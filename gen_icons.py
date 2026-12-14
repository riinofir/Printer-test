# Membuat ikon adaptif Android dari icon-only.png
# pemakaian: python3 gen_icons.py icon-only.png app/src/main/res
import sys, os
from PIL import Image, ImageChops

src, res = sys.argv[1], sys.argv[2]
im = Image.open(src).convert("RGB")
# potong bagian putih di sekeliling logo
bbox = ImageChops.difference(im, Image.new("RGB", im.size, (255, 255, 255))).getbbox()
logo = im.crop(bbox)

sizes = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
for name, px in sizes.items():
    d = os.path.join(res, "mipmap-" + name)
    os.makedirs(d, exist_ok=True)
    canvas = Image.new("RGB", (px, px), (255, 255, 255))
    target = int(px * 0.56)  # tetap di dalam area aman ikon adaptif
    k = target / max(logo.size)
    l = logo.resize((max(1, round(logo.width * k)), max(1, round(logo.height * k))), Image.LANCZOS)
    canvas.paste(l, ((px - l.width) // 2, (px - l.height) // 2))
    canvas.save(os.path.join(d, "ic_launcher_foreground.png"))

d = os.path.join(res, "mipmap-anydpi")
os.makedirs(d, exist_ok=True)
with open(os.path.join(d, "ic_launcher.xml"), "w") as f:
    f.write('''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@android:color/white"/>
    <foreground android:drawable="@mipmap/ic_launcher_foreground"/>
</adaptive-icon>
''')
