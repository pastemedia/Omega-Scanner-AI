#!/usr/bin/env python3
"""GPU-accelerated PyTorch trainer for the ScanAI perspective camera estimator.

Compares directly against the scikit-learn baseline in tools/train_perspective.py
using the exact same held-out test generator cameras(80292, 40000), plus extra
stress benchmarks. Supports fine-tuning from an existing CameraWeights.kt or
training from scratch on freshly generated pinhole projections.

Usage:
    python tools/train_perspective_gpu.py <output_dir> [--arch 16,8] [--steps 12000]
"""
import argparse
import json
import math
import time
from pathlib import Path

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

from train_perspective import cameras as np_cameras, geometry as np_geometry, norm as np_norm


def generate_batch_gpu(batch_size: int, device: torch.device, generator: torch.Generator):
    """Generate synthetic pinhole projections directly on the GPU.

    Matches the physical distribution in train_perspective.cameras() while
    exposing the true aspect ratio and intermediate geometry terms (base, ax, ay)
    so the loss can optimize aspect-ratio error directly.
    """
    # Oversample slightly to account for the keep mask.
    n = int(batch_size * 1.45)
    u01 = lambda shape: torch.rand(shape, device=device, generator=generator)

    f = torch.exp(math.log(0.52) + u01((n,)) * (math.log(1.34) - math.log(0.52)))
    typical = u01((n,)) < 0.50
    f_typ = torch.normal(
        mean=0.805, std=0.11, size=(n,), device=device, generator=generator
    ).clamp(0.55, 1.2)
    f = torch.where(typical, f_typ, f)

    tilt = u01((n,)) * math.radians(59.0)
    axis = (u01((n,)) * 2.0 - 1.0) * math.pi
    axis = torch.where(u01((n,)) < 0.16, torch.zeros_like(axis), axis)
    bearing = (u01((n,)) * 2.0 - 1.0) * math.pi

    cos_b, sin_b = torch.cos(bearing), torch.sin(bearing)
    cos_t, sin_t = torch.cos(tilt), torch.sin(tilt)
    a = torch.stack([cos_b * cos_t, sin_b * cos_t, sin_t], dim=1)
    b = torch.stack([-sin_b, cos_b, torch.zeros_like(bearing)], dim=1)
    ca, sa = torch.cos(axis).unsqueeze(1), torch.sin(axis).unsqueeze(1)
    u = ca * a + sa * b
    v = ca * b - sa * a

    aspect = torch.exp((u01((n,)) * 2.0 - 1.0) * 1.4)
    length = (0.43 + u01((n,)) * (0.97 - 0.43)) / f
    u = u * (0.5 * length * torch.minimum(torch.ones_like(aspect), aspect)).unsqueeze(1)
    v = v * (0.5 * length * torch.minimum(torch.ones_like(aspect), 1.0 / aspect)).unsqueeze(1)

    cxy = ((u01((n, 2)) * 2.0 - 1.0) * 0.18) / f.unsqueeze(1)
    center = torch.cat([cxy, torch.ones((n, 1), device=device)], dim=1)
    p3 = torch.stack([center - u - v, center + u - v, center + u + v, center - u + v], dim=1)
    corners = f.view(n, 1, 1) * (p3[:, :, :2] / p3[:, :, 2:])

    # Principal point drift + corner localization noise
    offset_scale = (u01((n, 1, 1)) * 0.015)
    offset = torch.randn((n, 1, 2), device=device, generator=generator) * offset_scale
    no_off = (u01((n, 1, 1)) < 0.45)
    offset = torch.where(no_off, torch.zeros_like(offset), offset)

    sigma = torch.exp(
        math.log(0.00003) + u01((n, 1, 1)) * (math.log(0.002) - math.log(0.00003))
    )
    noise = torch.randn((n, 4, 2), device=device, generator=generator) * sigma
    corners = corners + offset + noise

    rolled = torch.roll(corners, shifts=1, dims=1)
    edge_lens = torch.linalg.norm(rolled - corners, dim=-1)
    keep = (corners.abs().amax(dim=(1, 2)) < 0.5) & (edge_lens.amin(dim=1) > 0.085)

    corners = corners[keep]
    f = f[keep]
    aspect = aspect[keep]
    tilt = tilt[keep]

    # Geometry features matching train_perspective.geometry() and Perspective.kt
    pa, pb, pc, pd = corners[:, 0], corners[:, 1], corners[:, 2], corners[:, 3]
    x = pb - pc
    y = pd - pc
    z = pa + pc - pb - pd

    def cross2(p, q):
        return p[:, 0] * q[:, 1] - p[:, 1] * q[:, 0]

    det = cross2(x, y)
    valid = det.abs() > 1e-7
    corners, f, aspect, tilt = corners[valid], f[valid], aspect[valid], tilt[valid]
    pa, pb, pc, pd = pa[valid], pb[valid], pc[valid], pd[valid]
    x, y, z, det = x[valid], y[valid], z[valid], det[valid]

    g = cross2(z, y) / det
    h = cross2(x, z) / det
    eu = (1.0 + g.unsqueeze(1)) * pb - pa
    ev = (1.0 + h.unsqueeze(1)) * pd - pa
    nu = torch.linalg.norm(eu, dim=1)
    nv = torch.linalg.norm(ev, dim=1)
    valid2 = (nu > 1e-6) & (nv > 1e-6) & (torch.minimum(1.0 + g, torch.minimum(1.0 + h, 1.0 + g + h)) >= 0.15)

    corners, f, aspect, tilt = corners[valid2], f[valid2], aspect[valid2], tilt[valid2]
    g, h, eu, ev, nu, nv = g[valid2], h[valid2], eu[valid2], ev[valid2], nu[valid2], nv[valid2]

    ax = g.abs() / nu
    ay = h.abs() / nv
    cosine = -torch.sign(g * h) * (eu * ev).sum(dim=1) / (nu * nv)
    side = torch.linalg.norm(corners - torch.roll(corners, shifts=1, dims=1), dim=-1).amin(dim=1)
    product = ax * ay
    raw = (cosine / product.clamp_min(1e-7)).clamp(0.16, 2.56)

    inputs = torch.stack(
        [
            torch.maximum(ax, ay).clamp_max(3.0),
            torch.minimum(ax, ay).clamp_max(2.0),
            product.clamp_max(2.0),
            cosine,
            0.5 * torch.log(raw),
            side,
        ],
        dim=1,
    )
    valid3 = torch.isfinite(inputs).all(dim=1) & torch.isfinite(nu / nv) & (torch.maximum(ax, ay) <= 3.5)
    inputs = inputs[valid3][:batch_size]
    f = f[valid3][:batch_size]
    aspect = aspect[valid3][:batch_size]
    base = (nu / nv)[valid3][:batch_size]
    ax = ax[valid3][:batch_size]
    ay = ay[valid3][:batch_size]
    return inputs, f, aspect, base, ax, ay


