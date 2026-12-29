"use strict";
/* ================= utils ================= */
const store={get(k){try{return localStorage.getItem(k)}catch(e){return null}},set(k,v){try{localStorage.setItem(k,v)}catch(e){}},del(k){try{localStorage.removeItem(k)}catch(e){}}};
const $=id=>document.getElementById(id);
const clamp=(v,a,b)=>Math.max(a,Math.min(b,v)), clamp01=v=>clamp(v,0,1);
/* jog wheel, pitch bend (12.3): two settings per deck, the knobs JOG SENS and JOG ACCEL. vel = speed of the wheel, 1 = 33 1/3 rpm.
   bend = jogSens*vel*(1+jogAcc*|vel|), at most +-60 %. jogSens 1...40 % per unit of wheel speed; jogAcc 0 (in proportion) ... 3.
   Up to 12.2: one knob JOG ADJUST, bend = 0.38*vel (now: SENS fully right, ACCEL fully left). The same code is in App.java. */
const jogSensOf=k=>0.01*Math.pow(40,clamp01(k)), jogAccOf=k=>3*clamp01(k);
const jogCurve=(d,vel)=>{ const a=Math.abs(vel); return clamp(Math.sign(vel)*d.jogSens*a*(1+d.jogAcc*a),-0.6,0.6); };
/* the two jog settings are kept between starts; every other knob starts at its default as before */
const JOG_KEY='djm800-jog-v1', JOG_KEYS=['jogAdjA','jogAccA','jogAdjB','jogAccB']; let jogReady=false;
function jogSave(){ if(!jogReady)return; const m={}; JOG_KEYS.forEach(k=>{ if(ctl[k])m[k]=ctl[k].v; }); store.set(JOG_KEY,JSON.stringify(m)); }
function jogLoad(){ let m=null; try{ m=JSON.parse(store.get(JOG_KEY)||'null'); }catch(e){ m=null; } if(m)JOG_KEYS.forEach(k=>{ if(ctl[k]&&typeof m[k]==='number'&&isFinite(m[k]))ctl[k].set(clamp01(m[k])); }); jogReady=true; }
function jogBend(d,vel){ const now=performance.now(), t=jogCurve(d,vel); d.bend=now-d.bendLast<90?d.bend*0.5+t*0.5:t; d.bendLast=now; }
function log(m){ try{ const el=$('logBox'); if(el){ const d=document.createElement('div'); d.textContent=m; el.appendChild(d); while(el.childNodes.length>250)el.removeChild(el.firstChild); el.scrollTop=el.scrollHeight; } }catch(e){} }
function showErr(m){ const b=$('errBox'); if(b){ b.style.display='block'; b.textContent=m; } log('ERROR: '+m); }
window.addEventListener('error',e=>{ if(/ResizeObserver/i.test(e.message||'')){ e.stopImmediatePropagation(); e.preventDefault(); return; } showErr('Ошибка: '+(e.message||'unknown')+(e.lineno?' (строка '+e.lineno+')':'')); });
window.addEventListener('unhandledrejection',e=>log('Promise: '+((e.reason&&e.reason.message)||e.reason)));
function safe(fn,tag){ try{ return fn(); }catch(e){ log('⚠ '+tag+': '+e.message); } }
function setTxt(el,s,html){ if(el._t===s)return; el._t=s; if(html)el.innerHTML=s; else el.textContent=s; }
function setCls(el,c,on){ on=!!on; const k='_c_'+c; if(el[k]===on)return; el[k]=on; el.classList.toggle(c,on); }
function fmt(s){ if(!isFinite(s)||s<0)s=0; return String(Math.floor(s/60)).padStart(2,'0')+':'+String(Math.floor(s%60)).padStart(2,'0'); }

/* ================= audio graph ================= */
const ACx=window.AudioContext||window.webkitAudioContext;
const ASIO_KEY='djm800-asio-v6'; let asioCfg={}; try{ asioCfg=JSON.parse(store.get(ASIO_KEY)||'{}')||{}; }catch(e){ asioCfg={}; }
const WANT_RATE=[44100,48000,88200,96000].includes(+asioCfg.engineRate)?+asioCfg.engineRate:0;   // «Частота приложения» из настроек ASIO
let ctx=null; if(WANT_RATE){ try{ ctx=new ACx({latencyHint:'interactive',sampleRate:WANT_RATE}); }catch(e){ ctx=null; } }
if(!ctx){ try{ ctx=new ACx({latencyHint:'interactive'}); }catch(e){ try{ ctx=new ACx(); }catch(e2){} } }
if(!ctx){ showErr('Web Audio API недоступен в этом браузере — откройте в Chrome/Edge/Firefox.'); throw new Error('Web Audio unavailable'); }
function ac(){ if(ctx.state==='suspended'){ const p=ctx.resume(); if(p&&p.catch)p.catch(()=>{}); } return ctx; }
['pointerdown','keydown','touchstart'].forEach(ev=>document.addEventListener(ev,ac,true));
const gain=v=>{ const g=ctx.createGain(); g.gain.value=v; return g; };
const bq=(type,f)=>{ const b=ctx.createBiquadFilter(); b.type=type; b.frequency.value=f; return b; };
const G={};
G.nul=gain(0); G.nul.connect(ctx.destination);
const analyser=()=>{ const a=ctx.createAnalyser(); a.fftSize=512; a.smoothingTimeConstant=0; a.connect(G.nul); return a; };
const smooth=(param,v,tc)=>param.setTargetAtTime(v,ctx.currentTime,tc||0.012);
function fxPoint(){ const p={inp:gain(1),out:gain(1),dry:gain(1),send:gain(0),ret:gain(0)}; p.inp.connect(p.dry); p.dry.connect(p.out); p.inp.connect(p.send); p.ret.connect(p.out); return p; }

G.deckBus=gain(1); G.sum=gain(1); G.mfx=fxPoint(); G.master=gain(0.85);
G.bal=ctx.createStereoPanner?ctx.createStereoPanner():gain(1);
G.split=ctx.createChannelSplitter(2); G.anL=analyser(); G.anR=analyser();
G.recDest=ctx.createMediaStreamDestination(); G.micDest=ctx.createMediaStreamDestination(); G.hpDest=ctx.createMediaStreamDestination();
G.cueBus=gain(1); G.masterCue=gain(0); G.hpCue=gain(.7); G.hpMaster=gain(.7); G.hpLevel=gain(.7); G.hpLevel.channelCount=2; G.hpLevel.channelCountMode='explicit';
G.micIn=gain(.7); G.micLo=bq('lowshelf',200); G.micHi=bq('highshelf',4000); G.micFx=fxPoint(); G.micSw=gain(0); G.micAn=analyser();
G.deckBus.connect(G.sum); G.sum.connect(G.mfx.inp); G.mfx.out.connect(G.master); G.master.connect(G.bal);
G.out=gain(1); G.bal.connect(G.out); G.out.connect(ctx.destination); G.bal.connect(G.recDest); G.bal.connect(G.split); G.split.connect(G.anL,0); G.split.connect(G.anR,1);
G.bal.connect(G.masterCue); G.masterCue.connect(G.cueBus); G.cueBus.connect(G.hpCue); G.bal.connect(G.hpMaster); G.hpCue.connect(G.hpLevel); G.hpMaster.connect(G.hpLevel); G.hpLevel.connect(G.hpDest);
G.micIn.connect(G.micLo); G.micLo.connect(G.micHi); G.micHi.connect(G.micFx.inp); G.micFx.out.connect(G.micSw); G.micSw.connect(G.sum); G.micFx.out.connect(G.micAn); G.micFx.out.connect(G.micDest);

function makeDeck(id){
  const d={id,buffer:null,rev:null,track:null,source:null,srcDir:1,playing:false,pos:0,cue:0,hot:[null,null,null],mem:[],loopIn:null,loopOut:null,loopOn:false,bpm:0,
    tempoRange:10,tempoV:0,tempoReset:false,masterTempo:false,reverse:false,vinyl:true,env:0,brake:0,startT:0,scan:0,bend:0,bendLast:0,jogSens:jogSensOf(.5),jogAcc:jogAccOf(1/3),
    scratch:{on:false,vel:0,last:0},cueHold:false,name:'',trackNo:0,timeRemain:false,textMode:false,recMode:false,jogAngle:0,touch:false,peaks:null,waveImg:null,detune:0,ui:{}};
  d.line=gain(1); d.trim=gain(1); d.line.connect(d.trim); d.eqLow=bq('lowshelf',180); d.eqMid=bq('peaking',1000); d.eqMid.Q.value=.8; d.eqHigh=bq('highshelf',5000);
  d.color=bq('allpass',1000); d.crush=ctx.createWaveShaper(); d.fx=fxPoint(); d.fader=gain(.8); d.xf=gain(1); d.an=analyser(); d.cueTap=gain(0);
  d.trim.connect(d.eqLow); d.eqLow.connect(d.eqMid); d.eqMid.connect(d.eqHigh); d.eqHigh.connect(d.color); d.color.connect(d.crush); d.crush.connect(d.fx.inp);
  d.fx.out.connect(d.fader); d.fader.connect(d.xf); d.xf.connect(G.deckBus); d.fx.out.connect(d.an); d.fx.out.connect(d.cueTap); d.cueTap.connect(G.cueBus);
  return d;
}
const A=makeDeck('A'), B=makeDeck('B'), decks={A,B}, DECKS=[A,B];

/* ================= deck engine ================= */
const effPitch=d=>d.tempoReset?0:d.tempoV*d.tempoRange;
const rateFactor=d=>(1+effPitch(d)/100)*Math.pow(2,d.detune/1200);
function killSrc(d){ if(d.source){ try{ d.source.stop(); }catch(e){} try{ d.source.disconnect(); }catch(e){} d.source=null; } }
function reverseBuffer(b){ const r=ctx.createBuffer(b.numberOfChannels,b.length,b.sampleRate); for(let c=0;c<b.numberOfChannels;c++){ const o=r.getChannelData(c); o.set(b.getChannelData(c)); o.reverse(); } return r; }
function ensureSrc(d,dir){
  if(d.source&&d.srcDir===dir)return;
  killSrc(d);
  if(dir<0&&!d.rev){ d.rev=reverseBuffer(d.buffer); if(d.track)d.track.rev=d.rev; }
  const dur=d.buffer.duration, src=ctx.createBufferSource(); src.buffer=dir>0?d.buffer:d.rev;
  if(d.loopOn){ d.pos=clamp(d.pos,d.loopIn,d.loopOut-0.002); src.loop=true; if(dir>0){ src.loopStart=d.loopIn; src.loopEnd=d.loopOut; } else { src.loopStart=dur-d.loopOut; src.loopEnd=dur-d.loopIn; } }
  const off=clamp(dir>0?d.pos:dur-d.pos,0,Math.max(0,dur-0.002));
  src.playbackRate.value=0; src.connect(d.line); src.start(0,off); d.source=src; d.srcDir=dir;
}
function signedRate(d){
  if(d.scratch.on)return d.scratch.vel;
  if(d.scan)return d.scan*6;
  return rateFactor(d)*(d.reverse?-1:1)*d.env+(d.playing?d.bend:0);
}
function stopDeck(d){ d.playing=false; d.env=0; d.cueHold=false; killSrc(d); }
function tickDeck(d,dt){
  if(!d.buffer)return;
  const target=d.playing?1:0;
  if(d.env<target){ const ts=d.vinyl?d.startT:0; d.env=ts<0.03?1:Math.min(1,d.env+dt/ts); }
  else if(d.env>target){ const tb=d.vinyl?d.brake:0; d.env=tb<0.03?0:Math.max(0,d.env-dt/tb); }
  const now=performance.now();
  if(d.scratch.on&&now-d.scratch.last>70)d.scratch.vel*=0.55;
  if(d.bend&&now-d.bendLast>90){ d.bend*=0.7; if(Math.abs(d.bend)<0.003)d.bend=0; }
  const R=clamp(signedRate(d),-8,8), dur=d.buffer.duration;
  if(Math.abs(R)<0.004){ if(d.source){ if(d.scratch.on||d.playing)d.source.playbackRate.value=0; else killSrc(d); } return; }
  const dir=R>0?1:-1;
  ensureSrc(d,dir);
  d.source.playbackRate.value=Math.abs(R);
  d.pos+=R*dt;
  if(d.loopOn){ const L=d.loopOut-d.loopIn; if(L>0.004){ if(dir>0)while(d.pos>=d.loopOut)d.pos-=L; else while(d.pos<d.loopIn)d.pos+=L; } }
  if(d.pos>=dur){ d.pos=dur; if(dir>0&&!d.scratch.on){ stopDeck(d); d.scan=0; } }
  if(d.pos<=0){ d.pos=0; if(dir<0&&!d.scratch.on){ stopDeck(d); d.scan=0; } }
}
function resync(d){ killSrc(d); tickDeck(d,0); }
function play(d){ if(!d.buffer){ log('Deck '+d.id+': нет трека — Library → '+d.id); return; } ac(); if(d.pos>=d.buffer.duration-0.01&&!d.reverse)d.pos=d.cue; d.playing=true; if(!(d.vinyl&&d.startT>0.03))d.env=1; }
function pause(d){ d.playing=false; if(!(d.vinyl&&d.brake>0.03)){ d.env=0; killSrc(d); } }
function toggle(d){ d.playing?pause(d):play(d); }
function seek(d,t){ if(!d.buffer)return; d.pos=clamp(t,0,d.buffer.duration); if(d.loopOn&&(d.pos<d.loopIn||d.pos>=d.loopOut))d.loopOn=false; resync(d); }
function cueDown(d){ if(!d.buffer)return; ac();
  if(d.playing&&!d.cueHold){ d.playing=false; d.env=0; seek(d,d.cue); }
  else if(Math.abs(d.pos-d.cue)>0.02){ d.cue=d.pos; log('Deck '+d.id+' CUE = '+d.pos.toFixed(2)+'s'); }
  else { d.cueHold=true; d.playing=true; d.env=1; } }
function cueUp(d){ if(d.cueHold){ d.cueHold=false; d.playing=false; d.env=0; seek(d,d.cue); } }
function loopInSet(d){ if(!d.buffer)return; d.loopOn=false; d.loopIn=d.pos; d.loopOut=null; d.cue=d.pos; resync(d); }
function loopOutSet(d){ if(!d.buffer||d.loopIn==null)return; if(d.pos-d.loopIn<0.03)return; d.loopOut=d.pos; d.loopOn=true; d.pos=d.loopIn; resync(d); }
function reloop(d){ if(!d.buffer)return; if(d.loopOn){ d.loopOn=false; resync(d); } else if(d.loopIn!=null&&d.loopOut!=null){ d.loopOn=true; d.pos=d.loopIn; if(!d.playing)play(d); resync(d); } }
function autoLoop(d,beats){ if(!d.buffer)return; if(d.loopOn){ d.loopOn=false; resync(d); return; } const bpm=(d.bpm||120); d.loopIn=d.pos; d.loopOut=Math.min(d.buffer.duration,d.pos+beats*60/bpm); if(d.loopOut-d.loopIn<0.03)return; d.loopOn=true; resync(d); }
function firstSound(b){ const c=b.getChannelData(0), n=Math.min(c.length,b.sampleRate*30); for(let i=0;i<n;i++){ if(c[i]>0.02||c[i]<-0.02)return Math.max(0,i/b.sampleRate-0.004); } return 0; }
function computePeaks(b,N){ const c=b.getChannelData(0), p=new Float32Array(N), step=c.length/N, hop=Math.max(1,Math.floor(step/200)); for(let x=0;x<N;x++){ let m=0; const s=Math.floor(x*step), e=Math.min(c.length,Math.floor((x+1)*step)); for(let i=s;i<e;i+=hop){ const v=c[i]<0?-c[i]:c[i]; if(v>m)m=v; } p[x]=m; } return p; }
function detectBpm(buf){
  try{
    const sr=buf.sampleRate, ch=buf.getChannelData(0), hop=128, fps=sr/hop;
    const len=Math.min(ch.length,Math.floor(sr*30)), start=Math.max(0,Math.min(ch.length-len,Math.floor(ch.length*0.2)));
    const n=Math.floor(len/hop); if(n<600)return 0;
    const env=new Float32Array(n); let prev=0;
    for(let i=0;i<n;i++){ let s=0; const o=start+i*hop; for(let j=0;j<hop;j++){ const x=ch[o+j]; s+=x*x; } const e=Math.sqrt(s/hop); env[i]=e>prev?e-prev:0; prev=e; }
    const maxLag=Math.min(n-2,Math.ceil(fps*60/70*4)+2), acf=new Float32Array(maxLag+2);
    for(let l=1;l<=maxLag;l++){ let s=0; const m=n-l; for(let i=0;i<m;i++)s+=env[i]*env[i+l]; acf[l]=s/m; }
    const at=x=>{ if(x>=maxLag)return 0; const i=Math.floor(x), f=x-i; return acf[i]*(1-f)+acf[i+1]*f; };
    let best=0, bs=-1;
    for(let k=700;k<=1800;k++){ const bpm=k/10, lag=fps*60/bpm; const w=0.75+0.25*Math.exp(-0.5*Math.pow((bpm-126)/35,2)); const s=(at(lag)+at(2*lag)+at(4*lag))*w; if(s>bs){ bs=s; best=bpm; } }
    return bs>0?Math.round(best*10)/10:0;
  }catch(e){ return 0; }
}

/* ================= library ================= */
let library=[], libSel=0;
function libList(){ const q=($('searchLib').value||'').toLowerCase(); return library.filter(t=>t.name.toLowerCase().includes(q)); }
function libSetSel(i){ const L=libList(); if(!L.length)return; libSel=clamp(Math.round(i),0,L.length-1); renderLib(); const el=$('library'), row=el.children[libSel]; if(row){ const top=row.offsetTop-el.offsetTop; if(top<el.scrollTop)el.scrollTop=top; else if(top+row.offsetHeight>el.scrollTop+el.clientHeight)el.scrollTop=top+row.offsetHeight-el.clientHeight; } }
function libLoad(d){ const L=libList(), t=L[clamp(libSel,0,L.length-1)]; if(!t){ log('Library пуста — добавьте MP3/WAV или Demo'); return; } loadTrack(d,t); }
function addTrack(name,buffer,bpm){ const t={name,buffer,bpm:bpm||detectBpm(buffer),rev:null,peaks:null}; library.push(t); renderLib(); return t; }
function loadTrack(d,t){
  stopDeck(d); d.track=t; d.buffer=t.buffer; d.rev=t.rev||null; d.name=t.name; d.bpm=t.bpm||0; d.trackNo=library.indexOf(t)+1;
  d.hot=[null,null,null]; d.mem=[]; d.loopIn=d.loopOut=null; d.loopOn=false; d.scan=0; d.bend=0;
  d.cue=firstSound(t.buffer); d.pos=d.cue;
  d.peaks=t.peaks||(t.peaks=computePeaks(t.buffer,560)); renderWaveImg(d);
  $('lcd'+d.id).textContent=t.name; $('bpmInput'+d.id).value=d.bpm||'';
  if(!t.rev)setTimeout(()=>safe(()=>{ if(!t.rev)t.rev=reverseBuffer(t.buffer); if(d.track===t)d.rev=t.rev; },'reverse buffer'),60);
  log('Loaded → Deck '+d.id+': '+t.name+(d.bpm?' ('+d.bpm+' BPM)':''));
}
function unload(d){ stopDeck(d); d.buffer=null; d.rev=null; d.track=null; d.name=''; d.trackNo=0; d.pos=0; d.bpm=0; d.peaks=null; d.waveImg=null; d.loopOn=false; $('lcd'+d.id).textContent='— нет трека: Library → '+d.id+' —'; log('Deck '+d.id+' EJECT'); }
function stepTrack(d,k){ if(!library.length){ log('Library пуста — добавьте MP3/WAV или Demo'); return; } const was=d.playing; let i=library.indexOf(d.track); i=k==='first'?0:k==='last'?library.length-1:((i<0?(k>0?-1:0):i)+k+library.length)%library.length; loadTrack(d,library[i]); if(was)play(d); }
function renderLib(){ const el=$('library'), L=libList(); el.innerHTML=''; libSel=clamp(libSel,0,Math.max(0,L.length-1));
  L.forEach((t,ix)=>{ const div=document.createElement('div'); div.className='libItem'+(ix===libSel?' sel':'');
    div.innerHTML='<div class="info"><div class="name"></div><div class="meta"></div></div><button class="sbtn blue">→ A</button><button class="sbtn" style="background:#6a2c08;border-color:#ff6a1f">→ B</button><button class="sbtn">✕</button>';
    div.querySelector('.name').textContent=(library.indexOf(t)+1)+'. '+t.name; div.querySelector('.meta').textContent=fmt(t.buffer.duration)+' • '+(t.bpm?t.bpm+' BPM':'BPM ?');
    const bs=div.querySelectorAll('button'); bs[0].onclick=()=>{ if(pickLearn('loadA',bs[0]))return; loadTrack(A,t); }; bs[1].onclick=()=>{ if(pickLearn('loadB',bs[1]))return; loadTrack(B,t); }; bs[2].onclick=()=>{ library.splice(library.indexOf(t),1); renderLib(); };
    div.querySelector('.info').onclick=()=>{ libSel=ix; renderLib(); };
    el.appendChild(div); });
  if(!library.length)el.innerHTML='<p class="note">Нет треков. Нажмите Demo или добавьте MP3/WAV.</p>'; }
async function addFiles(files){ ac(); for(const f of files){ try{ const ab=await f.arrayBuffer(); const buf=await new Promise((res,rej)=>{ const p=ctx.decodeAudioData(ab,res,rej); if(p&&p.catch)p.catch(rej); }); const t=addTrack(f.name.replace(/\.[^.]+$/,''),buf); log('Added '+f.name+' — '+(t.bpm||'?')+' BPM'); if(!A.buffer)loadTrack(A,t); else if(!B.buffer)loadTrack(B,t); }catch(e){ log('Не удалось декодировать '+f.name+': '+(e&&e.message||e)); } } }
function makeDemo(bpm,root){
  const sr=ctx.sampleRate, beat=60/bpm, beats=64, n=Math.floor(sr*beat*beats), buf=ctx.createBuffer(2,n,sr), L=buf.getChannelData(0), Rr=buf.getChannelData(1), notes=[0,0,3,0,5,0,3,7], P=2*Math.PI;
  for(let i=0;i<n;i++){ const t=i/sr, bp=t/beat, bi=Math.floor(bp), ib=t-bi*beat, fr=bp-bi; let s=0, h=0;
    if(ib<0.3)s+=Math.sin(P*(46*ib+3.6*(1-Math.exp(-ib*30))))*Math.exp(-ib*8)*0.85;
    if(fr>=0.5&&fr<0.62)h+=(Math.random()*2-1)*0.2*Math.exp(-(fr-0.5)*beat*55);
    const q=(bp*4)%1; if(q<0.2&&bi>=8)h+=(Math.random()*2-1)*0.06*Math.exp(-q*beat*30);
    if(bi%2===1&&ib<0.14)s+=(Math.random()*2-1)*0.3*Math.exp(-ib*32);
    const e8=Math.floor(bp*2); if(e8%2===1){ const f=root*Math.pow(2,notes[(e8>>1)%8]/12), te=(bp*2-e8)*beat/2; s+=(Math.sin(P*f*t)+0.35*Math.sin(P*2*f*t))*0.3*Math.exp(-te*5); }
    if(bi>=16){ const a=0.035*(0.6+0.4*Math.sin(P*t/(beat*4))); s+=(Math.sin(P*root*4*t)+Math.sin(P*root*4*1.1892*t)+Math.sin(P*root*4*1.4983*t))*a; }
    L[i]=(s+h*0.7)*0.8; Rr[i]=(s+h*1.3)*0.8; }
  return buf;
}
function loadDemos(){ ac(); safe(()=>{ let t1=library.find(t=>t.demo===124), t2=library.find(t=>t.demo===128);
  if(!t1){ t1=addTrack('Demo House 124 BPM',makeDemo(124,55),124); t1.demo=124; }
  if(!t2){ t2=addTrack('Demo Tech 128 BPM',makeDemo(128,49),128); t2.demo=128; }
  renderLib(); loadTrack(A,t1); loadTrack(B,t2); log('Demo: Deck A = 124 BPM, Deck B = 128 BPM. Нажмите PLAY/PAUSE ▶ на CDJ.'); },'demo'); }

