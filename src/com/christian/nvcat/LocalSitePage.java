package com.christian.nvcat;

// v1.12-teste: pagina unica do site local servida pelo
// LocalSiteServer (login por senha + timeline das
// gravacoes LOCAIS). Sem framework, sem recurso externo:
// funciona em qualquer navegador da rede de casa.
final class LocalSitePage {
    private LocalSitePage() {}

    static final String HTML =
            "<!DOCTYPE html>" + "\n" +
            "<html lang=\"pt-BR\">" + "\n" +
            "<head>" + "\n" +
            "<meta charset=\"utf-8\">" + "\n" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" + "\n" +
            "<title>NV-CAT · Site local</title>" + "\n" +
            "<style>" + "\n" +
            "*{box-sizing:border-box}body{margin:0;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:#0d1424;color:#eef3fa}" + "\n" +
            ".wrap{max-width:980px;margin:0 auto;padding:14px}" + "\n" +
            "h1{font-size:20px;margin:4px 0 2px}.sub{color:#a8bad0;font-size:13px;margin-bottom:12px}" + "\n" +
            ".card{background:#1b2740;border:1px solid #2c3d5f;border-radius:16px;padding:14px;margin-bottom:12px}" + "\n" +
            "video{width:100%;aspect-ratio:16/9;background:#000;border-radius:12px;display:block}" + "\n" +
            ".row{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin-top:10px}" + "\n" +
            "button,select,input[type=date],input[type=password]{background:#24365a;color:#eef3fa;border:1px solid #3a5484;border-radius:999px;padding:8px 14px;font-size:14px;min-height:38px}" + "\n" +
            "button.on{background:#eef3fa;color:#14213c;font-weight:700}" + "\n" +
            "button:active{transform:scale(.97)}" + "\n" +
            "label{font-size:13px;color:#a8bad0}" + "\n" +
            "#tl{position:relative;height:64px;background:#101b31;border:1px solid #2c3d5f;border-radius:12px;margin-top:10px;overflow:hidden;touch-action:none;cursor:pointer}" + "\n" +
            ".seg{position:absolute;top:18px;height:30px;background:#3b82f6;border-radius:3px;min-width:2px}" + "\n" +
            ".tick{position:absolute;top:0;width:1px;height:12px;background:#5b739c}" + "\n" +
            ".ticklab{position:absolute;top:1px;font-size:10px;color:#8fa6c4;transform:translateX(2px);white-space:nowrap}" + "\n" +
            "#playhead{position:absolute;top:12px;bottom:4px;width:2px;background:#ef4444;pointer-events:none}" + "\n" +
            "#scroll{position:relative;height:26px;background:#101b31;border:1px solid #2c3d5f;border-radius:999px;margin-top:8px;touch-action:none}" + "\n" +
            "#thumb{position:absolute;top:3px;bottom:3px;background:#3a5484;border-radius:999px;min-width:34px;cursor:grab}" + "\n" +
            "#midmark{position:absolute;left:50%;top:3px;bottom:3px;width:2px;background:#5b739c;pointer-events:none}" + "\n" +
            "#status{font-size:14px;margin-top:8px;min-height:20px}" + "\n" +
            "#warn{display:none;background:#5a2b2b;border:1px solid #a14a4a;color:#ffd9d9;border-radius:12px;padding:10px 12px;font-size:14px;margin-top:10px}" + "\n" +
            "#login{max-width:380px;margin:8vh auto}" + "\n" +
            "#login input{width:100%;border-radius:12px;margin:8px 0}" + "\n" +
            "#login button{width:100%;background:#eef3fa;color:#14213c;font-weight:700}" + "\n" +
            "#err{color:#ffb4b4;font-size:14px;min-height:20px}" + "\n" +
            ".hidden{display:none}.grow{flex:1}" + "\n" +
            "@media(max-width:560px){button,select,input{font-size:13px;padding:7px 10px}}" + "\n" +
            "</style>" + "\n" +
            "</head>" + "\n" +
            "<body>" + "\n" +
            "<div class=\"wrap\">" + "\n" +
            "<div id=\"login\" class=\"card hidden\">" + "\n" +
            "<h1>NV-CAT · Site local</h1>" + "\n" +
            "<div class=\"sub\">Gravações guardadas neste aparelho, só na sua rede de casa. Digite a senha configurada no app.</div>" + "\n" +
            "<input id=\"pw\" type=\"password\" placeholder=\"Senha do site local\" autocomplete=\"current-password\">" + "\n" +
            "<button id=\"btnLogin\">Entrar</button>" + "\n" +
            "<div id=\"err\"></div>" + "\n" +
            "</div>" + "\n" +
            "<div id=\"app\" class=\"hidden\">" + "\n" +
            "<h1>NV-CAT · Site local</h1>" + "\n" +
            "<div class=\"sub\" id=\"devInfo\">Gravações locais do aparelho</div>" + "\n" +
            "<div class=\"card\">" + "\n" +
            "<video id=\"v\" controls playsinline preload=\"metadata\"></video>" + "\n" +
            "<div id=\"warn\"></div>" + "\n" +
            "<div id=\"status\">Carregando gravações…</div>" + "\n" +
            "<div class=\"row\">" + "\n" +
            "<label>Câmera <select id=\"ch\"></select></label>" + "\n" +
            "<label>Dia <input id=\"day\" type=\"date\"></label>" + "\n" +
            "<button id=\"btnReload\">Atualizar</button>" + "\n" +
            "<span class=\"grow\"></span>" + "\n" +
            "<span id=\"speeds\"></span>" + "\n" +
            "</div>" + "\n" +
            "<div class=\"row\" id=\"zooms\"></div>" + "\n" +
            "<div id=\"tl\"><div id=\"playhead\"></div></div>" + "\n" +
            "<div id=\"scroll\"><div id=\"midmark\"></div><div id=\"thumb\"></div></div>" + "\n" +
            "<div class=\"sub\" style=\"margin-top:6px\">Toque na linha do tempo para assistir daquele horário. Puxe a barrinha de baixo para deslizar o dia (puxada a puxada, sem teleportar).</div>" + "\n" +
            "</div>" + "\n" +
            "</div>" + "\n" +
            "</div>" + "\n" +
            "<script>" + "\n" +
            "\"use strict\";" + "\n" +
            "var $=function(id){return document.getElementById(id)};" + "\n" +
            "var M=null,segs=[],chanSegs=[],cur=null,playheadMs=0,winStart=0,winDur=86400000,dayStart=0,speed=1,seekOff=null;" + "\n" +
            "var ZOOMS=[[86400000,\"24h\"],[21600000,\"6h\"],[3600000,\"1h\"],[600000,\"10min\"]];" + "\n" +
            "function tz(){return (M&&M.timezone)||Intl.DateTimeFormat().resolvedOptions().timeZone}" + "\n" +
            "function fmt(ms){try{return new Intl.DateTimeFormat(\"pt-BR\",{timeZone:tz(),hour:\"2-digit\",minute:\"2-digit\",second:\"2-digit\",hour12:false}).format(new Date(ms))}catch(e){return new Date(ms).toLocaleTimeString()}}" + "\n" +
            "function fmtHM(ms){try{return new Intl.DateTimeFormat(\"pt-BR\",{timeZone:tz(),hour:\"2-digit\",minute:\"2-digit\",hour12:false}).format(new Date(ms))}catch(e){return new Date(ms).toLocaleTimeString()}}" + "\n" +
            "function tzOffset(ms){try{var p=new Intl.DateTimeFormat(\"en-US\",{timeZone:tz(),year:\"numeric\",month:\"2-digit\",day:\"2-digit\",hour:\"2-digit\",minute:\"2-digit\",second:\"2-digit\",hour12:false}).formatToParts(new Date(ms));var o={};p.forEach(function(x){o[x.type]=x.value});var asUTC=Date.UTC(+o.year,+o.month-1,+o.day,(+o.hour)%24,+o.minute,+o.second);return asUTC-Math.floor(ms/1000)*1000}catch(e){return -new Date(ms).getTimezoneOffset()*60000}}" + "\n" +
            "function dayStartFor(dateStr){var a=dateStr.split(\"-\");var guess=Date.UTC(+a[0],+a[1]-1,+a[2]);var start=guess-tzOffset(guess);start=guess-tzOffset(start);return start}" + "\n" +
            "function dateStrFor(ms){try{var p=new Intl.DateTimeFormat(\"en-CA\",{timeZone:tz(),year:\"numeric\",month:\"2-digit\",day:\"2-digit\"}).formatToParts(new Date(ms));var o={};p.forEach(function(x){o[x.type]=x.value});return o.year+\"-\"+o.month+\"-\"+o.day}catch(e){var d=new Date(ms);return d.getFullYear()+\"-\"+String(d.getMonth()+1).padStart(2,\"0\")+\"-\"+String(d.getDate()).padStart(2,\"0\")}}" + "\n" +
            "function hevcOk(){var v=document.createElement(\"video\");return !!(v.canPlayType('video/mp4; codecs=\"hvc1.1.6.L93.B0\"')||v.canPlayType('video/mp4; codecs=\"hev1.1.6.L93.B0\"'))}" + "\n" +
            "function showWarn(t){var w=$(\"warn\");if(t){w.textContent=t;w.style.display=\"block\"}else w.style.display=\"none\"}" + "\n" +
            "function status(t){$(\"status\").textContent=t}" + "\n" +
            "function api(path,opts){return fetch(path,opts||{}).then(function(r){if(r.status===401){showLogin(\"Sessão expirada. Entre de novo.\");throw new Error(\"401\")}return r})}" + "\n" +
            "function showLogin(msg){$(\"app\").classList.add(\"hidden\");$(\"login\").classList.remove(\"hidden\");$(\"err\").textContent=msg||\"\"}" + "\n" +
            "function doLogin(){var pw=$(\"pw\").value;$(\"err\").textContent=\"Entrando…\";" + "\n" +
            "fetch(\"/api/login\",{method:\"POST\",headers:{\"Content-Type\":\"application/json\"},body:JSON.stringify({password:pw})})" + "\n" +
            ".then(function(r){return r.json().then(function(j){return{ok:r.ok,j:j}})})" + "\n" +
            ".then(function(x){if(!x.ok){$(\"err\").textContent=(x.j&&x.j.error)||\"Senha incorreta.\";return}$(\"pw\").value=\"\";$(\"login\").classList.add(\"hidden\");$(\"app\").classList.remove(\"hidden\");loadManifest()})" + "\n" +
            ".catch(function(){$(\"err\").textContent=\"Não consegui falar com o aparelho. Confira se está na mesma rede Wi-Fi.\"})}" + "\n" +
            "$(\"btnLogin\").onclick=doLogin;" + "\n" +
            "$(\"pw\").addEventListener(\"keydown\",function(e){if(e.key===\"Enter\")doLogin()});" + "\n" +
            "function loadManifest(){status(\"Carregando gravações…\");" + "\n" +
            "api(\"/api/manifest\").then(function(r){return r.json()}).then(function(j){" + "\n" +
            "M=j;segs=(j.segmentos||[]).slice().sort(function(a,b){return a.inicioEpochMs-b.inicioEpochMs});" + "\n" +
            "$(\"devInfo\").textContent=\"Gravações locais\"+(j.aparelho?\" · \"+j.aparelho:\"\")+\" · fuso \"+tz()+\" · \"+segs.length+\" segmento(s)\";" + "\n" +
            "var chs=j.canais||[];var sel=$(\"ch\");var prev=sel.value;sel.innerHTML=\"\";" + "\n" +
            "chs.forEach(function(c){var o=document.createElement(\"option\");o.value=c.canal;o.textContent=\"Câmera \"+c.canal+(c.nome?\" · \"+c.nome:\"\");sel.appendChild(o)});" + "\n" +
            "if(prev&&chs.some(function(c){return String(c.canal)===prev}))sel.value=prev;" + "\n" +
            "pickDayDefault();applyChannel();" + "\n" +
            "}).catch(function(e){if(String(e.message)!==\"401\")status(\"Erro ao carregar as gravações locais.\")})}" + "\n" +
            "function pickDayDefault(){var ch=+$(\"ch\").value;var mine=segs.filter(function(s){return s.canal===ch});" + "\n" +
            "if(mine.length)$(\"day\").value=dateStrFor(mine[mine.length-1].inicioEpochMs);" + "\n" +
            "else if(!$(\"day\").value)$(\"day\").value=dateStrFor(Date.now())}" + "\n" +
            "function applyChannel(){var ch=+$(\"ch\").value;chanSegs=segs.filter(function(s){return s.canal===ch});" + "\n" +
            "dayStart=dayStartFor($(\"day\").value||dateStrFor(Date.now()));" + "\n" +
            "winStart=dayStart;winDur=86400000;markZooms();" + "\n" +
            "var daySegs=chanSegs.filter(function(s){return s.fimEpochMs>dayStart&&s.inicioEpochMs<dayStart+86400000});" + "\n" +
            "if(!daySegs.length){status(\"Nenhuma gravação desta câmera neste dia.\");cur=null;playheadMs=dayStart;draw();return}" + "\n" +
            "status(daySegs.length+\" segmento(s) neste dia. Toque na linha do tempo ou aperte play.\");" + "\n" +
            "playheadMs=daySegs[daySegs.length-1].inicioEpochMs;draw()}" + "\n" +
            "function daySegsList(){return chanSegs.filter(function(s){return s.fimEpochMs>dayStart&&s.inicioEpochMs<dayStart+86400000})}" + "\n" +
            "function draw(){var tl=$(\"tl\");var W=tl.clientWidth||600;" + "\n" +
            "Array.prototype.slice.call(tl.querySelectorAll(\".seg,.tick,.ticklab\")).forEach(function(n){n.remove()});" + "\n" +
            "var step=winDur>=86400000?7200000:winDur>=21600000?3600000:winDur>=3600000?600000:120000;" + "\n" +
            "var first=Math.ceil(winStart/step)*step;" + "\n" +
            "for(var t=first;t<winStart+winDur;t+=step){var x=(t-winStart)/winDur*W;" + "\n" +
            "var tick=document.createElement(\"div\");tick.className=\"tick\";tick.style.left=x+\"px\";tl.appendChild(tick);" + "\n" +
            "var lab=document.createElement(\"div\");lab.className=\"ticklab\";lab.style.left=x+\"px\";lab.textContent=fmtHM(t);tl.appendChild(lab)}" + "\n" +
            "daySegsList().forEach(function(s){var a=Math.max(s.inicioEpochMs,winStart),b=Math.min(s.fimEpochMs,winStart+winDur);" + "\n" +
            "if(b<=a)return;var d=document.createElement(\"div\");d.className=\"seg\";" + "\n" +
            "d.style.left=((a-winStart)/winDur*W)+\"px\";d.style.width=Math.max(2,(b-a)/winDur*W)+\"px\";tl.appendChild(d)});" + "\n" +
            "var ph=$(\"playhead\");var px=(playheadMs-winStart)/winDur*W;" + "\n" +
            "ph.style.left=Math.max(0,Math.min(W,px))+\"px\";ph.style.display=(playheadMs>=winStart&&playheadMs<=winStart+winDur)?\"block\":\"none\";" + "\n" +
            "var sc=$(\"scroll\"),th=$(\"thumb\");var sw=sc.clientWidth||600;" + "\n" +
            "var tw=Math.max(34,winDur/86400000*sw);th.style.width=tw+\"px\";" + "\n" +
            "th.style.left=((winStart-dayStart)/86400000*(sw-tw))+\"px\"}" + "\n" +
            "function clampWin(){winStart=Math.max(dayStart,Math.min(dayStart+86400000-winDur,winStart))}" + "\n" +
            "function segAt(ms){for(var i=0;i<chanSegs.length;i++){var s=chanSegs[i];if(ms>=s.inicioEpochMs&&ms<s.fimEpochMs)return s}return null}" + "\n" +
            "function nextSegAfter(ms){for(var i=0;i<chanSegs.length;i++)if(chanSegs[i].inicioEpochMs>=ms)return chanSegs[i];return null}" + "\n" +
            "function playAt(ms){var s=segAt(ms)||nextSegAfter(ms);" + "\n" +
            "if(!s){status(\"Sem gravação a partir de \"+fmt(ms)+\" neste dia.\");return}" + "\n" +
            "playSegment(s,Math.max(0,ms-s.inicioEpochMs))}" + "\n" +
            "function playSegment(s,offMs){cur=s;seekOff=offMs/1000;playheadMs=s.inicioEpochMs+offMs;" + "\n" +
            "var v=$(\"v\");v.src=\"/api/segment/\"+encodeURIComponent(s.id);v.playbackRate=speed;" + "\n" +
            "if(s.codec===\"h265\"&&!hevcOk())showWarn(\"Este navegador pode não tocar H.265 (HEVC), o formato desta câmera: a imagem pode ficar preta. Tente Safari (iPhone/Mac), Chrome num aparelho/PC com decodificador HEVC, ou baixe/assista no app. A câmera H.264 toca em qualquer navegador.\");" + "\n" +
            "else showWarn(\"\");" + "\n" +
            "status(\"Câmera \"+s.canal+(s.nome?\" · \"+s.nome:\"\")+\" · \"+fmt(s.inicioEpochMs)+\" – \"+fmt(s.fimEpochMs)+(s.codec?\" · \"+s.codec.toUpperCase():\"\"));" + "\n" +
            "var p=v.play();if(p&&p.catch)p.catch(function(){});" + "\n" +
            "draw()}" + "\n" +
            "var v=$(\"v\");" + "\n" +
            "v.addEventListener(\"loadedmetadata\",function(){if(seekOff!=null&&isFinite(v.duration)){try{v.currentTime=Math.min(seekOff,Math.max(0,v.duration-0.2))}catch(e){}seekOff=null}v.playbackRate=speed});" + "\n" +
            "v.addEventListener(\"timeupdate\",function(){if(cur){playheadMs=cur.inicioEpochMs+v.currentTime*1000;draw()}});" + "\n" +
            "v.addEventListener(\"ended\",function(){if(!cur)return;var n=nextSegAfter(cur.fimEpochMs-500);" + "\n" +
            "if(n&&n.inicioEpochMs-cur.fimEpochMs<120000)playSegment(n,0);" + "\n" +
            "else status(\"Fim das gravações deste trecho (\"+fmt(cur.fimEpochMs)+\").\")});" + "\n" +
            "v.addEventListener(\"error\",function(){if(cur&&cur.codec===\"h265\")showWarn(\"O navegador não conseguiu tocar este segmento H.265 (HEVC). Tente outro navegador/aparelho com suporte a HEVC, ou assista no app NV-CAT.\");" + "\n" +
            "else if(cur)status(\"Erro ao tocar o segmento. Toque em Atualizar e tente de novo.\")});" + "\n" +
            "$(\"tl\").addEventListener(\"pointerdown\",function(e){var r=$(\"tl\").getBoundingClientRect();" + "\n" +
            "var ms=winStart+(e.clientX-r.left)/r.width*winDur;playheadMs=ms;draw();playAt(ms)});" + "\n" +
            "var drag=null;" + "\n" +
            "$(\"scroll\").addEventListener(\"pointerdown\",function(e){drag={x:e.clientX,start:winStart};$(\"scroll\").setPointerCapture(e.pointerId)});" + "\n" +
            "$(\"scroll\").addEventListener(\"pointermove\",function(e){if(!drag)return;var w=$(\"scroll\").clientWidth||600;" + "\n" +
            "winStart=drag.start-(e.clientX-drag.x)/w*winDur*3;clampWin();draw()});" + "\n" +
            "$(\"scroll\").addEventListener(\"pointerup\",function(){drag=null});" + "\n" +
            "$(\"scroll\").addEventListener(\"pointercancel\",function(){drag=null});" + "\n" +
            "function markZooms(){Array.prototype.forEach.call($(\"zooms\").children,function(b,i){b.className=ZOOMS[i][0]===winDur?\"on\":\"\"})}" + "\n" +
            "ZOOMS.forEach(function(z){var b=document.createElement(\"button\");b.textContent=z[1];" + "\n" +
            "b.onclick=function(){var center=playheadMs>=winStart&&playheadMs<=winStart+winDur?playheadMs:winStart+winDur/2;" + "\n" +
            "winDur=z[0];winStart=center-winDur/2;clampWin();markZooms();draw()};$(\"zooms\").appendChild(b)});" + "\n" +
            "[0.5,1,2,4].forEach(function(s){var b=document.createElement(\"button\");b.textContent=s+\"x\";if(s===1)b.className=\"on\";" + "\n" +
            "b.onclick=function(){speed=s;v.playbackRate=s;Array.prototype.forEach.call($(\"speeds\").children,function(x){x.className=\"\"});b.className=\"on\"};" + "\n" +
            "$(\"speeds\").appendChild(b)});" + "\n" +
            "$(\"ch\").onchange=function(){pickDayDefault();applyChannel()};" + "\n" +
            "$(\"day\").onchange=function(){applyChannel()};" + "\n" +
            "$(\"btnReload\").onclick=loadManifest;" + "\n" +
            "window.addEventListener(\"resize\",draw);" + "\n" +
            "// Se ja tem sessao valida, entra direto; senao mostra o login." + "\n" +
            "fetch(\"/api/manifest\").then(function(r){if(r.ok){$(\"login\").classList.add(\"hidden\");$(\"app\").classList.remove(\"hidden\");return r.json().then(function(j){M=j;segs=(j.segmentos||[]).slice().sort(function(a,b){return a.inicioEpochMs-b.inicioEpochMs});$(\"devInfo\").textContent=\"Gravações locais\"+(j.aparelho?\" · \"+j.aparelho:\"\")+\" · fuso \"+tz()+\" · \"+segs.length+\" segmento(s)\";var sel=$(\"ch\");(j.canais||[]).forEach(function(c){var o=document.createElement(\"option\");o.value=c.canal;o.textContent=\"Câmera \"+c.canal+(c.nome?\" · \"+c.nome:\"\");sel.appendChild(o)});pickDayDefault();applyChannel()})}showLogin(\"\")}).catch(function(){showLogin(\"\")});" + "\n" +
            "</script>" + "\n" +
            "</body>" + "\n" +
            "</html>" + "\n" +
            "";
}
