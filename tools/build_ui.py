#!/usr/bin/env python3
"""Builds ui/index.html (the control surface that is compiled into DJM800.exe) from the browser version 10:
ui/src/head.v10.html + ui/src/app.v10.js are taken as they are and patched so that all sound goes to the Rust engine
(ui/src/engine.js = the link, ui/src/devices.js + devices.html = the new Devices / Recordings part).
Every patch must match exactly once - the script stops otherwise."""
import os, re, sys
R = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'ui')
rd = lambda n: open(os.path.join(R, 'src', n), encoding='utf-8').read()
head, app, eng, dev, devhtml = rd('head.v10.html'), rd('app.v10.js'), rd('engine.js'), rd('devices.js'), rd('devices.html')
phone, phonecss, netmidi = rd('phone.js'), rd('phone.css'), rd('netmidi.html')
libjs = rd('library.js')                                                        # 12.4: playlists, kept library, memory budget   # 12.2: network MIDI, phone / tablet mode

def sub(s, old, new, what):
    if s.count(old) != 1:
        sys.exit('PATCH FAILED (%d matches): %s' % (s.count(old), what))
    return s.replace(old, new)

def cut(s, a, b, new, what, keep_b=True):
    """replace everything from marker a up to marker b (b itself is kept)"""
    if s.count(a) != 1 or s.count(b) < 1:
        sys.exit('CUT FAILED: %s (%d / %d)' % (what, s.count(a), s.count(b)))
    i = s.index(a); j = s.index(b, i + len(a))
    return s[:i] + new + s[j if keep_b else j + len(b):]

# ---------------------------------------------------------------- app.js
app = cut(app, "const ACx=window.AudioContext||window.webkitAudioContext;", "const gain=v=>",
          "const ctx=EN.ctx;   // v11: the audio graph lives in the Rust engine, EN mirrors the Web Audio calls\nfunction ac(){ return ctx; }\n", 'audio context')
app = sub(app, "G.recDest=ctx.createMediaStreamDestination(); G.micDest=ctx.createMediaStreamDestination(); G.hpDest=ctx.createMediaStreamDestination();",
          "G.rec=EN.node('rec'); G.recMaster=gain(1); G.recMic=gain(0); G.recMaster.connect(G.rec); G.recMic.connect(G.rec);", 'record sinks')