/* ================= UI builders ================= */
const ctl={}, acts={}, sws={}, holds={}, inits=[];
const MT={};      // MIDI targets: every control registers here (type abs | btn | hold | sel | jog)
function regT(key,type,el,o){ MT[key]=Object.assign({key,type,el:el||null},o||{}); }
let learnMode=false, learnTarget=null, learnEl=null, learnHook=null;
function E(p,tag,cls,style,html){ const e=document.createElement(tag); if(cls)e.className=cls; if(style)e.style.cssText=style; if(html!=null)e.innerHTML=html; p.appendChild(e); return e; }
function Lb(p,x,y,t,cls){ return E(p,'div','lb'+(cls?' '+cls:''),'left:'+x+'px;top:'+y+'px',t); }
function pickLearn(key,el){ if(!learnMode)return false; if(learnEl)learnEl.classList.remove('learn'); learnTarget=key; learnEl=el; el.classList.add('learn'); if(learnHook)learnHook(key); else log('MIDI Learn: выбран «'+key+'»'); return true; }
function knob(p,key,x,y,d,cls,def,fn){
  const k=E(p,'div','knob '+cls,'left:'+x+'px;top:'+y+'px;--d:'+d+'px','<div class="cap"></div>'), cap=k.firstChild;
  const c={v:def,def,el:k,set(v,silent){ v=clamp01(v); c.v=v; cap.style.transform='rotate('+(-135+v*270)+'deg)'; if(fn&&!silent)safe(()=>fn(v),key); }};
  ctl[key]=c; regT(key,'abs',k,{get:()=>c.v,set:v=>c.set(v),def}); let sy=null, sv=0;
  k.addEventListener('pointerdown',e=>{ e.preventDefault(); if(pickLearn(key,k))return; sy=e.clientY; sv=c.v; try{ k.setPointerCapture(e.pointerId); }catch(_){} });
  k.addEventListener('pointermove',e=>{ if(sy===null)return; c.set(sv+(sy-e.clientY)/(e.shiftKey?600:150)); });
  const up=()=>{ sy=null; }; k.addEventListener('pointerup',up); k.addEventListener('pointercancel',up);
  k.addEventListener('dblclick',()=>c.set(def));
  k.addEventListener('wheel',e=>{ e.preventDefault(); c.set(c.v-Math.sign(e.deltaY)*0.03); },{passive:false});
  inits.push(()=>c.set(def)); return c;
}
function slider(p,key,o){
  const s=E(p,'div','sl '+(o.vert?'v ':'h ')+(o.cls||''),'left:'+o.x+'px;top:'+o.y+'px;width:'+o.w+'px;height:'+o.h+'px','<div class="slot"></div><div class="cap2"></div>'), cap=s.lastChild, span=o.vert?o.h-o.ch:o.w-o.cw;
  const c={v:o.def,def:o.def,el:s,set(v,silent){ v=clamp01(v); c.v=v; const f=o.inv?1-v:v; if(o.vert)cap.style.top=(f*span)+'px'; else cap.style.left=(f*span)+'px'; if(o.fn&&!silent)safe(()=>o.fn(v),key); }};
  ctl[key]=c; regT(key,'abs',s,{get:()=>c.v,set:v=>c.set(v),def:o.def}); let drag=false, off=0;
  function mv(e){ const r=s.getBoundingClientRect(), sc=o.vert?r.height/o.h:r.width/o.w; let f=o.vert?((e.clientY-off-r.top)/sc-o.ch/2)/span:((e.clientX-off-r.left)/sc-o.cw/2)/span; f=clamp01(f); let v=o.inv?1-f:f; if(o.snap&&Math.abs(v-o.def)<o.snap)v=o.def; c.set(v); }
  s.addEventListener('pointerdown',e=>{ e.preventDefault(); if(pickLearn(key,s))return; drag=true; try{ s.setPointerCapture(e.pointerId); }catch(_){}
    const cr=cap.getBoundingClientRect(), inside=e.clientX>=cr.left&&e.clientX<=cr.right&&e.clientY>=cr.top&&e.clientY<=cr.bottom;
    off=inside?(o.vert?e.clientY-(cr.top+cr.height/2):e.clientX-(cr.left+cr.width/2)):0; mv(e); });
  s.addEventListener('pointermove',e=>{ if(drag)mv(e); });
  const up=()=>{ drag=false; }; s.addEventListener('pointerup',up); s.addEventListener('pointercancel',up);
  s.addEventListener('dblclick',()=>c.set(o.def));
  s.addEventListener('wheel',e=>{ e.preventDefault(); const dlt=-Math.sign(e.deltaY)*0.02*(o.vert?(o.inv?1:-1):1); c.set(c.v+dlt); },{passive:false});
  inits.push(()=>c.set(o.def)); return c;
}
function sw(p,key,x,y,n,def,fn,w){ w=w||30; const s=E(p,'div','sw','left:'+x+'px;top:'+y+'px;width:'+w+'px','<i></i>'), k=s.firstChild;
  const st={v:def,set(v){ st.v=v; k.style.left=(1+v/(n-1)*(w-14))+'px'; if(fn)safe(()=>fn(v),key); }};
  s.addEventListener('click',e=>{ if(pickLearn(key,s))return; const r=s.getBoundingClientRect(); let v=clamp(Math.floor((e.clientX-r.left)/r.width*n),0,n-1); if(n===2)v=st.v?0:1; st.set(v); });
  sws[key]=st; regT(key,'sel',s,{n,get:()=>st.v,set:v=>st.set(clamp(Math.round(v),0,n-1))}); inits.push(()=>st.set(def)); return st; }
function btn(p,cls,x,y,html,fn,key){ const b=E(p,'div','bt '+cls,'left:'+x+'px;top:'+y+'px',html||'');
  b.addEventListener('click',e=>{ if(key&&pickLearn(key,b))return; safe(()=>fn(e,b),key||cls); });
  if(key){ acts[key]=()=>safe(()=>fn({},b),key); regT(key,'btn',b,{fire:()=>acts[key]()}); } return b; }
function holdBtn(p,cls,x,y,html,down,up,key){ const b=E(p,'div','bt '+cls,'left:'+x+'px;top:'+y+'px',html||''); let held=false;
  b.addEventListener('pointerdown',e=>{ e.preventDefault(); if(key&&pickLearn(key,b))return; held=true; try{ b.setPointerCapture(e.pointerId); }catch(_){} safe(()=>down(e),key||cls); });
  const u=e=>{ if(!held)return; held=false; safe(()=>up(e),key||cls); }; b.addEventListener('pointerup',u); b.addEventListener('pointercancel',u);
  if(key){ acts[key]=()=>{ safe(()=>down({}),key); setTimeout(()=>safe(()=>up({}),key),30); }; holds[key]={down:()=>safe(()=>down({}),key),up:()=>safe(()=>up({}),key)}; regT(key,'hold',b,holds[key]); } return b; }
function meter(p,x,y){ const m=E(p,'div','meter','left:'+x+'px;top:'+y+'px','<i class="dim"></i><i class="lit"></i>'); return {lit:m.lastChild,n:0,k:0}; }
const TH=[-24,-15,-10,-7,-5,-3,-2,-1,0,1,2,4,7,10,13], tbuf=new Float32Array(512);
function peakDb(an){ an.getFloatTimeDomainData(tbuf); let p=0; for(let i=0;i<512;i+=2){ const a=tbuf[i]<0?-tbuf[i]:tbuf[i]; if(a>p)p=a; } return p>1e-5?20*Math.log10(p)+5:-99; }
function mset(m,db){ let n=0; while(n<15&&TH[n]<=db)n++; m.n=Math.max(n,m.n-0.35); const k=Math.round(m.n); if(k!==m.k){ m.k=k; m.lit.style.clipPath='inset('+((15-k)*12)+'px 0 0 0)'; } }

/* ================= DJM-800 ================= */
const mix={assign:[0,2,1,1],chCurve:1,xfCurve:1,fs:[false,false,false,false],cue:[false,false,false,false],colorMode:'filter',micMode:0,fprev:[.8,.8,0,0],meters:[],colorLed:[]};
const eqDb=v=>v>=.5?(v-.5)*12:-(.5-v)*52;
const chDeck=i=>i===0?A:i===1?B:null;
/* v10: CH3 / CH4 are live channel strips (same chain as a deck channel) fed by the inputs of the audio interface
   through the bridge: input -> line -> trim -> EQ -> color -> beat-fx point -> fader -> crossfader assign -> mix, CUE tap. */
function makeStrip(n){ const d={id:'CH'+n,strip:true,detune:0};
  d.line=gain(1); d.trim=gain(1); d.line.connect(d.trim); d.eqLow=bq('lowshelf',180); d.eqMid=bq('peaking',1000); d.eqMid.Q.value=.8; d.eqHigh=bq('highshelf',5000);
  d.color=bq('allpass',1000); d.crush=ctx.createWaveShaper(); d.fx=fxPoint(); d.fader=gain(0); d.xf=gain(1); d.an=analyser(); d.cueTap=gain(0);
  d.trim.connect(d.eqLow); d.eqLow.connect(d.eqMid); d.eqMid.connect(d.eqHigh); d.eqHigh.connect(d.color); d.color.connect(d.crush); d.crush.connect(d.fx.inp);
  d.fx.out.connect(d.fader); d.fader.connect(d.xf); d.xf.connect(G.deckBus); d.fx.out.connect(d.an); d.fx.out.connect(d.cueTap); d.cueTap.connect(G.cueBus);
  return d; }
const X3=makeStrip(3), X4=makeStrip(4), STRIPS=[A,B,X3,X4], chStrip=i=>STRIPS[i]||null;
function crushCurve(a){ const steps=Math.pow(2,8-7*a), N=2048, c=new Float32Array(N); for(let i=0;i<N;i++){ const x=i/(N-1)*2-1; c[i]=Math.round(x*steps/2)/(steps/2); } return c; }
function applyColor(d,v){ const x=(v-.5)*2, a=Math.abs(x), m=mix.colorMode, i=STRIPS.indexOf(d); const active=!!m&&a>0.03;
  if(mix.colorLed[i])setCls(mix.colorLed[i],'on',active);
  d.detune=0; if(!active||m!=='crush'){ if(d._crushOn){ d.crush.curve=null; d._crushOn=false; } }
  if(!active||m==='crush'||m==='harmonic'){ if(d.color.type!=='allpass')d.color.type='allpass'; }
  if(!active)return;
  if(m==='filter'){ const t=x<0?'lowpass':'highpass'; if(d.color.type!==t)d.color.type=t; smooth(d.color.frequency,x<0?20000*Math.pow(0.004,a):20*Math.pow(500,a)); smooth(d.color.Q,1+a*7); }
  else if(m==='sweep'){ const t=x<0?'notch':'bandpass'; if(d.color.type!==t)d.color.type=t; smooth(d.color.frequency,x<0?8000*Math.pow(0.02,a):300*Math.pow(20,a)); smooth(d.color.Q,x<0?1.2:0.4+a*5); }
  else if(m==='crush'){ d.crush.curve=crushCurve(a); d._crushOn=true; }
  else if(m==='harmonic'){ d.detune=x*100; } }
function reColor(){ STRIPS.forEach((d,i)=>{ const c=ctl['color'+(i+1)]; if(c)applyColor(d,c.v); }); }
function setFader(i,v){ const d=chStrip(i); if(!d)return; smooth(d.fader.gain,Math.pow(v,[3,1.8,1][mix.chCurve]));
  const pv=mix.fprev[i]; mix.fprev[i]=v; if(mix.fs[i]&&d.buffer){ if(pv<=0.02&&v>0.02){ play(d); } else if(pv>0.02&&v<=0.02){ d.playing=false; d.env=0; seek(d,d.cue); } } }
function updateXf(){ const v=ctl.xf?ctl.xf.v:.5, c=mix.xfCurve; let gA,gB;
  if(c===0){ gA=v<0.95?1:(1-v)/0.05; gB=v>0.05?1:v/0.05; } else if(c===1){ gA=Math.min(1,2*(1-v)); gB=Math.min(1,2*v); } else { gA=Math.cos(v*Math.PI/2); gB=Math.sin(v*Math.PI/2); }
  STRIPS.forEach((d,i)=>{ const as=mix.assign[i]; smooth(d.xf.gain,as===0?gA:as===2?gB:1,0.006); }); }
function setCue(i,on){ mix.cue[i]=on; const d=chStrip(i); if(d)smooth(d.cueTap.gain,on?1:0); }
function setMic(mode){ mix.micMode=mode; if(mode>0&&!micStream)micEnable(); smooth(G.micSw.gain,mode>0?1:0); if(mix.micLed)setCls(mix.micLed,'on',mode>0); if(mode!==2)smooth(G.deckBus.gain,1,0.1); }

function buildDJM(){
  const m=$('djm');
  [[6,6],[547,6],[6,643],[547,643]].forEach(s=>E(m,'div','screw','left:'+s[0]+'px;top:'+s[1]+'px'));
  Lb(m,252,18,'Pioneer','logo');
  Lb(m,510,22,'PROFESSIONAL MIXER','s4'); Lb(m,510,38,'DJM-800','s9 boxed'); Lb(m,522,7,'POWER ━━','s4 dim');
  [100,176,252,328,404,462].forEach(x=>E(m,'div','vline','left:'+x+'px;top:34px;height:'+(x===100||x>=404?616:526)+'px'));
  E(m,'div','hline','left:100px;top:292px;width:362px'); E(m,'div','hline','left:100px;top:560px;width:304px');
  /* ---- channels ---- */
  const inL=[['CD/<br>DIGITAL','LINE'],['CD/<br>DIGITAL','PHONO'],['LINE/<br>DIGITAL','PHONO'],['LINE/<br>DIGITAL','PHONO']];
  for(let i=0;i<4;i++){ const x0=100+76*i, cx=x0+38, kx=cx+9, n=i+1, d=chStrip(i);
    Lb(m,cx-17,45,inL[i][0],'s4'); Lb(m,cx+19,45,inL[i][1],'s4'); sw(m,'in'+n,cx,58,2,0,null,26);
    mix.meters[i]=meter(m,x0+8,92);
    ['OVER','10','7','4','2','1','0','-1','-2','-3','-5','-7','-10','-15','-24'].forEach((t,j)=>{ if(j%2===0||j===14)Lb(m,x0+17,97+j*12,t,'s4 dim l'); });
    Lb(m,kx,78,'TRIM'); knob(m,'trim'+n,kx,99,24,'k-sm',.5,d?v=>smooth(d.trim.gain,Math.pow(v*2,1.6)):null);
    Lb(m,kx,124,'HI'); knob(m,'hi'+n,kx,150,34,'k-eq',.5,d?v=>smooth(d.eqHigh.gain,eqDb(v)):null);
    Lb(m,kx,180,'MID'); knob(m,'mid'+n,kx,206,34,'k-eq',.5,d?v=>smooth(d.eqMid.gain,eqDb(v)):null);
    Lb(m,kx,236,'LOW'); knob(m,'low'+n,kx,262,34,'k-eq',.5,d?v=>smooth(d.eqLow.gain,eqDb(v)):null);
    Lb(m,x0+29,172,'-26','s4 dim'); Lb(m,x0+66,172,'+6','s4 dim');
    Lb(m,x0+69,285,String(n),'num');
    mix.colorLed[i]=E(m,'div','dot','left:'+(x0+13)+'px;top:304px');
    Lb(m,cx,302,'COLOR'); knob(m,'color'+n,cx,327,26,'k-blk',.5,d?v=>applyColor(d,v):null);
    Lb(m,x0+13,345,'LOW','s4'); Lb(m,x0+63,345,'HI','s4');
    const cb=btn(m,'cue',cx,366,'CUE',()=>{ setCue(i,!mix.cue[i]); cb.classList.toggle('on',mix.cue[i]); },'cue'+n);
    E(m,'div','plate','left:'+(x0+8)+'px;top:382px;width:60px;height:142px');
    ['10','8','6','4','2','0'].forEach((t,j)=>Lb(m,x0+38+22,399+j*21.4,t,'s4 dim'));
    slider(m,'fader'+n,{x:cx-24,y:386,w:48,h:134,vert:true,ch:18,inv:true,def:i<2?.8:0,cls:'chf',fn:v=>setFader(i,v)});
    sw(m,'assign'+n,cx,538,3,mix.assign[i],v=>{ mix.assign[i]=v; updateXf(); },34);
    Lb(m,cx-15,549,'A','s5'); Lb(m,cx,549,'THRU','s4'); Lb(m,cx+15,549,'B','s5');
  }
  Lb(m,252,567,'CROSS FADER ASSIGN','s5');
  E(m,'div','plate','left:150px;top:578px;width:204px;height:66px');
  Lb(m,168,611,'‹A','s9'); Lb(m,336,611,'B›','s9');
  slider(m,'xf',{x:184,y:588,w:136,h:46,vert:false,cw:15,def:.5,cls:'xf',fn:()=>updateXf()});
  /* ---- mic / left ---- */
  Lb(m,50,20,'MIC','s8'); E(m,'div','hline','left:6px;top:28px;width:88px'); Lb(m,26,37,'MIC 1','s5'); Lb(m,74,37,'MIC 2','s5');
  E(m,'div','jack','left:26px;top:66px;width:34px;height:34px'); E(m,'div','jack','left:74px;top:66px;width:20px;height:20px');
  knob(m,'mic1',34,112,22,'k-sm',.6,v=>smooth(G.micIn.gain,v*v*2.2)); Lb(m,52,112,'MIC 1<br>LEVEL','s4 l');
  knob(m,'mic2',34,146,22,'k-sm',0,null); Lb(m,52,146,'MIC 2<br>LEVEL','s4 l');
  knob(m,'micHi',38,186,20,'k-sm',.5,v=>smooth(G.micHi.gain,(v-.5)*24)); Lb(m,56,186,'HI','s4 l');
  knob(m,'micLow',38,220,20,'k-sm',.5,v=>smooth(G.micLo.gain,(v-.5)*24)); Lb(m,56,220,'LOW','s4 l'); Lb(m,80,203,'EQ','s5');
  E(m,'div','frame','left:68px;top:184px;width:5px;height:38px;border-left:none;border-radius:0');
  Lb(m,38,246,'MIC','s5'); mix.micLed=E(m,'div','dot','left:82px;top:254px');
  sw(m,'micSw',40,260,3,0,v=>setMic(v),40); Lb(m,22,272,'OFF','s4'); Lb(m,40,272,'ON','s4'); Lb(m,60,275,'TALK<br>OVER','s4');
  E(m,'div','plate','left:5px;top:288px;width:90px;height:72px;background:#0b0b0c');
  const cf=[['harmonic','HARMONIC',30,302],['sweep','SWEEP',70,302],['crush','CRUSH',30,346],['filter','FILTER',70,346]], cfb={};
  Lb(m,50,324,'SOUND COLOR FX','s5');
  cf.forEach(c=>{ cfb[c[0]]=btn(m,'cfx',c[2],c[3],c[1],()=>{ mix.colorMode=mix.colorMode===c[0]?null:c[0]; cf.forEach(q=>cfb[q[0]].classList.toggle('on',mix.colorMode===q[0])); reColor(); log('Sound Color FX: '+(mix.colorMode||'OFF').toUpperCase()); },'color_'+c[0]); });
  cfb.filter.classList.add('on');
  E(m,'div','plate','left:5px;top:366px;width:90px;height:38px;background:#0b0b0c'); Lb(m,50,376,'FADER START','s5');
  for(let i=0;i<4;i++){ const b=btn(m,'fs',20+i*20,392,String(i+1),()=>{ mix.fs[i]=!mix.fs[i]; b.classList.toggle('on',mix.fs[i]); log('Fader Start CH'+(i+1)+': '+(mix.fs[i]?'ON':'OFF')); },'fs'+(i+1)); }
  E(m,'div','hline','left:6px;top:412px;width:88px'); Lb(m,50,420,'HEADPHONES','s5');
  Lb(m,34,432,'MONO SPLIT','s4'); Lb(m,72,432,'STEREO','s4'); sw(m,'hpMode',50,443,2,1,null,30);
  Lb(m,46,460,'MIXING','s5'); knob(m,'hpMix',46,484,26,'k-sm',.5,v=>{ smooth(G.hpCue.gain,Math.cos(v*Math.PI/2)); smooth(G.hpMaster.gain,Math.sin(v*Math.PI/2)); }); Lb(m,24,505,'CUE','s4'); Lb(m,70,505,'MASTER','s4');
  Lb(m,46,520,'LEVEL','s5'); knob(m,'hpLevel',46,544,26,'k-sm',.6,v=>smooth(G.hpLevel.gain,v*v*2)); Lb(m,30,565,'-∞','s4'); Lb(m,62,565,'0','s4');
  Lb(m,46,590,'PHONES','s5'); E(m,'div','jack','left:46px;top:616px;width:26px;height:26px');
  /* ---- master ---- */
  Lb(m,433,42,'MASTER<br>LEVEL','s5'); knob(m,'master',433,68,24,'k-sm',.7,v=>smooth(G.master.gain,Math.pow(v/0.7,2)*0.85));
  mix.mL=meter(m,414,92); mix.mR=meter(m,446,92); Lb(m,417,280,'L','s4'); Lb(m,449,280,'R','s4');
  ['OVER','10','7','4','2','1','0','-1','-2','-3','-5','-7','-10','-15','-24'].forEach((t,j)=>Lb(m,433,97+j*12,t,'s4 dim')); Lb(m,433,280,'dB','s4 dim');
  Lb(m,433,301,'BALANCE','s5'); knob(m,'balance',433,326,24,'k-sm',.5,v=>{ if(G.bal.pan)smooth(G.bal.pan,(v-.5)*2); }); Lb(m,416,345,'L','s4'); Lb(m,450,345,'R','s4');
  const mcb=btn(m,'cue',433,366,'CUE',()=>{ mix.mcue=!mix.mcue; smooth(G.masterCue.gain,mix.mcue?1:0); mcb.classList.toggle('on',mix.mcue); },'cueMaster'); mcb.style.width='40px';
  Lb(m,420,392,'MONO','s4'); Lb(m,447,392,'STEREO','s4'); sw(m,'mono',433,403,2,1,null,30);
  E(m,'div','hline','left:404px;top:420px;width:58px'); Lb(m,433,432,'BOOTH MONITOR','s4'); knob(m,'booth',433,458,24,'k-sm',.5,null);
  E(m,'div','hline','left:404px;top:486px;width:58px'); Lb(m,433,496,'CH FADER','s5'); sw(m,'chCurve',433,510,3,1,v=>{ mix.chCurve=v; [0,1,2,3].forEach(i=>ctl['fader'+(i+1)]&&setFader(i,ctl['fader'+(i+1)].v)); },34); Lb(m,433,522,'◣ ◢◣ ╱','s4 dim');
  Lb(m,433,548,'CROSS FADER','s5'); sw(m,'xfCurve',433,562,3,1,v=>{ mix.xfCurve=v; updateXf(); },34); Lb(m,433,574,'⎍ ╳ ⋀','s4 dim');
  /* ---- beat effects ---- */
  E(m,'div','fxd','','<div class="fl">EFFECT SELECT</div><div class="fxname" id="fxName">DELAY</div><div class="fl">CH. SELECT</div><div class="chs" id="fxCh1"><b>1</b><b>2</b><b>3</b><b>4</b></div><div class="chs" id="fxCh2"><b>MIC</b><b>A</b><b>B</b><b>MST</b></div><div class="row"><span id="fxAuto">AUTO</span><b id="fxBpm">120</b><i>BPM</i></div><div class="row"><b id="fxMs">500</b><i>ms</i></div><div class="bb" id="fxBB"><u></u><u></u><u></u><u></u><u></u><u></u><u></u></div><div class="bl" id="fxBL">1/1</div>');
  Lb(m,510,232,'◄ BEAT ►','s5'); btn(m,'beat',486,232,'◄',()=>fxBeat(-1),'fxBeatDn'); btn(m,'beat',534,232,'►',()=>fxBeat(1),'fxBeatUp');
  Lb(m,482,252,'AUTO/TAP','s4'); Lb(m,538,252,'MIDI<br>START/STOP','s4');
  btn(m,'rb',482,266,'',()=>{ fx.auto=!fx.auto; fxRetime(); },'fxAuto').style.setProperty('--d','11px');
  btn(m,'rb',538,268,'',()=>midiStartStop(),'midiStart').style.setProperty('--d','11px');
  btn(m,'tap',510,294,'TAP',()=>fxTap(),'fxTap');
  const fcb=btn(m,'cue',510,332,'CUE',()=>fcb.classList.toggle('on'),'fxCue'); fcb.style.width='32px'; fcb.style.height='14px';
  E(m,'div','hline','left:462px;top:347px;width:98px'); Lb(m,510,356,'BEAT EFFECTS','s5');
  selector(m,'fxSel',510,409,24,FX_LIST.map(f=>f[0]),0,-150,150,22,39,i=>{ fx.type=i; applyFx(); });
  selector(m,'fxChSel',510,472,22,FX_CH,0,-125,125,22,23,i=>{ fx.ch=i; applyFx(); });
  Lb(m,510,502,'TIME','s5'); knob(m,'fxTime',510,522,24,'k-blk',.5,v=>{ fx.timeMul=Math.pow(2,(v-.5)*2); fxRetime(); });
  Lb(m,510,546,'LEVEL/DEPTH','s5'); knob(m,'fxDepth',510,566,24,'k-sm',.6,v=>{ fx.depth=v; fxDepth(); }); Lb(m,490,584,'MIN','s4'); Lb(m,530,584,'MAX','s4');
  Lb(m,510,598,'ON/OFF','s5'); mix.fxOnBtn=btn(m,'fxon',510,624,'',()=>{ fx.on=!fx.on; applyFx(); log('Beat FX '+(fx.on?'ON':'OFF')+': '+FX_LIST[fx.type][0]+' → '+FX_CH[fx.ch]); },'fxOn');
}
function selector(p,key,x,y,d,labels,def,a0,a1,rx,ry,fn){
  const n=labels.length, k=E(p,'div','knob k-sel','left:'+x+'px;top:'+y+'px;--d:'+d+'px','<div class="cap"></div>'), cap=k.firstChild, els=[];
  labels.forEach((t,i)=>{ const a=(a0+(a1-a0)*i/(n-1))*Math.PI/180, lx=x+Math.sin(a)*rx, ly=y-Math.cos(a)*ry; const side=Math.abs(Math.sin(a))<0.08?'':(Math.sin(a)<0?' r':' l'); els.push(Lb(p,lx,ly,t,'s4'+side)); });
  const st={v:def,set(i,silent){ i=clamp(i,0,n-1); st.v=i; cap.style.transform='rotate('+(a0+(a1-a0)*i/(n-1))+'deg)'; els.forEach((e,j)=>e.style.color=j===i?'#ffb347':''); if(!silent)safe(()=>fn(i),key); }};
  let sy=null, sv=0, moved=false;
  k.addEventListener('pointerdown',e=>{ e.preventDefault(); if(pickLearn(key,k))return; sy=e.clientY; sv=st.v; moved=false; try{ k.setPointerCapture(e.pointerId); }catch(_){} });
  k.addEventListener('pointermove',e=>{ if(sy===null)return; const i=clamp(sv+Math.round((sy-e.clientY)/9),0,n-1); if(i!==st.v){ moved=true; st.set(i); } });
  k.addEventListener('pointerup',e=>{ if(sy!==null&&!moved){ const r=k.getBoundingClientRect(); st.set((st.v+(e.clientX<r.left+r.width/2||e.shiftKey?-1:1)+n)%n); } sy=null; });
  k.addEventListener('wheel',e=>{ e.preventDefault(); st.set(st.v-Math.sign(e.deltaY)); },{passive:false});
  sws[key]=st; regT(key,'sel',k,{n,labels,get:()=>st.v,set:i=>st.set(Math.round(i))}); inits.push(()=>st.set(def,true)); return st;
}

