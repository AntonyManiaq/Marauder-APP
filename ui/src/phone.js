
/* ================= network MIDI (RTP-MIDI received by the engine) ================= */
const NM=(function(){ let c={}; try{ c=JSON.parse(store.get('djm800net')||'{}')||{}; }catch(e){} return {on:!!c.on,port:+c.port||5004,st:null,seen:0}; })();
function netMidiSend(){ EN.send({t:'net',rtp:{on:NM.on,port:NM.port}}); }
function netMidiSave(){ store.set('djm800net',JSON.stringify({on:NM.on,port:NM.port})); }
function netMidiShow(m){ if(m&&m.rtp)NM.st=m; const el=$('netMidiState'); if(!el)return; const r=NM.st&&NM.st.rtp; el.className='';
  if(!NM.on||!r||!r.on){ if(r&&r.err&&NM.on){ el.className='err'; el.textContent='не запущен: '+r.err; } else el.textContent='выключен — движок ничего не слушает в сети'; return; }
  el.className='on'; const peers=(r.peers||[]).map(p=>p.name||p.addr||p).join(', ');
  el.innerHTML='слушает <b>'+esc(NM.st.ip||'?')+':'+r.port+'</b> как «'+esc(r.name||'')+'»'+(r.mdns?' • виден в сети сам':' • добавьте адрес вручную')+' • '+(peers?'подключены: '+esc(peers):'никто не подключён'); }
function netMidiInit(){
  const sel=$('midiInSelect'); if(sel&&!sel.querySelector('option[value="net"]')){ const o=document.createElement('option'); o.value='net'; o.textContent='Сеть (RTP-MIDI)'; sel.appendChild(o); }
  $('netMidiOn').checked=NM.on; $('netMidiPort').value=NM.port;
  $('netMidiOn').onchange=e=>{ NM.on=e.target.checked; netMidiSave(); netMidiSend(); netMidiShow(); log(NM.on?'Сетевой MIDI: включён, порт '+NM.port:'Сетевой MIDI: выключен'); };
  $('netMidiPort').onchange=e=>{ let p=Math.round(+e.target.value)||5004; p=clamp(p,1024,65534); if(p%2)p--; NM.port=p; e.target.value=p; netMidiSave(); if(NM.on)netMidiSend(); };
  EN.on('net',netMidiShow);
  /* the engine forgets the network part when its panel disconnects: ask again on every (re)connection */
  EN.on('hello',m=>{ if(m.net)netMidiShow(m.net); if(NM.on)netMidiSend(); });
  EN.on('midi',m=>{ const src={id:'net',name:m.src||'RTP-MIDI'}; if(!NM.seen++){ log('MIDI по сети: '+src.name); $('midiInLabel').textContent=src.name; } (m.l||[]).forEach(b=>{ try{ handleMidi({data:b,target:src}); }catch(e){ console.error(e); } }); });
  if(EN.hello){ if(EN.hello.net)netMidiShow(EN.hello.net); if(NM.on)netMidiSend(); } else netMidiShow();
}
safe(netMidiInit,'net-midi');

/* ================= phone / tablet mode =================
   Touch screens too small for the whole rig: a bar on top switches between deck A, the mixer and deck B, shows one, two or
   three of them as large as the screen allows, and moves library / devices / settings into a sheet.
   ?phone=1 forces the mode, ?phone=0 forbids it; the Android app opens the panel with ?phone=1. */
const PH=(function(){
  const q=new URLSearchParams(location.search).get('phone'), android=!!window.DJM;
  const small=Math.min(screen.width,screen.height)<820&&window.matchMedia&&matchMedia('(pointer:coarse)').matches;
  return {on:q==='1'||(q!=='0'&&(android||small)), android, cur:store.get('djm800face')||'A', n:+store.get('djm800faces')||0, s:1, shown:[]};
})();
function phUnits(){ return {A:$('unitA'),M:$('unitM'),B:$('unitB')}; }
function phPick(n){ if(n>=3)return ['A','M','B']; if(n===2)return PH.cur==='B'?['M','B']:['A','M']; return [PH.cur]; }
function phScale(list,W,H){ const u=phUnits(), ws=list.map(k=>560), hs=list.map(k=>u[k].offsetHeight||800), g=12*(list.length-1);
  const row=Math.min(W/(ws.reduce((a,b)=>a+b,0)+g),H/Math.max.apply(null,hs)), col=Math.min(W/560,H/(hs.reduce((a,b)=>a+b,0)+g));
  return col>row*1.02?{s:col,col:true,w:560,h:hs.reduce((a,b)=>a+b,0)+g}:{s:row,col:false,w:ws.reduce((a,b)=>a+b,0)+g,h:Math.max.apply(null,hs)}; }