app = sub(app, "G.bal.connect(G.recDest);", "G.bal.connect(G.recMaster);", 'record master tap')
app = sub(app, " G.hpLevel.connect(G.hpDest);", "", 'headphone sink')
app = sub(app, "G.micFx.out.connect(G.micDest);", "G.micFx.out.connect(G.recMic);", 'record mic tap')
app = cut(app, "function reverseBuffer(b){", "function ensureSrc(d,dir){", "function reverseBuffer(b){ return EN.reversed(b); }\n", 'reverse buffer')
app = cut(app, "function firstSound(b){", "/* ================= library", "", 'analysis functions (the engine does it)')
# 12.4: the whole library section is ui/src/library.js (playlists, library kept between starts, limit of decoded sound)
app = cut(app, "/* ================= library ================= */", "function makeDemo(bpm,root){", libjs + "\n", 'library section')
app = cut(app, "function makeDemo(bpm,root){", "/* ================= UI builders", """let demoBusy=false;
async function loadDemos(){ if(demoBusy)return; demoBusy=true;
  try{ let t1=library.find(t=>t.demo===124), t2=library.find(t=>t.demo===128);
    if(!t1){ t1=addTrack('Demo House 124 BPM',await EN.demo(124,55,'Demo House 124 BPM'),124); t1.demo=124; }
    if(!t2){ t2=addTrack('Demo Tech 128 BPM',await EN.demo(128,49,'Demo Tech 128 BPM'),128); t2.demo=128; }
    t1.used=t2.used=++LIB.clock; renderLib(); loadTrack(A,t1); loadTrack(B,t2); log('Demo: Deck A = 124 BPM, Deck B = 128 BPM. Нажмите PLAY/PAUSE ▶ на CDJ.');
  }catch(e){ log('⚠ demo: '+(e&&e.message||e)); } demoBusy=false; }

""", 'demo tracks')
app = cut(app, "function impulse(sec){", "function buildFxUnit(type,t){", "", 'impulse response')
app = sub(app, "const c=ctx.createConvolver(); c.buffer=impulse(clamp(0.6+t*2,0.6,4));", "const c=EN.reverb(clamp(0.6+t*2,0.6,4));", 'reverb')
app = cut(app, "/* ================= record ================= */", "/* ================= MIDI ================= */", dev + "\n", 'record + devices sections')
app = cut(app, "$('refreshAudioBtn').onclick=refreshAudioDevices;", "$('refreshMidiBtn').onclick=refreshMidiDevices;", "", 'browser device handlers')
app = cut(app, "safe(asioInitUi,'asio-ui');", "let lastT=ctx.currentTime", "safe(devInitUi,'dev-ui');\n\n", 'device ui init')
app = sub(app, "if(micStream){ const db=peakDb(G.micAn); $('vuMic').style.width=clamp((db+26)/40*100,0,100)+'%'; if(mix.micMode===2)", "if(micStream){ const db=peakDb(G.micAn); if(mix.micMode===2)", 'mic vu')
app = cut(app, "$('audioInfo').textContent=", "log('v4 готово", "frame();\n", 'start of the frame loop')
app = sub(app, "time-stretch в браузере не реализован", "time-stretch не реализован", 'master tempo text')
app = sub(app, "log('v4 готово: DJM-800 + 2× CDJ-1000MK3.", "log('v11 готово: DJM-800 + 2× CDJ-1000MK3, звуковой движок на Rust.", 'ready line')
for bad in ['createMediaStream', 'decodeAudioData', 'getUserMedia', 'setSinkId', 'AudioWorklet', 'ScriptProcessor', 'MediaRecorder', 'getChannelData', 'createBuffer(', 'asioCfg', 'refreshAudioDevices', 'asioConnect']:
    if bad in app:
        sys.exit('left over in app.js: ' + bad)

# ---------------------------------------------------------------- head.html
head = sub(head, "DJ App v10 (ASIO in/out / DirectX / MME • MIDI + Keyboard Map)", "DJ App v11 (Rust engine • ASIO / WASAPI / DirectX / MME • MIDI + Keyboard Map)", 'title')
head = sub(head, "DJ APP v10 • ASIO IN/OUT • DX / MME • MIDI + KEY MAP", "DJ APP v11 • RUST ENGINE • ASIO IN/OUT • WASAPI / DX / MME • MIDI + KEY MAP", 'brand')
head = sub(head, '<b id="audioOutLabel">Default</b>', '<b id="audioOutLabel">—</b>', 'audio pill')
head = cut(head, '    <div id="tab-devices" hidden>', '        <div class="devCard">\n          <h3>🎹 MIDI INPUT', devhtml, 'devices tab')
head = cut(head, '    <div id="tab-rec" hidden>', '    <div id="tab-midi" hidden>', '''    <div id="tab-rec" hidden>
      <div style="display:flex;gap:8px;flex-wrap:wrap;align-items:center">
        <span class="note">● REC пишет WAV-файл прямо из звукового движка.</span>
        <select id="recSourceSelect" style="width:auto"><option value="master">Источник: Master Mix (всё, что слышно)</option><option value="mic">Источник: только Mic</option></select>
        <select id="recBits" style="width:auto"><option value="16">WAV 16 бит</option><option value="24">WAV 24 бит</option></select>
        <button class="sbtn" id="recDirBtn">📂 Открыть папку записей</button>
      </div>
      <p class="note" id="recInfo"></p>
      <div id="recordings"></div>
    </div>
''', 'recordings tab')
for bad in ['Bridge', 'bridge', 'Start.bat', 'webm', 'audioOutSelect', 'phonesSelect', 'permBtn']:
    if bad in head:
        sys.exit('left over in head.html: ' + bad)
