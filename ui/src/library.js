/* ================= library (12.4) =================
   1. Playlists: named lists of tracks of the collection.
   2. The collection, the analysis of every track (BPM, length, first sound, waveform) and the playlists are kept
      between starts. A page cannot open a music file again by itself, so the engine keeps a copy of every added file
      in its own folder (POST /track?keep=1) and this page keeps its document there too (/lib/doc).
   3. Decoded sound: up to 12.3 every track of the library stayed decoded in the engine (about 100 MB per five minutes
      of music). Now: the tracks on the decks plus the most recently used ones up to LIB.budget megabytes; any other
      track is decoded again, without analysis, when it is loaded into a deck. */
let library=[], libSel=0;
const LIB={ lists:[], view:null, budget:/Android|iPhone|iPad/i.test(navigator.userAgent)?512:1024, BUDGETS:[256,512,1024,2048,4096], clock:0, loading:new Map(), ready:false, timer:0, saved:0, saveErr:'', disk:null, analysed:0, filling:false, fillDone:0, fillTotal:0 };
const libBytes=t=>t.buffer?Math.round(t.buffer.duration*t.buffer.sampleRate)*8:0;
const libLive=()=>library.concat(LIB.ghosts||[]).filter(t=>t.buffer&&t.buffer.id);
const libLiveMb=()=>libLive().reduce((s,t)=>s+libBytes(t),0)/1048576;
const libBusy=t=>A.track===t||B.track===t||A.pending===t||B.pending===t||LIB.loading.has(t);
function libRelease(t){ if(t.buffer&&t.buffer.id){ EN.free(t.buffer); t.buffer.id=0; } t.rev=null; if(LIB.ghosts)LIB.ghosts=LIB.ghosts.filter(x=>x!==t); }
/* frees the sound of the tracks that were not used for the longest time until the budget holds; never a deck track,
   never a track that could not be decoded again (demo, or a file whose copy was not kept) */
function libTrim(){ let total=libLiveMb(); if(total<=LIB.budget)return;
  const c=libLive().filter(t=>t.key&&!libBusy(t)).sort((a,b)=>(a.used||0)-(b.used||0));
  for(const t of c){ if(total<=LIB.budget)break; total-=libBytes(t)/1048576; libRelease(t); } }
function libSetBudget(mb){ LIB.budget=Math.max(0,+mb||0); libTrim(); libSave(); renderLib(); }
/* makes sure that the sound of the track is in the engine */
function libNeed(t){ if(t.buffer.id){ t.used=++LIB.clock; return Promise.resolve(t); }
  if(!t.key)return Promise.reject(new Error('у трека нет сохранённой копии'));
  let p=LIB.loading.get(t); if(p)return p;
  const old=(t.buffer.an||0)<2;                                    // 12.5: a track of a 12.4 library gets key and loudness now
  p=fetch('/lib/open?key='+encodeURIComponent(t.key)+(old?'&analyse=1':''),{method:'POST'}).then(r=>r.json()).then(j=>{ LIB.loading.delete(t);
      if(!j.ok){ if(j.missing){ t.missing=true; renderLib(); } throw new Error(j.err||'ошибка декодирования'); }
      if(old&&j.track.an){ libTake(t,EN.track(j.track)); LIB.analysed++; libSave(); }
      t.buffer.id=j.track.id; t.rev=null; t.missing=false; t.used=++LIB.clock; libTrim(); renderLib(); return t; },
    e=>{ LIB.loading.delete(t); throw e; });
  LIB.loading.set(t,p); return p; }