/* ================= Beat FX ================= */
const FX_LIST=[['DELAY','delay'],['ECHO','echo'],['REV DLY','revdly'],['PAN','pan'],['TRANS','trans'],['FILTER','filter'],['FLANGER','flanger'],['PHASER','phaser'],['REVERB','reverb'],['ROBOT','robot'],['CHORUS','chorus'],['ROLL','roll'],['REV ROLL','revroll'],['SND/RTN','sndrtn']];
const FX_CH=['1','2','3','4','MIC','CF.A','CF.B','MASTER'];
const BEATS=[[1/8,'1/8'],[1/4,'1/4'],[1/2,'1/2'],[3/4,'3/4'],[1,'1/1'],[2,'2/1'],[4,'4/1']];
const fx={type:0,ch:0,on:false,beat:4,bpm:120,auto:true,depth:.6,timeMul:1,unit:null,point:null,taps:[],lastT:0};
function fxPointFor(i){ const n=FX_CH[i]; if(n==='1')return A.fx; if(n==='2')return B.fx; if(n==='3')return X3.fx; if(n==='4')return X4.fx; if(n==='MIC')return G.micFx; if(n==='MASTER')return G.mfx;
  if(n==='CF.A'||n==='CF.B'){ const want=n==='CF.A'?0:2; for(let k=0;k<4;k++){ if(mix.assign[k]===want)return STRIPS[k].fx; } } return null; }
function fxDeck(){ const n=FX_CH[fx.ch]; if(n==='1')return A; if(n==='2')return B; if(n==='CF.A')return mix.assign[1]===0?B:A; if(n==='CF.B')return mix.assign[0]===2?A:B; return A.playing||!B.playing?A:B; }
function fxBpmNow(){ if(!fx.auto)return fx.bpm; const d=fxDeck(); return d&&d.bpm?d.bpm*rateFactor(d):fx.bpm; }
function fxTimeSec(){ return clamp(BEATS[fx.beat][0]*60/fxBpmNow()*fx.timeMul,0.005,3.9); }
function impulse(sec){ const sr=ctx.sampleRate, len=Math.floor(sr*sec), b=ctx.createBuffer(2,len,sr); for(let c=0;c<2;c++){ const d=b.getChannelData(c); for(let i=0;i<len;i++)d[i]=(Math.random()*2-1)*Math.pow(1-i/len,2.6); } return b; }
function buildFxUnit(type,t){
  const I=gain(1), O=gain(1), oscs=[]; let insert=false, setTime=()=>{}, rebuild=false;
  const lfo=(f,shape)=>{ const o=ctx.createOscillator(); o.type=shape||'sine'; o.frequency.value=f; o.start(); oscs.push(o); return o; };
  const now=ctx.currentTime;
  switch(type){
    case 'delay': case 'revdly': { const dl=ctx.createDelay(4); dl.delayTime.value=t; I.connect(dl); dl.connect(O); setTime=x=>smooth(dl.delayTime,x,0.05); break; }
    case 'echo': { const dl=ctx.createDelay(4), fb=gain(.62), lp=bq('lowpass',6000); dl.delayTime.value=t; I.connect(dl); dl.connect(lp); lp.connect(fb); fb.connect(dl); dl.connect(O); setTime=x=>smooth(dl.delayTime,x,0.05); break; }
    case 'pan': { insert=true; if(ctx.createStereoPanner){ const p=ctx.createStereoPanner(), o=lfo(1/t); o.connect(p.pan); I.connect(p); p.connect(O); setTime=x=>smooth(o.frequency,1/x); } else I.connect(O); break; }
    case 'trans': { insert=true; const g=gain(.5), o=lfo(1/t,'square'), og=gain(.5); o.connect(og); og.connect(g.gain); I.connect(g); g.connect(O); setTime=x=>smooth(o.frequency,1/x); break; }
    case 'filter': { insert=true; const f=bq('lowpass',1100); f.Q.value=7; const o=lfo(1/t), og=gain(3300); o.connect(og); og.connect(f.detune); I.connect(f); f.connect(O); setTime=x=>smooth(o.frequency,1/x); break; }
    case 'flanger': { insert=true; const dl=ctx.createDelay(.05), fb=gain(.65), o=lfo(1/t), og=gain(.0022), dry=gain(.75), wet=gain(.75); dl.delayTime.value=.0035; o.connect(og); og.connect(dl.delayTime); I.connect(dry); dry.connect(O); I.connect(dl); dl.connect(fb); fb.connect(dl); dl.connect(wet); wet.connect(O); setTime=x=>smooth(o.frequency,1/x); break; }
    case 'phaser': { insert=true; const o=lfo(1/t), og=gain(2400); o.connect(og); let prev=I; for(let i=0;i<4;i++){ const ap=bq('allpass',900); ap.Q.value=.7; og.connect(ap.detune); prev.connect(ap); prev=ap; } const dry=gain(.7), wet=gain(.7); I.connect(dry); dry.connect(O); prev.connect(wet); wet.connect(O); setTime=x=>smooth(o.frequency,1/x); break; }
    case 'reverb': { const c=ctx.createConvolver(); c.buffer=impulse(clamp(0.6+t*2,0.6,4)); I.connect(c); c.connect(O); setTime=()=>{}; break; }
    case 'robot': { insert=true; const g=gain(0), o=lfo(clamp(110/t,30,1500)); o.connect(g.gain); I.connect(g); g.connect(O); setTime=x=>smooth(o.frequency,clamp(110/x,30,1500)); break; }
    case 'chorus': { const dl=ctx.createDelay(.1), o=lfo(clamp(1/t,0.05,8)), og=gain(.004); dl.delayTime.value=.022; o.connect(og); og.connect(dl.delayTime); I.connect(dl); dl.connect(O); setTime=x=>smooth(o.frequency,clamp(1/x,0.05,8)); break; }
    case 'roll': case 'revroll': { insert=true; rebuild=true; const tt=type==='revroll'?t/2:t, gate=gain(1), dl=ctx.createDelay(4), fb=gain(1); dl.delayTime.value=tt; gate.gain.setValueAtTime(1,now); gate.gain.setValueAtTime(0,now+tt); I.connect(gate); gate.connect(O); gate.connect(dl); dl.connect(fb); fb.connect(dl); dl.connect(O); break; }
    default: break;
  }
  return {I,O,insert,setTime,rebuild,dispose(){ oscs.forEach(o=>{ try{ o.stop(); }catch(e){} }); try{ I.disconnect(); }catch(e){} try{ O.disconnect(); }catch(e){} }};
}
function applyFx(){
  if(fx.point){ const p=fx.point; try{ p.send.disconnect(); }catch(e){} smooth(p.dry.gain,1); smooth(p.send.gain,0); smooth(p.ret.gain,0); fx.point=null; }
  if(fx.unit){ const u=fx.unit; fx.unit=null; setTimeout(()=>u.dispose(),80); }
  if(fx.on){ const p=fxPointFor(fx.ch), type=FX_LIST[fx.type][1]; if(p&&type!=='sndrtn'){ fx.lastT=fxTimeSec(); const u=buildFxUnit(type,fx.lastT); p.send.connect(u.I); u.O.connect(p.ret); fx.point=p; fx.unit=u; fxDepth(); } }
  updFxDisplay();
}
function fxDepth(){ const p=fx.point, u=fx.unit; if(!p||!u)return; const d=fx.depth; smooth(p.send.gain,1); if(u.insert){ smooth(p.dry.gain,Math.cos(d*Math.PI/2)); smooth(p.ret.gain,Math.sin(d*Math.PI/2)); } else { smooth(p.dry.gain,1); smooth(p.ret.gain,d*1.1); } }
function fxRetime(){ const t=fxTimeSec(); if(fx.unit&&Math.abs(t-fx.lastT)>0.0005){ fx.lastT=t; if(fx.unit.rebuild)applyFx(); else fx.unit.setTime(t); } updFxDisplay(); }
function fxBeat(k){ fx.beat=clamp(fx.beat+k,0,BEATS.length-1); fxRetime(); }
function fxTap(){ const n=performance.now(); if(fx.taps.length&&n-fx.taps[fx.taps.length-1]>2000)fx.taps=[]; fx.taps.push(n); if(fx.taps.length>5)fx.taps.shift(); if(fx.taps.length>=2){ const iv=(fx.taps[fx.taps.length-1]-fx.taps[0])/(fx.taps.length-1); fx.bpm=clamp(Math.round(600000/iv)/10,40,300); fx.auto=false; fxRetime(); } }
function updFxDisplay(){ if(!$('fxName'))return; setTxt($('fxName'),FX_LIST[fx.type][0]);
  const c=FX_CH[fx.ch], map={'1':[0,0],'2':[0,1],'3':[0,2],'4':[0,3],'MIC':[1,0],'CF.A':[1,1],'CF.B':[1,2],'MASTER':[1,3]}[c];
  [$('fxCh1'),$('fxCh2')].forEach((row,r)=>[...row.children].forEach((b,i)=>setCls(b,'on',map[0]===r&&map[1]===i)));
  setTxt($('fxAuto'),fx.auto?'AUTO':'TAP'); setTxt($('fxBpm'),fxBpmNow().toFixed(fxBpmNow()<100?1:0)); setTxt($('fxMs'),String(Math.round(fxTimeSec()*1000)));
  [...$('fxBB').children].forEach((u,i)=>setCls(u,'on',i===fx.beat)); setTxt($('fxBL'),BEATS[fx.beat][1]+' BEAT');
  if(mix.fxOnBtn)setCls(mix.fxOnBtn,'on',fx.on); }

