/* ================= record (the engine writes a WAV file) ================= */
let recOn=false, recT0=0, recName='';
function toggleRec(){ if(recOn){ EN.send({t:'rec',on:false}); return; }
  const src=$('recSourceSelect').value; smooth(G.recMaster.gain,src==='mic'?0:1,0.005); smooth(G.recMic.gain,src==='mic'?1:0,0.005);
  AS.bits=+$('recBits').value||16; devSave();
  const d=new Date(), p=n=>String(n).padStart(2,'0');
  EN.send({t:'rec',on:true,bits:AS.bits,stamp:d.getFullYear()+'-'+p(d.getMonth()+1)+'-'+p(d.getDate())+'_'+p(d.getHours())+'-'+p(d.getMinutes())+'-'+p(d.getSeconds())});
  if(!asio.state.running)log('⚠ Вывод звука не запущен (Devices → Старт) — в запись попадёт тишина'); }
function recBtnUpd(){ const b=$('recBtn'); setTxt(b,recOn?'■ STOP '+fmt((performance.now()-recT0)/1000):'● REC'); setCls(b,'on',recOn); }
function renderRecs(m){ const el=$('recordings'); el.innerHTML=''; $('recInfo').textContent='Папка записей: '+m.dir;
  if(!m.files.length){ el.innerHTML='<p class="note">Записей пока нет. Нажмите ● REC вверху.</p>'; return; }
  m.files.forEach(f=>{ const div=document.createElement('div'); div.className='libItem'; const cur=recOn&&f.name===recName, url='/rec/'+encodeURIComponent(f.name);
    div.innerHTML='<div class="info"><div class="name"></div><div class="meta"></div></div>'+(cur?'<span class="note">идёт запись…</span>':'<audio controls preload="none" src="'+url+'" style="max-width:240px;height:30px"></audio><a class="sbtn blue" href="'+url+'?dl=1" download title="Сохранить копию">⬇</a><button class="sbtn" title="Удалить файл">✕</button>');
    div.querySelector('.name').textContent=f.name; div.querySelector('.meta').textContent=(f.size/1048576).toFixed(1)+' МБ • '+new Date(f.mtime*1000).toLocaleString();
    const del=div.querySelector('button'); if(del)del.onclick=()=>{ if(confirm('Удалить файл '+f.name+'?'))EN.send({t:'recdel',name:f.name}); };
    el.appendChild(div); }); }
EN.on('rec',m=>{ const was=recOn; recOn=!!m.on;
  if(m.on){ recT0=performance.now(); recName=m.name; log('⏺ Запись: '+m.name+' • '+m.sr+' Гц, '+m.bits+' бит • '+m.dir); EN.send({t:'recs'}); }
  else { if(m.name)log('⏺ Запись сохранена: '+m.name+' — '+fmt(m.sec||0)+', '+((m.size||0)/1048576).toFixed(1)+' МБ'+(m.why?' ('+m.why+')':'')+' — вкладка Recordings'); if(m.err)log('Record error: '+m.err); else if(was&&!m.name)log('⏺ Запись остановлена'); }
  recBtnUpd(); });
EN.on('recs',renderRecs);

/* ================= devices (native engine) =================
   The engine opens the driver itself (ASIO / WASAPI / DirectSound / MME): two stereo outputs with level and delay,
   inputs of the interface -> CH3 / CH4 / MIC of the on-screen mixer. Nothing goes through the browser any more. */