function libBase(){ return LIB.view?LIB.view.tracks:library; }
function libList(){ const q=($('searchLib').value||'').toLowerCase(); return libBase().filter(t=>t.name.toLowerCase().includes(q)||(t.buffer.camelot||'').toLowerCase()===q||(t.buffer.key||'').toLowerCase()===q||(t.file&&t.file.name.toLowerCase().includes(q))); }
/* 12.5: key, loudness, tags */
const libNameOf=(fileName,b)=>{ const g=b.tags||{}; return g.title?(g.artist?g.artist+' — '+g.title:g.title):fileName.replace(/\.[^.]+$/,''); };
function libKeyText(t){ const b=t.buffer, tk=(b.tags||{}).camelot||''; if(!b.camelot)return tk?tk+' · '+b.tags.key+' (тег)':''; return b.camelot+' · '+b.key+(b.keyConf<0.05?' ?':'')+(tk&&tk!==b.camelot?' (тег '+tk+')':''); }
function libBpmText(t){ const tb=+((t.buffer.tags||{}).bpm)||0; return (t.bpm?t.bpm+' BPM':'BPM ?')+(tb&&t.bpm&&Math.abs(tb-t.bpm)>1?' (тег '+tb+')':''); }
const libLoudText=t=>t.buffer.lufs==null?'':String(t.buffer.lufs.toFixed(1)).replace('-','−')+' LUFS';
function libTake(t,b){ const id=t.buffer?t.buffer.id:0; Object.assign(t.buffer,b,{id}); t.bpm=b.bpm||+((b.tags||{}).bpm)||0; t.peaks=null; if(t.file)t.name=libNameOf(t.file.name,b); }
const libLacking=()=>library.filter(t=>t.key&&!t.missing&&(t.buffer.an||0)<2);
/* analyses, one after another, the tracks that 12.4 added (no key, loudness, tags); the engine does not keep their sound */
async function libFill(){ if(LIB.filling){ LIB.filling=false; return; } const l=libLacking(); if(!l.length)return; LIB.filling=true; LIB.fillDone=0; LIB.fillTotal=l.length; log('Анализ тональности и громкости: треков '+l.length+' …'); renderLib();
  for(const t of l){ if(!LIB.filling)break; if(!library.includes(t)||(t.buffer.an||0)>=2)continue;
    try{ const j=await (await fetch('/lib/open?key='+encodeURIComponent(t.key)+'&analyse=1&only=1',{method:'POST'})).json();
      if(j.ok){ libTake(t,EN.track(j.track)); LIB.analysed++; LIB.fillDone++; libSave(); } else { if(j.missing)t.missing=true; log('Анализ не удался «'+t.name+'»: '+(j.err||'')); } }
    catch(e){ log('Анализ не удался «'+t.name+'»: '+(e&&e.message||e)); }
    renderLib(); }
  log(LIB.filling?'Анализ завершён: треков '+LIB.fillDone:'Анализ остановлен: готово '+LIB.fillDone+' из '+LIB.fillTotal); LIB.filling=false; libFlush(); renderLib(); }
function libSetSel(i){ const L=libList(); if(!L.length)return; libSel=clamp(Math.round(i),0,L.length-1); renderLib(); const el=$('library'), row=el.children[libSel]; if(row){ const top=row.offsetTop-el.offsetTop; if(top<el.scrollTop)el.scrollTop=top; else if(top+row.offsetHeight>el.scrollTop+el.clientHeight)el.scrollTop=top+row.offsetHeight-el.clientHeight; } }
function libLoad(d){ const L=libList(), t=L[clamp(libSel,0,L.length-1)]; if(!t){ log('Library пуста — добавьте MP3/WAV или Demo'); return; } loadTrack(d,t); }
function addTrack(name,buffer,bpm){ const t={name,buffer,bpm:bpm||buffer.bpm||0,rev:null,peaks:null,key:null,file:null,used:++LIB.clock,missing:false}; library.push(t); renderLib(); return t; }
/* the deck keeps what it plays until the sound of the new track is there */
function loadTrack(d,t,thenPlay){
  if(t.buffer.id){ d.pending=null; t.used=++LIB.clock; loadNow(d,t); if(thenPlay)play(d); return; }
  d.pending=t; $('lcd'+d.id).textContent='Загрузка: '+t.name+' …'; log('Загрузка → Deck '+d.id+': '+t.name+' …');
  libNeed(t).then(()=>{ if(d.pending!==t)return; d.pending=null; loadNow(d,t); if(thenPlay)play(d); },
    e=>{ if(d.pending===t){ d.pending=null; $('lcd'+d.id).textContent=d.track?d.name:'— нет трека: Library → '+d.id+' —'; } log('Не удалось загрузить в Deck '+d.id+' «'+t.name+'»: '+(e&&e.message||e)); renderLib(); }); }