/* ================= CDJ-1000MK3 ================= */
function buildCDJ(id){
  const d=decks[id], f=$('cdj'+id), u=d.ui;
  $('util'+id).innerHTML='<div class="uRow"><span class="uTag '+id+'">'+id+'</span><span class="uTitle" id="lcd'+id+'">— нет трека: Library → '+id+' —</span><button class="sbtn" id="sync'+id+'">SYNC</button><button class="sbtn" id="loop'+id+'">LOOP 4</button><span class="note">BPM</span><input type="number" id="bpmInput'+id+'" step="0.1" min="40" max="300"></div><canvas id="wave'+id+'" width="1120" height="92"></canvas>';
  E(f,'div','dpanel');
  Lb(f,238,12,'POWER ━━ ▁OFF ▃ON','s4 dim'); Lb(f,378,14,'COMPACT DISC PLAYER <b>CDJ-1000MK3</b>','model');
  Lb(f,520,11,'UNLOCK · LOCK','s4'); sw(f,'lock'+id,520,25,2,0,null,26); Lb(f,538,44,'EJECT','s5');
  btn(f,'rb',520,72,'<span style="font-size:11px">⏏</span>',()=>{ if(d.playing){ log('Deck '+id+': остановите воспроизведение перед EJECT'); return; } unload(d); },'eject'+id).style.setProperty('--d','32px');
  /* hot cue */
  Lb(f,39,20,'HOT CUE','s8'); E(f,'div','frame','left:19px;top:30px;width:40px;height:182px'); u.hot=[];
  ['A','B','C'].forEach((t,i)=>{ u.hot[i]=btn(f,'hot',39,52+i*46,t,e=>{ if(!d.buffer)return; if(d.recMode||e.shiftKey){ d.hot[i]=d.pos; log('Deck '+id+' HOT CUE '+t+' = '+d.pos.toFixed(2)+'s'); } else if(d.hot[i]!=null){ seek(d,d.hot[i]); play(d); } else log('HOT CUE '+t+' пуст — включите REC MODE и нажмите '+t); },'hot'+id+t); });
  Lb(f,39,178,'REC MODE','s5'); u.recMode=btn(f,'sq',39,195,'',()=>{ d.recMode=!d.recMode; },'recMode'+id); u.recMode.style.width='22px'; u.recMode.style.height='20px';
  /* display + panel buttons */
  Lb(f,108,36,'TIME MODE<br>/AUTO CUE','s4'); btn(f,'rb',108,53,'',()=>{ d.timeRemain=!d.timeRemain; },'timeMode'+id).style.setProperty('--d','11px');
  Lb(f,108,71,'TEXT MODE','s4'); btn(f,'rb',108,84,'',()=>{ d.textMode=!d.textMode; },'textMode'+id).style.setProperty('--d','11px');
  const v=E(f,'div','vfd','','<div class="v1"><span class="vtk"><i>TRACK</i><b>--</b></span><span class="vrem">REMAIN</span><b class="vtime">00:00.<small>00</small></b><span class="vtempo"><i>TEMPO</i><b>0.00%</b></span></div><div class="v2">NO DISC</div><div class="v3"><span class="bdg"><i class="acue on">A.CUE</i><i class="vmem">MEMORY</i><i class="vloop">LOOP</i></span><canvas width="316" height="44"></canvas><span class="vbpm"><b>---</b><i>BPM</i></span><span class="vr"><i class="rng">±10</i><i class="mt">MT</i></span></div>');
  u.trk=v.querySelector('.vtk b'); u.rem=v.querySelector('.vrem'); u.time=v.querySelector('.vtime'); u.tempo=v.querySelector('.vtempo b'); u.txt=v.querySelector('.v2'); u.vw=v.querySelector('canvas'); u.bpm=v.querySelector('.vbpm b'); u.rng=v.querySelector('.rng'); u.mt=v.querySelector('.mt'); u.vmem=v.querySelector('.vmem'); u.vloop=v.querySelector('.vloop');
  u.vw.addEventListener('pointerdown',e=>{ if(!d.buffer)return; const r=u.vw.getBoundingClientRect(); seek(d,clamp01((e.clientX-r.left)/r.width)*d.buffer.duration); });
  Lb(f,450,31,'CUE/LOOP','s4 boxed'); Lb(f,450,42,'MEMORY','s4'); btn(f,'rb',450,55,'',()=>{ if(!d.buffer)return; d.mem.push(d.pos); d.mem.sort((a,b)=>a-b); log('Deck '+id+' MEMORY cue '+d.pos.toFixed(2)+'s ('+d.mem.length+')'); },'memory'+id).style.setProperty('--d','11px');
  Lb(f,450,73,'DELETE','s4'); btn(f,'rb',450,86,'',()=>{ if(!d.mem.length)return; let bi=0,bd=1e9; d.mem.forEach((t,i)=>{ const q=Math.abs(t-d.pos); if(q<bd){ bd=q; bi=i; } }); d.mem.splice(bi,1); log('Deck '+id+' memory cue удалён'); },'delete'+id).style.setProperty('--d','11px');
  Lb(f,108,105,'REALTIME CUE<br>IN','s4'); u.in=btn(f,'amb',108,130,'',()=>loopInSet(d),'loopIn'+id);
  Lb(f,170,109,'OUT','s5'); u.out=btn(f,'amb',170,130,'',()=>loopOutSet(d),'loopOut'+id);
  E(f,'div','hline','left:124px;top:130px;width:30px;background:#aaa'); E(f,'div','hline','left:186px;top:130px;width:14px;background:#aaa'); Lb(f,213,130,'LOOP','s5'); E(f,'div','hline','left:226px;top:130px;width:16px;background:#aaa');
  Lb(f,258,109,'RELOOP/EXIT','s5'); u.reloop=btn(f,'rb o',258,130,'<span class="led"></span>',()=>reloop(d),'reloop'+id); u.reloop.style.setProperty('--d','22px');
  Lb(f,108,152,'IN ADJUST','s4 boxed'); Lb(f,170,152,'OUT ADJUST','s4 boxed');
  Lb(f,344,113,'MP3 FOLDER SEARCH','s4'); btn(f,'rb',328,130,'◄',()=>stepTrack(d,'first'),'folderPrev'+id).style.setProperty('--d','15px'); btn(f,'rb',360,130,'►',()=>stepTrack(d,'last'),'folderNext'+id).style.setProperty('--d','15px'); E(f,'div','hline','left:338px;top:130px;width:12px;background:#aaa');
  Lb(f,435,113,'CALL','s4'); const call=k=>{ if(!d.buffer||!d.mem.length){ log('CALL: нет memory cue (кнопка MEMORY)'); return; } let t=k>0?d.mem.find(x=>x>d.pos+0.03):[...d.mem].reverse().find(x=>x<d.pos-0.03); if(t==null)t=k>0?d.mem[0]:d.mem[d.mem.length-1]; d.playing=false; d.env=0; d.cue=t; seek(d,t); };
  btn(f,'rb',419,130,'◄',()=>call(-1),'callPrev'+id).style.setProperty('--d','15px'); btn(f,'rb',451,130,'►',()=>call(1),'callNext'+id).style.setProperty('--d','15px'); E(f,'div','hline','left:429px;top:130px;width:12px;background:#aaa');
  Lb(f,140,178,'MP3','mp3');
  Lb(f,424,152,'JOG SENS','s4'); knob(f,'jogAdj'+id,424,172,18,'k-sm',.5,x=>{ d.jogSens=jogSensOf(x); jogSave(); });
  knob(f,'jogAcc'+id,466,197,18,'k-sm',1/3,x=>{ d.jogAcc=jogAccOf(x); jogSave(); }); Lb(f,466,216,'JOG ACCEL','s4');
  Lb(f,521,101,'VINYL SPEED ADJUST','s4'); E(f,'div','frame','left:497px;top:108px;width:48px;height:108px');
  Lb(f,521,116,'TOUCH/BRAKE','s4'); knob(f,'brake'+id,521,137,18,'k-sm',0,x=>{ d.brake=x*3; });
  Lb(f,521,166,'RELEASE/START','s4'); knob(f,'start'+id,521,188,18,'k-sm',0,x=>{ d.startT=x*3; });
  /* left transport */
  Lb(f,54,231,'DIRECTION','s5'); u.dir=E(f,'div','dir','','<div class="lev"></div><span class="fw">FWD</span><span class="rv">REV</span>');
  u.dir.addEventListener('click',()=>{ if(pickLearn('reverse'+id,u.dir))return; acts['reverse'+id](); }); acts['reverse'+id]=()=>{ d.reverse=!d.reverse; if(d.reverse&&d.buffer&&d.pos<=0.01)d.pos=d.buffer.duration-0.01; resync(d); }; regT('reverse'+id,'btn',u.dir,{fire:()=>acts['reverse'+id]()});
  Lb(f,47,316,'TRACK SEARCH','s5'); E(f,'div','pillbg','left:47px;top:345px'); btn(f,'sv',30,345,'⏮',()=>stepTrack(d,-1),'trackPrev'+id); btn(f,'sv',64,345,'⏭',()=>stepTrack(d,1),'trackNext'+id);
  Lb(f,47,386,'SEARCH','s5'); E(f,'div','pillbg','left:47px;top:415px');
  holdBtn(f,'sv',30,415,'◀◀',()=>{ if(d.buffer){ ac(); d.scan=-1; } },()=>{ d.scan=0; resync(d); },'searchRw'+id);
  holdBtn(f,'sv',64,415,'▶▶',()=>{ if(d.buffer){ ac(); d.scan=1; } },()=>{ d.scan=0; resync(d); },'searchFf'+id);
  u.cue=holdBtn(f,'big c',47,488,'CUE',()=>cueDown(d),()=>cueUp(d),'cue'+id);
  Lb(f,47,531,'PLAY/PAUSE','s5'); u.play=btn(f,'big p',47,572,'▶/❙❙',()=>toggle(d),'play'+id);
  /* jog */
  const j=E(f,'div','jog','','<div class="jogRing"></div><div class="jogSilver"></div><div class="jogTop"></div><canvas width="296" height="296"></canvas>'); u.ring=j.firstChild; u.jc=j.querySelector('canvas');
  for(let i=0;i<24;i++){ const a=i*15; E(u.ring,'b','d1','transform:rotate('+a+'deg) translateY(-171px)'); E(u.ring,'b','d2','transform:rotate('+(a+7.5)+'deg) translateY(-180px)'); }
  let jd=false, la=0, lt=0, mode='';
  j.addEventListener('pointerdown',e=>{ e.preventDefault(); if(pickLearn('jog'+id,j))return; ac(); if(!d.buffer)return; const r=j.getBoundingClientRect(), cx=r.left+r.width/2, cy=r.top+r.height/2, rn=Math.hypot(e.clientX-cx,e.clientY-cy)/(r.width/2);
    jd=true; try{ j.setPointerCapture(e.pointerId); }catch(_){} la=Math.atan2(e.clientY-cy,e.clientX-cx); lt=performance.now();
    mode=((d.vinyl&&rn<0.8)||!d.playing)?'scratch':'bend'; if(mode==='scratch'){ d.scratch.on=true; d.scratch.vel=0; d.scratch.last=lt; d.touch=rn<0.8; } });
  j.addEventListener('pointermove',e=>{ if(!jd)return; const r=j.getBoundingClientRect(), cx=r.left+r.width/2, cy=r.top+r.height/2, a=Math.atan2(e.clientY-cy,e.clientX-cx); let dl=a-la; if(dl>Math.PI)dl-=2*Math.PI; if(dl<-Math.PI)dl+=2*Math.PI; la=a;
    const now=performance.now(), dtm=Math.max(0.004,(now-lt)/1000); lt=now; d.jogAngle+=dl; u.ring.style.transform='rotate('+d.jogAngle+'rad)';
    const vel=clamp(dl/dtm/3.49,-6,6);
    if(mode==='scratch'){ d.scratch.vel=d.scratch.vel*0.45+vel*0.55; d.scratch.last=now; } else jogBend(d,vel); });
  const jup=()=>{ if(!jd)return; jd=false; d.touch=false; if(mode==='scratch'){ d.scratch.on=false; d.scratch.vel=0; if(d.playing&&d.vinyl&&d.startT>0.03)d.env=0; resync(d); } };
  j.addEventListener('pointerup',jup); j.addEventListener('pointercancel',jup);
  /* jog from a MIDI controller: turn(part of a revolution), touch = hand on the platter */
  let jt=0, jtm=0, jHeld=false;
  const jogRelease=()=>{ if(jd||jHeld)return; d.touch=false; if(d.scratch.on){ d.scratch.on=false; d.scratch.vel=0; if(d.playing&&d.vinyl&&d.startT>0.03)d.env=0; resync(d); } };
  regT('jog'+id,'jog',j,{turn:fr=>{ if(!d.buffer||jd)return; const now=performance.now(), ang=fr*2*Math.PI, dtm=clamp((now-jt)/1000,0.004,0.06); jt=now;
    d.jogAngle+=ang; u.ring.style.transform='rotate('+d.jogAngle+'rad)'; const vel=clamp(ang/dtm/3.49,-6,6);
    if((d.vinyl&&jHeld)||!d.playing){ if(!d.scratch.on){ d.scratch.on=true; d.scratch.vel=0; } d.touch=true; d.scratch.vel=d.scratch.vel*0.5+vel*0.5; d.scratch.last=now; clearTimeout(jtm); if(!jHeld)jtm=setTimeout(jogRelease,140); }
    else jogBend(d,vel); }});
  regT('jogTouch'+id,'hold',null,{down:()=>{ jHeld=true; clearTimeout(jtm); if(d.buffer&&d.vinyl&&!jd){ ac(); d.scratch.on=true; d.scratch.vel=0; d.scratch.last=performance.now(); d.touch=true; } },up:()=>{ jHeld=false; jogRelease(); }});
  j.addEventListener('wheel',e=>{ e.preventDefault(); if(!d.buffer)return; const k=-Math.sign(e.deltaY); d.jogAngle+=k*0.12; u.ring.style.transform='rotate('+d.jogAngle+'rad)'; if(d.playing){ d.bend=clamp(k*2*d.jogSens,-0.6,0.6); d.bendLast=performance.now(); } else seek(d,d.pos+k*0.05); },{passive:false});
  Lb(f,138,496,'−<br>REV','s5'); Lb(f,422,496,'+<br>FWD','s5');
  /* right */
  Lb(f,506,231,'JOG MODE','s5'); u.jm=E(f,'div','jm','','<span class="vn on">VINYL</span><span class="cd">CDJ</span>');
  btn(f,'sq',522,257,'SELECT',()=>{ d.vinyl=!d.vinyl; },'jogMode'+id);
  Lb(f,520,289,'TEMPO','s5'); Lb(f,520,297,'±6/±10/±16/WIDE','s4'); btn(f,'rb',520,311,'',()=>{ const R=[6,10,16,100]; d.tempoRange=R[(R.indexOf(d.tempoRange)+1)%4]; log('Deck '+id+' TEMPO range ±'+(d.tempoRange===100?'WIDE (100%)':d.tempoRange+'%')); },'tempoRange'+id).style.setProperty('--d','13px');
  Lb(f,520,328,'MASTER<br>TEMPO','s4'); u.mtb=btn(f,'rb',520,347,'<span class="led"></span>',()=>{ d.masterTempo=!d.masterTempo; if(d.masterTempo)log('MASTER TEMPO: индикация включена (time-stretch в браузере не реализован — тональность меняется вместе с темпом)'); },'masterTempo'+id); u.mtb.style.setProperty('--d','13px');
  E(f,'div','frame','left:499px;top:368px;width:44px;height:222px;border-color:#3a3a3c');
  slider(f,'tempo'+id,{x:503,y:372,w:36,h:214,vert:true,ch:28,def:.5,snap:.012,cls:'tempo',fn:x=>{ d.tempoV=(x-.5)*2; }});
  Lb(f,494,381,'−','s8'); Lb(f,494,577,'+','s8'); Lb(f,493,479,'0','s5'); E(f,'div','hline','left:480px;top:479px;width:9px;background:#aaa');
  Lb(f,466,461,'TEMPO<br>RESET','s4'); u.trb=btn(f,'rb g',466,479,'<span class="led"></span>',()=>{ d.tempoReset=!d.tempoReset; },'tempoReset'+id); u.trb.style.setProperty('--d','13px');
  Lb(f,521,598,'TEMPO','s5');
  Lb(f,280,572,'Pioneer','logo'); E(f,'div','slotbay');
  /* util strip */
  const syncFn=()=>{ const o=id==='A'?B:A; if(!o.bpm||!d.bpm){ log('SYNC: нужен BPM на обеих деках'); return; } const p=(o.bpm*rateFactor(o)/d.bpm-1)*100, R=[6,10,16,100].find(r=>Math.abs(p)<=r)||100; d.tempoRange=Math.max(d.tempoRange,R); d.tempoReset=false; ctl['tempo'+id].set(.5+clamp(p/d.tempoRange,-1,1)/2); log('SYNC '+id+' → '+(o.bpm*rateFactor(o)).toFixed(1)+' BPM ('+(p>=0?'+':'')+p.toFixed(2)+'%)'); };
  $('sync'+id).onclick=e=>{ if(pickLearn('sync'+id,e.currentTarget))return; syncFn(); }; regT('sync'+id,'btn',$('sync'+id),{fire:()=>safe(syncFn,'sync'+id)});
  $('loop'+id).onclick=e=>{ if(pickLearn('autoLoop'+id,e.currentTarget))return; autoLoop(d,4); }; regT('autoLoop'+id,'btn',$('loop'+id),{fire:()=>safe(()=>autoLoop(d,4),'autoLoop'+id)});
  $('bpmInput'+id).oninput=e=>{ const x=parseFloat(e.target.value); if(x>0){ d.bpm=x; if(d.track)d.track.bpm=x; } };
  $('wave'+id).addEventListener('pointerdown',e=>{ if(pickLearn('needle'+id,e.target))return; if(!d.buffer)return; const r=e.target.getBoundingClientRect(); seek(d,clamp01((e.clientX-r.left)/r.width)*d.buffer.duration); });
  regT('needle'+id,'abs',$('wave'+id),{get:()=>d.buffer?d.pos/d.buffer.duration:0,set:v=>{ if(d.buffer)seek(d,clamp01(v)*d.buffer.duration); },def:0});
}
function renderWaveImg(d){ const c=document.createElement('canvas'); c.width=1120; c.height=92; const g=c.getContext('2d'), p=d.peaks, col=d.id==='A'?'#58a6ff':'#ff9a4a'; g.fillStyle='#000'; g.fillRect(0,0,1120,92); let mx=0.05; for(let i=0;i<p.length;i++)if(p[i]>mx)mx=p[i]; g.fillStyle=col; for(let x=0;x<p.length;x++){ const h=Math.max(1,p[x]/mx*84); g.fillRect(x*2,46-h/2,1.5,h); } d.waveImg=c; }
function updDeck(d){
  const u=d.ui, has=!!d.buffer, dur=has?d.buffer.duration:0, atCue=has&&Math.abs(d.pos-d.cue)<0.02;
  setCls(u.play,'on',d.playing); setCls(u.play,'blink',has&&!d.playing);
  setCls(u.cue,'on',has&&(d.playing||atCue)); setCls(u.cue,'blink',has&&!d.playing&&!atCue);
  for(let i=0;i<3;i++){ setCls(u.hot[i],'rec',d.recMode); setCls(u.hot[i],'set',!d.recMode&&d.hot[i]!=null); }
  setCls(u.recMode,'on',d.recMode); setCls(u.in,'blink',d.loopOn); setCls(u.out,'blink',d.loopOn); setCls(u.in,'off',!has); setCls(u.out,'off',!has||d.loopIn==null);
  setCls(u.reloop,'on',d.loopOn||(d.loopIn!=null&&d.loopOut!=null)); setCls(u.dir,'rev',d.reverse);
  setCls(u.jm.firstChild,'on',d.vinyl); setCls(u.jm.lastChild,'on',!d.vinyl); setCls(u.mtb,'on',d.masterTempo); setCls(u.trb,'on',d.tempoReset);
  setCls(u.mt,'on',d.masterTempo); setCls(u.rem,'on',d.timeRemain); setCls(u.vmem,'on',d.mem.length>0); setCls(u.vloop,'on',d.loopOn);
  const t=d.timeRemain?dur-d.pos:d.pos, mm=Math.floor(t/60), ss=Math.floor(t%60), ff=Math.floor((t%1)*75);
  setTxt(u.time,String(mm).padStart(2,'0')+':'+String(ss).padStart(2,'0')+'.<small>'+String(ff).padStart(2,'0')+'</small>',true);
  setTxt(u.trk,has?String(d.trackNo||1).padStart(2,'0'):'--');
  const p=effPitch(d); setTxt(u.tempo,(p>=0?'+':'')+p.toFixed(d.tempoRange===100?1:2)+'%');
  setTxt(u.rng,d.tempoRange===100?'WIDE':'±'+d.tempoRange);
  setTxt(u.bpm,has&&d.bpm?(d.bpm*rateFactor(d)).toFixed(1):'---');
  setTxt(u.txt,has?(d.textMode?fmt(dur)+'  '+d.buffer.sampleRate+'Hz  '+d.buffer.numberOfChannels+'ch':d.name.toUpperCase()):'NO DISC');
  /* VFD waveform */
  const c=u.vw, g=c.getContext('2d'); g.clearRect(0,0,316,44);
  if(has){ const pk=d.peaks, N=100, fpos=d.pos/dur; let mx=0.05; for(let i=0;i<pk.length;i++)if(pk[i]>mx)mx=pk[i];
    for(let i=0;i<N;i++){ let m=0; const s=Math.floor(i*pk.length/N), e=Math.floor((i+1)*pk.length/N); for(let k=s;k<e;k++)if(pk[k]>m)m=pk[k]; const lv=Math.max(1,Math.round(m/mx*7)); g.fillStyle=i/N<=fpos?'#ffffff':'#7c86a8'; for(let q=0;q<lv;q++)g.fillRect(8+i*3,26-q*4,2,3); g.fillStyle=i/N<=fpos?'#ff4a3a':'#3b1512'; g.fillRect(8+i*3,34,2,4); }
    g.fillStyle='#ff2a2a'; g.fillRect(8+d.cue/dur*300-1,40,3,4); g.fillStyle='#35e04a'; d.hot.forEach(h=>{ if(h!=null)g.fillRect(8+h/dur*300-1,40,3,4); }); }
  /* overview */
  const w=$('wave'+d.id), wg=w.getContext('2d');
  if(has&&d.waveImg){ wg.drawImage(d.waveImg,0,0); const X=s=>s/dur*1120;
    if(d.loopIn!=null&&d.loopOut!=null){ wg.fillStyle=d.loopOn?'rgba(255,154,31,.35)':'rgba(255,154,31,.14)'; wg.fillRect(X(d.loopIn),0,X(d.loopOut)-X(d.loopIn),92); }
    wg.fillStyle='#ff2a2a'; wg.beginPath(); wg.moveTo(X(d.cue)-7,92); wg.lineTo(X(d.cue)+7,92); wg.lineTo(X(d.cue),78); wg.fill();
    wg.font='bold 16px Arial'; d.hot.forEach((h,i)=>{ if(h!=null){ wg.fillStyle='#35e04a'; wg.fillRect(X(h)-1,0,3,92); wg.fillText('ABC'[i],X(h)+5,16); } });
    wg.fillStyle='#ff6a6a'; d.mem.forEach(mt=>wg.fillRect(X(mt)-1,0,2,14));
    wg.fillStyle='rgba(0,0,0,.45)'; wg.fillRect(0,0,X(d.pos),92); wg.fillStyle='#fff'; wg.fillRect(X(d.pos)-1,0,3,92);
  } else { wg.fillStyle='#000'; wg.fillRect(0,0,1120,92); wg.fillStyle='#555'; wg.font='22px Arial'; wg.fillText('Library → '+d.id+'  (или кнопка DEMO вверху)',20,54); }
  /* jog display */
  const jc=u.jc, jg=jc.getContext('2d'), W=296, cx=148; jg.clearRect(0,0,W,W); jg.fillStyle='#030304'; jg.beginPath(); jg.arc(cx,cx,cx,0,7); jg.fill();
  const ang=(d.pos*(100/3)/60*2*Math.PI)%(2*Math.PI), cueAng=(d.cue*(100/3)/60*2*Math.PI)%(2*Math.PI), NN=120;
  jg.lineWidth=2.2;
  for(let i=0;i<NN;i++){ const rel=i/NN, a=ang-rel*2*Math.PI-Math.PI/2, lit=has&&rel<0.78; jg.strokeStyle=lit?'rgba(255,255,255,'+(0.95-rel*0.45)+')':'rgba(255,255,255,.07)'; jg.beginPath(); jg.moveTo(cx+Math.cos(a)*84,cx+Math.sin(a)*84); jg.lineTo(cx+Math.cos(a)*128,cx+Math.sin(a)*128); jg.stroke(); }
  if(has){ const a=cueAng-Math.PI/2; jg.strokeStyle='#ff2a2a'; jg.lineWidth=5; jg.beginPath(); jg.moveTo(cx+Math.cos(a)*120,cx+Math.sin(a)*120); jg.lineTo(cx+Math.cos(a)*136,cx+Math.sin(a)*136); jg.stroke(); }
  jg.strokeStyle=d.touch||d.scratch.on?'#ffffff':'#55607a'; jg.lineWidth=3; jg.beginPath(); jg.arc(cx,cx,62,0,7); jg.stroke();
  jg.setLineDash([10,7]); jg.strokeStyle='#cfd6ee'; jg.lineWidth=5; jg.beginPath(); jg.arc(cx,cx,50,0,7); jg.stroke(); jg.setLineDash([]);
  jg.fillStyle=d.vinyl?'#2f6fe0':'#3a3a3e'; jg.beginPath(); jg.arc(cx,cx,38,0,7); jg.fill();
  jg.fillStyle='#fff'; jg.font='italic bold 22px Arial'; jg.textAlign='center'; jg.textBaseline='middle'; jg.fillText(d.vinyl?'Vinyl':'CDJ',cx,cx+1);
}

/* ================= record ================= */
let recorder=null, chunks=[];
function toggleRec(){ if(recorder&&recorder.state==='recording'){ recorder.stop(); return; } ac();
  const src=$('recSourceSelect').value, stream=src==='mic'?G.micDest.stream:G.recDest.stream;
  try{ chunks=[]; recorder=new MediaRecorder(stream); recorder.ondataavailable=e=>{ if(e.data&&e.data.size)chunks.push(e.data); };
    recorder.onstop=()=>{ const blob=new Blob(chunks,{type:recorder.mimeType||'audio/webm'}), url=URL.createObjectURL(blob), div=document.createElement('div'); div.className='libItem';
      div.innerHTML='<div class="info"><div class="name">Set '+new Date().toLocaleTimeString()+'</div><div class="meta">'+(blob.size/1024).toFixed(0)+' KB • '+src+'</div></div><audio controls src="'+url+'" style="max-width:220px;height:30px"></audio><a class="sbtn blue" href="'+url+'" download="djm800-set.webm">⬇</a>';
      $('recordings').prepend(div); $('recBtn').textContent='● REC'; $('recBtn').classList.remove('on'); log('⏺ Запись сохранена — вкладка Recordings'); };
    recorder.start(500); $('recBtn').textContent='■ STOP'; $('recBtn').classList.add('on'); log('⏺ Запись: '+src);
  }catch(e){ log('Record error: '+e.message); } }

/* ================= devices ================= */
let micStream=null, micSource=null, hpAudio=null;
function fillSel(sel,first,list,prefix){ const prev=sel.value; sel.innerHTML=''; const o0=document.createElement('option'); o0.value=''; o0.textContent=first; sel.appendChild(o0); list.forEach((d,i)=>{ const o=document.createElement('option'); o.value=d.deviceId; o.textContent=d.label||(prefix+' '+(i+1)); sel.appendChild(o); }); if(prev&&[...sel.options].some(o=>o.value===prev))sel.value=prev; }
async function refreshAudioDevices(){
  try{ if(!navigator.mediaDevices||!navigator.mediaDevices.enumerateDevices){ log('enumerateDevices не поддерживается (нужен HTTPS/localhost)'); return; }
    const devs=await navigator.mediaDevices.enumerateDevices(), outs=devs.filter(d=>d.kind==='audiooutput'), ins=devs.filter(d=>d.kind==='audioinput');
    fillSel($('audioOutSelect'),'Default (системное)',outs,'Output'); fillSel($('phonesSelect'),'— выключено —',outs,'Output'); fillSel($('audioInSelect'),'Default (микрофон)',ins,'Input');
    const row=(ic,d,i,p)=>{ const e=document.createElement('div'); e.textContent=ic+' '+(d.label||(p+' '+(i+1))); return e; };
    const ol=$('audioOutList'); ol.innerHTML=''; if(outs.length)outs.forEach((d,i)=>ol.appendChild(row('🔊',d,i,'Output'))); else ol.textContent='Нет output-устройств в списке. Нажмите «Разрешить доступ».';
    const il=$('audioInList'); if(!micStream){ il.innerHTML=''; if(ins.length)ins.forEach((d,i)=>il.appendChild(row('🎤',d,i,'Input'))); else il.textContent='Нет input-устройств.'; }
    log('Audio devices: '+outs.length+' out, '+ins.length+' in');
  }catch(e){ log('refreshAudio error: '+e.message); } }
async function micEnable(){ ac(); try{ if(!navigator.mediaDevices||!navigator.mediaDevices.getUserMedia){ log('Микрофон недоступен (нужен HTTPS/localhost)'); return; }
    const id=$('audioInSelect').value; if(micStream)micDisable(true);
    micStream=await navigator.mediaDevices.getUserMedia({audio:id?{deviceId:{exact:id},echoCancellation:false,noiseSuppression:false,autoGainControl:false}:{echoCancellation:false,noiseSuppression:false,autoGainControl:false}});
    micSource=ctx.createMediaStreamSource(micStream); micSource.connect(G.micIn);
    if(mix.micMode===0&&sws.micSw)sws.micSw.set(1);
    $('audioInList').textContent='🎤 Mic ON: '+$('audioInSelect').options[$('audioInSelect').selectedIndex].textContent; log('🎤 Mic ON → MIC 1 (переключатель MIC на микшере: OFF / ON / TALK OVER)'); refreshAudioDevices();
  }catch(e){ log('Mic error: '+e.message); } }
function micDisable(keep){ if(micSource){ try{ micSource.disconnect(); }catch(e){} micSource=null; } if(micStream){ micStream.getTracks().forEach(t=>t.stop()); micStream=null; } if(!keep){ if(sws.micSw&&mix.micMode!==0)sws.micSw.set(0); $('audioInList').textContent='Микрофон выключен'; log('🎤 Mic OFF'); } }
function testTone(f){ ac(); const o=ctx.createOscillator(), g=gain(0); o.frequency.value=f||880; g.gain.setValueAtTime(0,ctx.currentTime); g.gain.linearRampToValueAtTime(0.25,ctx.currentTime+0.02); g.gain.linearRampToValueAtTime(0,ctx.currentTime+0.45); o.connect(g); g.connect(G.bal); o.start(); o.stop(ctx.currentTime+0.5); }


/* ================= ASIO bridge ================= */
const ASIO_DEF=()=>({api:'',dev:'',dev2:'',rate:0,engineRate:0,buf:0,target:30,o1:{src:'master',ch:'0,1',lvl:100,dly:0},o2:{src:'cue',ch:'2,3',lvl:100,dly:0},mute:true,auto:false,in3:'',in4:'',inBuf:20});
const AS=Object.assign(ASIO_DEF(),asioCfg); AS.o1=Object.assign(ASIO_DEF().o1,asioCfg.o1||{}); AS.o2=Object.assign(ASIO_DEF().o2,asioCfg.o2||{});
function asioSave(){ store.set(ASIO_KEY,JSON.stringify(AS)); }
const ASIO_SRC={master:{t:'MASTER',node:()=>G.bal},cue:{t:'CUE/наушники',node:()=>G.hpLevel},deckA:{t:'DECK A',node:()=>A.line},deckB:{t:'DECK B',node:()=>B.line}};
const ASIO_MODES={mix:['master','cue'],ext:['deckA','deckB'],booth:['master','master']};
const ASIO_MODE_NOTE={mix:'Выход 1 — на усилитель / колонки, выход 2 — в наушники (кнопки CUE и ручки HEADPHONES на экранном микшере).',
  ext:'Каждая дека идёт на свой вход настоящего микшера: CDJ A → CH1, CDJ B → CH2. Экранные EQ, фейдеры, кроссфейдер и эффекты на эти выходы не влияют — сводите на DJM-800.',
  booth:'Один и тот же мастер-микс на двух выходах (зал + вторая зона или рекордер). Уровень и задержка каждого выхода — своими ползунками.',
  custom:'Источник каждого выхода выбран вручную.'};
