(function () {
  'use strict';

  var $ = function (id) { return document.getElementById(id); };

  // Public MQTT brokers (WebSocket/TLS). Ordered by preference; cycled on failure.
  var BROKERS = [
    'wss://broker.emqx.io:8084/mqtt',
    'wss://test.mosquitto.org:8081/mqtt',
    'wss://broker.hivemq.com:8884/mqtt'
  ];
  var ICE_SERVERS = [{ urls: ['stun:stun.l.google.com:19302', 'stun:stun1.l.google.com:19302'] }];
  var TOPIC_PREFIX = 'camcast/v1';
  var OPEN_ROOM = 'CAMCAST'; // no-code open room: every device joins this one

  var role = null;                 // 'cast' | 'view'
  var room = null;
  var pc = null, mq = null;
  var localStream = null, screenTrack = null, videoSender = null;
  var camFacing = 'user', micOn = true;
  var helloTimer = null, tickTimer = null;
  var lastOfferAt = 0, answeredAt = 0, offering = false, lastOfferSdp = '', lastRemoteOffer = '';
  var onAirFrom = 0;
  var started = false;

  // ---------------------------------------------------------- ui helpers
  var curScreen = null, soundOn = true;
  function show(id) {
    var scr = document.querySelectorAll('.screen');
    for (var i = 0; i < scr.length; i++) scr[i].hidden = (scr[i].id !== id);
    window.scrollTo(0, 0);
    curScreen = id;
    if (id === 'scrMic') startMicMeter(); else stopMicMeter();
    applyAudio();
  }
  function applyAudio() {
    var v = $('remoteV'), a = $('remoteA');
    if (!v || !a) return;
    v.muted = !(curScreen === 'scrView' && soundOn);
    a.muted = !(curScreen === 'scrMic' && soundOn);
    if (!v.muted && v.srcObject) { var p = v.play(); if (p && p.catch) p.catch(function () {}); }
    if (!a.muted && a.srcObject) { var q = a.play(); if (q && q.catch) q.catch(function () {}); }
  }
  var apkPerms = null;
  function renderPerms() {
    var boxes = document.querySelectorAll('[data-permbox]');
    for (var i = 0; i < boxes.length; i++) {
      var b = boxes[i];
      if (!apkPerms) { b.hidden = true; continue; }
      var f = function (v) { return v ? '<span class="ok">✓</span>' : '<span class="no">✗</span>'; };
      b.innerHTML = '📱 <b>APK phone</b> — Camera ' + f(!!apkPerms.cam) + ' · Mic ' + f(!!apkPerms.mic) +
        ' · Notifications ' + f(!!apkPerms.n) + ' · Screen share ' +
        (apkPerms.s ? '<span class="ok">on</span>' : '<span class="no">off</span>');
      b.hidden = false;
    }
  }
  function hidePerms() { apkPerms = null; renderPerms(); }
  function onPermsMsg(m) { apkPerms = m; renderPerms(); }

  var callRec = null;
  function setRecBtns(on) {
    var b1 = $('btnRecCast'), b2 = $('btnRec');
    if (b1) { b1.classList.toggle('rec', on); b1.innerHTML = on ? '<span class="i">⏹</span>Stop' : '<span class="i">⏺</span>Rec'; }
    if (b2) { b2.classList.toggle('rec', on); b2.innerHTML = on ? '<span class="i">⏹</span>Stop' : '<span class="i">⏺</span>Rec'; }
  }
  function startCallRec(stream, tag) {
    if (callRec) { stopCallRec(); return; }
    var rec, chunks = [];
    try { rec = new MediaRecorder(stream); }
    catch (e) {
      try { rec = new MediaRecorder(stream, { mimeType: 'video/webm' }); }
      catch (e2) { toast('Recording not supported in this browser'); return; }
    }
    rec.ondataavailable = function (e) { if (e.data && e.data.size) chunks.push(e.data); };
    rec.onstop = function () {
      try {
        var blob = new Blob(chunks, { type: rec.mimeType || 'video/webm' });
        var a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = 'camcast-' + tag + '-' + Date.now() + '.webm';
        document.body.appendChild(a); a.click(); a.remove();
        setTimeout(function () { URL.revokeObjectURL(a.href); }, 10000);
        toast('💿 Recording saved (' + Math.round(blob.size / 1024) + ' KB)');
      } catch (e) { toast('Recording save failed'); }
      callRec = null;
      setRecBtns(false);
    };
    callRec = rec;
    try { rec.start(1000); } catch (e) { callRec = null; toast('Recording failed to start'); return; }
    setRecBtns(true);
    toast('⏺ Recording — tap to stop');
  }
  function stopCallRec() { if (callRec && callRec.state !== 'inactive') callRec.stop(); }

  function toast(msg) {
    var t = $('toast'); t.textContent = msg; t.classList.add('show');
    clearTimeout(t._h); t._h = setTimeout(function () { t.classList.remove('show'); }, 2200);
  }
  function pill(txt, cls) {
    var p = $('netPill'); p.className = 'pill ' + (cls || '');
    $('netTxt').textContent = txt;
  }
  function status(id, txt, cls) {
    var e = $(id); if (!e) return;
    e.textContent = txt; e.className = 'status ' + (cls || '');
  }
  function viewerUrl() {
    var s = location.search.length > 1 ? location.search.substring(1) : '';
    var base;
    if (/^https?:\/\//.test(s)) {
      // Proxied hosting (e.g. htmlpreview.github.io): the query string IS the target URL.
      // Strip any previous mode/room params, then re-append them to the target.
      var target = s
        .replace(/[?&]mode=[^&]*/g, '')
        .replace(/[?&]room=[^&]*/g, '')
        .replace(/\?$/,'');
      base = location.origin + location.pathname + '?' + target;
    } else {
      base = location.origin + location.pathname;
    }
    return base;
  }

  // ---------------------------------------------------------- signaling (MQTT)
  function topicFor(role_, code) {
    // caster listens on /in  (hello from viewer)
    // viewer listens on /out (offer from caster)
    return TOPIC_PREFIX + '/' + code + (role_ === 'cast' ? '/in' : '/out');
  }
  function topicPub(role_, code) {
    return TOPIC_PREFIX + '/' + code + (role_ === 'cast' ? '/out' : '/in');
  }

  function connectSignaling(code, myRole, onMsg) {
    return new Promise(function (resolve, reject) {
      var idx = 0, settled = false, cur = null;

      function attempt() {
        var url = BROKERS[idx];
        status(myRole === 'cast' ? 'castStatus' : 'viewStatus',
          'Signaling: ' + url.replace('wss://', '').split('/')[0] + ' …');
        var c = mqtt.connect(url, {
          connectTimeout: 8000, reconnectPeriod: 5000, keepalive: 30,
          clean: true, resubscribe: true, protocolVersion: 4
        });
        cur = c;
        c.on('connect', function () {
          c.subscribe(topicFor(myRole, code), { qos: 1 }, function (err) {
            if (err) return;
            if (!settled) { settled = true; resolve(c); }
            pill('signaling ✓', 'ok');
          });
        });
        c.on('message', function (t, p) {
          if (t !== topicFor(myRole, code)) return;
          var m; try { m = JSON.parse(p.toString()); } catch (e) { return; }
          onMsg(m);
        });
        c.on('error', function () {
          if (!settled) {
            try { c.end(true); } catch (e) {}
            idx++;
            if (idx < BROKERS.length) attempt();
            else reject(new Error('Could not reach any signaling server'));
          }
        });
        c.on('close', function () {
          if (settled) pill('signaling …', '');
        });
        c.on('reconnect', function () { pill('reconnecting …', ''); });
      }
      attempt();
    });
  }

  function pub(obj) {
    if (!mq || !room) return;
    mq.publish(topicPub(role, room), JSON.stringify(obj), { qos: 1 });
  }

  // ---------------------------------------------------------- webrtc helpers
  function waitIceComplete(peer, ms) {
    ms = ms || 3500;
    return new Promise(function (res) {
      if (peer.iceGatheringState === 'complete') return res();
      var done = false;
      function finish() {
        if (done) return; done = true;
        peer.removeEventListener('icegatheringstatechange', check);
        clearTimeout(timer); res();
      }
      function check() { if (peer.iceGatheringState === 'complete') finish(); }
      var timer = setTimeout(finish, ms);
      peer.addEventListener('icegatheringstatechange', check);
    });
  }

  function newPeer() {
    var p = new RTCPeerConnection({ iceServers: ICE_SERVERS });
    p.onconnectionstatechange = function () {
      var st = p.connectionState;
      if (role === 'cast') {
        status('castStatus', 'Peer: ' + st, st === 'connected' ? 'ok' : (st === 'failed' ? 'err' : ''));
      } else {
        status('viewStatus', st === 'connected' ? 'Live ✓' : 'Peer: ' + st,
          st === 'connected' ? 'ok' : (st === 'failed' ? 'err' : ''));
        if (st === 'failed' || st === 'disconnected') startHellos();
        if (st === 'connected') stopHellos();
      }
      pill(st === 'connected' ? 'peer ✓' : 'peer ' + st, st === 'connected' ? 'ok' : (st === 'failed' ? 'err' : ''));
    };
    p.oniceconnectionstatechange = function () {
      if (p.iceConnectionState === 'failed' && role === 'cast') { answeredAt = 0; sendOffer(true); }
    };
    return p;
  }

  // ---------------------------------------------------------- CASTER
  async function startCaster() {
    if (started) return;
    room = OPEN_ROOM;
    status('castStatus', 'Requesting camera & microphone …');
    try {
      localStream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: camFacing, width: { ideal: 1280 }, height: { ideal: 720 } },
        audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true }
      });
    } catch (e) {
      status('castStatus', 'Camera/mic permission denied (' + (e.name || e.message) + ')', 'err');
      return;
    }
    started = true;
    $('localV').srcObject = localStream;
    $('castPh').style.display = 'none';
    $('castIdle').hidden = true;
    $('castLive').hidden = false;
    $('shareUrl').value = viewerUrl();
    $('onAir').classList.add('show');
    onAirFrom = Date.now();
    tickTimer = setInterval(function () {
      var s = Math.floor((Date.now() - onAirFrom) / 1000);
      $('onAirT').textContent = Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0');
    }, 1000);
    requestWakeLock();

    pc = newPeer();
    localStream.getTracks().forEach(function (t) { pc.addTrack(t, localStream); });
    videoSender = pc.getSenders().find(function (s) { return s.track && s.track.kind === 'video'; });

    try {
      mq = await connectSignaling(room, 'cast', onCasterMsg);
    } catch (e) {
      status('castStatus', e.message, 'err');
      return;
    }
    status('castStatus', 'Waiting for viewer … anyone opening the page can watch now', 'warn');
    await sendOffer(false);
  }

  async function sendOffer(iceRestart) {
    if (!pc || offering) return;
    offering = true;
    try {
      lastOfferAt = Date.now();
      var offer = await pc.createOffer(iceRestart ? { iceRestart: true } : {});
      await pc.setLocalDescription(offer);
      await waitIceComplete(pc);
      lastOfferSdp = pc.localDescription.sdp;
      pub({ t: 'offer', sdp: lastOfferSdp });
      if (answeredAt) status('castStatus', 'Viewer connected ✓ live', 'ok');
    } catch (e) {
      status('castStatus', 'Offer failed: ' + e.message, 'err');
    } finally { offering = false; }
  }

  function onCasterMsg(m) {
    if (m.t === 'hello') {
      var need = !answeredAt || answeredAt < lastOfferAt ||
        (pc && (pc.connectionState === 'failed'));
      if (need) sendOffer(false);
    } else if (m.t === 'answer') {
      if (!pc || !m.sdp) return;
      if (m.sdp === lastOfferSdp) return; // stale duplicate
      pc.setRemoteDescription({ type: 'answer', sdp: m.sdp })
        .then(function () {
          answeredAt = Date.now();
          status('castStatus', 'Viewer connected ✓ live', 'ok');
          pill('live ✓', 'ok');
        })
        .catch(function (e) {
          status('castStatus', 'Answer error: ' + e.message, 'err');
        });
    } else if (m.t === 'perms') {
      onPermsMsg(m);
    } else if (m.t === 'bye') {
      answeredAt = 0;
      status('castStatus', 'Viewer left — waiting for a new viewer …', 'warn');
      hidePerms();
    }
  }

  async function flipCamera() {
    if (!localStream) return;
    camFacing = (camFacing === 'user') ? 'environment' : 'user';
    try {
      var ns = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: camFacing, width: { ideal: 1280 }, height: { ideal: 720 } }, audio: false
      });
      var newT = ns.getVideoTracks()[0];
      var oldT = localStream.getVideoTracks()[0];
      localStream.removeTrack(oldT); oldT.stop();
      localStream.addTrack(newT);
      $('localV').srcObject = localStream;
      if (videoSender && !screenTrack) await videoSender.replaceTrack(newT);
      toast(camFacing === 'user' ? 'Front camera' : 'Back camera');
    } catch (e) { toast('Camera switch failed: ' + e.name); }
  }

  function toggleMic() {
    if (!localStream) return;
    micOn = !micOn;
    localStream.getAudioTracks().forEach(function (t) { t.enabled = micOn; });
    var b = $('btnMic');
    b.classList.toggle('on', micOn);
    b.classList.toggle('off', !micOn);
    b.innerHTML = '<span class="i">' + (micOn ? '🎤' : '🔇') + '</span>' + (micOn ? 'Mic on' : 'Mic off');
    toast(micOn ? 'Microphone on' : 'Microphone muted');
  }

  async function toggleScreen() {
    if (!videoSender) return;
    if (screenTrack) {
      screenTrack.stop(); screenTrack = null;
      var cam = localStream && localStream.getVideoTracks()[0];
      if (cam) await videoSender.replaceTrack(cam);
      $('btnScreen').classList.remove('on');
      $('btnScreen').innerHTML = '<span class="i">🖥️</span>Screen';
      toast('Back to camera');
      return;
    }
    try {
      var ds = await navigator.mediaDevices.getDisplayMedia({ video: { frameRate: 30 }, audio: false });
      screenTrack = ds.getVideoTracks()[0];
      await videoSender.replaceTrack(screenTrack);
      $('btnScreen').classList.add('on');
      $('btnScreen').innerHTML = '<span class="i">🖥️</span>Sharing';
      $('localV').srcObject = ds;
      screenTrack.onended = function () {
        screenTrack = null;
        var c = localStream && localStream.getVideoTracks()[0];
        if (c && videoSender) videoSender.replaceTrack(c);
        $('localV').srcObject = localStream;
        $('btnScreen').classList.remove('on');
        $('btnScreen').innerHTML = '<span class="i">🖥️</span>Screen';
      };
      toast('Sharing screen');
    } catch (e) {
      if (e.name !== 'NotAllowedError') toast('Screen share: ' + e.name);
    }
  }

  function stopCaster() {
    stopCallRec();
    pub({ t: 'bye' });
    if (tickTimer) { clearInterval(tickTimer); tickTimer = null; }
    stopWakeLock();
    if (screenTrack) { try { screenTrack.stop(); } catch (e) {} screenTrack = null; }
    if (localStream) { localStream.getTracks().forEach(function (t) { t.stop(); }); localStream = null; }
    if (pc) { try { pc.close(); } catch (e) {} pc = null; }
    if (mq) { try { mq.end(true); } catch (e) {} mq = null; }
    started = false; answeredAt = 0; lastOfferSdp = '';
    $('localV').srcObject = null;
    $('castPh').style.display = '';
    $('castIdle').hidden = false;
    $('castLive').hidden = true;
    $('onAir').classList.remove('show');
    status('castStatus', '');
    hidePerms();
    pill('idle', '');
    show('scrMenu');
  }

  // ---------------------------------------------------------- VIEWER
  async function startViewer(code) {
    room = code;
    status('viewStatus', 'Connecting …');
    $('viewPh').style.display = 'none';
    $('viewForm').hidden = true;
    $('viewLive').hidden = false;

    try {
      mq = await connectSignaling(code, 'view', onViewerMsg);
    } catch (e) {
      status('viewStatus', e.message, 'err');
      $('viewForm').hidden = false; $('viewLive').hidden = true;
      $('viewPh').style.display = '';
      return;
    }
    if (!pc) {
      pc = newPeer();
      pc.ontrack = function (ev) {
        var v = $('remoteV');
        if (v.srcObject !== ev.streams[0]) v.srcObject = ev.streams[0];
        var a = $('remoteA');
        if (a && a.srcObject !== ev.streams[0]) a.srcObject = ev.streams[0];
        $('viewPh').style.display = 'none';
        if (curScreen === 'scrMic') startMicMeter();
        var p = v.play();
        if (p && p.catch) p.catch(function () { $('tapPlay').classList.add('show'); });
        applyAudio();
      };
    }
    startHellos();
    status('viewStatus', 'Waiting for the sharing phone …', 'warn');
  }

  function startHellos() {
    if (helloTimer) return;
    pub({ t: 'hello' });
    helloTimer = setInterval(function () {
      if (!pc || pc.connectionState !== 'connected') pub({ t: 'hello' });
    }, 3000);
  }
  function stopHellos() {
    if (helloTimer) { clearInterval(helloTimer); helloTimer = null; }
  }

  async function onViewerMsg(m) {
    if (m.t === 'offer') {
      if (!pc || !m.sdp || m.sdp === lastRemoteOffer) return;
      lastRemoteOffer = m.sdp;
      try {
        await pc.setRemoteDescription({ type: 'offer', sdp: m.sdp });
        var ans = await pc.createAnswer();
        await pc.setLocalDescription(ans);
        await waitIceComplete(pc);
        pub({ t: 'answer', sdp: pc.localDescription.sdp });
        status('viewStatus', 'Connecting media …', 'warn');
      } catch (e) {
        status('viewStatus', 'Negotiation error: ' + e.message, 'err');
        lastRemoteOffer = '';
      }
    } else if (m.t === 'perms') {
      onPermsMsg(m);
    } else if (m.t === 'fx') {
      onFx(m);
    } else if (m.t === 'phone') {
      onPhone(m);
    } else if (m.t === 'bye') {
      status('viewStatus', 'Sharing phone stopped the stream.', 'err');
      resetPhone();
      hidePerms();
      startHellos(); // wait for it to come back
    }
  }

  function stopViewer() {
    stopCallRec();
    pub({ t: 'bye' });
    stopHellos();
    if (pc) { try { pc.close(); } catch (e) {} pc = null; }
    if (mq) { try { mq.end(true); } catch (e) {} mq = null; }
    lastRemoteOffer = '';
    var v = $('remoteV'); v.srcObject = null;
    $('tapPlay').classList.remove('show');
    $('viewPh').style.display = '';
    $('viewForm').hidden = false;
    $('viewLive').hidden = true;
    status('viewStatus', '');
    hidePerms();
    pill('idle', '');
    $('remoteA').srcObject = null;
    resetPhone();
    show('scrMenu');
  }

  // ---------------------------------------------------------- wake lock
  async function requestWakeLock() {
    try { if ('wakeLock' in navigator) wakeLock = await navigator.wakeLock.request('screen'); }
    catch (e) {}
  }
  function stopWakeLock() {
    if (wakeLock) { try { wakeLock.release(); } catch (e) {} wakeLock = null; }
  }
  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'visible' && role === 'cast' && started && !wakeLock) requestWakeLock();
  });

  // ---------------------------------------------------------- wire up UI
  function onboarded() { try { return !!localStorage.getItem('camcast.onboard'); } catch (e) { return false; } }
  function setOnboarded() { try { localStorage.setItem('camcast.onboard', '1'); } catch (e) {} }

  // ---------------------------------------------------------- login gate
  // Credentials exist in source only as a salted PBKDF2-SHA256 hash —
  // nothing recoverable (no username, no password) is shipped in the page.
  var AUTH_SALT = 'ef73e77677b2a2a553cf4efa102f681b';
  var AUTH_ITERS = 600000;
  var AUTH_HASH = '57e79df3445553c0161c396df94317a3e7909bc9e508b15652e54814f0e818c2';
  function authed() { try { return sessionStorage.getItem('camcast.auth') === '1'; } catch (e) { return false; } }
  function afterAuth() {
    var q = new URLSearchParams(location.search);
    if (q.get('mode') === 'cast') { role = 'cast'; show('scrCast'); return; }
    ensureViewer();
    show('scrMenu');
  }
  function hex(buf) {
    return Array.prototype.map.call(new Uint8Array(buf), function (b) {
      return ('0' + b.toString(16)).slice(-2);
    }).join('');
  }
  async function deriveHash(user, pass) {
    var enc = new TextEncoder();
    var base = await crypto.subtle.importKey('raw', enc.encode(user + '\n' + pass), 'PBKDF2', false, ['deriveBits']);
    var salt = new Uint8Array(AUTH_SALT.match(/.{2}/g).map(function (h) { return parseInt(h, 16); }));
    var bits = await crypto.subtle.deriveBits(
      { name: 'PBKDF2', hash: 'SHA-256', salt: salt, iterations: AUTH_ITERS }, base, 256);
    return hex(bits);
  }
  var loginBusy = false;
  async function tryLogin() {
    if (loginBusy) return;
    if (!window.crypto || !crypto.subtle) {
      $('loginErr').textContent = 'Secure connection (HTTPS) required.';
      $('loginErr').hidden = false;
      return;
    }
    var u = $('loginUser').value.trim(), p = $('loginPass').value;
    if (!u || !p) {
      $('loginErr').textContent = 'Wrong username or password — try again.';
      $('loginErr').hidden = false;
      return;
    }
    loginBusy = true;
    var btn = $('btnLogin'), label = btn.textContent;
    btn.textContent = 'Checking…';
    try {
      var h = await deriveHash(u, p);
      if (h === AUTH_HASH) {
        try { sessionStorage.setItem('camcast.auth', '1'); } catch (e) {}
        $('loginErr').hidden = true;
        btn.textContent = label;
        loginBusy = false;
        afterAuth();
        return;
      }
    } catch (e) {}
    btn.textContent = label;
    loginBusy = false;
    $('loginErr').textContent = 'Wrong username or password — try again.';
    $('loginErr').hidden = false;
    $('loginPass').value = '';
    $('loginPass').focus();
  }
  $('btnLogin').onclick = tryLogin;
  $('loginUser').addEventListener('keydown', function (e) { if (e.key === 'Enter') tryLogin(); });
  $('loginPass').addEventListener('keydown', function (e) { if (e.key === 'Enter') tryLogin(); });
  function ensureViewer() {
    role = 'view';
    if (!mq) startViewer(OPEN_ROOM);
  }
  function openView() {
    ensureViewer();
    show('scrView');
  }
  function toCast() {
    if (role === 'view' && mq) stopViewer(); // one role at a time on the shared connection
    role = 'cast'; show('scrCast');
  }
  $('btnGoCast').onclick = function () {
    if (!onboarded()) { show('scrPerm'); return; }
    toCast();
  };
  $('btnGoView').onclick = openView;
  $('btnPermAllow').onclick = function () { setOnboarded(); toCast(); };
  $('btnPermLater').onclick = function () { setOnboarded(); openView(); };
  $('btnMenuView').onclick = openView;
  $('btnMenuMic').onclick = function () { ensureViewer(); show('scrMic'); };
  $('btnMenuFiles').onclick = function () { ensureViewer(); show('scrFiles'); fxEnter(); };
  $('btnMenuShot').onclick = function () {
    ensureViewer();
    $('shotPrev').hidden = false;
    $('shotPrev').innerHTML = '<div class="hint">Capturing on the APK phone …</div>';
    status('shotStatus', 'Waiting for the phone …', 'warn');
    fxGet('__shot__');
  };
  $('btnMenuAbout').onclick = function () { show('scrHome'); };

  var backs = document.querySelectorAll('[data-back]');
  for (var i = 0; i < backs.length; i++) {
    backs[i].onclick = function (e) {
      e.preventDefault();
      if (started && role === 'cast') { toast('Stop the broadcast first'); return; }
      show(this.getAttribute('data-back') || 'scrHome');
    };
  }

  $('btnStart').onclick = function () { role = 'cast'; startCaster(); };
  $('btnStop').onclick = stopCaster;
  $('btnCam').onclick = flipCamera;
  $('btnMic').onclick = toggleMic;
  $('btnScreen').onclick = toggleScreen;

  $('btnShare').onclick = function () {
    var url = viewerUrl();
    if (navigator.share) {
      navigator.share({ title: 'CamCast live stream', text: 'Open the CamCast page to watch live:', url: url }).catch(function () {});
    } else {
      copy(url); toast('Page link copied — open it on your other phone');
    }
  };

  function copy(text) {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).catch(function () {});
    } else {
      var ta = document.createElement('textarea'); ta.value = text;
      document.body.appendChild(ta); ta.select();
      try { document.execCommand('copy'); } catch (e) {}
      document.body.removeChild(ta);
    }
  }

  $('btnLeave').onclick = stopViewer;
  function toggleSound() {
    soundOn = !soundOn;
    var btns = [$('btnAudio'), $('btnMicSound')];
    for (var b = 0; b < btns.length; b++) {
      if (!btns[b]) continue;
      btns[b].innerHTML = '<span class="i">' + (soundOn ? '🔊' : '🔇') + '</span>' + (soundOn ? 'Sound on' : 'Sound off');
      btns[b].classList.toggle('on', soundOn);
    }
    applyAudio();
  }
  $('btnAudio').onclick = function () { toggleSound(); };

  // ---------------------------------------------------------- mic access screen
  var micCtx = null, micSrc = null, micStream = null, micAnalyser = null, micRaf = 0;
  function updateMicStatus() {
    var v = $('remoteV');
    if (v && v.srcObject) status('micStatus', 'Live — listening to the APK phone', 'ok');
    else status('micStatus', 'Waiting for the sharing phone …', 'warn');
  }
  function startMicMeter() {
    updateMicStatus();
    try {
      if (!micCtx) micCtx = new (window.AudioContext || window.webkitAudioContext)();
      if (micCtx.state === 'suspended') micCtx.resume();
      var v = $('remoteV');
      if (!v || !v.srcObject) return;
      if (!micSrc || micStream !== v.srcObject) {
        micStream = v.srcObject;
        micSrc = micCtx.createMediaStreamSource(micStream);
        micAnalyser = micCtx.createAnalyser();
        micAnalyser.fftSize = 128;
        micSrc.connect(micAnalyser);
      }
      var data = new Uint8Array(micAnalyser.frequencyBinCount);
      var bars = $('micBars').children;
      cancelAnimationFrame(micRaf);
      (function loop() {
        micRaf = requestAnimationFrame(loop);
        micAnalyser.getByteFrequencyData(data);
        for (var i = 0; i < bars.length; i++) {
          var idx = Math.floor(i * data.length / bars.length);
          bars[i].style.height = Math.max(6, Math.min(100, data[idx] / 255 * 140)) + '%';
        }
      })();
    } catch (e) {}
  }
  function stopMicMeter() {
    if (micRaf) { cancelAnimationFrame(micRaf); micRaf = 0; }
  }
  $('btnMicSound').onclick = function () { toggleSound(); };
  $('btnMicLeave').onclick = function () { stopViewer(); };
  $('btnShot').onclick = function () {
    var v = $('remoteV');
    if (!v.videoWidth || !v.videoHeight) { toast('No live video to capture yet'); return; }
    try {
      var c = document.createElement('canvas');
      c.width = v.videoWidth; c.height = v.videoHeight;
      c.getContext('2d').drawImage(v, 0, 0);
      c.toBlob(function (b) {
        if (!b) { toast('Screenshot failed'); return; }
        var a = document.createElement('a');
        a.href = URL.createObjectURL(b);
        a.download = 'camcast-' + (room || 'live') + '-' + Date.now() + '.png';
        document.body.appendChild(a); a.click(); a.remove();
        setTimeout(function () { URL.revokeObjectURL(a.href); }, 8000);
        toast('📸 Screenshot saved');
      }, 'image/png');
    } catch (e) { toast('Screenshot failed'); }
  };
  $('btnDlApk').onclick = function (e) { e.preventDefault(); show('scrDownload'); };
  $('btnRecCast').onclick = function () {
    if (callRec) { stopCallRec(); return; }
    if (!localStream) { toast('Start the broadcast first'); return; }
    startCallRec(localStream, room || 'call');
  };

  $('btnRec').onclick = function () {
    if (callRec) { stopCallRec(); return; }
    var v = $('remoteV');
    if (!v.srcObject) { toast('No live stream to record yet'); return; }
    startCallRec(v.srcObject, room || 'call');
  };
  $('btnFull').onclick = function () {
    var v = $('remoteV');
    if (v.requestFullscreen) v.requestFullscreen().catch(function () {});
    else if (v.webkitEnterFullscreen) v.webkitEnterFullscreen();
  };
  $('tapPlay').onclick = function () {
    applyAudio();
    $('remoteV').play().then(function () { $('tapPlay').classList.remove('show'); }).catch(function () {});
  };

  // ---------------------------------------------------------- phone status (top-right pill)
  function onPhone(m) {
    var el = $('phoneTxt');
    if (!el) return;
    var id = String(m.id || '').slice(0, 24);
    el.textContent = (m.dt || '') + ' · ' + (m.kind || 'ID') + ' ' + id;
    var p = $('phonePill');
    if (p) { p.classList.add('ok'); p.title = 'APK phone status — updated ' + (m.dt || ''); }
  }
  function resetPhone() {
    var el = $('phoneTxt');
    if (el) el.textContent = '…';
    var p = $('phonePill');
    if (p) { p.classList.remove('ok'); p.title = 'APK phone status'; }
  }

  // ---------------------------------------------------------- file explorer (fetch from the APK phone)
  var fxSeq = 0, fxPending = null, fxTimer = 0, fxFile = null, fxPath = '', fxRetries = 0;
  var fxOutEl = 'fxPrev', fxOutSt = 'fxStatus';
  function fxPub(o) { o.t = 'fx'; pub(o); }
  function fxArm(kind, onMsg) {
    clearTimeout(fxTimer);
    fxPending = { id: ++fxSeq, kind: kind, onMsg: onMsg };
    fxTimer = setTimeout(function () {
      fxPending = null;
      status(fxOutSt, 'APK phone not responding — is it still casting?', 'err');
    }, 15000);
    return fxPending.id;
  }
  function esc(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }
  function fmtSize(n) {
    if (n < 1024) return n + ' B';
    if (n < 1048576) return (n / 1024).toFixed(1) + ' KB';
    return (n / 1048576).toFixed(1) + ' MB';
  }
  function fxEnter() {
    fxFile = null;
    fxOutEl = 'fxPrev'; fxOutSt = 'fxStatus';
    $('fxPrev').hidden = true; $('fxPrev').innerHTML = '';
    if (!mq) {
      if (fxRetries++ < 8) {
        status('fxStatus', 'Connecting to the APK phone …', 'warn');
        setTimeout(function () { if (curScreen === 'scrFiles') fxEnter(); }, 1500);
      } else {
        fxRetries = 0;
        status('fxStatus', 'APK phone not connected — start the broadcast on the phone', 'err');
      }
      return;
    }
    fxRetries = 0;
    fxList(fxPath || '');
  }
  function fxList(path) {
    status('fxStatus', 'Loading …', 'warn');
    var id = fxArm('list', function (m) { fxRender(m.p || '', m.e || []); });
    fxPub({ k: 'list', id: id, p: path });
  }
  function fxRender(path, e) {
    fxPath = path;
    $('fxCrumb').textContent = path || 'Phone storage';
    var html = '';
    if (path) {
      var parent = path.replace(/\/[^/]+$/, '');
      html += '<div class="fxrow" data-godir="' + esc(parent) + '">⬆ <b>.. (up)</b></div>';
    }
    for (var i = 0; i < e.length; i++) {
      var it = e[i];
      if (it.d) html += '<div class="fxrow" data-godir="' + esc(it.p) + '">📁 ' + esc(it.n) + '</div>';
      else html += '<div class="fxrow" data-goget="' + esc(it.p) + '">📄 ' + esc(it.n) +
        '<span class="sz">' + fmtSize(it.s || 0) + '</span></div>';
    }
    if (!e.length) html = '<div class="fxrow">Empty folder</div>';
    $('fxList').innerHTML = html;
    status('fxStatus', e.length + ' items — tap a folder or media file', '');
    var rows = $('fxList').querySelectorAll('[data-godir]');
    for (var j = 0; j < rows.length; j++) {
      rows[j].onclick = function () { fxList(this.getAttribute('data-godir')); };
    }
    var files = $('fxList').querySelectorAll('[data-goget]');
    for (var k = 0; k < files.length; k++) {
      files[k].onclick = function () { fxGet(this.getAttribute('data-goget')); };
    }
  }
  function fxGet(path) {
    if (path === '__shot__') { fxOutEl = 'shotPrev'; fxOutSt = 'shotStatus'; }
    else { fxOutEl = 'fxPrev'; fxOutSt = 'fxStatus'; }
    $(fxOutEl).hidden = false;
    $(fxOutEl).innerHTML = '<div class="hint">' +
      (path === '__shot__' ? 'Capturing on the APK phone …' : 'Fetching …') + '</div>';
    status(fxOutSt, path === '__shot__' ? 'Capturing …' : 'Requesting file …', 'warn');
    var id = fxArm('meta', function (m) {
      fxFile = { path: path, mime: m.m || 'application/octet-stream', chunks: m.c, buf: [] };
      fxChunk();
    });
    fxPub({ k: 'get', id: id, p: path });
  }
  function fxChunk() {
    var f = fxFile; if (!f) return;
    var want = f.buf.length;
    var id = fxArm('data', function (m) {
      var g = fxFile; if (!g) return;
      if (m.i !== g.buf.length) { fxChunk(); return; }
      g.buf.push(m.b);
      status(fxOutSt, 'Fetching … ' + Math.round(g.buf.length * 100 / g.chunks) + '%', 'warn');
      if (g.buf.length >= g.chunks) fxDone(); else fxChunk();
    });
    fxPub({ k: 'chunk', id: id, p: f.path, i: want });
  }
  function fxDone() {
    var f = fxFile; if (!f) return;
    var parts = [], total = 0;
    try {
      for (var i = 0; i < f.buf.length; i++) {
        var bin = atob(f.buf[i]);
        var u = new Uint8Array(bin.length);
        for (var j = 0; j < bin.length; j++) u[j] = bin.charCodeAt(j);
        parts.push(u); total += u.length;
      }
    } catch (e) { status('fxStatus', 'Decode failed', 'err'); return; }
    var out = new Uint8Array(total), off = 0;
    for (var k = 0; k < parts.length; k++) { out.set(parts[k], off); off += parts[k].length; }
    var blob = new Blob([out], { type: f.mime });
    var url = URL.createObjectURL(blob);
    var name = f.path === '__shot__' ? 'camcast-shot-' + Date.now() + '.png' : f.path.split('/').pop();
    var inner = '';
    if (/^image\//.test(f.mime)) inner = '<img src="' + url + '" alt="">';
    else if (/^video\//.test(f.mime)) inner = '<video src="' + url + '" controls playsinline></video>';
    else if (/^audio\//.test(f.mime)) inner = '<audio src="' + url + '" controls></audio>';
    else inner = '<div class="hint">No preview for ' + esc(f.mime) + '</div>';
    $(fxOutEl).innerHTML = inner +
      '<div class="hint"><a href="' + url + '" download="' + esc(name) + '">⬇ Save ' + esc(name) + '</a></div>';
    status(fxOutSt, 'Fetched ' + fmtSize(total) + ' ✓' +
      (f.path === '__shot__' ? ' — also saved on the phone' : ''), 'ok');
    fxPub({ k: 'cancel', p: f.path });
    fxFile = null;
  }
  function onFx(m) {
    if (!fxPending || m.id !== fxPending.id) return;
    clearTimeout(fxTimer);
    var fn = fxPending.onMsg;
    fxPending = null;
    if (m.k === 'err') {
      $(fxOutEl).hidden = true; $(fxOutEl).innerHTML = '';
      status(fxOutSt, m.m || 'Error from the APK phone', 'err');
      return;
    }
    fn(m);
  }

  // ---------------------------------------------------------- boot: login gate, then open the live view (no code)
  (function boot() {
    if (!authed()) { show('scrLogin'); return; }
    afterAuth();
  })();

})();