function loadNow(d,t){
  const old=d.track;
  stopDeck(d); d.track=t; d.buffer=t.buffer; d.rev=t.rev||null; d.name=t.name; d.bpm=t.bpm||0; d.trackNo=library.indexOf(t)+1;
  d.hot=[null,null,null]; d.mem=[]; d.loopIn=d.loopOut=null; d.loopOn=false; d.scan=0; d.bend=0;
  d.cue=t.buffer.cue||0; d.pos=d.cue;
  d.peaks=t.peaks||(t.peaks=Float32Array.from(t.buffer.peaks||[])); renderWaveImg(d);
  $('lcd'+d.id).textContent=t.name; $('bpmInput'+d.id).value=d.bpm||'';
  if(!t.rev)setTimeout(()=>safe(()=>{ if(!t.rev&&t.buffer.id)t.rev=reverseBuffer(t.buffer); if(d.track===t)d.rev=t.rev; },'reverse buffer'),60);
  log('Loaded → Deck '+d.id+': '+t.name+(d.bpm?' ('+d.bpm+' BPM)':''));
  if(old&&old!==t&&!library.includes(old)&&!libBusy(old))libRelease(old);
  libTrim(); renderLib();
}
function unload(d){ const old=d.track; stopDeck(d); d.buffer=null; d.rev=null; d.track=null; d.pending=null; d.name=''; d.trackNo=0; d.pos=0; d.bpm=0; d.peaks=null; d.waveImg=null; d.loopOn=false; $('lcd'+d.id).textContent='— нет трека: Library → '+d.id+' —'; log('Deck '+d.id+' EJECT');
  if(old&&!library.includes(old)&&!libBusy(old))libRelease(old); libTrim(); renderLib(); }
/* the neighbour inside the shown playlist when the track of the deck is in it, else inside the whole library */
function stepTrack(d,k){ if(!library.length){ log('Library пуста — добавьте MP3/WAV или Demo'); return; } const was=d.playing, cur=d.pending||d.track;
  let L=libBase(); if(!L.length||(cur&&!L.includes(cur)))L=library;
  let i=L.indexOf(cur); i=k==='first'?0:k==='last'?L.length-1:((i<0?(k>0?-1:0):i)+k+L.length)%L.length; loadTrack(d,L[i],was); }
function libRemove(t){ const i=library.indexOf(t); if(i<0)return; library.splice(i,1); LIB.lists.forEach(p=>{ const k=p.tracks.indexOf(t); if(k>=0)p.tracks.splice(k,1); });
  if(libBusy(t))(LIB.ghosts||(LIB.ghosts=[])).push(t); else libRelease(t);          // on a deck: freed when it leaves the deck
  if(t.key)fetch('/lib/drop?key='+encodeURIComponent(t.key),{method:'POST'}).then(libDisk,()=>{});
  libSave(); renderLib(); }

