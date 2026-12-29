#!/usr/bin/env python3
"""Makes the program icon from res/icon-src.png -> res/djm800.ico, res/djm800.icns (macOS), java/res/djm/icon<N>.png, installer pictures."""
import math, os
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
S = 1024

SPLASH_COLS = 3      # the frames of the start animation lie in a grid of 3 columns (9 frames -> 3 x 3; every side stays under 2048 pixels)

def make():
    """12.5.1: the icon is the picture res/icon-src.png (512 x 512 pixel art). Enlarged without smoothing first, so that
    the pixels keep sharp edges in the big sizes; every size is then cut down from that."""
    src = Image.open(f"{ROOT}/res/icon-src.png").convert("RGBA")
    return src.resize((S * 2, S * 2), Image.NEAREST).resize((S, S), Image.LANCZOS)

def splash(path):
    """The start animation res/splash.gif as one PNG: every frame drawn in full (transparent where the GIF is), frames
    side by side in a grid of SPLASH_COLS columns. The programs show the frames themselves, so no GIF decoder is needed
    on any platform. Returns (frames, milliseconds per frame, frame width, frame height)."""
    g = Image.open(f"{ROOT}/res/splash.gif")
    n, (w, h) = g.n_frames, g.size
    rows = (n + SPLASH_COLS - 1) // SPLASH_COLS
    sheet = Image.new("RGBA", (w * SPLASH_COLS, h * rows), (0, 0, 0, 0))
    ms = set()
    for i in range(n):
        g.seek(i); ms.add(g.info.get("duration", 100))
        f = g.convert("RGBA")
        clean = Image.new("RGBA", (w, h), (0, 0, 0, 0)); clean.paste(f, (0, 0), f.getchannel("A").point(lambda a: 255 if a > 127 else 0))
        sheet.paste(clean, ((i % SPLASH_COLS) * w, (i // SPLASH_COLS) * h))
    assert len(ms) == 1, "the frames of res/splash.gif have different lengths: %s" % ms
    os.makedirs(os.path.dirname(path), exist_ok=True); sheet.save(path, optimize=True)
    return n, ms.pop(), w, h

def font(sz, bold=True):
    for p in ("/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf" if bold else "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
              "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf" if bold else "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"):
        if os.path.exists(p): return ImageFont.truetype(p, sz)
    return ImageFont.load_default()

def icns(im, path):
    """macOS icon file (.icns): PNG pictures of 128 ... 1024 pixels. The drawing takes 824 of 1024 pixels, as Apple's icon grid asks."""
    import io, struct
    base = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    base.alpha_composite(im.resize((824, 824), Image.LANCZOS), (100, 100))
    parts = b""
    for kind, size in ((b"ic07", 128), (b"ic08", 256), (b"ic09", 512), (b"ic10", 1024), (b"ic11", 32), (b"ic12", 64), (b"ic13", 256), (b"ic14", 512)):
        f = io.BytesIO(); base.resize((size, size), Image.LANCZOS).save(f, "PNG", optimize=True)
        parts += kind + struct.pack(">I", 8 + len(f.getvalue())) + f.getvalue()
    with open(path, "wb") as o: o.write(b"icns" + struct.pack(">I", 8 + len(parts)) + parts)

def android(res):
    """Launcher icons of the Android app: <res>/mipmap-*/ic_launcher.png (tools/build_android.sh: make_icon.py android DIR)."""
    im = make()
    for name, size in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
        os.makedirs(f"{res}/mipmap-{name}", exist_ok=True)
        im.resize((size, size), Image.LANCZOS).save(f"{res}/mipmap-{name}/ic_launcher.png", optimize=True)
    if len(__import__("sys").argv) >= 4: print("android splash:", splash(__import__("sys").argv[3] + "/splash.png"))   # make_icon.py android RES ASSETS
    print("android icons written to", res)

def main():
    import sys
    if len(sys.argv) >= 3 and sys.argv[1] == "android":
        return android(sys.argv[2])
    im = make()
    os.makedirs(f"{ROOT}/res", exist_ok=True); os.makedirs(f"{ROOT}/java/res/djm", exist_ok=True); os.makedirs(f"{ROOT}/installer", exist_ok=True)
    sizes = [16, 24, 32, 48, 64, 128, 256]
    im.resize((256, 256), Image.LANCZOS).save(f"{ROOT}/res/djm800.ico", sizes=[(s, s) for s in sizes])
    for s in (16, 32, 48, 256): im.resize((s, s), Image.LANCZOS).save(f"{ROOT}/java/res/djm/icon{s}.png")
    # installer pictures (NSIS Modern UI): side picture 164x314, header 150x57, 24-bit BMP
    side = Image.new("RGB", (164, 314), (16, 16, 18))
    g = ImageDraw.Draw(side)
    for y in range(314): g.line([0, y, 164, y], fill=(int(26 - y * 0.04), int(26 - y * 0.04), int(30 - y * 0.04)))
    ic = im.resize((132, 132), Image.LANCZOS); side.paste(ic, (16, 34), ic)
    g.text((82, 196), "DJM-800", font=font(24), fill=(255, 255, 255), anchor="mm")
    g.text((82, 222), "DJ App 12", font=font(15), fill=(255, 154, 31), anchor="mm")
    g.text((82, 262), "2 × CDJ-1000MK3", font=font(11, False), fill=(170, 170, 176), anchor="mm")
    g.text((82, 278), "Java UI + Rust engine", font=font(11, False), fill=(170, 170, 176), anchor="mm")
    side.save(f"{ROOT}/installer/side.bmp")
    head = Image.new("RGB", (150, 57), (255, 255, 255))
    ic = im.resize((49, 49), Image.LANCZOS); head.paste(ic, (97, 4), ic)
    head.save(f"{ROOT}/installer/header.bmp")
    icns(im, f"{ROOT}/res/djm800.icns")
    print("splash frames, ms, width, height:", splash(f"{ROOT}/java/res/djm/splash.png"))
    print("icon written:", os.path.getsize(f"{ROOT}/res/djm800.ico"), "bytes; macOS icon:", os.path.getsize(f"{ROOT}/res/djm800.icns"), "bytes")

main()