const ASIO_API_ORDER=['ASIO','Windows DirectSound','MME','Windows WASAPI','Windows WDM-KS'];
const ASIO_API_LABEL={'ASIO':'ASIO','Windows DirectSound':'DirectX (DirectSound)','MME':'MME','Windows WASAPI':'WASAPI','Windows WDM-KS':'WDM-KS'};
const asioApiName=a=>ASIO_API_LABEL[a]||a;
const asio={inNode:null,inSt:null,inOn:[null,null],inWarn:'',ctl:null,ok:false,running:false,devices:[],info:null,last:null,node:null,sp:null,worker:null,merge:null,g:[],spl:[],dl:[],cur:[null,null],tapOn:false,modOk:false,wantStart:false,restart:false,autoDone:false,warn:'',api:'',freed:false,hpPaused:false,t0:0,engApplied:WANT_RATE};
const ASIO_WORKLET="class AsioTap extends AudioWorkletProcessor{constructor(){super();this.cap=1024;this.buf=new Float32Array(this.cap*4);this.n=0;this.out=null;this.dead=false;this.port.onmessage=e=>{if(e.data.port)this.out=e.data.port;if(e.data.stop)this.dead=true;};}"+
  "process(inputs){if(this.dead)return false;const inp=inputs[0],len=inp.length?inp[0].length:128;if(this.n+len>this.cap)this.n=0;let b=this.buf,o=this.n*4;const c0=inp[0],c1=inp[1],c2=inp[2],c3=inp[3];for(let i=0;i<len;i++){b[o++]=c0?c0[i]:0;b[o++]=c1?c1[i]:0;b[o++]=c2?c2[i]:0;b[o++]=c3?c3[i]:0;}this.n+=len;"+
  "if(this.n>=256){if(this.out){const a=b.slice(0,this.n*4);this.out.postMessage(a.buffer,[a.buffer]);}this.n=0;}return true;}}registerProcessor('asio-tap',AsioTap);";
/* v10: device inputs. The bridge sends 4-channel float PCM (CH3 L/R, CH4 L/R) at the DEVICE rate; this processor keeps a small
   jitter buffer, converts to the AudioContext rate and follows the clock drift between the driver and the browser. */
const ASIO_IN_WORKLET=`class AsioIn extends AudioWorkletProcessor{
constructor(o){super();const p=(o&&o.processorOptions)||{};this.cap=32768;this.mask=this.cap-1;this.buf=new Float32Array(this.cap*4);this.w=0;this.r=0;this.n=0;this.frac=0;
this.rate=p.rate||sampleRate;this.base=this.rate/sampleRate;this.reserve=p.reserve||960;this.blk=0;this.primed=false;this.avg=0;this.under=0;this.over=0;this.rx=0;this.dead=false;this.cnt=0;this.ratio=this.base;this.gap=0;this.low=1e9;
this.port.onmessage=e=>{const d=e.data;if(d.port)d.port.onmessage=m=>this.push(new Float32Array(m.data));if(d.stop)this.dead=true;if(d.reserve)this.reserve=d.reserve;};}
push(a){const k=a.length>>2,b=this.buf,M=this.mask;if(!k)return;if(k>this.blk)this.blk=k;this.rx+=k;const now=currentFrame;if(this.last!==undefined&&now-this.last>this.gap)this.gap=now-this.last;this.last=now;let w=this.w;for(let i=0,j=0;i<k;i++){const o=w*4;b[o]=a[j++];b[o+1]=a[j++];b[o+2]=a[j++];b[o+3]=a[j++];w=(w+1)&M;}this.w=w;this.n+=k;
if(this.n>this.cap){const d=this.n-this.cap;this.r=(this.r+d)&M;this.n=this.cap;this.over++;}}
process(inputs,outputs){if(this.dead)return false;const o3=outputs[0],o4=outputs[1],len=o3[0].length,b=this.buf,M=this.mask,target=this.reserve+this.blk;
if(++this.cnt>=40){this.cnt=0;this.port.postMessage({fill:this.primed?this.avg:this.n,rate:this.rate,under:this.under,over:this.over,rx:this.rx,primed:this.primed,ratio:this.ratio/this.base,target:target,blk:this.blk,gap:this.gap/sampleRate*1000,low:this.low});this.gap=0;this.low=1e9;}
if(!this.primed){if(!this.blk||this.n<target+len*this.base+2)return true;this.primed=true;this.avg=this.n;}
this.avg+=0.01*(this.n-this.avg);
if(this.avg>target+Math.max(target,this.rate*0.04)){const d=Math.floor(this.avg-target);if(d>0&&d<this.n){this.r=(this.r+d)&M;this.n-=d;this.over++;}this.avg=this.n;}
let adj=(this.avg-target)/this.rate;if(adj>0.006)adj=0.006;else if(adj<-0.006)adj=-0.006;
const ratio=this.base*(1+adj),need=Math.floor(this.frac+ratio*len)+2;
if(this.n<need){this.under++;this.primed=false;this.frac=0;return true;}
const l3=o3[0],r3=o3[1],l4=o4[0],r4=o4[1],r=this.r;let pos=this.frac;
for(let i=0;i<len;i++){const i0=Math.floor(pos),f=pos-i0,g=1-f,a=((r+i0)&M)*4,c=((r+i0+1)&M)*4;
l3[i]=b[a]*g+b[c]*f;if(r3)r3[i]=b[a+1]*g+b[c+1]*f;l4[i]=b[a+2]*g+b[c+2]*f;if(r4)r4[i]=b[a+3]*g+b[c+3]*f;pos+=ratio;}
const cons=Math.floor(pos);this.frac=pos-cons;this.r=(r+cons)&M;this.n-=cons;if(this.n<this.low)this.low=this.n;this.ratio=ratio;return true;}}
registerProcessor('asio-in',AsioIn);`;
const ASIO_WORKER="let ws=null,port=null,inp=null;function fwd(buf){if(ws&&ws.readyState===1&&ws.bufferedAmount<1500000)ws.send(buf);}"+
  "onmessage=e=>{const d=e.data;if(d.port){port=d.port;port.onmessage=m=>fwd(m.data);}if(d.inPort)inp=d.inPort;if(d.pcm)fwd(d.pcm);"+
  "if(d.url){ws=new WebSocket(d.url);ws.binaryType='arraybuffer';ws.onmessage=m=>{if(inp&&m.data instanceof ArrayBuffer)inp.postMessage(m.data,[m.data]);};ws.onopen=()=>postMessage({open:true});ws.onclose=()=>postMessage({closed:true});ws.onerror=()=>postMessage({error:true});}"+
  "if(d.close){try{ws&&ws.close();}catch(_){}}};";
function asioBase(){ const h=location.hostname; return (location.protocol==='http:'&&(h==='localhost'||h==='127.0.0.1'))?'ws://'+location.host:'ws://127.0.0.1:8800'; }
function asioStatus(t,cls){ const el=$('asioStatus'); el.textContent=t; el.style.color=cls==='ok'?'#7dff9a':cls==='err'?'#ff8a8a':''; }
function asioSend(o){ if(asio.ctl&&asio.ctl.readyState===1)asio.ctl.send(JSON.stringify(o)); }
function asioConnect(){
  if(asio.ctl&&asio.ctl.readyState<=1)return;
  asioStatus('Подключение к Bridge ('+asioBase()+')…');
  let ws; try{ ws=new WebSocket(asioBase()+'/ctl'); }catch(e){ asioStatus('Bridge недоступен: '+e.message,'err'); return; }
  asio.ctl=ws;
  ws.onopen=()=>{ asio.ok=true; asioStatus('Bridge подключён. Выберите режим, устройство и выходы, затем нажмите «Старт».','ok'); log('ASIO Bridge подключён'); if(asio.wantStart){ asio.wantStart=false; setTimeout(asioStart,300); } };
  ws.onclose=()=>{ const was=asio.ok; asio.ok=false; asio.ctl=null; asio.restart=false; if(asio.running||asio.starting){ asioTeardown(); log('Bridge отключился — звук возвращён на обычный выход браузера'); }
    asioStatus(was?'Bridge отключён. Запустите Start.bat и нажмите «Подключить».':'Bridge не запущен. Запустите Start.bat (Windows) — откроется http://localhost:8800 — и нажмите «Подключить».',was?'err':''); };
  ws.onerror=()=>{};
  ws.onmessage=e=>{ let m; try{ m=JSON.parse(e.data); }catch(_){ return; } safe(()=>asioMsg(m),'asio'); };
}
function asioSrcName(s){ return s&&ASIO_SRC[s]?ASIO_SRC[s].t:'—'; }
function asioRunStatus(){ const i=asio.info; if(!i||!asio.running)return; const o=i.outs||[i.master,i.cue], nm=i.outDev||[], two=(i.sinks||[]).length>1, pr=k=>(two&&nm[k]?nm[k]+' ':'')+'OUT '+(o[k][0]+1)+'/'+(o[k][1]+1);
  asioStatus('▶ '+asioApiName(i.hostapi)+' работает: '+(two?'2 устройства':i.device)+' • '+i.srOut+' Гц • ВЫХОД 1: '+asioSrcName(AS.o1.src)+' → '+pr(0)+(AS.o1.dly?' (+'+AS.o1.dly+' мс)':'')+' • ВЫХОД 2: '+(o[1]?(AS.o2.src?asioSrcName(AS.o2.src):'тишина')+' → '+pr(1)+(AS.o2.dly?' (+'+AS.o2.dly+' мс)':''):'выключен')+asioInText(' • ')+(asio.viaWl?'':' • режим ScriptProcessor')+(ctx.state!=='running'?' • звук пойдёт после первого клика в окне':'')+asio.warn,'ok'); }
/* ---- v10: inputs of the audio interface -> mixer channels CH3 / CH4 ---- */
const asioInName=v=>{ if(!v)return '—'; const p=String(v).split(',').map(Number); return p.length<2||p[0]===p[1]?'IN '+(p[0]+1)+' (моно)':'IN '+(p[0]+1)+'/'+(p[1]+1); };
function asioInText(pre){ const on=asio.inOn||[]; if(!asio.running||!(on[0]||on[1]))return asio.running&&asio.inWarn?pre+asio.inWarn:'';
  return pre+[0,1].filter(k=>on[k]).map(k=>'CH'+(k+3)+' ← '+asioInName(on[k].join(','))).join(' • ')+(asio.inWarn?' • '+asio.inWarn:''); }
function asioInInfo(){ const el=$('mixInfo'); if(!el)return; const on=asio.inOn||[], live=asio.running&&(on[0]||on[1]);
  el.textContent='CH1 = Deck A • CH2 = Deck B • '+(live?[0,1].map(k=>'CH'+(k+3)+(on[k]?' ← '+asioInName(on[k].join(','))+' (вход аудиоинтерфейса)':' — выключен')).join(' • ')+' — поднимите фейдер канала'
    :'CH3 / CH4 — сквозные входы аудиоинтерфейса: вкладка Devices → «ВХОДЫ → CH3 / CH4» (режим ASIO) → Старт'); el.style.color=live?'#7dff9a':''; }
function asioFillIns(){ const d=asioDev(), n=d?(d.ins||0):0, names=(d&&d.inNames)||[];
  [3,4].forEach(c=>{ const s=$('asioIn'+c); if(!s)return; s.innerHTML=''; const add=(v,t)=>{ const o=document.createElement('option'); o.value=v; o.textContent=t; s.appendChild(o); };
    add('','— выключен —');
    for(let i=0;i+1<n;i+=2)add(i+','+(i+1),'IN '+(i+1)+'/'+(i+2)+' стерео'+(names[i]&&names[i+1]?' — '+names[i]+' / '+names[i+1]:''));
    for(let i=0;i<n;i++)add(i+','+i,'IN '+(i+1)+' моно'+(names[i]?' — '+names[i]:''));
    const want=AS['in'+c]||''; s.value=[...s.options].some(x=>x.value===want)?want:''; s.disabled=!n; });
  const nt=$('asioInNote'); if(nt)nt.textContent=!d?'Устройство не выбрано.':n?'Входы берутся с устройства стерео-выхода 1 («'+d.name+'», входов: '+n+'). Сигнал проходит через экранный канал: TRIM, EQ, COLOR, BEAT FX, фейдер, кроссфейдер, CUE. Не забудьте поднять фейдер CH3 / CH4. Щелчки и растущий счётчик «пропуски» в строке «входы» — увеличьте «Буфер входов» (ориентир — «джиттер доставки»).'
    :'У устройства «'+d.name+'» нет входов'+(asio.api==='ASIO'?' — нужен аудиоинтерфейс с линейными / phono входами.':'. Сквозные каналы работают в режиме ASIO (вход и выход — один драйвер).'); }
function asioBuildIn(){ const i=asio.info||{}, ins=i.ins||[]; asio.inOn=[null,null]; asio.inSt=null; asio.inWarn='';
  if(i.inError){ asio.inWarn='⚠ входы CH3 / CH4 не открылись: '+i.inError; log('Bridge: входы устройства не открылись — '+i.inError); return; }
  if(!ins.some(x=>x))return;
  if(!asio.modOk||!asio.node){ asio.inWarn='⚠ входы CH3 / CH4 недоступны: браузер без AudioWorklet'; return; }
  const rate=i.inRate||i.srOut||ctx.sampleRate;
  const n=new AudioWorkletNode(ctx,'asio-in',{numberOfInputs:0,numberOfOutputs:2,outputChannelCount:[2,2],processorOptions:{rate,reserve:Math.max(48,Math.round(rate*(Number(AS.inBuf)||20)/1000))}});
  const ch=new MessageChannel(); n.port.postMessage({port:ch.port1},[ch.port1]); asio.worker.postMessage({inPort:ch.port2},[ch.port2]);
  asio.inGap=0; n.port.onmessage=e=>{ asio.inSt=e.data; asio.inGap=Math.max(asio.inGap*0.995,e.data.gap||0); };
  n.connect(X3.line,0); n.connect(X4.line,1); asio.inNode=n; asio.inOn=[0,1].map(k=>ins[k]||null);
  log('Bridge: сквозные входы — '+[0,1].filter(k=>ins[k]).map(k=>'CH'+(k+3)+' ← '+asioInName(ins[k].join(','))).join(', ')+' ('+rate+' Гц)'); }
function asioDropIn(){ if(asio.inNode){ try{ asio.inNode.port.postMessage({stop:true}); asio.inNode.disconnect(); }catch(e){} asio.inNode=null; } asio.inOn=[null,null]; asio.inSt=null; }
function asioInStats(m,i,sk){ const pk=m.inPeaks||[0,0], on=asio.inOn||[]; [0,1].forEach(k=>{ const el=$('asioInPk'+(k+3)); if(!el)return; const db=on[k]&&pk[k]>0?20*Math.log10(pk[k]):-99; el.style.width=clamp((db+54)/54*100,0,100)+'%'; });
  if(!(on[0]||on[1]))return asio.inWarn?'\n'+asio.inWarn:''; const st=asio.inSt, s0=sk[0]||{}, f0=(i.sinks||[])[0]||{};
  if(!st)return '\nвходы CH3 / CH4: жду звук от драйвера…';
  const inMs=st.fill/st.rate*1000, half=(st.blk||0)/st.rate*500, total=(i.inLatencyMs||0)+Math.max(inMs-half,0)+128/ctx.sampleRate*1000+Math.max((s0.targetMs||s0.bufferMs||0)-half,0)+(f0.deviceLatencyMs||0)+Math.max(AS.o1.dly||0,0);
  return '\nвходы → '+[0,1].filter(k=>on[k]).map(k=>'CH'+(k+3)+' ← '+asioInName(on[k].join(','))).join(', ')+' • '+st.rate+' Гц • буфер входа '+inMs.toFixed(0)+' / '+(st.target/st.rate*1000).toFixed(0)+' мс • джиттер доставки '+(asio.inGap||0).toFixed(0)+' мс • пропуски: '+st.under+(st.over?' • сбросы: '+st.over:'')+(m.inDropped?' • потеряно bridge: '+m.inDropped:'')+' • сквозная задержка вход → выход 1 ≈ '+total.toFixed(0)+' мс (оценка)'; }
function asioMsg(m){
  if(m.type==='devices'){ asio.devices=m.devices||[]; asio.meta=m; asioFillDevices();
    if(!asio.autoDone){ asio.autoDone=true; const d=asioDev(); if(AS.auto&&d&&asioDevKey(d)===AS.dev){ log('Bridge: автозапуск вывода'); setTimeout(asioStart,200); } } }
  else if(m.type==='started'){ asio.info=m; asioOpenAudio(); }
  else if(m.type==='stopped'){ asioTeardown(); if(asio.restart){ asio.restart=false; asioStatus('Перезапуск вывода с новыми настройками…'); setTimeout(asioStart,150); }
    else if(m.reason!=='panel'){ asioStatus('Вывод через Bridge остановлен. Звук идёт через обычный выход браузера.','ok'); } log('ASIO stop'); }
  else if(m.type==='panel'){ asioStatus('Панель ASIO-драйвера: '+(m.result==='ok'?'открыта / закрыта':m.result)+'. Список устройств обновлён; если меняли буфер или частоту — нажмите «Старт».','ok'); log('ASIO control panel: '+m.result); }
  else if(m.type==='error'){ asio.restart=false; asioTeardown(); asioStatus('Ошибка: '+m.message,'err'); log('ASIO error: '+m.message); }
  else if(m.type==='stats'&&asio.running){ asio.last=m; const i=asio.info||{}, pk=m.peaks||[m.peak||0,0], sk=m.sinks||[], si=i.sinks||[];
    [0,1].forEach(k=>{ const db=pk[k]>0?20*Math.log10(pk[k]):-99; $('asioPk'+(k+1)).style.width=clamp((db+54)/54*100,0,100)+'%'; });
    let t=sk.map((s,n)=>{ const f=si[n]||{}; return (s.primed?'▶ ':'… буферизация ')+(sk.length>1?'[выход '+(f.outputs||[n+1]).join('+')+'] ':'')+s.device+' • '+f.srOut+' Гц'+(f.resampling?' (ресемплинг из '+i.srIn+')':'')+' • блок '+(f.blocksize||'драйвера')+' • буфер bridge '+s.bufferMs+' / '+s.targetMs+' мс • задержка драйвера '+(f.deviceLatencyMs||'?')+' мс • пропуски: '+s.underruns+(s.overflows?' • сбросы: '+s.overflows:'')+(s.deviceFlags?' • xrun драйвера: '+s.deviceFlags:'')+' • drift '+((s.ratio-1)*100).toFixed(3)+'%'+(s.error?' • ERR '+s.error:''); }).join('\n');
    t+=asioInStats(m,i,sk); t+='\nджиттер браузера '+m.jitterMs+' мс • CPU '+m.cpu+'%';
    let hint=''; if(performance.now()-asio.t0>2500){
      if(!m.rxFrames)hint='⚠ Браузер не передаёт звук в bridge (AudioContext: '+ctx.state+'). Кликните в окне приложения; если не помогло — снимите галочку «освободить звуковое устройство Windows» и нажмите Стоп → Старт.';
      else if(sk.some(s=>!s.callbacks))hint='⚠ Драйвер открыт, но не запрашивает звук: устройство занято другой программой или не запущено. Откройте панель драйвера или выберите режим DirectX / MME.';
      else if(i.hostapi==='ASIO'&&!asio.hintShown){ asio.hintShown=true; log('ASIO: если индикаторы выходов двигаются, а звука нет — откройте «Панель ASIO-драйвера»: нужное устройство должно быть включено и не помечено как недоступное (занято Windows). Либо выберите режим DirectX / MME.'); } }
    $('asioStats').textContent=(hint?hint+'\n':'')+t; }
}
function asioDevKey(d){ return d.name+'|'+d.hostapi; }
function asioDevBy(id){ const v=$(id).value; return v===''?null:asio.devices.find(x=>String(x.index)===v)||null; }
function asioDev(){ return asioDevBy('asioDevSel'); }
function asioDev2(){ return asioDevBy('asioDev2')||asioDev(); }
function asioFillDevices(){
  const m=asio.meta||{}, usable=asio.devices.filter(d=>d.outs>=2), have=[...new Set(usable.map(d=>d.hostapi))];
  const apis=ASIO_API_ORDER.slice(0,3).concat(ASIO_API_ORDER.slice(3).filter(a=>have.includes(a)),have.filter(a=>!ASIO_API_ORDER.includes(a))), as=$('asioApi');
  as.innerHTML=''; apis.forEach(a=>{ const o=document.createElement('option'), ok=have.includes(a); o.value=a; o.textContent=asioApiName(a)+(ok?'':' — нет устройств'); o.disabled=!ok; as.appendChild(o); });
  const api=have.includes(AS.api)?AS.api:(have.includes('ASIO')?'ASIO':(have[0]||'')); as.value=api; asio.api=api;
  const list=usable.filter(d=>d.hostapi===api), sel=$('asioDevSel'), txt=d=>d.name+' — '+d.outs+' out, '+d.sr+' Hz';
  sel.innerHTML=''; list.forEach(d=>{ const o=document.createElement('option'); o.value=d.index; o.textContent=txt(d); if(asioDevKey(d)===AS.dev)o.selected=true; sel.appendChild(o); });
  if(!list.length){ const o=document.createElement('option'); o.value=''; o.textContent='— устройств нет —'; sel.appendChild(o); }
  let note='';
  if(m.sdError)note='На стороне bridge не загрузился sounddevice: '+m.sdError+' → запустите Install.bat (или pip install sounddevice).';
  else if(AS.api&&AS.api!==api)note='Режим '+asioApiName(AS.api)+' сейчас недоступен (нет устройств) — выбран '+asioApiName(api)+'.';
  else if(!have.includes('ASIO'))note='ASIO-драйверы не найдены. Для режима ASIO установите драйвер аудиоинтерфейса (или ASIO4ALL / FlexASIO); режимы DirectX и MME работают без него.';
  else if(api==='ASIO')note='ASIO: одновременно работает один драйвер, поэтому оба стерео-выхода — это две пары каналов одного устройства. В режимах DirectX / MME выходы можно развести на два разных устройства. Настройки сохраняются автоматически.';
  else note=asioApiName(api)+': стерео-выходы 1 и 2 можно назначить на два разных устройства (у каждого свои часы — bridge синхронизирует их сам). Задержка больше, чем в ASIO. Настройки сохраняются автоматически.';
  $('asioNote').textContent=note; $('asioPanel').style.display=api==='ASIO'?'':'none'; asioFillDev2();
}
function asioFillDev2(){ const main=asioDev(), s2=$('asioDev2'), list=asio.api==='ASIO'?[]:asio.devices.filter(d=>d.outs>=2&&d.hostapi===asio.api&&(!main||d.index!==main.index));
  s2.innerHTML=''; const o0=document.createElement('option'); o0.value=''; o0.textContent='— то же устройство, что у выхода 1 —'; s2.appendChild(o0);
  list.forEach(d=>{ const o=document.createElement('option'); o.value=d.index; o.textContent=d.name+' — '+d.outs+' out'; if(asioDevKey(d)===AS.dev2)o.selected=true; s2.appendChild(o); });
  s2.disabled=!list.length; s2.title=asio.api==='ASIO'?'В режиме ASIO оба выхода — на одном устройстве (один драйвер одновременно)':'Устройство стерео-выхода 2'; asioFillCaps(); }