/* ---- playlists ---- */
const plByName=n=>LIB.lists.find(p=>p.name===n)||null;
function plFree(want,self){ let base=String(want==null?'':want).trim().slice(0,80)||'Плейлист', n=base; for(let i=2;;i++){ const p=plByName(n); if(!p||p===self)return n; n=base+' '+i; } }
function plCreate(name){ const p={name:plFree(name,null),tracks:[]}; LIB.lists.push(p); log('Плейлист создан: '+p.name); libSave(); renderLib(); return p; }
function plRename(p,name){ if(!p||!LIB.lists.includes(p))return; p.name=plFree(name,p); libSave(); renderLib(); }
function plDelete(p){ const i=LIB.lists.indexOf(p); if(i<0)return; LIB.lists.splice(i,1); if(LIB.view===p){ LIB.view=null; libSel=0; } log('Плейлист удалён: '+p.name+' (треки остались в библиотеке)'); libSave(); renderLib(); }
function plAdd(p,ts){ if(!p||!LIB.lists.includes(p))return 0; let n=0; ts.forEach(t=>{ if(t&&library.includes(t)&&!p.tracks.includes(t)){ p.tracks.push(t); n++; } }); if(n){ libSave(); renderLib(); } return n; }
function plRemove(p,t){ if(!p)return; const i=p.tracks.indexOf(t); if(i>=0){ p.tracks.splice(i,1); libSave(); renderLib(); } }
function plMove(p,t,dir){ if(!p)return; const i=p.tracks.indexOf(t), k=i+dir; if(i<0||k<0||k>=p.tracks.length)return; p.tracks[i]=p.tracks[k]; p.tracks[k]=t; if(LIB.view===p)libSel=k; libSave(); renderLib(); }
function plShow(p){ if(p&&!LIB.lists.includes(p))p=null; if(LIB.view===p)return; LIB.view=p; libSel=0; libSave(); renderLib(); }
/* a small dialog of the page itself (window.prompt is not available in every embedded browser) */
function libAsk(title,def,withInput){ return new Promise(res=>{ const box=$('libAsk'), inp=$('libAskIn'); $('libAskT').textContent=title; inp.hidden=!withInput; inp.value=def||''; box.hidden=false; if(withInput){ inp.focus(); inp.select(); }
  const done=v=>{ box.hidden=true; $('libAskOk').onclick=$('libAskNo').onclick=inp.onkeydown=null; res(v); };
  $('libAskOk').onclick=()=>done(withInput?inp.value:true); $('libAskNo').onclick=()=>done(null); inp.onkeydown=e=>{ e.stopPropagation(); if(e.key==='Enter')done(inp.value); if(e.key==='Escape')done(null); }; }); }
async function plNewAsk(ts){ const n=await libAsk('Название нового плейлиста','Плейлист '+(LIB.lists.length+1),true); if(n==null)return null; const p=plCreate(n); const k=plAdd(p,ts||[]); if(k)log('В плейлист «'+p.name+'» добавлено треков: '+k); return p; }
/* the chooser "to playlist" of one track */
function plPick(t,anchor){ const m=$('plPick'); m.innerHTML=''; const item=(text,fn)=>{ const b=document.createElement('button'); b.className='sbtn'; b.textContent=text; b.onclick=()=>{ m.hidden=true; fn(); }; m.appendChild(b); };
  LIB.lists.forEach(p=>{ if(p!==LIB.view)item((p.tracks.includes(t)?'✓ ':'')+'В плейлист «'+p.name+'»',()=>{ const k=plAdd(p,[t]); log(k?'«'+t.name+'» → плейлист «'+p.name+'»':'«'+t.name+'» уже в плейлисте «'+p.name+'»'); }); });
  item('В новый плейлист…',()=>plNewAsk([t])); item('Отмена',()=>{});
  m.hidden=false; const r=anchor.getBoundingClientRect(), host=$('tab-lib').getBoundingClientRect(); m.style.top=Math.max(0,r.bottom-host.top+2)+'px'; m.style.right=Math.max(4,host.right-r.right)+'px'; }