head = sub(head, '      <div class="midiBar">', netmidi + '      <div class="midiBar">', 'network MIDI card')
head = sub(head, '</head>', '<style>\n' + phonecss + '</style>\n</head>', 'phone css')
# 12.4: playlists
head = sub(head, '      <div class="drop" id="dropZone">Перетащите MP3/WAV сюда</div>', '''      <div class="plBar">
        <select id="plSelect" title="Какой список показан: все треки или плейлист"></select>
        <button class="sbtn green" id="plNewBtn">+ Плейлист</button>
        <button class="sbtn" id="plNameBtn" title="Переименовать плейлист">Имя…</button>
        <button class="sbtn" id="plDelBtn" title="Удалить плейлист (треки останутся в библиотеке)">× Плейлист</button>
        <button class="sbtn" id="libAnBtn" style="display:none" title="Досчитать тональность, громкость и теги у треков, добавленных в прошлой версии. Ещё раз — остановить."></button>
        <select id="libBudget" title="Сколько декодированной музыки держать в памяти. Треки на деках остаются всегда; остальные декодируются заново при загрузке в деку."></select>
      </div>
      <div class="note" id="libMem"></div>
      <div class="drop" id="dropZone">Перетащите MP3/WAV сюда</div>
      <div id="plPick" hidden></div>
      <div id="libAsk" hidden><div class="libAskBox"><div id="libAskT"></div><input id="libAskIn" maxlength="80"><div class="libAskRow"><button class="sbtn blue" id="libAskOk">OK</button><button class="sbtn" id="libAskNo">Отмена</button></div></div></div>''', 'playlist bar')
head = sub(head, '<div id="tab-lib">', '<div id="tab-lib" style="position:relative">', 'library tab anchor')
# 12.5: a whole folder at once
head = sub(head, '<button class="sbtn" id="demoBtn">', '<button class="sbtn blue" id="folderBtn" title="Добавить все музыкальные файлы папки (со вложенными папками)">+ ПАПКА</button><input type="file" id="folderInput" webkitdirectory multiple hidden>\n        <button class="sbtn" id="demoBtn">', 'folder button')
head = sub(head, '</head>', '''<style>
.plBar{display:flex;gap:6px;flex-wrap:wrap;align-items:center;margin-top:8px}
.plBar select{width:auto;max-width:100%;background:#000;color:#fff;border:1px solid #3a3a3e;padding:7px;border-radius:5px;font-size:12px}
#plSelect{flex:1;min-width:150px;font-weight:700}
.plBar .sbtn:disabled{opacity:.4;cursor:default}
#libMem{margin-top:6px}
.libItem.gone .name{color:#ff8a8a}
#plPick{position:absolute;z-index:50;display:flex;flex-direction:column;gap:4px;padding:8px;background:#101012;border:1px solid #ff9a1f;border-radius:6px;box-shadow:0 6px 24px #000;max-width:90%;max-height:300px;overflow:auto}
#plPick[hidden],#libAsk[hidden]{display:none}
#plPick .sbtn{text-align:left}
#libAsk{position:fixed;inset:0;z-index:9000;background:rgba(0,0,0,.6);display:flex;align-items:center;justify-content:center}
.libAskBox{background:#17171a;border:1px solid #3a3a3e;border-radius:8px;padding:16px;min-width:260px;max-width:90vw;font-size:13px;color:#eee}
.libAskBox input{display:block;width:100%;box-sizing:border-box;margin-top:10px;background:#000;color:#fff;border:1px solid #3a3a3e;padding:9px;border-radius:5px;font-size:14px}
.libAskRow{display:flex;gap:8px;justify-content:flex-end;margin-top:12px}
</style>
</head>''', 'playlist css')
app = app + "\n" + phone
out = head + "\n<script>\n" + eng + "\n" + app + "\n</script>\n</body>\n</html>\n"
open(os.path.join(R, 'index.html'), 'w', encoding='utf-8').write(out)
open(os.path.join(R, 'app.js'), 'w', encoding='utf-8').write(eng + "\n" + app)   # only for `node --check`
print('ui/index.html: %d bytes' % len(out.encode('utf-8')))