function asioFillCaps(){ const d=asioDev(), d2=asioDev2(), same=!d||!d2||d.index===d2.index, b=d&&d.buf;
  [1,2].forEach(k=>{ const s=$('asioCh'+k), o=AS['o'+k], dv=k===1?d:d2, n=dv?dv.outs:2, names=(dv&&dv.chNames)||[]; s.innerHTML='';
    for(let i=0;i+1<n;i+=2){ const op=document.createElement('option'); op.value=i+','+(i+1); op.textContent='OUT '+(i+1)+'/'+(i+2)+(names[i]&&names[i+1]?' — '+names[i]+' / '+names[i+1]:''); s.appendChild(op); }
    if(!s.options.length){ const op=document.createElement('option'); op.value='0,1'; op.textContent='OUT 1/2'; s.appendChild(op); }
    const has=v=>[...s.options].some(x=>x.value===v); s.value=has(o.ch)?o.ch:(k===2&&same&&has('2,3')?'2,3':'0,1'); });
  const bs=$('asioBuf'); let sizes=[64,128,256,512,1024,2048]; bs.innerHTML='';
  if(b&&b.min>0&&b.max>=b.min){ sizes=sizes.filter(x=>x>=b.min&&x<=b.max).concat([b.min,b.pref,b.max].filter(x=>x>0)); sizes=[...new Set(sizes)].sort((x,y)=>x-y); if(b.min===b.max)sizes=[]; }
  const o0=document.createElement('option'); o0.value='0'; o0.textContent='Как в драйвере'+(b&&b.pref>0?' ('+b.pref+')':''); bs.appendChild(o0);
  sizes.forEach(x=>{ const op=document.createElement('option'); op.value=String(x); op.textContent=x+(b&&x===b.pref?' ★':''); bs.appendChild(op); });
  bs.value=[...bs.options].some(x=>x.value===String(AS.buf))?String(AS.buf):'0';
  let info=''; if(d){ info='Выходов: '+d.outs+' • входов: '+(d.ins||0)+' • частота по умолчанию '+d.sr+' Гц • задержка ≈ '+d.lowLatMs+' мс';
    if(b&&b.pref>0)info+=' • буфер драйвера: '+(b.min===b.max?b.pref+' сэмплов (фиксированный — меняется в панели драйвера)':b.min+'…'+b.max+', предпочтительный '+b.pref);
    if(d.outs<4&&same)info+=' • одна стерео-пара: для второго стерео-выхода '+(asio.api==='ASIO'?'нужен интерфейс с 4+ выходами (или режим DirectX / MME с двумя устройствами)':'выберите в строке «СТЕРЕО-ВЫХОД 2» другое устройство'); }
  $('asioDrvInfo').textContent=info; asioFillIns();
}
const asioLvlDb=v=>(v-100)*0.4, asioLvlGain=v=>v<=0?0:Math.pow(10,asioLvlDb(v)/20);
function asioModeOf(){ for(const k in ASIO_MODES){ if(ASIO_MODES[k][0]===AS.o1.src&&ASIO_MODES[k][1]===AS.o2.src)return k; } return 'custom'; }
function asioSyncUi(){
  const setSel=(id,v,def)=>{ const s=$(id); s.value=String(v); if(s.value!==String(v))s.value=def; };
  setSel('asioRate',AS.rate,'0'); setSel('asioTarget',AS.target,'30'); setSel('asioEngRate',AS.engineRate,'0'); setSel('asioSrc1',AS.o1.src,'master'); setSel('asioSrc2',AS.o2.src,'');
  $('asioRate').options[0].textContent='Как у приложения ('+ctx.sampleRate+' Гц)'; $('asioEngNow').textContent='Приложение: сейчас '+ctx.sampleRate+' Гц';
  [1,2].forEach(k=>{ const o=AS['o'+k]; o.dly=clamp(Math.round(Number(o.dly)||0),0,1000); $('asioLvl'+k).value=o.lvl; $('asioLvlV'+k).textContent=o.lvl<=0?'−∞':(asioLvlDb(o.lvl)>-0.05?'0':asioLvlDb(o.lvl).toFixed(0))+' dB';
    $('asioDly'+k).value=o.dly; if(document.activeElement!==$('asioDlyN'+k))$('asioDlyN'+k).value=o.dly; });
  $('asioMute').checked=!!AS.mute; $('asioAuto').checked=!!AS.auto; if($('asioInBuf'))setSel('asioInBuf',AS.inBuf,'20');
  const md=asioModeOf(); $('asioMode').value=md; $('asioModeNote').textContent=ASIO_MODE_NOTE[md];
  $('asioEngApply').style.display=(+AS.engineRate||0)===asio.engApplied?'none':'';
}
function asioTapInit(){ if(asio.merge)return; asio.merge=ctx.createChannelMerger(4);
  for(let k=0;k<2;k++){ const g=gain(1); g.channelCount=2; g.channelCountMode='explicit'; g.channelInterpretation='speakers';
    const s=ctx.createChannelSplitter(2); s.connect(asio.merge,0,2*k); s.connect(asio.merge,1,2*k+1); asio.g.push(g); asio.spl.push(s); } }
function asioFreshDelays(){ // new delay lines on every start: an old one would replay up to 1 s of the previous session
  for(let k=0;k<2;k++){ const old=asio.dl[k]; if(old){ try{ asio.g[k].disconnect(old); old.disconnect(); }catch(e){} }
    const dl=ctx.createDelay(1.05); dl.delayTime.value=clamp((AS['o'+(k+1)].dly||0)/1000,0,1); asio.g[k].connect(dl); dl.connect(asio.spl[k]); asio.dl[k]=dl; } }
function asioRoute(){ if(!asio.merge)return;
  [AS.o1,AS.o2].forEach((o,k)=>{ const want=asio.tapOn&&o.src&&ASIO_SRC[o.src]?ASIO_SRC[o.src].node():null;
    if(asio.cur[k]!==want){ if(asio.cur[k]){ try{ asio.cur[k].disconnect(asio.g[k]); }catch(e){} } if(want)want.connect(asio.g[k]); asio.cur[k]=want; }
    smooth(asio.g[k].gain,asioLvlGain(o.lvl),0.02); if(asio.dl[k])asio.dl[k].delayTime.setTargetAtTime(clamp((o.dly||0)/1000,0,1),ctx.currentTime,0.03); }); }
/* The browser keeps the Windows playback device open all the time. Many ASIO drivers (ASIO4ALL, FlexASIO, some
   interface drivers) then get no access to it and stay silent - so while the bridge plays, the AudioContext is
   moved to a "no device" sink (Chrome/Edge 110+): the device is released and the audio clock keeps running. */
async function asioRestoreSink(tries){
  if(typeof ctx.setSinkId!=='function'){ asio.freed=false; return; }
  let err=''; for(const id of [...new Set([$('audioOutSelect').value||'',''])]){ try{ await ctx.setSinkId(id); asio.freed=false; return; }catch(e){ err=e.message; } }
  if(asio.running||asio.starting)return;                    // the bridge was started again meanwhile
  if(tries>1)setTimeout(()=>{ if(asio.freed&&!asio.running&&!asio.starting)asioRestoreSink(tries-1); },1000);   // the driver may need a moment to let the device go
  else log('Обычный выход браузера не восстановился ('+err+') — выберите его в «AUDIO OUTPUT — Master».');
}
async function asioBrowserOut(on){
  if(on){ smooth(G.out.gain,1,0.02);
    if(asio.freed)await asioRestoreSink(6);
    if(asio.hpPaused){ asio.hpPaused=false; if(hpAudio&&hpAudio.srcObject){ const p=hpAudio.play(); if(p&&p.catch)p.catch(()=>{}); } }
    return; }
  smooth(G.out.gain,0,0.02);
  if(hpAudio&&!hpAudio.paused){ hpAudio.pause(); asio.hpPaused=true; }
  if(typeof ctx.setSinkId==='function'&&!asio.freed){ try{ await ctx.setSinkId({type:'none'}); asio.freed=true; log('Звуковое устройство Windows освобождено браузером (на время работы Bridge)'); }catch(e){ log('Не удалось освободить звуковое устройство браузера: '+e.message); } }
}
async function asioBuildTap(){
  asioTapInit(); asioFreshDelays(); asio.tapOn=true; asioRoute();
  asio.worker=new Worker(URL.createObjectURL(new Blob([ASIO_WORKER],{type:'application/javascript'})));
  let viaWorklet=false;
  if(ctx.audioWorklet&&window.AudioWorkletNode){ try{
      if(!asio.modOk){ await ctx.audioWorklet.addModule(URL.createObjectURL(new Blob([ASIO_WORKLET+'\n'+ASIO_IN_WORKLET],{type:'application/javascript'}))); asio.modOk=true; }
      asio.node=new AudioWorkletNode(ctx,'asio-tap',{numberOfInputs:1,numberOfOutputs:1,outputChannelCount:[1],channelCount:4,channelCountMode:'explicit',channelInterpretation:'discrete'});
      const ch=new MessageChannel(); asio.node.port.postMessage({port:ch.port1},[ch.port1]); asio.worker.postMessage({port:ch.port2},[ch.port2]);
      asio.merge.connect(asio.node); asio.node.connect(G.nul); viaWorklet=true;
    }catch(e){ log('AudioWorklet недоступен ('+e.message+') — использую ScriptProcessor'); asio.node=null; } }
  if(!viaWorklet){ const sp=ctx.createScriptProcessor(512,4,1); sp.channelCountMode='explicit'; sp.channelInterpretation='discrete';
    sp.onaudioprocess=ev=>{ const ib=ev.inputBuffer, n=ib.length, a=new Float32Array(n*4); for(let c=0;c<4;c++){ const d=ib.getChannelData(c); for(let i=0;i<n;i++)a[i*4+c]=d[i]; } if(asio.worker)asio.worker.postMessage({pcm:a.buffer},[a.buffer]); };
    asio.merge.connect(sp); sp.connect(G.nul); asio.sp=sp; }
  safe(asioBuildIn,'asio-in');
  return viaWorklet;
}
async function asioStart(){
  ac(); if(!asio.ok){ asio.wantStart=true; asioConnect(); return; }
  if(asio.running||asio.starting)return;
  const d=asioDev(); if(!d){ asioStatus('Нет устройства — нажмите «↻ Устройства».','err'); return; }
  const d2=asioDev2(), same=!d2||d2.index===d.index, p1=$('asioCh1').value.split(',').map(Number); let o2=null; asio.warn='';
  if(AS.o2.src){ const p2=$('asioCh2').value.split(',').map(Number);
    if(same&&d.outs<4)asio.warn=' • ВЫХОД 2 не используется: у устройства только '+d.outs+' канала'+(asio.api==='ASIO'?'':' — выберите для него другое устройство');
    else if(same&&p2[0]===p1[0]){ asioStatus('Стерео-выходы 1 и 2 назначены на одну и ту же пару каналов — выберите разные.','err'); return; }
    else o2={device:(same?d:d2).index,ch:p2}; }
  const ins=[3,4].map(c=>{ const v=(d.ins||0)>0?$('asioIn'+c).value:''; return v?{ch:v.split(',').map(Number)}:null; });
  AS.dev=asioDevKey(d); AS.api=asio.api; asioSave();
  asio.starting=true; asio.hintShown=false; asioStatus('Открываю устройство ('+asioApiName(asio.api)+')…');
  if(AS.mute)await asioBrowserOut(false);
  asioSend({type:'start',device:d.index,sampleRate:ctx.sampleRate,deviceRate:Number($('asioRate').value)||0,blocksize:Number($('asioBuf').value)||0,outs:[{device:d.index,ch:p1},o2],ins:ins,targetMs:Number($('asioTarget').value)||30});
}
async function asioOpenAudio(){
  try{ asio.viaWl=await asioBuildTap();
    asio.worker.onmessage=e=>{ if(e.data.open){ asio.running=true; asio.starting=false; asio.t0=performance.now();
        const i=asio.info; $('audioOutLabel').textContent=asioApiName(i.hostapi)+': '+i.device; asioRunStatus(); asioInInfo();
        log('Bridge start ['+asioApiName(i.hostapi)+']: '+(i.sinks||[]).map(s=>s.device+' '+s.srOut+' Hz, блок '+(s.blocksize||'driver')+', драйвер '+s.deviceLatencyMs+' мс').join(' + ')+', выходы '+JSON.stringify(i.outs)+(i.resampling?' — частота устройства отличается от частоты приложения ('+i.srIn+'), включён ресемплинг':'')); }
      if(e.data.closed&&asio.running){ log('Bridge: аудио-соединение закрыто'); asioStop(); } };
    asio.worker.postMessage({url:asioBase()+'/audio'});
  }catch(e){ asio.starting=false; asioSend({type:'stop'}); asioStatus('Не удалось запустить передачу звука: '+e.message,'err'); log('ASIO tap error: '+e.message); }
}
function asioTeardown(){
  asio.running=false; asio.starting=false; asio.tapOn=false; asioRoute(); if(!asio.restart)asioBrowserOut(true);
  asioDropIn(); asio.inWarn=''; asioInInfo(); [3,4].forEach(c=>{ const el=$('asioInPk'+c); if(el)el.style.width='0'; });
  if(asio.node){ try{ asio.node.port.postMessage({stop:true}); asio.merge.disconnect(asio.node); asio.node.disconnect(); }catch(e){} asio.node=null; }
  if(asio.sp){ try{ asio.sp.onaudioprocess=null; asio.merge.disconnect(asio.sp); asio.sp.disconnect(); }catch(e){} asio.sp=null; }
  if(asio.worker){ try{ asio.worker.postMessage({close:true}); }catch(e){} const w=asio.worker; asio.worker=null; setTimeout(()=>{ try{ w.terminate(); }catch(e){} },300); }
  const os=$('audioOutSelect'); $('audioOutLabel').textContent=os.options[os.selectedIndex]?os.options[os.selectedIndex].textContent:'Default'; $('asioStats').textContent='—'; $('asioPk1').style.width='0'; $('asioPk2').style.width='0';
}
function asioStop(){ if(asio.ok)asioSend({type:'stop'}); else asioTeardown(); }
function asioRestart(){ if(!(asio.running||asio.starting)||!asio.ok)return; asio.restart=true; asioSend({type:'stop'}); }
function asioTest(k){
  if(!asio.running){ asioStatus('Тест выхода: сначала нажмите «▶ Старт».','err'); return; }
  if(k===1&&!((asio.info.outs||[])[1])){ asioStatus('Стерео-выход 2 сейчас выключен — выберите для него источник'+(asio.warn?' и устройство':'')+'.','err'); return; }
  ac(); const o=ctx.createOscillator(), g=gain(0), t=ctx.currentTime; o.frequency.value=k?660:880;
  g.gain.setValueAtTime(0,t); g.gain.linearRampToValueAtTime(0.3,t+0.02); g.gain.setValueAtTime(0.3,t+0.6); g.gain.linearRampToValueAtTime(0,t+0.7);
  o.connect(g); g.connect(asio.g[k]); o.start(t); o.stop(t+0.75); o.onended=()=>{ try{ g.disconnect(); }catch(e){} }; log('Тест: стерео-выход '+(k+1)+' ('+(k?660:880)+' Гц)');
}
function asioPanel(){
  if(!asio.ok){ asioStatus('Bridge не подключён — запустите Start.bat и нажмите «Подключить».','err'); return; }
  const d=asioDev(); if(!d)return;
  if(!d.asio||!(asio.meta&&asio.meta.panel)){ asioStatus('Собственная панель настроек есть только у ASIO-драйверов (Windows).','err'); return; }
  asioStatus('Открываю панель ASIO-драйвера… Вывод на это время остановлен; окно панели может оказаться под окном приложения.');
  asioSend({type:'panel',device:d.index});
}
function asioDiag(){
  const m=asio.meta||{}, sink=ctx.sinkId&&typeof ctx.sinkId==='object'?ctx.sinkId.type:ctx.sinkId;
  const rep={app:document.title,browser:navigator.userAgent,audioContext:{state:ctx.state,sampleRate:ctx.sampleRate,baseLatency:ctx.baseLatency,outputLatency:ctx.outputLatency,sinkId:sink,setSinkId:typeof ctx.setSinkId==='function'},
    bridge:{connected:asio.ok,running:asio.running,starting:asio.starting,worklet:!!asio.node,mode:asio.api,hostapis:m.hostapis,platform:m.platform,sounddevice:m.sdVersion,sdError:m.sdError,panel:m.panel,browserDeviceReleased:asio.freed},
    settings:AS,started:asio.info,stats:asio.last,inputs:{node:!!asio.inNode,on:asio.inOn,warn:asio.inWarn,state:asio.inSt},status:$('asioStatus').textContent,
    devices:asio.devices.map(d=>'['+d.index+'] '+d.hostapi+' | '+d.name+' | out '+d.outs+' | in '+(d.ins||0)+' | '+d.sr+' Hz'+(d.buf?' | buf '+d.buf.min+'/'+d.buf.pref+'/'+d.buf.max:'')),
    log:[...$('logBox').childNodes].slice(-40).map(n=>n.textContent)};
  const ta=$('asioDiag'); ta.style.display=''; ta.value=JSON.stringify(rep,null,1); ta.focus(); ta.select();
  const b=$('asioDiagBtn'), done=t=>{ b.textContent=t; setTimeout(()=>{ b.textContent='📋 Диагностика'; },2500); };
  try{ navigator.clipboard.writeText(ta.value).then(()=>done('✓ Скопировано'),()=>done('Выделено — Ctrl+C')); }catch(e){ done('Выделено — Ctrl+C'); }
}
function asioInitUi(){
  asioSyncUi();
  $('asioConnect').onclick=asioConnect; $('asioRefresh').onclick=()=>{ if(asio.ok)asioSend({type:'list'}); else asioConnect(); };
  $('asioStart').onclick=asioStart; $('asioStop').onclick=()=>{ asio.restart=false; asioStop(); }; $('asioPanel').onclick=asioPanel; $('asioDiagBtn').onclick=asioDiag;
  $('asioApi').onchange=e=>{ AS.api=e.target.value; asioSave(); asioFillDevices(); const d=asioDev(); if(d){ AS.dev=asioDevKey(d); asioSave(); } asioRestart(); };
  $('asioDevSel').onchange=()=>{ const d=asioDev(); if(d){ AS.dev=asioDevKey(d); asioSave(); } asioFillDev2(); asioRestart(); };
  $('asioDev2').onchange=()=>{ const d=asioDevBy('asioDev2'); AS.dev2=d?asioDevKey(d):''; asioSave(); asioFillCaps(); asioRestart(); };
  $('asioAuto').onchange=e=>{ AS.auto=e.target.checked; const d=asioDev(); if(d)AS.dev=asioDevKey(d); asioSave(); };
  $('asioMute').onchange=e=>{ AS.mute=e.target.checked; asioSave(); if(asio.running)asioBrowserOut(!AS.mute); };
  $('asioRate').onchange=e=>{ AS.rate=Number(e.target.value)||0; asioSave(); asioRestart(); };
  $('asioBuf').onchange=e=>{ AS.buf=Number(e.target.value)||0; asioSave(); asioRestart(); };
  $('asioTarget').onchange=e=>{ AS.target=Number(e.target.value)||30; asioSave(); asioRestart(); };
  [3,4].forEach(c=>{ $('asioIn'+c).onchange=e=>{ AS['in'+c]=e.target.value; asioSave(); asioRestart(); }; });
  $('asioInBuf').onchange=e=>{ AS.inBuf=Number(e.target.value)||20; asioSave(); if(asio.inNode){ const r=(asio.info&&asio.info.inRate)||ctx.sampleRate; asio.inNode.port.postMessage({reserve:Math.max(48,Math.round(r*AS.inBuf/1000))}); } };
  asioInInfo();
  $('asioEngRate').onchange=e=>{ AS.engineRate=Number(e.target.value)||0; asioSave(); asioSyncUi(); };
  $('asioEngApply').onclick=()=>{ if(confirm('Перезапустить приложение? Загруженные треки нужно будет загрузить заново.'))location.reload(); };
  $('asioMode').onchange=e=>{ const m=ASIO_MODES[e.target.value]; if(m){ AS.o1.src=m[0]; AS.o2.src=m[1]; asioSave(); } asioSyncUi(); asioSrcChanged(); };
  [1,2].forEach(k=>{ const o=AS['o'+k], dly=v=>{ o.dly=clamp(Math.round(Number(v)||0),0,1000); asioSave(); asioSyncUi(); asioRoute(); asioRunStatus(); };
    $('asioSrc'+k).onchange=e=>{ o.src=e.target.value; asioSave(); asioSyncUi(); asioSrcChanged(); };
    $('asioCh'+k).onchange=e=>{ o.ch=e.target.value; asioSave(); asioRestart(); };
    $('asioLvl'+k).oninput=e=>{ o.lvl=Number(e.target.value); asioSave(); asioSyncUi(); asioRoute(); };
    $('asioDly'+k).oninput=e=>dly(e.target.value); $('asioDlyN'+k).oninput=e=>dly(e.target.value); $('asioDlyN'+k).onchange=e=>{ e.target.value=o.dly; };
    $('asioTest'+k).onclick=()=>asioTest(k-1); });
  $('asioReset').onclick=()=>{ const d=ASIO_DEF(); Object.keys(d).forEach(k=>{ if(k==='o1'||k==='o2')Object.assign(AS[k],d[k]); else AS[k]=d[k]; }); asioSave(); asioSyncUi(); asioFillDevices(); asioRoute(); asioRestart(); log('Bridge: настройки сброшены'); };
  if(WANT_RATE&&ctx.sampleRate!==WANT_RATE)log('Частота приложения '+WANT_RATE+' Гц не принята браузером — работаем на '+ctx.sampleRate+' Гц');
}
function asioSrcChanged(){ asioRoute(); if(asio.running){ const need2=!!AS.o2.src&&!((asio.info.outs||[])[1])&&!asio.warn; if(need2)asioRestart(); else asioRunStatus(); } }

/* ================= MIDI ================= */
/* v8: every control of the rig is a MIDI target (registry MT, filled by the UI builders).
   A mapping = {key, t:'cc'|'note'|'pb', ch:-1(any)|0..15, n, mode (cc only), inv, arg}.
   v9: the same targets take computer-keyboard keys: {key, t:'key', code (KeyboardEvent.code = physical key,
   independent of the RU/EN layout), mods ('C','A','S' = Ctrl, Alt, Shift), arg, step}. */
let midiAccess=null, midiInputs={}, midiOutputs={}, midiRun=false, lastMidiLog=0;
const MIDI_KEY='djm800-midi-v8';
const CC_DEF={16:'hi1',17:'mid1',18:'low1',19:'trim1',20:'fader1',22:'color1',24:'hi2',25:'mid2',26:'low2',27:'trim2',28:'fader2',30:'color2',31:'xf',32:'master',33:'booth',34:'hpLevel',40:'fxDepth',41:'fxTime',50:'mic1',51:'micHi',52:'micLow',56:'hi3',57:'mid3',58:'low3',60:'hi4',61:'mid4',62:'low4'};
const NOTE_DEF={21:'cue1',29:'cue2',42:'fxOn',54:'playA',55:'playB'};
const KEY_DEF=[{key:'playA',code:'Space'},{key:'playB',code:'Enter'},{key:'xf',code:'ArrowLeft',arg:'dec',step:5},{key:'xf',code:'ArrowRight',arg:'inc',step:5},{key:'rec',code:'KeyR'}];   // the shortcuts that were fixed before v9
const STEPS=[1,2,5,10,25], JOG_SP=[15,30,60,100], MOD_CODES=['ShiftLeft','ShiftRight','ControlLeft','ControlRight','AltLeft','AltRight','MetaLeft','MetaRight','OSLeft','OSRight'];
const KEY_NAMES={Space:'Пробел',Enter:'Enter',NumpadEnter:'Num Enter',ArrowLeft:'←',ArrowRight:'→',ArrowUp:'↑',ArrowDown:'↓',Backspace:'Backspace',Tab:'Tab',Delete:'Del',Insert:'Ins',Home:'Home',End:'End',PageUp:'PgUp',PageDown:'PgDn',CapsLock:'CapsLock',
  Minus:'-',Equal:'=',BracketLeft:'[',BracketRight:']',Backslash:'\\',Semicolon:';',Quote:"'",Comma:',',Period:'.',Slash:'/',Backquote:'`',IntlBackslash:'\\ (доп.)',NumpadAdd:'Num +',NumpadSubtract:'Num -',NumpadMultiply:'Num *',NumpadDivide:'Num /',NumpadDecimal:'Num .'};