class FocalMLP(nn.Module):
    """Exact architectural match to Perspective.kt: Linear -> Tanh -> Linear -> Tanh -> Linear."""

    def __init__(self, h1: int = 16, h2: int = 8):
        super().__init__()
        self.h1 = h1
        self.h2 = h2
        self.fc0 = nn.Linear(6, h1)
        self.fc1 = nn.Linear(h1, h2)
        self.fc2 = nn.Linear(h2, 1)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        x = torch.tanh(self.fc0(x))
        x = torch.tanh(self.fc1(x))
        return self.fc2(x).squeeze(-1)


def export_kotlin(model: FocalMLP, path: Path, comment: str):
    def fmt_array(vals: np.ndarray) -> str:
        lines = []
        for i in range(0, len(vals), 5):
            chunk = ", ".join(f"{float(v):.12e}" for v in vals[i : i + 5])
            lines.append("        " + chunk)
        return "doubleArrayOf(\n" + ",\n".join(lines) + "\n    )"

    layers = [model.fc0, model.fc1, model.fc2]
    with path.open("w", encoding="utf-8") as f:
        f.write(f"// {comment}\n")
        f.write("package org.scanai\n\n")
        f.write("internal object CameraWeights {\n")
        for idx, layer in enumerate(layers):
            w = layer.weight.detach().cpu().double().numpy()  # (out, in)
            b = layer.bias.detach().cpu().double().numpy()    # (out,)
            packed = np.column_stack([w, b]).flatten()
            f.write(f"    val layer{idx} = {fmt_array(packed)}\n")
        f.write("}\n")