function renderLib(){ const el=$('library'), L=libList(), inList=!!LIB.view, q=!!($('searchLib').value||''); el.innerHTML=''; libSel=clamp(libSel,0,Math.max(0,L.length-1));
  const sel=$('plSelect'); if(sel){ sel.innerHTML=''; const o=(v,text)=>{ const x=document.createElement('option'); x.value=v; x.textContent=text; sel.appendChild(x); };
    o('','Все треки ('+library.length+')'); LIB.lists.forEach((p,i)=>o(String(i),'▸ '+p.name+' ('+p.tracks.length+')')); sel.value=inList?String(LIB.lists.indexOf(LIB.view)):'';
    $('plNameBtn').disabled=$('plDelBtn').disabled=!inList;
    const lack=libLacking().length, ab=$('libAnBtn'); ab.style.display=(lack||LIB.filling)?'':'none'; ab.textContent=LIB.filling?'Стоп ('+LIB.fillDone+' / '+LIB.fillTotal+')':'Анализ: '+lack;
    const b=$('libBudget'); if(b&&!b.options.length)LIB.BUDGETS.forEach(v=>{ const x=document.createElement('option'); x.value=v; x.textContent='Память: '+v+' МБ'; b.appendChild(x); }); if(b)b.value=String(LIB.budget);
    $('libMem').textContent=(LIB.adding?'Добавление: '+LIB.adding.done+' из '+LIB.adding.total+(LIB.adding.bad?' (не прочитано: '+LIB.adding.bad+')':'')+' • ':'')+'В памяти: '+Math.round(libLiveMb())+' из '+LIB.budget+' МБ'+(LIB.disk?' • копий файлов: '+LIB.disk.files+' ('+Math.round(LIB.disk.bytes/1048576)+' МБ на диске)':'')+(LIB.saveErr?' • ⚠ библиотека не сохранена: '+LIB.saveErr:''); }
  L.forEach((t,ix)=>{ const div=document.createElement('div'); div.className='libItem'+(ix===libSel?' sel':'')+(t.missing?' gone':'');
    div.innerHTML='<div class="info"><div class="name"></div><div class="meta"></div></div><button class="sbtn blue">→ A</button><button class="sbtn" style="background:#6a2c08;border-color:#ff6a1f">→ B</button><button class="sbtn" title="В плейлист">☰+</button>'+(inList&&!q?'<button class="sbtn" title="Выше">▲</button><button class="sbtn" title="Ниже">▼</button>':'')+'<button class="sbtn"></button>';
    div.querySelector('.name').textContent=(libBase().indexOf(t)+1)+'. '+t.name;
    const kt=libKeyText(t), lt=libLoudText(t), g=t.buffer.tags||{};
    div.querySelector('.info').title=[g.album&&'Альбом: '+g.album,g.genre&&'Жанр: '+g.genre,g.year&&'Год: '+g.year,t.file&&'Файл: '+t.file.name,t.buffer.peakDb!=null&&'Пик: '+t.buffer.peakDb+' dBFS'].filter(Boolean).join('\n');
    div.querySelector('.meta').textContent=fmt(t.buffer.duration)+' • '+libBpmText(t)+(kt?' • '+kt:'')+(lt?' • '+lt:'')+(A.track===t?' • Deck A':'')+(B.track===t?' • Deck B':'')+(A.pending===t||B.pending===t?' • загрузка…':'')+(t.missing?' • ⚠ копия файла не найдена — добавьте файл снова':'')+(!t.key&&!t.demo?' • не сохранён':'');
    const bs=div.querySelectorAll('button'), last=bs[bs.length-1];
    bs[0].onclick=()=>{ if(pickLearn('loadA',bs[0]))return; loadTrack(A,t); }; bs[1].onclick=()=>{ if(pickLearn('loadB',bs[1]))return; loadTrack(B,t); };
    bs[2].onclick=e=>{ e.stopPropagation(); plPick(t,bs[2]); };
    if(inList&&!q){ bs[3].onclick=()=>plMove(LIB.view,t,-1); bs[4].onclick=()=>plMove(LIB.view,t,1); }
    last.textContent=inList?'−':'✕'; last.title=inList?'Убрать из плейлиста (трек останется в библиотеке)':'Удалить из библиотеки'; last.onclick=()=>{ if(inList)plRemove(LIB.view,t); else libRemove(t); };
    div.querySelector('.info').onclick=()=>{ libSel=ix; renderLib(); };
    el.appendChild(div); });
  if(!L.length)el.innerHTML='<p class="note">'+(inList?(q?'В плейлисте нет треков с таким названием.':'Плейлист пуст. Откройте «Все треки» и нажмите ☰+ у трека, или добавьте файлы прямо сюда.'):library.length?'Нет треков с таким названием.':'Нет треков. Нажмите Demo или добавьте MP3/WAV.')+'</p>'; }

