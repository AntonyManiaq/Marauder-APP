# Java window, part 9 (12.5.1): the start animation and the new icon
#   J9_PHASE=1  started with "--splash 40" (the animation would run 40 times): what is shown, the click that ends it, the program after it
#   J9_PHASE=2  started with "--splash 2" (as a normal start does): the animation ends by itself after two rounds
import sys, os, json, time, struct, io; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
from PIL import Image, ImageChops, ImageStat
import threading, numpy as np
PHASE = int(os.environ.get("J9_PHASE", "1"))
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
gif = Image.open(ROOT + "/res/splash.gif"); N = gif.n_frames; GW, GH = gif.size
def gframe(i):
    """frame i of the animation as the user's GIF has it, on white"""
    gif.seek(i); f = gif.convert("RGBA"); bg = Image.new("RGB", gif.size, (255, 255, 255)); bg.paste(f, (0, 0), f.getchannel("A").point(lambda a: 255 if a > 127 else 0)); return bg

# ---- the real screen, from the start of the program on: Xvfb keeps it in a file (xvfb-run -fbdir, XWD format)
SX, SY = (1760 - GW - 72) // 2 + 36, (1040 - GH - 72) // 2 + 36           # where the picture of a centred animation window lies
REF = [np.asarray(gframe(i).convert("L"), dtype=np.int16)[::3, ::3] for i in range(N)]
watch = []; watching = True
def screen():
    fb = "/tmp/jt/fb/Xvfb_screen0"
    h = np.fromfile(fb, dtype=">u4", count=25); off = int(h[0]) + int(h[19]) * 12; W, H, bpl = int(h[4]), int(h[5]), int(h[12])
    return np.memmap(fb, dtype=np.uint8, mode="r", offset=off, shape=(H, bpl))[:, :W * 4].reshape(H, W, 4)
def watcher():
    t0 = time.time(); m = None
    while watching:
        try:
            if m is None: m = screen()
            g = m[SY:SY + GH:3, SX:SX + GW * 1:3, :3].astype(np.int16).mean(axis=2)
            d = [float(np.abs(g - r).mean()) for r in REF]; f = int(np.argmin(d))
            watch.append((time.time() - t0, f if d[f] < 2.0 else -1, int(m[40, 40, :3].max())))
        except Exception as e: watch.append((time.time() - t0, -2, 0))
        time.sleep(0.02)
if PHASE == 2: threading.Thread(target=watcher, daemon=True).start()

j = J(); check = j.check; w = j.w
sp = lambda **kw: j("splash", **kw)
def diff(a, b): return sum(ImageStat.Stat(ImageChops.difference(a.convert("RGB"), b.convert("RGB"))).mean) / 3

