from PIL import Image,ImageFont,ImageDraw
from pathlib import Path
import numpy as np
r=Path('/tmp/scanai-eval-extra')
r.mkdir(exist_ok=True)
for lang,lines in [('eng',['Please send the report by Monday.','Contact the office for help.','Check your address and order number.','The total is 1,240 rupees.']),('ben',['আমাদের গ্রাম খুব সুন্দর।','শিশুরা মাঠে খেলা করে।','আমি বই পড়তে ভালোবাসি।','আমাদের বাড়ি নদীর পাশে।'])]:
    for i,(angle,pt) in enumerate([(0,34),(-2,26),(2.8,38),(-7.5,31),(6.5,38),(0.7,29)]):
        font=ImageFont.truetype(str(Path(__file__).resolve().parents[1]/'app/src/main/assets')+'/'+('latin.ttf' if lang=='eng' else 'bengali.ttf'),pt)
        data=Image.new('L',(960,460),241)
        draw=ImageDraw.Draw(data)
        for j,t in enumerate(lines):draw.text((65,50+80*j),t,font=font,fill=57)
        data=data.rotate(angle,expand=True,resample=Image.Resampling.BICUBIC,fillcolor=241)
        if i%2:
            yy,xx=np.indices((data.height,data.width))
            noise=np.random.default_rng(540+i).normal(0,3,xx.shape)
            data=Image.fromarray(np.clip(np.asarray(data)*(.6+.35*(xx/data.width))+noise,0,255).astype(np.uint8))
        data.convert('RGB').save(r/f'{lang}-{i}.png')
        (r/f'{lang}-{i}.txt').write_text('\n'.join(lines))