/* a file that the library knows (same name, size and date) is not sent to the engine again */
function libKnown(f){ return library.find(t=>t.file&&t.file.name===f.name&&t.file.size===f.size&&t.file.mtime===(f.lastModified||0))||null; }
async function addFiles(files,into){ ac(); if(into===undefined)into=LIB.view; files=[...files];
  /* 12.5: a whole folder may come at once - show how far the work is (several calls may overlap: the counts add up) */
  const ad=LIB.adding||(LIB.adding={done:0,total:0,bad:0,calls:0}); ad.total+=files.length; ad.calls++; renderLib();
  for(const f of files){ try{
      let t=libKnown(f);
      if(t&&!t.missing){ log('Уже в библиотеке (анализ не нужен): '+f.name); }
      else { log('Декодирование: '+f.name+' …'); const buf=await EN.upload(f,true); LIB.analysed++;
        if(t){ t.buffer=buf; t.bpm=buf.bpm||+((buf.tags||{}).bpm)||0; t.name=libNameOf(f.name,buf); t.peaks=null; t.rev=null; t.missing=false; }           // the copy was gone: the file is back
        else { const same=buf.copy&&library.find(x=>x.key===buf.copy);                               // the same sound under another name or date
          if(same){ EN.free(buf); t=same; log('Уже в библиотеке (тот же файл): '+f.name); }
          else t=addTrack(libNameOf(f.name,buf),buf,buf.bpm?0:+((buf.tags||{}).bpm)||0); }
        if(t.buffer===buf){ t.key=buf.copy||null; t.file={name:f.name,size:f.size,mtime:f.lastModified||0}; t.used=++LIB.clock;
          if(!t.key)log('⚠ «'+f.name+'» не сохранён в библиотеке ('+(buf.keepErr||'нет места?')+') — трек доступен до закрытия программы');
          log('Added '+f.name+' — '+(t.bpm||'?')+' BPM'); } }
      if(into)plAdd(into,[t]);
      if(!A.buffer&&!A.pending)loadTrack(A,t); else if(!B.buffer&&!B.pending&&A.track!==t&&A.pending!==t)loadTrack(B,t);
      libTrim(); libSave(); renderLib();
    }catch(e){ ad.bad++; log('Не удалось декодировать '+f.name+': '+(e&&e.message||e)); }
    ad.done++; renderLib(); }
  if(--ad.calls<=0){ if(ad.total>1)log('Добавление закончено: '+(ad.total-ad.bad)+' из '+ad.total+(ad.bad?' (не прочитано: '+ad.bad+')':'')); LIB.adding=null; renderLib(); }
  libDisk(); }

/* ---- the document ---- */
function libDoc(){ return { v:1, budgetMb:LIB.budget, view:LIB.view?LIB.view.name:'',
  tracks:library.filter(t=>t.key).map(t=>({key:t.key,name:t.name,file:t.file,bpm:t.bpm,dur:t.buffer.duration,sr:t.buffer.sampleRate,ch:t.buffer.numberOfChannels,cue:t.buffer.cue||0,peaks:Array.from(t.buffer.peaks||[],v=>Math.round(v*1000)),an:t.buffer.an||0,keyName:t.buffer.key||'',cam:t.buffer.camelot||'',keyConf:t.buffer.keyConf||0,lufs:t.buffer.lufs,peakDb:t.buffer.peakDb,tags:t.buffer.tags||{}})),
  playlists:LIB.lists.map(p=>({name:p.name,tracks:p.tracks.filter(t=>t.key).map(t=>t.key)})) }; }
function libSave(){ if(!LIB.ready)return; clearTimeout(LIB.timer); LIB.timer=setTimeout(libFlush,400); }
function libFlush(){ clearTimeout(LIB.timer); LIB.timer=0; if(!LIB.ready)return Promise.resolve();
  return fetch('/lib/doc',{method:'POST',body:JSON.stringify(libDoc()),keepalive:false}).then(r=>r.json()).then(j=>{ const was=LIB.saveErr; LIB.saveErr=j.ok?'':(j.err||'ошибка'); if(j.ok)LIB.saved++; if(was!==LIB.saveErr){ if(LIB.saveErr)log('⚠ Библиотека не сохранена: '+LIB.saveErr); renderLib(); } },
    e=>{ LIB.saveErr=String(e&&e.message||e); }); }