let micStream=false;   // true while a microphone input is open (the name is kept from the browser version)
const DEV_KEY='djm800-rs-dev-v1';
const DEV_DEF=()=>({api:'',dev:'',dev2:'',rate:0,buf:0,target:30,o1:{src:'master',ch:'0,1',lvl:100,dly:0},o2:{src:'cue',ch:'2,3',lvl:100,dly:0},auto:true,in3:'',in4:'',mic:'',bits:16});
let AS=DEV_DEF(); const DEV_FIRST=!store.get(DEV_KEY);
try{ const s=JSON.parse(store.get(DEV_KEY)||'null'); if(s&&typeof s==='object'){ AS=Object.assign(DEV_DEF(),s); AS.o1=Object.assign(DEV_DEF().o1,s.o1||{}); AS.o2=Object.assign(DEV_DEF().o2,s.o2||{}); } }catch(e){ AS=DEV_DEF(); }
const devSave=()=>store.set(DEV_KEY,JSON.stringify(AS));
const asio={devs:[],apis:[],state:{running:false},starting:false,got:false,lib:null,libVersion:'',log:[],err:'',warn:[],timer:0,autoDone:false};
const ASIO_SRC={master:{t:'MASTER',node:()=>G.bal},cue:{t:'CUE/наушники',node:()=>G.hpLevel},deckA:{t:'DECK A',node:()=>A.line},deckB:{t:'DECK B',node:()=>B.line}};
const ASIO_MODES={mix:['master','cue'],ext:['deckA','deckB'],booth:['master','master']};
const ASIO_MODE_NOTE={mix:'Выход 1 — на усилитель / колонки, выход 2 — в наушники (кнопки CUE и ручки HEADPHONES на экранном микшере).',
  ext:'Каждая дека идёт на свой вход настоящего микшера: CDJ A → CH1, CDJ B → CH2. Экранные EQ, фейдеры, кроссфейдер и эффекты на эти выходы не влияют — сводите на DJM-800.',
  booth:'Один и тот же мастер-микс на двух выходах (зал + вторая зона или рекордер). Уровень и задержка каждого выхода — своими ползунками.',
  custom:'Источник каждого выхода выбран вручную.'};
const API_ORDER=[3,13,1,2,11,-100], API_ASIO=3, API_NULL=-100;
const apiLabel=n=>({'ASIO':'ASIO','Windows WASAPI':'WASAPI','Windows DirectSound':'DirectX (DirectSound)','MME':'MME','Windows WDM-KS':'WDM-KS'})[n]||n;
const asioLvlDb=v=>(v-100)*0.4, asioLvlGain=v=>v<=0?0:Math.pow(10,asioLvlDb(v)/20);
function asioModeOf(){ for(const k in ASIO_MODES){ if(ASIO_MODES[k][0]===AS.o1.src&&ASIO_MODES[k][1]===AS.o2.src)return k; } return 'custom'; }
/* signal path of the two outputs: source tap -> delay -> level -> device output */
const OUTS=[0,1].map(k=>{ const o={sel:gain(1),dly:ctx.createDelay(1.05),lvl:gain(1),node:EN.node('out',k),cur:null}; o.sel.connect(o.dly); o.dly.connect(o.lvl); o.lvl.connect(o.node); return o; });
const INS=[EN.node('in',0),EN.node('in',1),EN.node('in',2)]; INS[0].connect(X3.line); INS[1].connect(X4.line); INS[2].connect(G.micIn);
function asioRoute(){ [AS.o1,AS.o2].forEach((o,k)=>{ const O=OUTS[k], want=o.src&&ASIO_SRC[o.src]?o.src:null;
  if(O.cur!==want){ if(O.cur)ASIO_SRC[O.cur].node().disconnect(O.sel); if(want)ASIO_SRC[want].node().connect(O.sel); O.cur=want; }
  smooth(O.lvl.gain,asioLvlGain(o.lvl),0.02); smooth(O.dly.delayTime,clamp((o.dly||0)/1000,0,1),0.03); }); }