function phFit(){ const wrap=$('rigWrap'), rig=$('rig'), W=wrap.clientWidth, H=wrap.clientHeight; if(!W||!H)return; fitW=W; const u=phUnits();
  Object.values(u).forEach(x=>x.classList.remove('phHide'));
  /* how many faces: the user's choice; else every face that costs no size (a phone held sideways: the height is the limit),
     else as many as stay comfortably large (the same rule as the remote page) */
  let n=PH.n; if(!n){ const s1=phScale([PH.cur],W,H).s, s3=phScale(['A','M','B'],W,H).s, s2=phScale(['A','M'],W,H).s;
    n=(s3>=s1*0.98||(Math.min(W,H)>=600&&s3>=0.58))?3:(s2>=s1*0.98||s2>=0.7)?2:1; }
  const list=phPick(n), f=phScale(list,W,H); PH.shown=list; PH.s=f.s;
  Object.keys(u).forEach(k=>u[k].classList.toggle('phHide',list.indexOf(k)<0));
  rig.classList.remove('narrow'); rig.classList.toggle('col',f.col); rig.style.width=f.w+'px'; rig.style.transform='scale('+f.s+')';
  rig.style.left=Math.max(0,(W-f.w*f.s)/2)+'px'; rig.style.top=Math.max(0,(H-f.h*f.s)/2)+'px';
  ['A','M','B'].forEach(k=>$('ph'+k).classList.toggle('on',list.indexOf(k)>=0)); $('phN').textContent='▦ '+list.length; }
function phFace(k){ if(document.body.classList.contains('sheet'))phSheet(false); PH.cur=k; store.set('djm800face',k); phFit(); }
function phCount(){ const cur=PH.shown.length||1, n=cur>=3?1:cur+1; PH.n=n; store.set('djm800faces',String(n)); if(n===2&&PH.cur==='M')PH.cur='A'; phFit(); }
function phSheet(v){ const b=document.body; const on=v===undefined?!b.classList.contains('sheet'):!!v; b.classList.toggle('sheet',on); $('phMenu').classList.toggle('on',on); if(!on)requestAnimationFrame(phFit); }
function phState(){ const el=$('phState'); if(!el)return; const s=asio.state||{}; el.classList.toggle('run',!!s.running);
  el.textContent=s.running?(Math.round(s.sr/100)/10+' кГц • '+(Math.round(((s.outLatency||0)+(s.inLatency||0))*10000)/10)+' мс'):(asio.err?'✖ нет звука':'■ звук остановлен'); }
function phInit(){
  if(!PH.on)return; const b=document.body; b.classList.add('phone'); if(PH.android)b.classList.add('android');
  const vp=document.querySelector('meta[name=viewport]'); if(vp)vp.content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no,viewport-fit=cover';
  const bar=document.createElement('div'); bar.id='phBar';
  bar.innerHTML='<button id="phA">A</button><button id="phM">MIX</button><button id="phB">B</button><button id="phN" title="Сколько приборов на экране">▦</button><span class="sp"></span><span id="phState"></span><button id="phRec" class="rec">●</button><button id="phMenu">☰</button>';
  b.appendChild(bar);
  $('phA').onclick=()=>phFace('A'); $('phM').onclick=()=>phFace('M'); $('phB').onclick=()=>phFace('B'); $('phN').onclick=phCount; $('phMenu').onclick=()=>phSheet();
  $('phRec').onclick=()=>$('recBtn').click();
  /* the buttons of the hidden top bar move into the sheet */
  const tools=document.createElement('div'); tools.id='phTools'; ['demoTop','testBtn','learnBtn','recBtn'].forEach(id=>{ const x=$(id); if(x)tools.appendChild(x); });
  if(PH.android){ const m=document.createElement('button'); m.className='sbtn'; m.id='phHome'; m.textContent='⏏ В меню приложения'; m.onclick=()=>{ try{ window.DJM.menu(); }catch(e){} }; tools.appendChild(m); }
  const bottom=document.querySelector('.bottom'); bottom.insertBefore(tools,bottom.firstChild); tools.style.gridColumn='1 / -1';
  new MutationObserver(()=>$('phRec').classList.toggle('on',$('recBtn').classList.contains('on'))).observe($('recBtn'),{attributes:true,attributeFilter:['class']});
  fit=phFit; addEventListener('resize',()=>requestAnimationFrame(phFit)); addEventListener('orientationchange',()=>setTimeout(phFit,250));
  EN.on('state',phState); EN.on('start',phState); EN.on('stop',phState); EN.on('hello',phState); setInterval(phState,1000);
  /* Android: the back key closes the sheet first; a new or removed sound device refreshes the list; an input needs the microphone permission */
  window.onAndroidBack=()=>{ if(b.classList.contains('sheet')){ phSheet(false); return true; } return false; };
  window.onAndroidDevices=()=>{ if(asio.state&&asio.state.running){ log('Звуковые устройства изменились. Чтобы выбрать новое: Devices → «Стоп», затем «↻ Устройства».'); EN.send({t:'devs'}); } else EN.send({t:'devs',rescan:true}); };
  window.onAndroidMic=ok=>{ if(ok){ log('Микрофон разрешён.'); if(asio.state&&asio.state.running)devStart(); } else log('⚠ Нет разрешения «Микрофон»: входы в микшер будут молчать.'); };
  if(PH.android)['asioIn3','asioIn4','asioInMic'].forEach(id=>{ const x=$(id); if(x)x.addEventListener('change',e=>{ if(e.target.value){ try{ window.DJM.askMic(); }catch(_){} } }); });
  phFit(); setTimeout(phFit,300); phState();
}
safe(phInit,'phone');