if PHASE == 1:
    s = sp()
    check("start: the animation is on the screen, the program window is not yet", s["on"] and not s["main"] and s["ended"] == "", str({k: s[k] for k in ("on", "main", "ended", "ms")}))
    gif.seek(0); check("animation: frames and speed are those of the GIF (%d frames, %d ms each)" % (N, gif.info["duration"]), s["frames"] == N and s["frameMs"] == gif.info["duration"] and (s["fw"], s["fh"]) == (GW, GH), str((s["frames"], s["frameMs"], s["fw"], s["fh"])))
    check("animation: a window of its own in the middle of the screen, the picture in full size", s["w"] == GW + 72 and s["h"] == GH + 72 and abs(s["x"] + s["w"] / 2 - 880) <= 1 and abs(s["y"] + s["h"] / 2 - 520) <= 1, str((s["x"], s["y"], s["w"], s["h"])))
    check("start: the program is built behind the animation (engine connected, decks ready)", j.wait(lambda: j.st()["ready"], 30) and sp()["on"] and not sp()["main"], "")
    w(2400); s = sp(); seen = s["seen"]
    steps = [(b - a) % N for a, b in zip(seen, seen[1:])]                         # one step at a time (two when the machine was busy)
    check("animation: all %d frames are shown, in order, round after round" % N, set(seen) == set(range(N)) and all(x in (1, 2) for x in steps) and steps.count(1) >= 0.8 * len(steps) and len(seen) >= N * 2, str(seen))
    check("animation: the robot keeps dancing while the program is being built behind it (%d ms, %d frames)" % (s["builtMs"], s["duringBuild"]), s["duringBuild"] >= max(2, s["builtMs"] // s["frameMs"] - 2), "")
    check("animation: the frame on the screen is the one the clock asks for", abs(s["frame"] - s["ms"] // s["frameMs"] % N) in (0, 1, N - 1) and s["paints"] >= len(seen) * 0.6, "frame %d at %d ms, %d paints" % (s["frame"], s["ms"], s["paints"]))
    worst = 0; got = set()
    for k in range(60):                                                             # every frame as it is painted, against the GIF
        a = sp()["frame"]; sp(path=TP + "splash.png"); b = sp()["frame"]
        if a != b or a in got: time.sleep(0.03); continue
        im = Image.open("/tmp/jt/splash.png"); got.add(a)
        worst = max(worst, diff(im.crop((36, 36, 36 + GW, 36 + GH)), gframe(a)))
        if a == 0: im.save("/tmp/jt/j9-splash.png")
        if len(got) == N: break
    check("picture: each of the %d frames on the screen is the frame of the GIF, on white" % N, len(got) == N and worst < 0.5, "frames compared %s, largest mean difference %.3f of 255" % (sorted(got), worst))
    im = Image.open("/tmp/jt/splash.png"); check("picture: white around the robot", all(im.getpixel(p) == (255, 255, 255) for p in ((3, 3), (im.width - 4, 3), (3, im.height - 4), (im.width - 4, im.height - 4), (18, im.height // 2))), "")
    worst = 9; s = sp()
    r = sp(screen=TP + "screen.png"); a = r["frame"]                               # the real screen: the animation window is on it, nothing of the program
    scr = Image.open("/tmp/jt/screen.png").convert("RGB"); scr.save("/tmp/jt/j9-screen.png")
    crop = scr.crop((s["x"] + 36, s["y"] + 36, s["x"] + 36 + GW, s["y"] + 36 + GH)); ds = [diff(crop, gframe(i)) for i in range(N)]; on_screen = ds.index(min(ds))
    if a >= 0 and (a - on_screen) % N <= 2: worst = min(ds)             # the frame asked for, or the one or two before it (Wine puts a frame on the screen late)
    edge = [scr.getpixel((s["x"] + 5, s["y"] + 5)), scr.getpixel((s["x"] + s["w"] - 6, s["y"] + s["h"] - 6))]; out = [scr.getpixel((s["x"] - 20, s["y"] + 100)), scr.getpixel((40, 40)), scr.getpixel((scr.width - 40, scr.height - 40))]
    check("screen: the robot is really on the screen, in a white box, and the program window is not", worst < 0.5 and all(p == (255, 255, 255) for p in edge) and all(max(p) < 40 for p in out), "frame %d asked, frame %d on the screen, differs by %.3f, box %s, outside %s" % (a, on_screen, worst, edge, out))
    s = sp(); check("still running after %d ms (asked to play 40 times), window still hidden" % s["ms"], s["on"] and not s["main"] and s["ms"] > 2 * N * s["frameMs"], "")
    s = sp(click=True); w(400); s = sp()
    check("click: the animation goes, the program window is there", not s["on"] and s["main"] and s["ended"] == "click", str({k: s[k] for k in ("on", "main", "ended", "shownMs")}))
    # the program after it
    click = lambda k, **kw: j("click", key=k, **kw)
    j("add", files=[M + "sine1k.mp3"])
    ok = j.wait(lambda: j.st()["lib"] >= 1, 60); w(400); j("load", deck="A", i=0); w(600)
    j.start(); click("playA"); w(1500); s = j.st(); click("playA"); w(300); j.stop()
    check("after the animation: a file is added, loaded and plays by a mouse click on the deck", ok and s["A"]["pos"] > 0.8 and s["meters"][0] > 0, "pos %.2f, meter %.3f" % (s["A"]["pos"], s["meters"][0]))
    # ---- the icon
    src = Image.open(ROOT + "/res/icon-src.png").convert("RGBA")
    def near(im, size):
        """how far a picture is from the user's icon picture at that size (alpha included)"""
        return sum(ImageStat.Stat(ImageChops.difference(im.convert("RGBA"), src.resize((size, size), Image.LANCZOS))).mean) / 4
    ic = sp()["icons"]; f256 = Image.open(ROOT + "/java/res/djm/icon256.png").convert("RGBA")
    want = [dict(w=n, h=n) for n in (16, 32, 48, 256)]
    big = [x for x in ic if x["w"] == 256][0] if any(x["w"] == 256 for x in ic) else {}
    px = lambda p: (p[0] << 16) | (p[1] << 8) | p[2]
    check("icon: the window carries the new picture in 16, 32, 48 and 256 pixels", [dict(w=x["w"], h=x["h"]) for x in ic] == want and big.get("mid") == px(f256.getpixel((128, 128))) and big.get("top") == px(f256.getpixel((128, 32))) and big.get("corner") == 0 and near(f256, 256) < 1.0, "%s, file differs from the picture by %.2f" % (ic, near(f256, 256)))
    ico = Image.open(ROOT + "/res/djm800.ico"); sizes = sorted(ico.info["sizes"]); ico.size = (256, 256)
    check("icon: the Windows icon file holds the picture in 16 ... 256 pixels", sizes == [(n, n) for n in (16, 24, 32, 48, 64, 128, 256)] and near(ico, 256) < 1.0, "%s, differs by %.2f" % (sizes, near(ico, 256)))
    raw = open(ROOT + "/res/djm800.icns", "rb").read(); pos = 8; parts = {}
    while pos < len(raw): kind, ln = raw[pos:pos + 4], struct.unpack(">I", raw[pos + 4:pos + 8])[0]; parts[kind] = raw[pos + 8:pos + ln]; pos += ln
    m = Image.open(io.BytesIO(parts[b"ic09"])).convert("RGBA"); inner = m.crop((50, 50, 462, 462))          # Apple's grid: the picture takes 824 of 1024
    check("icon: the Mac icon file holds the picture (8 sizes, inside Apple's margin)", raw[:4] == b"icns" and len(parts) == 8 and m.size == (512, 512) and near(inner, 412) < 1.5 and m.getpixel((10, 256))[3] == 0, "%d parts, differs by %.2f" % (len(parts), near(inner, 412)))
    sheet = Image.open(ROOT + "/java/res/djm/splash.png"); bad = 0
    for i in range(N):
        fr = sheet.crop(((i % 3) * GW, (i // 3) * GH, (i % 3 + 1) * GW, (i // 3 + 1) * GH)); bg = Image.new("RGB", (GW, GH), (255, 255, 255)); bg.paste(fr, (0, 0), fr)
        if diff(bg, gframe(i)) != 0: bad += 1
    check("animation file: its %d frames are exactly the frames of the GIF" % N, sheet.size == (3 * GW, 3 * GH) and bad == 0, "%s, %d frames differ" % (sheet.size, bad))
    ja = open(ROOT + "/java/src/djm/Splash.java").read(); an = open(ROOT + "/android/src/com/djm800/app/MainActivity.java").read(); K = "FRAMES = %d, COLS = 3, FRAME_MS = %d, LOOPS = 2" % (N, gif.info["duration"])
    check("Android: its animation uses the same frames, speed and number of rounds as the desktop one", K in ja and K in an and 'getAssets().open("splash.png")' in an, K)
else:
    ok = j.wait(lambda: sp()["main"], 30, 0.05); s = sp(); full = s["loops"] * s["frames"] * s["frameMs"]
    check("normal start: the animation plays twice (%d ms) and then gives way to the program by itself" % full, ok and not s["on"] and s["ended"] == "time" and s["loops"] == 2 and full <= s["shownMs"] <= full + 1500, str({k: s[k] for k in ("on", "main", "ended", "shownMs", "loops")}))
    check("normal start: the program is ready", j.wait(lambda: j.st()["ready"], 30), "")
    w(300); watching = False; w(100)
    robot = [(t, f) for t, f, bg in watch if f >= 0]; fr = [f for i, (t, f) in enumerate(robot) if i == 0 or robot[i - 1][1] != f]; steps = [(b - a) % N for a, b in zip(fr, fr[1:])]
    dur = (robot[-1][0] - robot[0][0]) * 1000 if robot else 0; gaps = [b[0] - a[0] for a, b in zip(watch, watch[1:])]
    check("real screen: the robot was on it for the whole animation (%.0f ms seen, %d ms played)" % (dur, s["shownMs"]), robot and abs(dur - s["shownMs"]) < 400, "screen looked at %d times, longest pause %.0f ms" % (len(watch), max(gaps) * 1000 if gaps else 0))
    if os.environ.get("J_WINE"):      # Wine draws slowly and maps the window late: frames are skipped there; the order must still hold
        check("real screen (Wine): the robot danced in the right order (frames may be skipped: Wine draws slowly)", len(fr) >= N and all(x in (1, 2, 3) for x in steps), str(fr))
    else:
        check("real screen: it danced from the first moment - frame after frame, two rounds, no standstill", len(fr) >= 2 * N - 2 and fr[0] == 0 and all(x in (1, 2) for x in steps) and steps.count(1) >= 0.7 * len(steps), str(fr))
    still = max((b[0] - a[0] for a, b in zip([r for i, r in enumerate(robot) if i == 0 or robot[i - 1][1] != r[1]], [r for i, r in enumerate(robot) if i == 0 or robot[i - 1][1] != r[1]][1:])), default=9) * 1000
    check("real screen: no frame stood longer than a quarter of a second (longest %.0f ms; a frame lasts %d ms)" % (still, s["frameMs"]), still < (400 if os.environ.get("J_WINE") else 250), "built in %d ms" % s["builtMs"])
    after = [x for x in watch if x[0] > robot[-1][0] + 0.25] if robot else []
    check("real screen: afterwards the program window is there instead", after and all(f == -1 for t, f, bg in after), str(after[:3]))
sys.exit(0 if j.done() else 1)