let keyIdx={}, learnArg=null, keyEat='';
let maps=[], midiIdx={}, learnAdd=false, learnProbe=null, midiRows={}, clearArm=0;
const mopt={pickup:false,jogTicks:256,keys:true};
const MODES={abs:'0–127 · ручка / фейдер',rel2:'энкодер · 1 / 127',rel64:'энкодер · 65 / 63',relsm:'энкодер · 1 / 65',btn:'кнопка · 127 / 0'};
const TYPE_RU={abs:'ручка / фейдер',btn:'кнопка',hold:'кнопка с удержанием',sel:'переключатель',jog:'джог'};
const DECK_L={play:'PLAY / PAUSE',cue:'CUE',recMode:'HOT CUE REC MODE',timeMode:'TIME MODE',textMode:'TEXT MODE',memory:'MEMORY',delete:'DELETE',loopIn:'LOOP IN / REALTIME CUE',loopOut:'LOOP OUT',reloop:'RELOOP / EXIT',autoLoop:'AUTO LOOP 4 (кнопка LOOP 4)',folderPrev:'FOLDER ◄ (первый трек)',folderNext:'FOLDER ► (последний трек)',callPrev:'CALL ◄',callNext:'CALL ►',jogAdj:'JOG SENS (чувствительность джога)',jogAcc:'JOG ACCEL (ускорение джога)',brake:'TOUCH / BRAKE',start:'RELEASE / START',reverse:'DIRECTION FWD / REV',trackPrev:'TRACK SEARCH ⏮',trackNext:'TRACK SEARCH ⏭',searchRw:'SEARCH ◀◀',searchFf:'SEARCH ▶▶',jog:'JOG — вращение',jogTouch:'JOG — касание пластины',jogMode:'JOG MODE VINYL / CDJ',tempoRange:'TEMPO ±6 / ±10 / ±16 / WIDE',masterTempo:'MASTER TEMPO',tempo:'TEMPO (фейдер)',tempoReset:'TEMPO RESET',eject:'EJECT',lock:'UNLOCK / LOCK',needle:'Позиция в треке (полоса волны)',sync:'SYNC'};
const CH_L={in:'Вход (переключатель)',trim:'TRIM',hi:'HI',mid:'MID',low:'LOW',color:'COLOR',cue:'CUE',fader:'Фейдер канала',assign:'CROSS FADER ASSIGN A / THRU / B',fs:'FADER START'};
const G_MST='DJM-800 • Crossfader / Master', G_MIC='DJM-800 • Mic / Phones', G_COL='DJM-800 • Sound Color FX', G_FX='DJM-800 • Beat FX', G_LIB='Библиотека и запись';
const OTHER_L={xf:[G_MST,'CROSSFADER'],master:[G_MST,'MASTER LEVEL'],balance:[G_MST,'BALANCE'],cueMaster:[G_MST,'MASTER CUE'],mono:[G_MST,'MONO / STEREO'],booth:[G_MST,'BOOTH MONITOR'],chCurve:[G_MST,'CH FADER — кривая'],xfCurve:[G_MST,'CROSS FADER — кривая'],
  mic1:[G_MIC,'MIC 1 LEVEL'],mic2:[G_MIC,'MIC 2 LEVEL'],micHi:[G_MIC,'MIC EQ HI'],micLow:[G_MIC,'MIC EQ LOW'],micSw:[G_MIC,'MIC OFF / ON / TALK OVER'],hpMode:[G_MIC,'PHONES MONO SPLIT / STEREO'],hpMix:[G_MIC,'PHONES MIXING'],hpLevel:[G_MIC,'PHONES LEVEL'],
  color_harmonic:[G_COL,'HARMONIC'],color_sweep:[G_COL,'SWEEP'],color_crush:[G_COL,'CRUSH'],color_filter:[G_COL,'FILTER'],
  fxSel:[G_FX,'EFFECT SELECT'],fxChSel:[G_FX,'CH. SELECT'],fxBeatDn:[G_FX,'BEAT ◄'],fxBeatUp:[G_FX,'BEAT ►'],fxAuto:[G_FX,'AUTO / TAP'],fxTap:[G_FX,'TAP'],fxCue:[G_FX,'FX CUE'],fxTime:[G_FX,'TIME'],fxDepth:[G_FX,'LEVEL / DEPTH'],fxOn:[G_FX,'ON / OFF'],midiStart:[G_FX,'MIDI START / STOP'],
  rec:[G_LIB,'● REC — запись'],libBrowse:[G_LIB,'Курсор списка треков (энкодер / ручка)'],libUp:[G_LIB,'Курсор ▲'],libDown:[G_LIB,'Курсор ▼'],loadA:[G_LIB,'Загрузить выбранный трек → Deck A'],loadB:[G_LIB,'Загрузить выбранный трек → Deck B']};
const G_ORDER=['CDJ-1000MK3 • Deck A','CDJ-1000MK3 • Deck B','DJM-800 • CH1','DJM-800 • CH2','DJM-800 • CH3','DJM-800 • CH4',G_MST,G_MIC,G_COL,G_FX,G_LIB,'Прочее'];
function tInfo(key){ let m;
  if((m=/^hot([AB])([ABC])$/.exec(key)))return {g:'CDJ-1000MK3 • Deck '+m[1],l:'HOT CUE '+m[2]};
  if((m=/^([a-zA-Z]+?)([AB])$/.exec(key))&&DECK_L[m[1]])return {g:'CDJ-1000MK3 • Deck '+m[2],l:DECK_L[m[1]]};
  if((m=/^([a-z]+)([1-4])$/.exec(key))&&CH_L[m[1]])return {g:'DJM-800 • CH'+m[2],l:CH_L[m[1]]};
  if(OTHER_L[key])return {g:OTHER_L[key][0],l:OTHER_L[key][1]};
  return {g:'Прочее',l:key}; }
const selN=T=>typeof T.n==='function'?T.n():T.n;
const isKey=m=>m.t==='key';
const isBtnSrc=m=>m.t==='note'||m.t==='key'||(m.t==='cc'&&m.mode==='btn');
function keyName(code){ let m; if(KEY_NAMES[code])return KEY_NAMES[code]; if((m=/^Key([A-Z])$/.exec(code)))return m[1]; if((m=/^Digit(\d)$/.exec(code)))return m[1]; if((m=/^Numpad(\d)$/.exec(code)))return 'Num '+m[1]; return code; }
function keyTxt(m){ const md=m.mods||''; return '⌨ '+(md.includes('C')?'Ctrl + ':'')+(md.includes('A')?'Alt + ':'')+(md.includes('S')?'Shift + ':'')+keyName(m.code); }
function srcTxt(m){ return isKey(m)?keyTxt(m):midiTxt(m); }
function evMods(e){ return (e.ctrlKey?'C':'')+(e.altKey?'A':'')+(e.shiftKey?'S':''); }
function sameSrc(a,b){ if(a.t!==b.t)return false; if(a.t==='key')return a.code===b.code&&(a.mods||'')===(b.mods||''); return a.n===b.n&&(a.ch<0||b.ch<0||a.ch===b.ch); }
/* what a press does when the action is not chosen: a key steps a knob up and nudges the jog forward, a MIDI button resets a knob */
function defArg(T,m){ return T.type==='abs'?(isKey(m)?'inc':'def'):T.type==='sel'?'next':T.type==='jog'?'fwd':''; }
function okArg(a){ return typeof a==='string'&&a.length<12; }
function midiTxt(m){ return (m.t==='cc'?'CC '+m.n:m.t==='note'?'Note '+m.n:'Pitch Bend')+' · '+(m.ch<0?'любой канал':'ch '+(m.ch+1)); }
function defMode(T,raw){ return T.type==='btn'||T.type==='hold'?'btn':T.type==='jog'?(raw>=58&&raw<=70?'rel64':'rel2'):'abs'; }
function validMap(o){ if(!o||typeof o!=='object')return null; const T=MT[o.key]; if(!T)return null; const t=o.t;
  if(t==='key'){ if(typeof o.code!=='string'||!/^[A-Za-z0-9]{1,24}$/.test(o.code)||MOD_CODES.includes(o.code)||o.code==='Escape')return null;
    const md=typeof o.mods==='string'?o.mods:'', k={key:o.key,t,code:o.code,mods:(md.includes('C')?'C':'')+(md.includes('A')?'A':'')+(md.includes('S')?'S':'')};
    if(okArg(o.arg))k.arg=o.arg; const st=Math.round(+o.step); if(st>=1&&st<=100)k.step=st; return k; }
  if(t!=='cc'&&t!=='note'&&t!=='pb')return null;
  const n=t==='pb'?0:Math.round(+o.n); if(!(n>=0&&n<=127))return null; let ch=Math.round(+o.ch); if(!(ch>=0&&ch<=15))ch=-1;
  const m={key:o.key,t,ch,n}; if(t==='cc')m.mode=MODES[o.mode]?o.mode:defMode(T,0); if(o.inv)m.inv=true; if(okArg(o.arg))m.arg=o.arg; const st=Math.round(+o.step); if(st>=1&&st<=100)m.step=st; return m; }
function cleanMap(m){ const o=isKey(m)?{key:m.key,t:m.t,code:m.code}:{key:m.key,t:m.t,ch:m.ch,n:m.n}; if(isKey(m)&&m.mods)o.mods=m.mods; if(m.t==='cc')o.mode=m.mode; if(m.inv)o.inv=true; if(m.arg)o.arg=m.arg; if(m.step)o.step=m.step; return o; }
function midiReindex(){ midiIdx={}; keyIdx={}; maps.forEach(m=>{ if(isKey(m)){ (keyIdx[m.code]||(keyIdx[m.code]=[])).push(m); return; } const k=m.t+m.n; (midiIdx[k]||(midiIdx[k]=[])).push(m); }); }
function midiSave(){ store.set(MIDI_KEY,JSON.stringify({v:9,maps:maps.map(cleanMap),opt:mopt})); midiReindex(); }
/* add a mapping. Normal learn: the control gets exactly this message and the message is taken away from other controls.
   add=true («＋»): keeps the other mappings of the control and allows one message to drive several controls. */
function midiPut(m,add){ const moved=[];
  maps=maps.filter(x=>{ const same=sameSrc(x,m); let keep=true;
    if(x.key===m.key)keep=(add||x.t==='key'!==(m.t==='key'))&&!same;               // a new key does not take away the MIDI mapping of the control, and the other way round
    else if(same&&!add){ if(!moved.includes(x.key))moved.push(x.key); keep=false; }
    if(!keep)mapStop(x); return keep; });
  maps.push(m); return moved; }
function keyPresetMaps(){ return KEY_DEF.map(o=>validMap(Object.assign({t:'key'},o))).filter(Boolean); }
/* adds the standard keys; a key that is already in use stays as the user set it */
function keyPresetAdd(){ let n=0; keyPresetMaps().forEach(m=>{ if(maps.some(x=>sameSrc(x,m)))return; maps.push(m); n++; }); return n; }
function presetMaps(){ const out=[]; Object.keys(CC_DEF).forEach(n=>{ const m=validMap({key:CC_DEF[n],t:'cc',ch:-1,n:+n}); if(m)out.push(m); }); Object.keys(NOTE_DEF).forEach(n=>{ const m=validMap({key:NOTE_DEF[n],t:'note',ch:-1,n:+n}); if(m)out.push(m); }); return out; }
function midiSetOpt(o){ if(!o)return; mopt.pickup=!!o.pickup; const j=Math.round(+o.jogTicks); if(j>=16&&j<=8192)mopt.jogTicks=j; if(typeof o.keys==='boolean')mopt.keys=o.keys; }
function midiLoad(){ let d=null; try{ d=JSON.parse(store.get(MIDI_KEY)||'null'); }catch(e){ d=null; }
  if(d&&Array.isArray(d.maps)){ maps=d.maps.map(validMap).filter(Boolean); midiSetOpt(d.opt); if(!(d.v>=9))keyPresetAdd(); }       // settings saved by v8 had no keys: add the standard ones
  else { maps=presetMaps().concat(keyPresetMaps()); let old={}; try{ old=JSON.parse(store.get('djm800-midi-v4')||'{}')||{}; }catch(e){ old={}; }      // mappings learned in v4…v7
    Object.keys(old).forEach(k=>{ const o=old[k]||{}, m=validMap({key:k,t:o.t===0xB0?'cc':'note',ch:-1,n:o.n}); if(m)midiPut(m,false); }); }
  midiReindex(); }
function midiExportObj(){ return {app:'DJM800-DJ-App',version:9,opt:{pickup:mopt.pickup,jogTicks:mopt.jogTicks,keys:mopt.keys},maps:maps.map(cleanMap)}; }
function midiImport(text){ let d; try{ d=JSON.parse(text); }catch(e){ log('MIDI import: файл не является JSON'); return -1; }
  let list=null;
  if(d&&Array.isArray(d.maps))list=d.maps;
  else if(d&&d.learned&&typeof d.learned==='object')list=Object.keys(d.learned).map(k=>({key:k,t:d.learned[k].t===0xB0?'cc':'note',ch:-1,n:d.learned[k].n}));   // export of v4…v7
  if(!list){ log('MIDI import: в файле нет привязок'); return -1; }
  const good=list.map(validMap).filter(Boolean); mapStopAll(); maps=[]; good.forEach(m=>midiPut(m,true)); if(d.opt)midiSetOpt(d.opt); midiSave(); midiOptUi(); renderMidiTable();
  log('Import: загружено привязок '+maps.length+' (клавиатура: '+maps.filter(isKey).length+')'+(list.length-good.length?' (пропущено '+(list.length-good.length)+' — неизвестный контрол или формат)':'')); return maps.length; }

/* ---- learn ---- */
function midiLearnStart(key,add){ if(!MT[key])return; if(learnTarget===key&&learnAdd===!!add&&!learnArg){ midiLearnCancel(); return; }
  if(learnEl)learnEl.classList.remove('learn'); learnTarget=key; learnAdd=!!add; learnArg=null; learnEl=MT[key].el||null; if(learnEl)learnEl.classList.add('learn');
  const i=tInfo(key); log('MIDI Learn: «'+i.l+'» ('+i.g+') — теперь подвигайте или нажмите контрол на MIDI-контроллере либо нажмите клавишу на клавиатуре'+(midiAccess?'':' • для контроллера включите MIDI: кнопка Enable Web MIDI')); renderMidiTable(); }
function midiLearnCancel(){ if(learnEl)learnEl.classList.remove('learn'); const had=!!learnTarget; learnTarget=null; learnEl=null; learnAdd=false; learnArg=null; if(had)renderMidiTable(); }
learnHook=key=>{ learnAdd=false; learnArg=null; const i=tInfo(key); log('Learn: выбран «'+i.l+'» ('+i.g+') — теперь подвигайте или нажмите контрол на MIDI-контроллере либо нажмите клавишу на клавиатуре'); renderMidiTable(); };
function midiLearned(msg){ const key=learnTarget, T=MT[key], m={key,t:msg.t,ch:msg.ch,n:msg.n}; if(msg.t==='cc')m.mode=defMode(T,msg.raw);
  const moved=midiPut(m,learnAdd||!!learnArg); midiSave();
  if(msg.t==='cc'){ learnProbe={m,ch:msg.ch,vals:[msg.raw],rep:false,until:performance.now()+650}; setTimeout(()=>{ if(learnProbe&&learnProbe.m===m)probeEnd(); },700); }
  const i=tInfo(key); log('★ MIDI: «'+i.l+'» ← '+midiTxt(m)+(moved.length?' (снято с: '+moved.map(k=>tInfo(k).l).join(', ')+')':''));
  if(learnEl)learnEl.classList.remove('learn'); learnTarget=null; learnEl=null; learnAdd=false; learnArg=null; renderMidiTable(); }
/* a key pressed while a control waits for learn. One key cannot move a knob both ways, so a knob, a fader, the jog and
   a selector with more than 2 positions ask for a second key (the opposite direction) right away; Esc skips it. */
const ARG_BACK={inc:'dec',next:'prev',fwd:'back'}, ARG_RU={inc:'больше ▲',dec:'меньше ▼',next:'следующее положение',prev:'предыдущее положение',fwd:'вперёд',back:'назад'};
function keyLearned(code,mods){ const key=learnTarget, T=MT[key], m={key,t:'key',code,mods}, arg=learnArg||defArg(T,m); if(arg)m.arg=arg;
  if(arg==='inc'||arg==='dec')m.step=5; else if(arg==='fwd'||arg==='back')m.step=30;
  const moved=midiPut(m,learnAdd||!!learnArg); midiSave(); const i=tInfo(key);
  log('★ Клавиша: «'+i.l+'» ← '+keyTxt(m)+(ARG_RU[arg]?' ('+ARG_RU[arg]+')':'')+(moved.length?' (снято с: '+moved.map(k=>tInfo(k).l).join(', ')+')':''));
  midiMon(keyTxt(m)+'  → назначено');
  const back=!learnArg&&ARG_BACK[arg], two=back&&(T.type!=='sel'||typeof T.n==='function'||T.n>2)&&!maps.some(x=>x.key===key&&isKey(x)&&(x.arg||defArg(T,x))===back);
  if(two){ learnArg=back; log('Клавиша: теперь нажмите клавишу для обратного направления — «'+ARG_RU[back]+'» (Esc — пропустить)'); renderMidiTable(); return; }
  if(learnEl)learnEl.classList.remove('learn'); learnTarget=null; learnEl=null; learnAdd=false; learnArg=null; renderMidiTable(); }
/* the messages that follow a learned CC within 0.65 s tell what kind of control it is:
   an encoder repeats the same value (65 65 65 / 1 1 1), a button sends only 127 and 0, a knob or fader sends changing values */
function probeEnd(){ const p=learnProbe; learnProbe=null; if(!p||!maps.includes(p.m))return; const m=p.m, T=MT[m.key], v=p.vals, was=m.mode;
  const lo=v.some(x=>x>=1&&x<=7), mid=v.some(x=>x>=65&&x<=71), allBtn=v.every(x=>x===0||x===127);
  if(T.type==='jog'){ if(lo&&mid)m.mode='relsm'; }
  else if(T.type==='abs'||T.type==='sel'){
    if(p.rep&&!allBtn||p.rep&&v.every(x=>x===127))m.mode=lo&&mid?'relsm':(v[0]>=58&&v[0]<=70?'rel64':'rel2');
    else if(allBtn&&!p.rep)m.mode='btn'; }
  if(m.mode!==was){ midiSave(); renderMidiTable(); log('MIDI: «'+tInfo(m.key).l+'» — определён режим «'+MODES[m.mode]+'» (можно изменить во вкладке MIDI Map)'); } }

/* ---- incoming messages ---- */
function pickupSet(T,m,x){ const cur=T.get();
  if(!mopt.pickup||(m._set!=null&&Math.abs(cur-m._set)<0.004)){ T.set(x); m._set=T.get(); m._prev=x; return; }      // off, or the control is still where MIDI left it
  const prev=m._prev; m._prev=x;
  if(Math.abs(x-cur)<0.04||(prev!=null&&(prev-cur)*(x-cur)<=0)){ T.set(x); m._set=T.get(); } }                     // hardware value reached / crossed the on-screen value
/* held button or key: repeated steps of a knob (inc / dec) and the turning jog (fwd / back) */
function tmStop(m){ if(m._tm){ clearTimeout(m._tm); clearInterval(m._tm); m._tm=0; } }
function mapStop(m){ tmStop(m); if(m._kd){ m._kd=false; const T=MT[m.key]; if(T&&T.type==='hold'&&m._on){ m._on=false; safe(()=>T.up(),'key up '+m.key); } } }
function mapStopAll(){ maps.forEach(mapStop); }
function stepRun(m,T,dir){ tmStop(m); const st=(m.step||5)/100*dir, go=()=>{ if(!maps.includes(m)){ tmStop(m); return; } T.set(T.get()+st); m._set=T.get(); };
  go(); m._tm=setTimeout(()=>{ m._tm=setInterval(go,70); },320); }
function jogRun(m,T,dir){ tmStop(m); let last=performance.now(); const sp=(m.step||30)/100*dir;
  m._tm=setInterval(()=>{ if(!maps.includes(m)){ tmStop(m); return; } const now=performance.now(), dt=Math.min(0.06,(now-last)/1000); last=now; T.turn(sp*3.49*dt/(2*Math.PI)); },25); }
function applyMap(m,msg){ const T=MT[m.key]; if(!T)return; let kind, x=0, dl=0, on=false;
  if(msg.t==='note'||msg.t==='key'){ kind='b'; on=msg.on; }
  else if(msg.t==='pb'){ kind='c'; x=msg.raw/16383; }
  else if(m.mode==='btn'){ kind='b'; on=msg.raw>=64; }
  else if(m.mode==='abs'){ if(T.type==='jog'){ const last=m._last; m._last=msg.raw; if(last==null)return; kind='r'; dl=((msg.raw-last+64)&127)-64; } else { kind='c'; x=msg.raw/127; } }
  else { kind='r'; const v=msg.raw; dl=m.mode==='rel64'?v-64:m.mode==='relsm'?(v<64?v:64-v):(v<64?v:v-128); }
  if(m.inv){ x=1-x; dl=-dl; }
  switch(T.type){
    case 'abs':
      if(kind==='c')pickupSet(T,m,x);
      else if(kind==='r'){ T.set(T.get()+dl/127); m._set=T.get(); }
      else { const a=m.arg||defArg(T,m);
        if(a==='inc'||a==='dec'){ if(on)stepRun(m,T,a==='inc'?1:-1); else tmStop(m); }
        else if(a==='hold')T.set((on!==!!m.inv)?1:0); else if(on){ if(a==='toggle')T.set(T.get()>0.5?0:1); else T.set(T.def); } }
      break;
    case 'sel': { const n=selN(T); if(n<1)break;
      if(kind==='c')T.set(Math.round(x*(n-1)));
      else if(kind==='r')T.set(clamp(T.get()+clamp(dl,-4,4),0,n-1));
      else if(on){ const a=m.arg||'next'; if(a==='prev')T.set((T.get()-1+n)%n); else if(a[0]==='=')T.set(clamp(+a.slice(1)||0,0,n-1)); else T.set((T.get()+1)%n); }
      break; }
    case 'btn':
      if(kind==='b'){ if(on)T.fire(); }
      else if(kind==='c'){ const o2=x>=0.5; if(o2&&!m._on)T.fire(); m._on=o2; }
      else if(dl>0)T.fire();
      break;
    case 'hold': { if(kind==='r')break; const o2=kind==='b'?on:x>=0.5; if(o2!==!!m._on){ m._on=o2; if(o2)T.down(); else T.up(); } break; }
    case 'jog': if(kind==='r'&&dl)T.turn(dl/mopt.jogTicks); else if(kind==='b'){ if(on)jogRun(m,T,(m.arg||'fwd')==='back'?-1:1); else tmStop(m); } break;
  } }
function handleMidi(e){ const sel=$('midiInSelect').value; if(sel!=='all'&&sel!==e.target.id)return; if(e.target._off)return;
  const st=e.data[0]; if(st>=0xF0)return; const hi=st&0xF0, ch=st&15, d1=e.data[1]||0, d2=e.data[2]||0; let msg;
  if(hi===0x90&&d2>0)msg={t:'note',n:d1,on:true,raw:d2}; else if(hi===0x80||hi===0x90)msg={t:'note',n:d1,on:false,raw:0};
  else if(hi===0xB0)msg={t:'cc',n:d1,raw:d2}; else if(hi===0xE0)msg={t:'pb',n:0,raw:d1|(d2<<7)}; else return;
  msg.ch=ch;
  const now=performance.now(); if(learnTarget||now-lastMidiLog>250){ lastMidiLog=now; log('MIDI '+(e.target.name||'')+': '+[...e.data].join(' ')); }
  if(learnProbe){ if(now>learnProbe.until)probeEnd(); else if(msg.t==='cc'&&msg.n===learnProbe.m.n&&ch===learnProbe.ch){ const p=learnProbe; if(msg.raw===p.vals[p.vals.length-1])p.rep=true; p.vals.push(msg.raw); return; } }
  const txt=(msg.t==='cc'?'CC '+msg.n:msg.t==='note'?'Note '+msg.n+(msg.on?' ON':' OFF'):'Pitch Bend')+' · ch '+(ch+1)+' = '+msg.raw;
  if(learnTarget){ if(msg.t==='note'&&!msg.on)return; midiLearned(msg); midiMon(txt+'  → назначено'); return; }
  const list=midiIdx[msg.t+msg.n], hit=[];
  if(list)for(let i=0;i<list.length;i++){ const m=list[i]; if(m.ch>=0&&m.ch!==ch)continue; safe(()=>applyMap(m,msg),'midi '+m.key); hit.push(m.key); }
  midiMon(txt+'  → '+(hit.length?hit.map(k=>tInfo(k).l).join(', '):'не назначено')); hit.forEach(midiFlash); }