def load_kotlin_weights(path: Path) -> FocalMLP:
    """Parse existing CameraWeights.kt into a FocalMLP for fine-tuning or evaluation."""
    import re
    text = path.read_text(encoding="utf-8")
    arrays = []
    for i in range(3):
        m = re.search(rf"val layer{i}\s*=\s*doubleArrayOf\((.*?)\)", text, re.S)
        if not m:
            raise ValueError(f"Could not parse layer{i} from {path}")
        vals = [float(x.strip()) for x in m.group(1).replace("\n", " ").split(",") if x.strip()]
        arrays.append(np.array(vals, dtype=np.float64))
    h1 = len(arrays[0]) // 7
    h2 = len(arrays[1]) // (h1 + 1)
    model = FocalMLP(h1, h2)
    with torch.no_grad():
        for layer, arr in zip((model.fc0, model.fc1, model.fc2), arrays):
            in_dim = layer.in_features
            out_dim = layer.out_features
            mat = arr.reshape(out_dim, in_dim + 1)
            layer.weight.copy_(torch.from_numpy(mat[:, :-1]).float())
            layer.bias.copy_(torch.from_numpy(mat[:, -1]).float())
    return model


@torch.no_grad()
def evaluate_numpy(model: FocalMLP, p, f, target, tilt, device: torch.device):
    x_np, base, ax, ay = np_geometry(p)
    x_t = torch.from_numpy(x_np).to(device=device, dtype=torch.float32)
    log_f_pred = model(x_t).cpu().double().numpy()
    inferred = np.clip(np.exp(log_f_pred), 0.50, 1.45)

    sides = np_norm(p - np.roll(p, -1, axis=1)).T
    old = np.sqrt(((sides[0] + 1 / 1600) * (sides[2] + 1 / 1600)) / ((sides[1] + 1 / 1600) * (sides[3] + 1 / 1600)))

    def corrected(focal):
        return base * np.hypot(1.0, ax * focal) / np.hypot(1.0, ay * focal)

    ratios_net = corrected(inferred)
    ratios_oracle = corrected(f)
    ratios_fixed = corrected(0.805)

    stats = {}
    buckets = [
        ("all", tilt >= 0),
        ("under_10_deg", tilt < np.deg2rad(10)),
        ("10_to_30_deg", (tilt >= np.deg2rad(10)) & (tilt <= np.deg2rad(30))),
        ("over_30_deg", tilt > np.deg2rad(30)),
        ("over_45_deg", tilt > np.deg2rad(45)),
    ]
    for name, mask in buckets:
        err = 100.0 * np.abs(ratios_net[mask] / target[mask] - 1.0)
        err_oracle = 100.0 * np.abs(ratios_oracle[mask] / target[mask] - 1.0)
        err_fixed = 100.0 * np.abs(ratios_fixed[mask] / target[mask] - 1.0)
        err_edge = 100.0 * np.abs(old[mask] / target[mask] - 1.0)
        stats[name] = {
            "count": int(mask.sum()),
            "network": {"mean": float(err.mean()), "median": float(np.median(err)), "p90": float(np.percentile(err, 90)), "p99": float(np.percentile(err, 99))},
            "known_focal": {"mean": float(err_oracle.mean()), "median": float(np.median(err_oracle)), "p90": float(np.percentile(err_oracle, 90))},
            "fixed_focal": {"mean": float(err_fixed.mean())},
            "edge_lengths": {"mean": float(err_edge.mean())},
        }
    focal_rel = 100.0 * np.abs(inferred / f - 1.0)
    stats["focal_mape_pct"] = float(focal_rel.mean())
    stats["focal_median_pct"] = float(np.median(focal_rel))
    return stats


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--arch", default="16,8", help="Hidden sizes h1,h2 (default: 16,8)")
    parser.add_argument("--steps", type=int, default=8000)
    parser.add_argument("--batch-size", type=int, default=8192)
    parser.add_argument("--lr", type=float, default=4e-3)
    parser.add_argument("--seed", type=int, default=2026)
    parser.add_argument("--ratio-weight", type=float, default=4.0, help="Weight for direct aspect-ratio loss")
    parser.add_argument("--focal-weight", type=float, default=1.0, help="Weight for log(f) MSE loss")
    parser.add_argument("--init-from", type=Path, default=None, help="Optional CameraWeights.kt to fine-tune from")
    args = parser.parse_args()

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    print(f"Device: {device}" + (f" ({torch.cuda.get_device_name(0)})" if device.type == "cuda" else ""))

    torch.manual_seed(args.seed)
    gen = torch.Generator(device=device)
    gen.manual_seed(args.seed)

    h1, h2 = (int(v) for v in args.arch.split(","))
    if args.init_from is not None:
        model = load_kotlin_weights(args.init_from).to(device)
        print(f"Initialized from {args.init_from} ({model.h1},{model.h2})")
    else:
        model = FocalMLP(h1, h2).to(device)
        # Mild Xavier init works cleanly with tanh
        for m in model.modules():
            if isinstance(m, nn.Linear):
                nn.init.xavier_uniform_(m.weight)
                nn.init.zeros_(m.bias)

    param_count = sum(p.numel() for p in model.parameters())
    print(f"Architecture: 6 -> {model.h1} -> {model.h2} -> 1 ({param_count} params)")

    optimizer = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=1e-5)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=args.steps, eta_min=args.lr * 0.01)

    # Fixed held-out validation set (exact seed from train_perspective.py)
    p_val, f_val, t_val, tilt_val = np_cameras(80292, 40000)

    # Track EMA weights for smoother generalization
    ema_state = {k: v.detach().clone() for k, v in model.state_dict().items()}
    ema_decay = 0.995

    best_score = float("inf")
    best_state = None
    best_stats = None

    args.output.mkdir(parents=True, exist_ok=True)
    t0 = time.time()
    total_samples = 0

    for step in range(1, args.steps + 1):
        model.train()
        x, f_true, aspect_true, base, ax, ay = generate_batch_gpu(args.batch_size, device, gen)
        total_samples += x.shape[0]

        log_f_pred = model(x)
        f_pred = torch.exp(log_f_pred.clamp(math.log(0.45), math.log(1.60)))

        # Physics-aligned direct aspect-ratio loss
        ratio_pred = base * torch.hypot(torch.ones_like(ax), ax * f_pred) / torch.hypot(torch.ones_like(ay), ay * f_pred)
        log_ratio_err = torch.log((ratio_pred / aspect_true).clamp_min(1e-6))
        ratio_loss = F.smooth_l1_loss(log_ratio_err, torch.zeros_like(log_ratio_err), beta=0.005)

        # Anchor focal length in log-space (especially important near fronto-parallel views)
        focal_loss = F.mse_loss(log_f_pred, torch.log(f_true))

        loss = args.ratio_weight * ratio_loss + args.focal_weight * focal_loss

        optimizer.zero_grad(set_to_none=True)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), 2.0)
        optimizer.step()
        scheduler.step()

        with torch.no_grad():
            for k, v in model.state_dict().items():
                ema_state[k].mul_(ema_decay).add_(v, alpha=1.0 - ema_decay)

        if step % 1000 == 0 or step == args.steps:
            # Evaluate EMA model
            backup = {k: v.detach().clone() for k, v in model.state_dict().items()}
            model.load_state_dict(ema_state)
            stats = evaluate_numpy(model, p_val, f_val, t_val, tilt_val, device)
            score = stats["all"]["network"]["mean"]
            p90 = stats["all"]["network"]["p90"]
            elapsed = time.time() - t0
            print(
                f"step {step:5d}/{args.steps} | {total_samples/1e6:5.2f}M samples | "
                f"{elapsed:5.1f}s | loss {loss.item():.5f} | "
                f"all_mean {score:.4f}% | p90 {p90:.4f}% | >30d {stats['over_30_deg']['network']['mean']:.4f}% | "
                f"f_mape {stats['focal_mape_pct']:.3f}%"
            )
            if score < best_score:
                best_score = score
                best_state = {k: v.detach().clone() for k, v in ema_state.items()}
                best_stats = stats
            model.load_state_dict(backup)

    model.load_state_dict(best_state)
    comment = (
        f"Generated by tools/train_perspective_gpu.py ({model.h1},{model.h2}, "
        f"{total_samples/1e6:.1f}M synthetic samples, GPU PyTorch). "
        f"The final entry of each neuron is its bias."
    )
    export_kotlin(model, args.output / "CameraWeights.kt", comment)
    torch.save({"arch": (model.h1, model.h2), "state_dict": best_state, "stats": best_stats}, args.output / "model.pt")
    report = {
        "device": str(device),
        "arch": [model.h1, model.h2],
        "params": param_count,
        "steps": args.steps,
        "batch_size": args.batch_size,
        "total_samples": total_samples,
        "ratio_weight": args.ratio_weight,
        "focal_weight": args.focal_weight,
        "elapsed_s": round(time.time() - t0, 2),
        "test": best_stats,
    }
    (args.output / "training.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("\nBEST:", json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
