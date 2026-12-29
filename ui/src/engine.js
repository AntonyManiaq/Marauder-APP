/* ================= native engine link =================
   The sound is not made in this page any more. This object mirrors the small part of the Web Audio API that the app
   uses (gain, biquad, delay, panner, oscillator, wave shaper, buffer source, analyser) and sends every operation over
   a local WebSocket to the Rust engine, which renders the same graph inside the callback of the audio driver. */
const EN=(function(){
  let ws=null, open=false, q=[], flushing=false, pending=[], nextId=1, nextRid=1, dead=false, everOpen=false;
  const an={}, waits={}, handlers={};
  const reg=window.FinalizationRegistry?new FinalizationRegistry(id=>{ op(['d',id]); delete an[id]; }):null;
  function op(o){ q.push(o); if(!flushing){ flushing=true; queueMicrotask(flush); } }
  function flush(){ flushing=false; if(!q.length)return; const s=JSON.stringify(q); q=[]; if(open)ws.send(s); else if(!everOpen)pending.push(s); }
  function send(o){ flush(); const s=JSON.stringify(o); if(open)ws.send(s); else if(!everOpen)pending.push(s); }
  function on(t,fn){ (handlers[t]||(handlers[t]=[])).push(fn); }
  function emit(t,m){ (handlers[t]||[]).forEach(fn=>{ try{ fn(m); }catch(e){ console.error(e); } }); }
  function banner(text,reload){ let b=document.getElementById('enBanner'); if(!b){ b=document.createElement('div'); b.id='enBanner'; b.style.cssText='position:fixed;left:0;right:0;top:0;z-index:9999;background:#7a1010;color:#fff;font:600 14px/1.4 Arial,sans-serif;padding:10px 16px;text-align:center;box-shadow:0 2px 12px #000'; document.body.appendChild(b); }
    b.textContent=text; if(reload){ const a=document.createElement('button'); a.textContent='Перезагрузить панель'; a.style.cssText='margin-left:14px;padding:4px 12px;cursor:pointer'; a.onclick=()=>location.reload(); b.appendChild(a); } }
  function connect(){
    try{ ws=new WebSocket((location.protocol==='https:'?'wss://':'ws://')+location.host+'/ws'); }catch(e){ banner('Нет связи со звуковым движком: '+e.message); return; }
    ws.onopen=()=>{ open=true; everOpen=true; pending.forEach(s=>ws.send(s)); pending=[]; emit('open',{}); };
    ws.onmessage=e=>{ let m; try{ m=JSON.parse(e.data); }catch(_){ return; }
      if(m.t==='m'){ for(let i=0;i<m.an.length;i++)an[m.an[i][0]]=m.an[i][1]; api.stats=m; emit('m',m); return; }
      if(m.t==='hello'){ api.hello=m; if(m.state&&m.state.sr)api.ctx.sampleRate=m.state.sr; }
      if(m.t==='state'&&m.state&&m.state.sr)api.ctx.sampleRate=m.state.sr;
      if(m.t==='track'&&m.rid&&waits[m.rid]){ const w=waits[m.rid]; delete waits[m.rid]; w(m.track); }
      if(m.t==='bye'){ dead=true; banner('Панель отключена: '+(m.why||'')+'.',true); }
      emit(m.t,m); };
    ws.onclose=()=>{ const was=open; open=false; emit('close',{}); if(dead)return;
      if(was||everOpen){ banner('Связь со звуковым движком потеряна (программа закрыта?). Запустите DJM800.exe — панель перезагрузится сама.');
        const t=setInterval(()=>{ fetch('/',{cache:'no-store'}).then(r=>{ if(r.ok){ clearInterval(t); location.reload(); } }).catch(()=>{}); },1500); }
      else { banner('Звуковой движок не отвечает. Эта панель работает только вместе с программой DJM800.exe.'); setTimeout(connect,1500); } };
  }
  /* ---- parameters and nodes ---- */
  class P{ constructor(n,i,v){ this.n=n; this.i=i; this._v=v; }
    get value(){ return this._v; } set value(v){ this._v=+v; op(['p',this.n.id,this.i,0,+v,0]); }
    setTargetAtTime(v,t,tc){ this._v=+v; op(['p',this.n.id,this.i,1,+v,+tc||0]); return this; }
    setValueAtTime(v,t){ this._v=+v; op(['p',this.n.id,this.i,2,+v,Math.max(0,t-api.ctx.currentTime)]); return this; }
    linearRampToValueAtTime(v,t){ this._v=+v; op(['p',this.n.id,this.i,3,+v,Math.max(0,t-api.ctx.currentTime)]); return this; }
    cancelScheduledValues(){ return this; } }
  class N{ constructor(kind,arg){ this.id=nextId++; this.kind=kind; this._in=new Set(); this._out=new Set(); op(arg===undefined?['n',this.id,kind]:['n',this.id,kind,arg]); if(reg)reg.register(this,this.id,this); }
    /* a node stays alive while something that is alive listens to it (as in Web Audio) */
    connect(dst,out){ const dn=dst instanceof P?dst.n:dst; dn._in.add(this); this._out.add(dn); op(['c',this.id,dn.id,dst instanceof P?dst.i:-1,out|0]); return dst; }
    disconnect(dst){ if(this._hold)return; if(dst){ const dn=dst instanceof P?dst.n:dst; dn._in.delete(this); this._out.delete(dn); op(['x',this.id,dn.id]); } else { this._out.forEach(d=>d._in.delete(this)); this._out.clear(); op(['x',this.id]); } }
    _kill(ms){ this._hold=true; setTimeout(()=>{ this._hold=false; this._out.forEach(d=>d._in.delete(this)); this._out.clear(); if(reg)reg.unregister(this); op(['d',this.id]); delete an[this.id]; },ms); } }
  const prop=(n,name,init,fn)=>{ let v=init; Object.defineProperty(n,name,{get:()=>v,set:x=>{ v=x; fn(x); }}); };
  const ctx={ sampleRate:48000, state:'running', baseLatency:0, outputLatency:0,
    get currentTime(){ return performance.now()/1000; }, resume(){ return Promise.resolve(); },
    createGain(){ const n=new N('gain'); n.gain=new P(n,0,1); return n; },
    createBiquadFilter(){ const n=new N('biquad'); n.frequency=new P(n,0,350); n.Q=new P(n,1,1); n.gain=new P(n,2,0); n.detune=new P(n,3,0); prop(n,'type','lowpass',t=>op(['t',n.id,'type',t])); return n; },
    createDelay(max){ const n=new N('delay',max||1); n.delayTime=new P(n,0,0); return n; },
    createStereoPanner(){ const n=new N('pan'); n.pan=new P(n,0,0); return n; },
    createWaveShaper(){ const n=new N('shaper'); prop(n,'curve',null,c=>op(['t',n.id,'curve',c?Array.from(c,x=>Math.round(x*1e5)/1e5):null])); return n; },
    createChannelSplitter(){ return new N('split'); },
    createAnalyser(){ const n=new N('an'); n.fftSize=512; n.smoothingTimeConstant=0; n.getFloatTimeDomainData=buf=>{ buf.fill(an[n.id]||0); }; return n; },
    createOscillator(){ const n=new N('osc'); n.frequency=new P(n,0,440); n.detune=new P(n,1,0); prop(n,'type','sine',t=>op(['t',n.id,'type',t]));
      n.start=()=>op(['t',n.id,'start',0,0]); n.stop=t=>{ const dt=t?Math.max(0,t-ctx.currentTime):0; op(['t',n.id,'stop',dt]); n._kill(dt*1000+150); }; return n; },
    createBufferSource(){ const n=new N('src'); n.playbackRate=new P(n,0,1); n.detune=new P(n,1,0); let lp=false, ls=0, le=0; const sl=()=>op(['t',n.id,'loop',lp,ls,le]);
      prop(n,'buffer',null,b=>op(['t',n.id,'buf',b?b.id:null,!!(b&&b.rev)]));
      Object.defineProperty(n,'loop',{get:()=>lp,set:v=>{ lp=!!v; sl(); }}); Object.defineProperty(n,'loopStart',{get:()=>ls,set:v=>{ ls=+v; sl(); }}); Object.defineProperty(n,'loopEnd',{get:()=>le,set:v=>{ le=+v; sl(); }});
      n.start=(when,off)=>op(['t',n.id,'start',0,+off||0]); n.stop=()=>{ if(n._hold)return; op(['t',n.id,'stop',0]); n._kill(60); }; return n; } };
  ctx.destination=new N('dest');
  const api={ ctx, op, send, on, an, stats:null, hello:null, get open(){ return open; },
    node:(kind,arg)=>new N(kind,arg),
    reverb(sec){ const n=new N('reverb'); op(['t',n.id,'len',sec]); return n; },
    /* a decoded track lives in the engine; the page keeps a small description of it */
    track(m){ return {id:m.id,duration:m.duration,sampleRate:m.sampleRate,numberOfChannels:m.channels,length:Math.round(m.duration*m.sampleRate),bpm:m.bpm,cue:m.cue,peaks:m.peaks,rev:false,key:m.key||'',camelot:m.camelot||'',keyConf:m.keyConf||0,lufs:m.lufs==null?null:m.lufs,peakDb:m.peakDb==null?null:m.peakDb,tags:m.tags||{},an:m.an||0}; },
    reversed(b){ return Object.assign({},b,{rev:true}); },
    /* keep (12.4): the engine keeps a copy of the file for the library; the answer names the copy (key) */
    async upload(file,keep){ const r=await fetch('/track?name='+encodeURIComponent(file.name)+(keep?'&keep=1':''),{method:'POST',body:file}); const j=await r.json(); if(!j.ok)throw new Error(j.err||'ошибка декодирования');
      const b=api.track(j.track); if(keep){ b.copy=j.keep&&j.keep.key||null; b.keepErr=j.keep&&j.keep.err||''; } return b; },
    demo(bpm,root,name){ return new Promise((res,rej)=>{ const rid=nextRid++; waits[rid]=m=>res(api.track(m)); send({t:'demo',bpm,root,name,rid}); setTimeout(()=>{ if(waits[rid]){ delete waits[rid]; rej(new Error('движок не ответил')); } },15000); }); },
    free(b){ if(b&&b.id)send({t:'free',id:b.id}); } };
  connect();
  return api;
})();