function asioStatus(html,cls){ const el=$('asioStatus'); el.innerHTML=html; el.style.color=cls==='err'?'#ff6b6b':cls==='ok'?'#7ee08a':''; }
const esc=s=>String(s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'})[c]);
const devMain=()=>asio.devs.find(d=>d.api===AS.api&&d.name===AS.dev&&d.outs>0)||null;
const devByKey=(key,out)=>{ const i=key.indexOf('::'); if(i<0)return null; const api=key.slice(0,i), name=key.slice(i+2); return asio.devs.find(d=>d.api===api&&d.name===name&&(out?d.outs>0:d.ins>0))||null; };
const isAsioLike=d=>!!d&&(d.apiType===API_ASIO||d.apiType===API_NULL);
/* API from which a second device (other output, separate inputs) is taken: the same API, or WASAPI next to ASIO */
function auxApi(){ const m=devMain(); if(m&&!isAsioLike(m))return m.api; for(const t of [13,1,2]){ const a=asio.apis.find(x=>x.type===t&&asio.devs.some(d=>d.api===x.name)); if(a)return a.name; } return null; }
function fillOpts(sel,opts,val){ sel.innerHTML=''; opts.forEach(o=>{ const e=document.createElement('option'); e.value=o[0]; e.textContent=o[1]; sel.appendChild(e); }); sel.value=val; if(sel.value!==val){ if(val){ const e=document.createElement('option'); e.value=val; e.textContent='⚠ нет в системе: '+val.replace(/^.*::/,''); sel.appendChild(e); sel.value=val; } else sel.selectedIndex=0; } }
function chPairs(n,names,pre){ const o=[]; if(n===1)o.push(['0,0',pre+' 1 (моно)']); for(let i=0;i+1<n;i+=2){ const nm=names&&names[i]?' — '+names[i]:''; o.push([i+','+(i+1),pre+' '+(i+1)+'/'+(i+2)+nm]); } return o; }
function inOpts(){ const o=[['','— выключен —']], m=devMain();
  if(isAsioLike(m)&&m.ins>0){ for(let i=0;i+1<m.ins;i+=2)o.push(['@|'+i+','+(i+1),'IN '+(i+1)+'/'+(i+2)+' (стерео)'+(m.inNames&&m.inNames[i]?' — '+m.inNames[i]:'')]); for(let i=0;i<m.ins;i++)o.push(['@|'+i+','+i,'IN '+(i+1)+' (моно)'+(m.inNames&&m.inNames[i]?' — '+m.inNames[i]:'')]); }
  const a=auxApi(); if(a)asio.devs.filter(d=>d.api===a&&d.ins>0).forEach(d=>o.push([d.api+'::'+d.name+'|'+(d.ins>=2?'0,1':'0,0'),'['+apiLabel(d.api)+'] '+d.name+(d.ins>=2?' (стерео)':' (моно)')]));
  return o; }
function inSel(v){ if(!v)return null; const i=v.lastIndexOf('|'); if(i<0)return null; const key=v.slice(0,i), ch=v.slice(i+1).split(',').map(Number); const d=key==='@'?devMain():devByKey(key,false); if(!d||!(ch[0]>=0))return null; if(key==='@'&&!isAsioLike(d))return null; return {dev:d.i,ch:[ch[0],ch.length>1?ch[1]:ch[0]]}; }
function devUi(){
  const apis=asio.apis.filter(a=>asio.devs.some(d=>d.api===a.name&&d.outs>0)).sort((a,b)=>API_ORDER.indexOf(a.type)-API_ORDER.indexOf(b.type));
  if(!apis.length){ fillOpts($('asioApi'),[['','— нет устройств —']],''); fillOpts($('asioDevSel'),[['','— нет устройств —']],''); }
  else {
    if(!apis.some(a=>a.name===AS.api)&&(DEV_FIRST||!AS.api)){ AS.api=apis[0].name; AS.dev=''; }
    fillOpts($('asioApi'),apis.map(a=>[a.name,apiLabel(a.name)]),AS.api);
    const outs=asio.devs.filter(d=>d.api===AS.api&&d.outs>0);
    if(!AS.dev&&outs.length){ const a=apis.find(x=>x.name===AS.api), def=a?outs.find(d=>d.i===a.defOut):null; AS.dev=(def||outs[0]).name; }
    fillOpts($('asioDevSel'),outs.map(d=>[d.name,d.name+' — '+d.outs+' вых.'+(d.ins?' / '+d.ins+' вх.':'')]),AS.dev);
  }
  const m=devMain(), aa=auxApi();
  fillOpts($('asioCh1'),m?chPairs(m.outs,m.outNames,'OUT'):[['0,1','OUT 1/2']],AS.o1.ch);
  fillOpts($('asioDev2'),[['','— то же устройство, что у выхода 1 —']].concat(aa?asio.devs.filter(d=>d.api===aa&&d.outs>0&&d!==m).map(d=>[d.api+'::'+d.name,'['+apiLabel(d.api)+'] '+d.name]):[]),AS.dev2);
  const d2=AS.dev2?devByKey(AS.dev2,true):m;
  fillOpts($('asioCh2'),d2?chPairs(d2.outs,d2.outNames,'OUT'):[['2,3','OUT 3/4']],AS.o2.ch);
  const io=inOpts(); fillOpts($('asioIn3'),io,AS.in3); fillOpts($('asioIn4'),io,AS.in4); fillOpts($('asioInMic'),io,AS.mic);
  const bufs=[['0','Как в драйвере']]; [32,64,128,256,512,1024,2048,4096].forEach(n=>{ if(!m||!m.asio||(n>=m.asio.min&&n<=m.asio.max))bufs.push([String(n),n+(m&&m.asio&&m.asio.pref===n?' (выбор драйвера)':'')]); });
  fillOpts($('asioBuf'),bufs,String(AS.buf||0));
  const setSel=(id,v,def)=>{ const s=$(id); s.value=String(v); if(s.value!==String(v))s.value=def; };
  setSel('asioRate',AS.rate,'0'); setSel('asioTarget',AS.target,'30'); setSel('asioSrc1',AS.o1.src,'master'); setSel('asioSrc2',AS.o2.src,''); setSel('recBits',AS.bits,'16');
  $('asioRate').options[0].textContent='Как у устройства'+(m?' ('+Math.round(m.sr)+' Гц)':'');
  [1,2].forEach(k=>{ const o=AS['o'+k]; o.dly=clamp(Math.round(Number(o.dly)||0),0,1000); $('asioLvl'+k).value=o.lvl; $('asioLvlV'+k).textContent=o.lvl<=0?'−∞':(asioLvlDb(o.lvl)>-0.05?'0':asioLvlDb(o.lvl).toFixed(0))+' dB';
    $('asioDly'+k).value=o.dly; if(document.activeElement!==$('asioDlyN'+k))$('asioDlyN'+k).value=o.dly; });
  $('asioAuto').checked=!!AS.auto; const md=asioModeOf(); $('asioMode').value=md; $('asioModeNote').textContent=ASIO_MODE_NOTE[md];
  $('asioPanel').style.display=m&&m.apiType===API_ASIO?'':'none';
  $('asioDrvInfo').textContent=m?(m.asio?'буфер драйвера: '+m.asio.min+'…'+m.asio.max+', предпочитает '+m.asio.pref+' сэмплов • ':'')+'частота по умолчанию '+Math.round(m.sr)+' Гц':'';
  $('asioInNote').textContent=isAsioLike(m)?(m.ins?'Входы интерфейса идут в микшер прямо в драйвере: задержка = буфер входа + буфер выхода.':'У этого ASIO-устройства нет входов.'):'В этом режиме вход — отдельное устройство Windows со своим буфером (задержка больше). Для игры «с пластинки» выберите режим ASIO.';
  devState();
}
function devState(){ const s=asio.state, st=EN.stats;
  micStream=!!(s.running&&s.ins&&s.ins[2]);
  $('audioOutLabel').textContent=s.running?s.device+' • '+Math.round(s.sr)+' Гц':'нет вывода';
  if(!EN.open)asioStatus('Нет связи со звуковым движком.','err');
  else if(asio.starting)asioStatus('⏳ Запуск драйвера…');
  else if(s.running){ const two=s.aux&&s.aux.length, o2=s.outs&&s.outs[1];
    asioStatus('▶ <b>'+esc(apiLabel(s.api))+'</b> работает: '+esc(s.device)+' • '+Math.round(s.sr)+' Гц'+(s.block?' • буфер '+s.block:'')+' • ВЫХОД 1: '+ASIO_SRC[AS.o1.src||'master'].t+(o2&&AS.o2.src?' • ВЫХОД 2: '+ASIO_SRC[AS.o2.src].t:'')+(two?' • доп. устройств: '+s.aux.length:'')+(asio.warn.length?'<br>⚠ '+asio.warn.map(esc).join('<br>⚠ '):''),asio.warn.length?'':'ok'); }
  else if(asio.err)asioStatus('✖ '+esc(asio.err),'err');
  else if(!asio.got)asioStatus('Поиск звуковых устройств…');
  else if(!asio.lib&&!asio.devs.length)asioStatus('✖ Не загрузилась библиотека звуковых драйверов (libportaudio64bit-asio.dll должна лежать рядом с DJM800.exe). '+esc((asio.log||[]).join('; ')),'err');
  else asioStatus('■ Вывод остановлен. Выберите устройство и нажмите «Старт».');
  if(s.running){ const ms=x=>(x*1000).toFixed(1), am=(st&&st.auxMs)||[], aux=s.aux||[];
    // an input that comes from another device adds the delay of that device and of the link between the two clocks
    let inLat=0, anyIn=false; (s.ins||[]).forEach((on,k)=>{ if(!on)return; anyIn=true; const a=aux.find(x=>x.ins&&x.ins.indexOf(k)>=0); inLat=Math.max(inLat,a?(a.inLatency||0)+(am[2+k]||0)/1000:(s.inLatency||0)); });
    let t='Выход: задержка драйвера '+ms(s.outLatency||0)+' мс'+(anyIn?' • вход '+ms(inLat)+' мс • сквозная CH3 / CH4 / MIC ≈ '+ms(inLat+(s.outLatency||0))+' мс':'');
    if(st)t+='\nНагрузка звукового потока: '+Math.round((st.load||0)*100)+' % • срывов буфера: '+(st.xr||0)+(s.aux&&s.aux.length?' • подстроек второго устройства: '+(st.slips||0):'')+' • узлов графа: '+st.nodes;
    aux.forEach(a=>{ t+='\nДоп. устройство «'+a.device+'»: '+Math.round(a.sr)+' Гц'+(a.out!=null?', выход '+(a.out+1)+' — задержка ≈ '+ms((a.outLatency||0)+(am[a.out]||0)/1000)+' мс (в связке '+(am[a.out]||0).toFixed(0)+' мс)':'')+(a.ins&&a.ins.length?', входы → '+a.ins.map(k=>['CH3','CH4','MIC'][k]+' (в связке '+(am[2+k]||0).toFixed(0)+' мс)').join(', '):''); });
    $('asioStats').textContent=t; }
  else $('asioStats').textContent='—';
}
function devStartMsg(){ const m=devMain(); if(!m)return {err:'устройство выхода 1 не выбрано или отключено'};
  const pair=s=>{ const c=String(s).split(',').map(Number); return [c[0]|0,c.length>1?c[1]|0:c[0]|0]; };
  const msg={t:'start',rate:+AS.rate||0,block:+AS.buf||0,auxMs:+AS.target||30,outs:[{dev:m.i,ch:pair(AS.o1.ch)},null],ins:[inSel(AS.in3),inSel(AS.in4),inSel(AS.mic)]}; let note='';
  if(AS.o2.src){ const d2=AS.dev2?devByKey(AS.dev2,true):m, c2=pair(AS.o2.ch);
    if(!d2)note='выход 2: устройство не найдено';
    else if(d2===m&&c2[0]===msg.outs[0].ch[0]&&c2[1]===msg.outs[0].ch[1])note='выход 2 выключен: выбраны те же каналы, что у выхода 1';
    else if(Math.max(c2[0],c2[1])>=d2.outs)note='выход 2 выключен: у «'+d2.name+'» только '+d2.outs+' вых. канала';
    else msg.outs[1]={dev:d2.i,ch:c2}; }
  return {msg,note}; }
function devStart(){ if(!EN.open)return; const r=devStartMsg(); asio.err=''; asio.warn=[];
  if(r.err){ asio.err=r.err; devState(); return; }
  asio.note=r.note; asio.starting=true; devState(); asioRoute(); EN.send(r.msg); }
function devStop(){ if(EN.open){ asio.err=''; EN.send({t:'stop'}); } }
function devRestartSoon(){ devSave(); devUi(); if(asio.state.running||asio.starting){ clearTimeout(asio.timer); asio.timer=setTimeout(devStart,180); } }
function asioTest(k){ const O=OUTS[k-1], o=ctx.createOscillator(), g=gain(0), t=ctx.currentTime; o.frequency.value=k===1?880:660; g.gain.setValueAtTime(0,t); g.gain.linearRampToValueAtTime(0.3,t+0.02); g.gain.linearRampToValueAtTime(0.3,t+0.6); g.gain.linearRampToValueAtTime(0,t+0.7);
  o.connect(g); g.connect(O.lvl); o.start(); o.stop(t+0.75); setTimeout(()=>{ try{ g.disconnect(); }catch(e){} },900);
  log('🔔 Тест выхода '+k+(asio.state.running?'':' — вывод не запущен, звука не будет')); }
function micEnable(){ if(micStream)return; if(!AS.mic){ log('🎤 Микрофон: выберите вход в Devices → «MIC ← ВХОД» и нажмите «Старт»'); return; } if(!asio.state.running&&!asio.starting)devStart(); }
function micDisable(){ if(sws.micSw&&mix.micMode!==0)sws.micSw.set(0); }
function testTone(f){ const o=ctx.createOscillator(), g=gain(0), t=ctx.currentTime; o.frequency.value=f||880; g.gain.setValueAtTime(0,t); g.gain.linearRampToValueAtTime(0.25,t+0.02); g.gain.linearRampToValueAtTime(0,t+0.45); o.connect(g); g.connect(G.bal); o.start(); o.stop(t+0.5); setTimeout(()=>{ try{ g.disconnect(); }catch(e){} },700); if(!asio.state.running)log('⚠ Вывод звука не запущен — Devices → Старт'); }
function devDiag(){ const rep={app:document.title,engine:EN.hello,state:asio.state,settings:AS,stats:EN.stats,library:asio.lib,libraryVersion:asio.libVersion,libraryLog:asio.log,lastError:asio.err,warnings:asio.warn,apis:asio.apis,devices:asio.devs,browser:navigator.userAgent,time:new Date().toISOString()};
  const txt=JSON.stringify(rep,null,1), ta=$('asioDiag'); ta.style.display='block'; ta.value=txt; ta.select();
  (navigator.clipboard&&navigator.clipboard.writeText?navigator.clipboard.writeText(txt):Promise.reject()).then(()=>log('📋 Диагностика скопирована в буфер обмена')).catch(()=>{ try{ document.execCommand('copy'); log('📋 Диагностика скопирована'); }catch(e){ log('📋 Диагностика показана в поле — скопируйте вручную'); } }); }
function devInitUi(){
  const ch=(id,fn)=>$(id).addEventListener('change',e=>{ fn(e.target.value); devRestartSoon(); });
  ch('asioApi',v=>{ AS.api=v; AS.dev=''; AS.dev2=''; AS.o1.ch='0,1'; AS.o2.ch='2,3'; AS.in3=AS.in4=AS.mic=''; AS.buf=0; });
  ch('asioDevSel',v=>{ AS.dev=v; AS.o1.ch='0,1'; AS.o2.ch='2,3'; AS.in3=AS.in4=AS.mic=''; AS.buf=0; if(AS.dev2&&!devByKey(AS.dev2,true))AS.dev2=''; });
  ch('asioRate',v=>{ AS.rate=+v||0; }); ch('asioBuf',v=>{ AS.buf=+v||0; }); ch('asioTarget',v=>{ AS.target=+v||30; });
  ch('asioCh1',v=>{ AS.o1.ch=v; }); ch('asioCh2',v=>{ AS.o2.ch=v; }); ch('asioDev2',v=>{ AS.dev2=v; AS.o2.ch=v?'0,1':'2,3'; });
  ch('asioIn3',v=>{ AS.in3=v; }); ch('asioIn4',v=>{ AS.in4=v; }); ch('asioInMic',v=>{ AS.mic=v; });
  [1,2].forEach(k=>{   // AS is replaced by «Сброс настроек»: always look the output up again
    $('asioSrc'+k).addEventListener('change',e=>{ const o=AS['o'+k], had=!!o.src; o.src=e.target.value; devSave(); asioRoute(); devUi(); if(k===2&&had!==!!o.src&&asio.state.running)devRestartSoon(); });
    $('asioLvl'+k).addEventListener('input',e=>{ AS['o'+k].lvl=+e.target.value; devSave(); asioRoute(); devUi(); });
    const dly=v=>{ AS['o'+k].dly=clamp(Math.round(+v||0),0,1000); devSave(); asioRoute(); devUi(); };
    $('asioDly'+k).addEventListener('input',e=>dly(e.target.value)); $('asioDlyN'+k).addEventListener('change',e=>dly(e.target.value));
    $('asioTest'+k).onclick=()=>asioTest(k); });
  $('asioMode').addEventListener('change',e=>{ const m=ASIO_MODES[e.target.value]; if(m){ const had=!!AS.o2.src; AS.o1.src=m[0]; AS.o2.src=m[1]; devSave(); asioRoute(); devUi(); if(!had&&asio.state.running)devRestartSoon(); } else devUi(); });
  $('asioAuto').addEventListener('change',e=>{ AS.auto=e.target.checked; devSave(); });
  $('asioStart').onclick=()=>{ devSave(); devStart(); }; $('asioStop').onclick=devStop;
  $('asioRefresh').onclick=()=>{ if(asio.state.running)log('Список устройств обновлён без пересканирования: чтобы увидеть только что подключённое устройство, нажмите «Стоп», затем «↻ Устройства»'); EN.send({t:'devs',rescan:!asio.state.running}); };
  $('asioPanel').onclick=()=>{ const m=devMain(); if(m)EN.send({t:'panel',dev:m.i}); };
  $('asioReset').onclick=()=>{ if(!confirm('Вернуть настройки звука по умолчанию?'))return; const run=asio.state.running; AS=DEV_DEF(); devSave(); asioRoute(); devUi(); if(run)devStart(); };
  $('asioDiagBtn').onclick=devDiag;
  $('recDirBtn').onclick=()=>EN.send({t:'recdir'}); $('recBits').addEventListener('change',e=>{ AS.bits=+e.target.value||16; devSave(); });
  asioRoute(); devUi();
}
EN.on('hello',m=>{ asio.state=m.state||{running:false}; asio.got=false; EN.send({t:'devs'}); EN.send({t:'recs'}); log('Звуковой движок '+m.version+' подключён'); });
EN.on('devs',m=>{ asio.devs=m.devs||[]; asio.apis=m.apis||[]; asio.lib=m.lib; asio.libVersion=m.libVersion; asio.log=m.log||[]; if(m.state)asio.state=m.state; asio.got=true; devUi();
  if(!asio.autoDone){ asio.autoDone=true; log('Звуковые устройства: '+asio.devs.length+(m.lib?' ('+m.lib+')':'')); if(AS.auto&&!asio.state.running&&devMain())devStart(); } });
EN.on('state',m=>{ asio.starting=false; asio.state=m.state||{running:false}; asio.err=m.ok?'':(m.err||'ошибка запуска'); asio.warn=(asio.state.warn||[]).concat(asio.note&&asio.state.running?[asio.note]:[]);
  if(m.ok&&asio.state.running)log('▶ Звук: '+apiLabel(asio.state.api)+' • '+asio.state.device+' • '+Math.round(asio.state.sr)+' Гц'); else if(!m.ok)log('✖ Звук: '+asio.err); else log('■ Вывод остановлен');
  asio.warn.forEach(w=>log('⚠ '+w)); devUi(); });
EN.on('panel',m=>{ if(m.err)log('⚙ '+m.err); });
EN.on('err',m=>log('Движок: '+m.msg));
EN.on('close',()=>devState());
let devTick=0;
EN.on('m',m=>{ const w=(id,v)=>{ const el=$(id); if(el)el.style.width=clamp((20*Math.log10(Math.max(v,1e-5))+48)/48*100,0,100)+'%'; };
  w('asioPk1',m.out[0]); w('asioPk2',m.out[1]); w('asioInPk3',m.in[0]); w('asioInPk4',m.in[1]); w('asioInPkMic',m.in[2]);
  if(++devTick%25===0){ devState(); if(recOn)recBtnUpd(); } });