function midiMon(s){ const el=$('midiMon'); if(el)el.textContent='Последнее сообщение: '+s; }
/* ---- computer keyboard ---- */
function typingTarget(el){ if(!el||!el.tagName)return false; const tg=el.tagName; return tg==='INPUT'||tg==='SELECT'||tg==='TEXTAREA'||el.isContentEditable; }
function onKeyDown(e){
  if(e.key==='Escape'){ if(learnTarget){ e.preventDefault(); midiLearnCancel(); log('Learn: отменено'); } return; }
  const code=e.code; if(!code||MOD_CODES.includes(code)||e.metaKey)return;
  if(learnTarget){ e.preventDefault(); e.stopPropagation(); keyEat=code; if(!e.repeat)keyLearned(code,evMods(e)); return; }
  if(keyEat===code&&e.repeat){ e.preventDefault(); return; }                         // the key that was just learned is still held: do not fire it
  if(!mopt.keys||typingTarget(e.target))return;
  const list=keyIdx[code]; if(!list)return; const md=evMods(e), hit=list.filter(m=>(m.mods||'')===md); if(!hit.length)return;
  e.preventDefault(); if(e.repeat)return; ac();
  hit.forEach(m=>{ m._kd=true; safe(()=>applyMap(m,{t:'key',on:true}),'key '+m.key); midiFlash(m.key); });
  midiMon(keyTxt(hit[0])+'  → '+hit.map(m=>tInfo(m.key).l).join(', ')); }
function onKeyUp(e){ if(keyEat&&keyEat===e.code){ keyEat=''; e.preventDefault(); e.stopPropagation(); }
  const list=keyIdx[e.code]; if(!list)return; let any=false;
  list.forEach(m=>{ if(!m._kd)return; any=true; m._kd=false; safe(()=>applyMap(m,{t:'key',on:false}),'key '+m.key); });
  if(any)e.preventDefault(); }                                                      // also stops Space from «clicking» a focused button
function keysRelease(){ maps.forEach(m=>{ if(m._kd){ m._kd=false; safe(()=>applyMap(m,{t:'key',on:false}),'key '+m.key); } }); }
function midiFlash(key){ const tr=midiRows[key]; if(!tr)return; tr.classList.add('hit'); clearTimeout(tr._ft); tr._ft=setTimeout(()=>tr.classList.remove('hit'),180); }

/* ---- table (tab «MIDI Map») ---- */
function midiOptUi(){ $('midiPickup').checked=mopt.pickup; $('midiJogTicks').value=mopt.jogTicks; $('keyEnable').checked=mopt.keys; }
function renderMidiTable(){ const tb=$('midiTable'); if(!tb)return;
  const q=($('midiFilter').value||'').trim().toLowerCase(), only=$('midiOnlyMapped').checked, by={}; maps.forEach((m,i)=>(by[m.key]||(by[m.key]=[])).push(i));
  const keys=Object.keys(MT).map((k,i)=>({k,i,inf:tInfo(k)})).sort((a,b)=>(G_ORDER.indexOf(a.inf.g)-G_ORDER.indexOf(b.inf.g))||(a.i-b.i));
  const opt=(v,t,cur)=>'<option value="'+v+'"'+(v===cur?' selected':'')+'>'+t+'</option>';
  let html='', lastG='', shown=0;
  keys.forEach(({k,inf})=>{ const T=MT[k], ms=by[k]||[], wait=learnTarget===k;
    if(T.el)T.el.classList.toggle('mapped',ms.length>0);
    if(q&&!(inf.l+' '+inf.g+' '+k).toLowerCase().includes(q))return; if(only&&!ms.length&&!wait)return;
    if(inf.g!==lastG){ lastG=inf.g; html+='<tr class="grp"><td colspan="4">'+inf.g+'</td></tr>'; }
    shown++;
    let cell=ms.map(i=>{ const m=maps[i], kb=isKey(m); let s='<div class="mm'+(kb?' kb':'')+'" data-i="'+i+'"><b>'+srcTxt(m)+'</b>';
      if(!kb)s+='<select data-f="ch" title="MIDI-канал">'+opt('-1','любой канал',String(m.ch))+Array.from({length:16},(_,c)=>opt(String(c),'ch '+(c+1),String(m.ch))).join('')+'</select>';
      if(m.t==='cc')s+='<select data-f="mode" title="Что присылает контроллер">'+Object.keys(MODES).map(o=>opt(o,MODES[o],m.mode)).join('')+'</select>';
      if(isBtnSrc(m)&&T.type==='abs'){ const a=m.arg||defArg(T,m);
        s+='<select data-f="arg" title="Что делает нажатие">'+opt('inc','шаг ▲ больше (удержание — повтор)',a)+opt('dec','шаг ▼ меньше (удержание — повтор)',a)+opt('def','нажатие: в исходное положение',a)+opt('hold','удержание: максимум, отпущено: минимум',a)+opt('toggle','нажатие: минимум ↔ максимум',a)+'</select>';
        if(a==='inc'||a==='dec')s+='<select data-f="step" title="Размер шага">'+STEPS.map(v=>opt(String(v),'шаг '+v+' %',String(m.step||5))).join('')+'</select>'; }
      if(isBtnSrc(m)&&T.type==='jog'){ const a=m.arg||'fwd';
        s+='<select data-f="arg" title="Куда крутить джог, пока нажато">'+opt('fwd','крутить вперёд (+)',a)+opt('back','крутить назад (−)',a)+'</select><select data-f="step" title="Скорость вращения относительно пластинки">'+JOG_SP.map(v=>opt(String(v),'скорость '+v+' %',String(m.step||30))).join('')+'</select>'; }
      if(isBtnSrc(m)&&T.type==='sel'){ const n=selN(T), a=m.arg||'next'; s+='<select data-f="arg" title="Что делает нажатие">'+opt('next','следующее положение',a)+opt('prev','предыдущее положение',a);
        if(typeof T.n!=='function')for(let p=0;p<n;p++)s+=opt('='+p,'→ '+(T.labels?T.labels[p]:'положение '+(p+1)),a); s+='</select>'; }
      if(!kb&&!(isBtnSrc(m)&&(T.type==='btn'||T.type==='hold'||T.type==='sel'||T.type==='jog')))s+='<label title="Инвертировать направление"><input type="checkbox" data-f="inv"'+(m.inv?' checked':'')+'> инв.</label>';
      return s+'<button class="sbtn" data-a="del" title="Удалить привязку">✕</button></div>'; }).join('');
    if(wait)cell+='<div class="mm"><b style="color:#ffb347">'+(learnArg?'… жду клавишу «'+ARG_RU[learnArg]+'» (Esc — пропустить)':'… жду MIDI-сообщение или клавишу'+(learnAdd?' (дополнительная привязка)':''))+'</b></div>'; else if(!ms.length)cell='<span class="none">—</span>';
    html+='<tr data-k="'+k+'"'+(wait?' class="wait"':'')+'><td>'+inf.l+'<small>'+k+'</small></td><td>'+TYPE_RU[T.type]+(T.type==='sel'&&typeof T.n!=='function'?' · '+selN(T):'')+'</td><td>'+cell+'</td>'
      +'<td class="mAct"><button class="sbtn'+(wait&&!learnAdd?' on':'')+'" data-a="learn">'+(wait&&!learnAdd?'Отмена':'Learn')+'</button><button class="sbtn'+(wait&&learnAdd?' on':'')+'" data-a="add" title="Добавить ещё одну привязку к этому контролу (например, второй контроллер или отдельные кнопки «вперёд» и «назад»)">＋</button></td></tr>'; });
  if(!shown)html='<tr><td colspan="4" class="none">Ничего не найдено</td></tr>';
  tb.innerHTML=html; midiRows={}; tb.querySelectorAll('tr[data-k]').forEach(tr=>{ midiRows[tr.dataset.k]=tr; });
  const nk=maps.filter(isKey).length; $('midiCount').textContent='Контролов: '+keys.length+' • привязок: '+maps.length+' (MIDI '+(maps.length-nk)+', клавиатура '+nk+')';
  document.body.classList.toggle('learning',learnMode||!!learnTarget); }
function midiInitUi(){ const tb=$('midiTable');
  tb.addEventListener('click',e=>{ const b=e.target.closest('button[data-a]'); if(!b)return; const tr=b.closest('tr[data-k]'); if(!tr)return; const a=b.dataset.a;
    if(a==='learn')midiLearnStart(tr.dataset.k,false); else if(a==='add')midiLearnStart(tr.dataset.k,true);
    else if(a==='del'){ const i=+b.closest('.mm').dataset.i; if(maps[i]){ mapStop(maps[i]); maps.splice(i,1); midiSave(); renderMidiTable(); } } });
  tb.addEventListener('change',e=>{ const f=e.target.dataset.f, box=e.target.closest('.mm'); if(!f||!box)return; const m=maps[+box.dataset.i]; if(!m)return;
    mapStop(m); if(f==='ch')m.ch=+e.target.value; else if(f==='mode'){ m.mode=e.target.value; delete m.arg; delete m.step; } else if(f==='arg'){ m.arg=e.target.value; delete m.step; } else if(f==='step')m.step=+e.target.value; else if(f==='inv')m.inv=e.target.checked;
    if(e.target.blur)e.target.blur();          // otherwise the list keeps the focus and takes the keys
    delete m._on; delete m._last; delete m._set; delete m._prev; midiSave(); renderMidiTable(); });
  $('midiFilter').oninput=renderMidiTable; $('midiOnlyMapped').onchange=renderMidiTable;
  $('midiPickup').onchange=e=>{ mopt.pickup=e.target.checked; midiSave(); log('MIDI Soft takeover: '+(mopt.pickup?'ON':'OFF')); };
  $('midiJogTicks').onchange=e=>{ const j=clamp(Math.round(+e.target.value)||256,16,8192); mopt.jogTicks=j; e.target.value=j; midiSave(); };
  $('enableMidiBtn2').onclick=()=>$('enableMidiBtn').click();
  $('keyEnable').onchange=e=>{ mopt.keys=e.target.checked; if(!mopt.keys)keysRelease(); midiSave(); e.target.blur(); log('Клавиатура: управление '+(mopt.keys?'включено':'выключено')); };
  $('keyPreset').onclick=()=>{ const n=keyPresetAdd(); midiSave(); renderMidiTable(); log('Клавиатура: стандартные клавиши — добавлено '+n+' из '+KEY_DEF.length+' (Пробел / Enter — Play A / B, ← / → — кроссфейдер, R — запись)'+(n<KEY_DEF.length?'; занятые клавиши оставлены как есть':'')); };
  $('midiPreset').onclick=()=>{ presetMaps().forEach(m=>midiPut(m,false)); midiSave(); renderMidiTable(); log('MIDI: пресет DJM-800 добавлен ('+(Object.keys(CC_DEF).length+Object.keys(NOTE_DEF).length)+' привязок, любой канал)'); };
  $('clearMidi').onclick=()=>{ const b=$('clearMidi'), now=Date.now(); if(now-clearArm>4000){ clearArm=now; b.textContent='Точно очистить? Нажмите ещё раз'; b.classList.add('red'); setTimeout(()=>{ b.textContent='Очистить всё'; b.classList.remove('red'); },4000); return; }
    clearArm=0; b.textContent='Очистить всё'; b.classList.remove('red'); mapStopAll(); maps=[]; midiLearnCancel(); midiSave(); renderMidiTable(); log('Все привязки MIDI и клавиатуры удалены (стандартные клавиши возвращает кнопка «Пресет клавиатуры»)'); };
  $('exportMidi').onclick=()=>{ const blob=new Blob([JSON.stringify(midiExportObj(),null,2)],{type:'application/json'}), a=document.createElement('a'); a.href=URL.createObjectURL(blob); a.download='djm800-midi-map.json'; a.click(); };
  $('importMidi').onchange=e=>{ const f=e.target.files[0]; e.target.value=''; if(!f)return; const r=new FileReader(); r.onload=()=>safe(()=>midiImport(String(r.result)),'midi import'); r.readAsText(f); };
  document.addEventListener('keydown',onKeyDown,true); document.addEventListener('keyup',onKeyUp,true); window.addEventListener('blur',keysRelease);
  midiOptUi(); }
async function refreshMidiDevices(){
  if(!midiAccess){ $('midiInList').textContent='MIDI не включён — нажмите Enable Web MIDI'; return; }
  midiInputs={}; midiOutputs={}; const inSel=$('midiInSelect'), outSel=$('midiOutSelect'), pi=inSel.value, po=outSel.value;
  inSel.innerHTML='<option value="all">All inputs (все)</option>'; outSel.innerHTML='<option value="">None</option>';
  midiAccess.inputs.forEach(inp=>{ midiInputs[inp.id]=inp; inp.onmidimessage=handleMidi; const o=document.createElement('option'); o.value=inp.id; o.textContent=inp.name||inp.id; inSel.appendChild(o); });
  midiAccess.outputs.forEach(out=>{ midiOutputs[out.id]=out; const o=document.createElement('option'); o.value=out.id; o.textContent=out.name||out.id; outSel.appendChild(o); });
  if([...inSel.options].some(o=>o.value===pi))inSel.value=pi; if([...outSel.options].some(o=>o.value===po))outSel.value=po;
  const il=$('midiInList'); il.innerHTML=''; if(midiAccess.inputs.size){ midiAccess.inputs.forEach(i=>{ const l=document.createElement('label'), cb=document.createElement('input'); cb.type='checkbox'; cb.checked=!i._off; cb.onchange=()=>{ i._off=!cb.checked; log('MIDI input '+(cb.checked?'enabled':'disabled')+': '+(i.name||i.id)); }; l.appendChild(cb); l.appendChild(document.createTextNode(' 🎹 '+(i.name||i.id)+' ('+i.state+')')); il.appendChild(l); }); } else il.textContent='Нет MIDI-входов. Подключите DJM-800 через USB-MIDI интерфейс и включите микшер.';
  const ol=$('midiOutList'); ol.innerHTML=''; if(midiAccess.outputs.size)midiAccess.outputs.forEach(o=>{ const e=document.createElement('div'); e.textContent='🎹 '+(o.name||o.id)+' ('+o.state+')'; ol.appendChild(e); }); else ol.textContent='Нет MIDI-выходов';
  $('midiInLabel').textContent=midiAccess.inputs.size+' in / '+midiAccess.outputs.size+' out'; log('MIDI: '+midiAccess.inputs.size+' in, '+midiAccess.outputs.size+' out');
}
function midiStartStop(){ const out=midiOutputs[$('midiOutSelect').value]; midiRun=!midiRun; if(out){ out.send([midiRun?0xFA:0xFC]); log('MIDI '+(midiRun?'START':'STOP')+' → '+out.name); } else log('MIDI START/STOP: выберите MIDI Output (Devices)'); }

/* ================= layout ================= */
let fitW=0, fitRaf=0;
function fitSoon(){ if(fitRaf)return; fitRaf=requestAnimationFrame(()=>{ fitRaf=0; const W=$('rigWrap').clientWidth; if(W&&W!==fitW)fit(); }); }
function fit(){ const wrap=$('rigWrap'), rig=$('rig'), W=wrap.clientWidth; if(!W)return; fitW=W; const narrow=W<1040; rig.classList.toggle('narrow',narrow); const rw=narrow?1132:1704, s=Math.min(1.25,W/rw); rig.style.transform='scale('+s+')'; rig.style.left=Math.max(0,(W-rw*s)/2)+'px'; wrap.style.height=Math.ceil(rig.offsetHeight*s)+'px'; }

/* ================= init ================= */
buildDJM(); buildCDJ('A'); buildCDJ('B');
inits.forEach(f=>safe(f,'init')); safe(jogLoad,'jog'); updateXf(); updFxDisplay(); renderLib();
acts.playA=()=>toggle(A); acts.playB=()=>toggle(B);
regT('rec','btn',$('recBtn'),{fire:()=>safe(toggleRec,'rec')});
regT('libBrowse','sel',null,{n:()=>libList().length,get:()=>libSel,set:i=>libSetSel(i)});
regT('libUp','btn',null,{fire:()=>libSetSel(libSel-1)}); regT('libDown','btn',null,{fire:()=>libSetSel(libSel+1)});
regT('loadA','btn',null,{fire:()=>safe(()=>libLoad(A),'loadA')}); regT('loadB','btn',null,{fire:()=>safe(()=>libLoad(B),'loadB')});
safe(midiLoad,'midi-load'); safe(midiInitUi,'midi-ui'); renderMidiTable();

$('testBtn').onclick=()=>{ testTone(880); log('🔊 TEST SOUND 880 Hz'); };
$('recBtn').onclick=e=>{ if(pickLearn('rec',e.currentTarget))return; toggleRec(); };
$('demoTop').onclick=loadDemos; $('demoBtn').onclick=loadDemos;
$('learnBtn').onclick=()=>{ learnMode=!learnMode; $('learnBtn').textContent='🎹 MIDI / ⌨ KEY LEARN: '+(learnMode?'ON':'OFF'); $('learnBtn').classList.toggle('on',learnMode); if(!learnMode)midiLearnCancel(); renderMidiTable(); log('MIDI / Key Learn '+(learnMode?'ON — кликните любой контрол на экране (ручку, фейдер, кнопку, переключатель, джог), затем подвигайте или нажмите контрол на MIDI-контроллере либо нажмите клавишу на клавиатуре. Синяя рамка = уже назначен':'OFF')); $('learnBtn').blur(); };
$('searchLib').oninput=renderLib; if(typeof libInit==='function')window.libReady=libInit(); $('fileInput').onchange=e=>{ addFiles([...e.target.files]); e.target.value=''; };
const dz=$('dropZone'); ['dragover','dragenter'].forEach(ev=>document.addEventListener(ev,e=>{ e.preventDefault(); dz.classList.add('over'); })); document.addEventListener('dragleave',()=>dz.classList.remove('over'));
document.addEventListener('drop',e=>{ e.preventDefault(); dz.classList.remove('over'); if(e.dataTransfer&&e.dataTransfer.files.length)addFiles([...e.dataTransfer.files]); });
const TABS=['lib','devices','rec','midi','setup'];
document.querySelectorAll('.tab').forEach(t=>t.onclick=()=>{ document.querySelectorAll('.tab').forEach(x=>x.classList.remove('on')); t.classList.add('on'); TABS.forEach(id=>$('tab-'+id).hidden=id!==t.dataset.tab); });

$('refreshAudioBtn').onclick=refreshAudioDevices; $('refreshAudioInBtn').onclick=refreshAudioDevices;
$('permBtn').onclick=async()=>{ try{ const s=await navigator.mediaDevices.getUserMedia({audio:true}); s.getTracks().forEach(t=>t.stop()); log('Доступ разрешён'); refreshAudioDevices(); }catch(e){ log('Permission error: '+e.message+' — нужен HTTPS/localhost и разрешение микрофона'); } };
if(navigator.mediaDevices&&navigator.mediaDevices.addEventListener)navigator.mediaDevices.addEventListener('devicechange',()=>{ log('devicechange → обновление'); refreshAudioDevices(); });
$('audioOutSelect').onchange=async e=>{ const id=e.target.value, label=e.target.options[e.target.selectedIndex].textContent; $('audioOutLabel').textContent=label;
  if(asio.freed&&(asio.running||asio.starting)){ log('Master Output → '+label+' — применится после остановки вывода через Bridge'); return; }
  if(typeof ctx.setSinkId==='function'){ try{ await ctx.setSinkId(id||''); asio.freed=false; log('Master Output → '+label); }catch(err){ log('setSinkId error: '+err.message); } } else log('Выбор выхода не поддерживается этим браузером (нужен Chrome/Edge 110+) — звук идёт в Default'); };
$('phonesSelect').onchange=async e=>{ const id=e.target.value, label=e.target.options[e.target.selectedIndex].textContent;
  try{ if(!id){ if(hpAudio){ hpAudio.pause(); hpAudio.srcObject=null; } log('🎧 Headphones/CUE выключены'); return; }
    if(!hpAudio){ hpAudio=new Audio(); hpAudio.autoplay=true; } hpAudio.srcObject=G.hpDest.stream;
    if(typeof hpAudio.setSinkId==='function')await hpAudio.setSinkId(id); else { log('setSinkId не поддерживается — CUE-выход недоступен'); return; }
    await hpAudio.play(); log('🎧 Headphones/CUE → '+label+' (кнопки CUE + ручки MIXING/LEVEL на микшере)');
  }catch(err){ log('Phones error: '+err.message); } };
$('testOutBtn').onclick=()=>{ testTone(660); log('Test → '+$('audioOutSelect').options[$('audioOutSelect').selectedIndex].textContent); };
$('micOnBtn').onclick=micEnable; $('micOffBtn').onclick=()=>micDisable(false);
$('refreshMidiBtn').onclick=refreshMidiDevices;
$('enableMidiBtn').onclick=async()=>{ try{ if(!navigator.requestMIDIAccess){ log('Web MIDI не поддерживается — нужен Chrome/Edge'); return; } midiAccess=await navigator.requestMIDIAccess({sysex:false}); midiAccess.onstatechange=()=>refreshMidiDevices(); refreshMidiDevices(); log('MIDI enabled'); }catch(e){ log('MIDI error: '+e.message); } };
$('midiInSelect').onchange=e=>{ const l=e.target.options[e.target.selectedIndex].textContent; $('midiInLabel').textContent=l; log('MIDI Input: '+l); };
$('midiOutSelect').onchange=e=>log('MIDI Output: '+e.target.options[e.target.selectedIndex].textContent);
$('testMidiBtn').onclick=()=>{ const out=midiOutputs[$('midiOutSelect').value]; if(out){ out.send([0x90,60,100]); setTimeout(()=>out.send([0x80,60,0]),300); log('MIDI Test Note → '+out.name); } else log('MIDI Output не выбран'); };
$('testMidiCCBtn').onclick=()=>{ const out=midiOutputs[$('midiOutSelect').value]; if(out){ out.send([0xB0,31,64]); log('MIDI Test CC31 → '+out.name); } else log('MIDI Output не выбран'); };


safe(asioInitUi,'asio-ui');
if(location.protocol==='http:'&&(location.hostname==='localhost'||location.hostname==='127.0.0.1'))setTimeout(asioConnect,400);

let lastT=ctx.currentTime, frameN=0, frameErr=0;
function frame(){ requestAnimationFrame(frame);
  try{ const now=ctx.currentTime, dt=Math.max(0,now-lastT); lastT=now; frameN++;
    DECKS.forEach(d=>{ tickDeck(d,dt); updDeck(d); });
    mset(mix.meters[0],peakDb(A.an)); mset(mix.meters[1],peakDb(B.an)); mset(mix.meters[2],peakDb(X3.an)); mset(mix.meters[3],peakDb(X4.an)); mset(mix.mL,peakDb(G.anL)); mset(mix.mR,peakDb(G.anR));
    if(micStream){ const db=peakDb(G.micAn); $('vuMic').style.width=clamp((db+26)/40*100,0,100)+'%'; if(mix.micMode===2)smooth(G.deckBus.gain,db>-12?0.25:1,db>-12?0.04:0.5); }
    if(frameN%12===0)fxRetime();
  }catch(e){ if(frameErr++<3)log('frame: '+e.message); } }
/* keyboard: see «computer keyboard» in the MIDI section — every key is a mapping (defaults: KEY_DEF) */
window.addEventListener('resize',fitSoon); if(window.ResizeObserver)new ResizeObserver(fitSoon).observe(document.documentElement); fit(); setTimeout(fit,100);
$('audioInfo').textContent='AudioContext: '+ctx.sampleRate+' Hz • выбор выхода (setSinkId): '+(typeof ctx.setSinkId==='function'?'да':'нет — только Default');
refreshAudioDevices(); frame();
log('v4 готово: DJM-800 + 2× CDJ-1000MK3. Нажмите «DEMO» вверху или добавьте MP3/WAV в Library.');
