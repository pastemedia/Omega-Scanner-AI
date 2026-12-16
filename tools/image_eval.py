"""Run ScanAI's compiled imaging code with lightweight desktop Bitmap adapters."""
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory


def add_libraries(parser):
    parser.add_argument("--opencv", type=Path, default=os.getenv("OPENCV_JAR"),
                        help="Path to OpenCV Java jar, or set OPENCV_JAR")
    parser.add_argument("--native", type=Path, default=os.getenv("OPENCV_NATIVE"),
                        help="Path to matching native library, or set OPENCV_NATIVE")
    parser.add_argument("--kotlin", type=Path, help="Kotlin standard library (defaults to Gradle cache)")


def run_bridge(args, name, source, inputs):
    lib = args.kotlin or next(Path.home().glob(
        ".gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/*/*/kotlin-stdlib-2.0.21.jar"), None)
    if not args.opencv or not args.native or not lib:
        raise SystemExit("Scoring requires --opencv, --native and --kotlin. See score --help.")
    with TemporaryDirectory() as work:
        files = []
        for stem, code in ((name, source), ("Bitmap", BITMAP), ("Utils", UTILS)):
            path = Path(work) / f"{stem}.java"
            path.write_text(code)
            files.append(path)
        cp = os.pathsep.join(map(str, [work, args.classes, args.opencv, lib]))
        subprocess.run(["javac", "-proc:none", "-sourcepath", "", "-classpath", cp,
                        "-d", work, *files], check=True)
        cmd = ["java", "-XX:ActiveProcessorCount=1", "-classpath", cp, name,
               args.native.resolve(), *inputs]
        return subprocess.check_output(cmd, text=True).splitlines()


BITMAP = """
package android.graphics;
import org.opencv.core.*;
public class Bitmap {
    public enum Config { ARGB_8888 }
    public Mat mat=new Mat();
    public int getWidth(){ return mat.width(); }
    public int getHeight(){ return mat.height(); }
    public void recycle(){ mat.release(); }
    public static Bitmap createScaledBitmap(Bitmap src,int w,int h,boolean filter){
        Bitmap result=new Bitmap();
        org.opencv.imgproc.Imgproc.resize(src.mat,result.mat,new Size(w,h));
        return result;
    }
    public static Bitmap createBitmap(int w,int h,Config config){ return new Bitmap(); }
}
"""
UTILS = """
package org.opencv.android;
import android.graphics.Bitmap;
import org.opencv.core.Mat;
import org.opencv.imgproc.Imgproc;
public class Utils {
    public static void bitmapToMat(Bitmap b,Mat src){ b.mat.copyTo(src); }
    public static void matToBitmap(Mat src,Bitmap b){
        if(src.channels()==4) src.copyTo(b.mat);
        else Imgproc.cvtColor(src,b.mat,src.channels()==3?Imgproc.COLOR_RGB2RGBA:Imgproc.COLOR_GRAY2RGBA);
    }
}
"""
