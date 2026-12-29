"""Test tracks for tests/t1.py ... t5.py in /tmp/media (needs an ffmpeg binary: the one of the Python package imageio-ffmpeg is used)."""
import numpy as np, wave, os, subprocess
D = "/tmp/media/"; os.makedirs(D, exist_ok=True); sr = 44100
def save(name, y):
    w = wave.open(D + name, 'wb'); w.setnchannels(2); w.setsampwidth(2); w.setframerate(sr)
    w.writeframes((np.clip(np.stack([y, y], 1), -1, 1) * 32767).astype('<i2').tobytes()); w.close()
t = np.arange(sr * 40) / sr
save('sine1k.wav', 0.5 * np.sin(2 * np.pi * 1000 * t))
save('lohi.wav', 0.3 * np.sin(2 * np.pi * 100 * t) + 0.3 * np.sin(2 * np.pi * 8000 * t))
f = 200 + 50 * t; y = 0.5 * np.sin(2 * np.pi * np.cumsum(f) / sr); y[:sr // 2] = 0; save('sweep.wav', y)     # the pitch tells the position
bpm = 126; y = np.zeros(sr * 40); n = int(0.12 * sr); k = np.sin(2 * np.pi * np.cumsum(60 + 140 * np.exp(-np.arange(n) / sr * 40)) / sr) * np.exp(-np.arange(n) / sr * 25); i = 0
while True:
    s = int((0.25 + i * 60 / bpm) * sr)
    if s + n > len(y): break
    y[s:s + n] += 0.8 * k; i += 1
save('kick126.wav', y)
import imageio_ffmpeg; F = imageio_ffmpeg.get_ffmpeg_exe()
ff = lambda *a: subprocess.run([F, "-loglevel", "error", "-y", *a], check=True)
ff("-i", D + "sine1k.wav", "-b:a", "192k", D + "sine1k.mp3"); ff("-i", D + "kick126.wav", D + "kick126.flac"); ff("-i", D + "sweep.wav", "-c:a", "aac", "-b:a", "160k", D + "sweep.m4a")
ff("-i", D + "sweep.wav", "-c:a", "libvorbis", D + "sweep.ogg"); ff("-i", D + "sine1k.wav", "-ar", "96000", "-c:a", "pcm_s24le", D + "sine96.wav")
open(D + "bad.mp3", "w").write("not audio\n")

# 12.4: three tracks of 4 minutes (81 MB of decoded sound each) for the tests of the memory budget, tests/j7.py
import shutil
for i, (bpm, f0) in enumerate([(120, 440), (128, 550), (140, 660)]):
    n = sr * 240; y = np.zeros(n, dtype=np.float32); kn = int(0.12 * sr)
    k = (np.sin(2 * np.pi * np.cumsum(60 + 140 * np.exp(-np.arange(kn) / sr * 40)) / sr) * np.exp(-np.arange(kn) / sr * 25)).astype(np.float32); b = 0
    while True:
        s0 = int((0.25 + b * 60 / bpm) * sr)
        if s0 + kn > n: break
        y[s0:s0 + kn] += 0.6 * k; b += 1
    y += 0.25 * np.sin(2 * np.pi * f0 * np.arange(n, dtype=np.float32) / sr).astype(np.float32)
    w = wave.open(D + "tmp-long.wav", 'wb'); w.setnchannels(2); w.setsampwidth(2); w.setframerate(sr)
    w.writeframes((np.clip(np.stack([y, y], 1), -1, 1) * 32767).astype('<i2').tobytes()); w.close()
    ff("-i", D + "tmp-long.wav", "-b:a", "128k", D + "long%d.mp3" % (i + 1)); os.remove(D + "tmp-long.wav")

# 12.5: tracks with a known key, loudness and tags (tests/j8.py, tests/t8.py)
def chords(root, minor, sec=24, kick=128):
    """one chord per bar (sines with harmonics, a bass note) + a kick - the key is known"""
    prog = [[0, 3, 7], [5, 8, 12], [7, 10, 14], [0, 3, 7], [8, 12, 15], [7, 11, 14], [0, 3, 7], [0, 3, 7]] if minor else [[0, 4, 7], [5, 9, 12], [7, 11, 14], [0, 4, 7], [9, 12, 16], [7, 11, 14], [0, 4, 7], [0, 4, 7]]
    beat = 60 / kick; bar = int(sr * beat * 2); y = np.zeros(int(sr * sec)); tt = np.arange(bar) / sr; i = 0
    while (i + 1) * bar <= len(y):
        ch = prog[i % len(prog)]; s = np.zeros(bar)
        for j, semi in enumerate(ch):
            f = 261.6256 * 2 ** ((root + semi) / 12)
            for h in (1, 2, 3, 4): s += np.sin(2 * np.pi * f * h * tt) / h ** 2 * (1.0 if j == 0 else 0.8)
        fb = 65.4064 * 2 ** ((root + ch[0]) / 12); s += 1.5 * np.sin(2 * np.pi * fb * tt) + 0.7 * np.sin(2 * np.pi * 2 * fb * tt)
        y[i * bar:(i + 1) * bar] += 0.1 * s * np.exp(-tt * 1.5); i += 1
    n = int(0.12 * sr); k = np.sin(2 * np.pi * np.cumsum(60 + 140 * np.exp(-np.arange(n) / sr * 40)) / sr) * np.exp(-np.arange(n) / sr * 25); b = 0
    while int((0.1 + b * beat) * sr) + n <= len(y): s0 = int((0.1 + b * beat) * sr); y[s0:s0 + n] += 0.35 * k; b += 1
    return y
save('key-F#m.wav', chords(6, True)); save('key-Eb.wav', chords(3, False)); save('key-Am.wav', chords(9, True))
t10 = np.arange(sr * 12) / sr
save('loud-20.wav', 0.1 * np.sin(2 * np.pi * 997 * t10)); save('loud-8.wav', 0.1 * 10 ** (12 / 20) * np.sin(2 * np.pi * 997 * t10))    # -20 and -8 LUFS exactly (BS.1770)
md = lambda **kw: sum((["-metadata", "%s=%s" % (k, v)] for k, v in kw.items()), [])
ff("-i", D + "key-Am.wav", "-b:a", "160k", "-id3v2_version", "3", *md(title="Night Drive", artist="Тест Артист", album="Album One", genre="House", date="2021", TBPM="128", TKEY="Am"), D + "tagged.mp3")
ff("-i", D + "key-F#m.wav", *md(TITLE="Flac Song", ARTIST="Flac Artist", BPM="128", INITIALKEY="11A"), D + "tagged.flac")
ff("-i", D + "key-Eb.wav", "-c:a", "aac", "-b:a", "160k", *md(title="Mp4 Song", artist="Mp4 Artist", genre="Techno"), D + "tagged.m4a")
ff("-i", D + "key-Eb.wav", "-c:a", "libvorbis", "-q:a", "5", *md(TITLE="Ogg Song", ARTIST="Ogg Artist", KEY="D#"), D + "tagged.ogg")
ff("-i", D + "key-Am.wav", "-b:a", "128k", *md(title="Wrong Tag", TBPM="64", TKEY="Em"), D + "wrongtag.mp3")     # tags that disagree with the sound