function libDisk(){ return fetch('/lib/info').then(r=>r.json()).then(j=>{ LIB.disk=j; renderLib(); },()=>{}); }
function libRead(m){ const by=new Map();
  (m.tracks||[]).forEach(x=>{ if(!x||!x.key||by.has(x.key))return; const dur=+x.dur||0, sr=+x.sr||44100;
    const buffer={id:0,duration:dur,sampleRate:sr,numberOfChannels:x.ch||2,length:Math.round(dur*sr),bpm:+x.bpm||0,cue:+x.cue||0,peaks:(x.peaks||[]).map(v=>v/1000),rev:false,an:x.an||0,key:x.keyName||'',camelot:x.cam||'',keyConf:x.keyConf||0,lufs:x.lufs==null?null:x.lufs,peakDb:x.peakDb==null?null:x.peakDb,tags:x.tags||{}};
    const t={name:String(x.name||x.key),buffer,bpm:+x.bpm||0,rev:null,peaks:null,key:x.key,file:x.file||null,used:0,missing:false}; by.set(x.key,t); library.push(t); });
  (m.playlists||[]).forEach(x=>{ if(!x)return; const p={name:plFree(x.name,null),tracks:[]}; (x.tracks||[]).forEach(k=>{ const t=by.get(k); if(t&&!p.tracks.includes(t))p.tracks.push(t); }); LIB.lists.push(p); });
  LIB.view=plByName(m.view||''); if(LIB.BUDGETS.includes(+m.budgetMb))LIB.budget=+m.budgetMb; }
function libInit(){
  $('plSelect').onchange=e=>plShow(e.target.value===''?null:LIB.lists[+e.target.value]);
  $('plNewBtn').onclick=()=>plNewAsk([]);
  $('plNameBtn').onclick=async()=>{ if(!LIB.view)return; const n=await libAsk('Название плейлиста',LIB.view.name,true); if(n!=null&&n.trim())plRename(LIB.view,n); };
  $('plDelBtn').onclick=async()=>{ if(!LIB.view)return; if(await libAsk('Удалить плейлист «'+LIB.view.name+'»? Треки останутся в библиотеке.','',false))plDelete(LIB.view); };
  $('libBudget').onchange=e=>libSetBudget(+e.target.value);
  $('libAnBtn').onclick=()=>libFill();
  /* 12.5: a whole folder. Android: the app shows its folder chooser instead of the file chooser (window.DJM.pickFolder);
     a browser: an input with "webkitdirectory" */
  const AUD=/\.(mp3|wav|flac|ogg|oga|m4a|mp4|aac|aif|aiff)$/i;
  $('folderBtn').onclick=()=>{ if(window.DJM&&DJM.pickFolder){ DJM.pickFolder(); $('fileInput').click(); } else $('folderInput').click(); };
  $('folderInput').onchange=e=>{ const fs=[...e.target.files].filter(f=>AUD.test(f.name)).sort((a,b)=>(a.webkitRelativePath||a.name).localeCompare(b.webkitRelativePath||b.name)); e.target.value='';
    if(!fs.length){ log('В папке нет музыкальных файлов'); return; } log('Папка: файлов '+fs.length); addFiles(fs); };
  document.addEventListener('click',e=>{ const m=$('plPick'); if(!m.hidden&&!m.contains(e.target))m.hidden=true; });
  document.addEventListener('visibilitychange',()=>{ if(document.visibilityState==='hidden'&&LIB.timer)libFlush(); });
  window.addEventListener('pagehide',()=>{ if(LIB.timer)libFlush(); });
  return fetch('/lib/doc').then(r=>r.json()).then(m=>{ try{ if(m&&m.v)libRead(m); }catch(e){ log('⚠ Библиотека не прочитана: '+(e&&e.message||e)); }
      if(library.length||LIB.lists.length)log('Библиотека: '+library.length+' треков, плейлистов: '+LIB.lists.length+'. Анализ взят из памяти, треки декодируются при загрузке в деку.'); },
    e=>log('⚠ Библиотека не прочитана: '+(e&&e.message||e))).then(()=>{ LIB.ready=true; renderLib(); libDisk(); }); }
