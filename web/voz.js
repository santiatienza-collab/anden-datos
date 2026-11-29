// Accesibilidad por voz para personas invidentes (web): control por voz y lectura en audio de las incidencias de una estación.
// Usa las funciones de voz del propio navegador (Web Speech API): la síntesis de voz funciona en todos los navegadores modernos;
// el reconocimiento de voz, en Chrome, Edge y Safari (en Chrome y Edge el audio lo procesa el servicio de voz del navegador,
// no Andén, que solo recibe el texto). Todo está desactivado hasta que el usuario lo enciende.
(() => {
  const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
  const synth = window.speechSynthesis;
  const KEY = 'anden_voz';

  // ───────── Preferencias ─────────
  const prefs = { control: false, audio: false, seen: false, home: null, last: null, sessions: 0 };
  try { Object.assign(prefs, JSON.parse(localStorage.getItem(KEY) || '{}')); } catch (_) { /* sin almacenamiento: valen los valores por defecto */ }
  const save = () => { try { localStorage.setItem(KEY, JSON.stringify(prefs)); } catch (_) { /* no pasa nada */ } };

  const $v = (s) => document.querySelector(s);
  const esc2 = (v) => String(v ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  // ───────── Lectura en voz alta ─────────
  let voice = null;
  function pickVoice() {
    if (!synth) return;
    const list = synth.getVoices();
    voice = list.find((v) => /^es[-_]ES/i.test(v.lang)) || list.find((v) => /^es/i.test(v.lang)) || null;
  }
  if (synth) { pickVoice(); synth.onvoiceschanged = pickVoice; }

  function chunks(text) {
    // Los motores de voz de algunos navegadores se cortan con textos largos: se leen por frases agrupadas
    const out = []; let cur = '';
    for (const s of text.split(/(?<=[.!?])\s+/)) {
      if ((cur + ' ' + s).length > 220 && cur) { out.push(cur); cur = s; } else cur = cur ? cur + ' ' + s : s;
    }
    if (cur) out.push(cur);
    return out;
  }

  /** Lee el texto (cortando lo que se estuviera leyendo). onDone se llama al terminar o si no hay voz. */
  function speak(text, onDone) {
    if (!synth) { if (onDone) onDone(); return; }
    synth.cancel();
    const parts = chunks(text);
    parts.forEach((p, i) => {
      const u = new SpeechSynthesisUtterance(p);
      u.lang = 'es-ES'; u.rate = 0.97;
      if (voice) u.voice = voice;
      if (i === parts.length - 1 && onDone) { u.onend = onDone; u.onerror = onDone; }
      synth.speak(u);
    });
  }
  const stopSpeaking = () => { if (synth) synth.cancel(); };

  // ───────── Reconocer qué estación se ha pedido (misma lógica que la app Android) ─────────
  const norm = (s) => s.normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase().replace(/[^a-z0-9 ]/g, ' ').replace(/\s+/g, ' ').trim();
  const FILLER = new Set(['estacion', 'estaciones', 'de', 'la', 'el', 'los', 'las', 'del', 'en', 'a', 'al', 'quiero', 'ir', 'abre', 'abrir', 'abreme', 'dime',
    'pon', 'ponme', 'muestrame', 'mostrar', 'informacion', 'sobre', 'info', 'parada', 'cercanias', 'tren', 'trenes', 'por', 'favor', 'que', 'como', 'esta']);
  function lev(a, b) {
    if (a === b) return 0;
    let prev = Array.from({ length: b.length + 1 }, (_, i) => i);
    for (let i = 1; i <= a.length; i++) {
      const cur = [i];
      for (let j = 1; j <= b.length; j++) cur[j] = Math.min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1));
      prev = cur;
    }
    return prev[b.length];
  }
  function matchStation(phrases, stations) {
    if (!stations.length) return null;
    const prepared = stations.map((s) => { const n = norm(s.name); return { s, n, nt: n.split(' ').filter(Boolean) }; });
    let best = null, bestScore = 0;
    phrases.forEach((phrase, idx) => {
      const q = norm(phrase);
      const qt = q.split(' ').filter((w) => w && !FILLER.has(w));
      if (!qt.length) return;
      const qj = qt.join(' '), bonus = idx === 0 ? 3 : 0;
      for (const { s, n, nt } of prepared) {
        const extras = Math.max(0, nt.length - qt.length);
        let score;
        if (n === q || n === qj) score = 100;
        else if (qt.every((w) => nt.includes(w))) score = 80 - extras * 2;
        else if (n.includes(qj)) score = 62 - extras;
        else {
          let dist = 0;
          const ok = qt.every((w) => { const d = Math.min(...nt.map((x) => lev(w, x)), 99); dist += d; return d <= Math.max(1, Math.floor(w.length / 4)); });
          score = ok ? 50 - dist * 3 - extras : 0;
        }
        if (score > 0 && score + bonus > bestScore) { bestScore = score + bonus; best = s; }
      }
    });
    return bestScore >= 40 ? best : null;
  }

  // ───────── Lo que se lee al abrir una estación ─────────
  const plural = (n, one, many) => (n === 1 ? n + ' ' + one : n + ' ' + many);
  function clean(raw, max = 260) {
    let t = String(raw ?? '').replace(/https?:\/\/\S+/g, ' ').replace(/#\w+/g, ' ').replace(/#/g, ' ').replace(/\s+/g, ' ').trim();
    if (t.length > max) {
      let cut = t.lastIndexOf('.', max); if (cut < 80) cut = t.lastIndexOf(' ', max); if (cut <= 0) cut = max;
      t = t.slice(0, cut).replace(/[,; ]+$/, '') + '.';
    }
    // Siempre acaba en punto: así la voz hace una pausa antes de la frase siguiente
    return /[.!?]$/.test(t) ? t : t + '.';
  }
  const LEAD = { strike: 'Huelga: ', works: 'Obras o mantenimiento: ', bus: 'Servicio de autobuses: ', disruption: 'Incidencia: ', accessibility: 'Accesibilidad: ', other: 'Aviso: ' };
  const PRIO = { disruption: 0, strike: 1, bus: 2, works: 3 };

  function summary(station, board, alerts, nowEpoch) {
    const parts = ['Estación de ' + station.name + '.'];
    const acc = board.accessibility ?? {};
    if (acc.stationInaccessible || acc.elevatorsOut || acc.escalatorsOut || acc.otherOut) {
      const bits = [];
      if (acc.stationInaccessible) bits.push('la estación está inaccesible para personas con movilidad reducida');
      if (acc.elevatorsOut) bits.push(plural(acc.elevatorsOut, 'ascensor fuera de servicio', 'ascensores fuera de servicio'));
      if (acc.escalatorsOut) bits.push(plural(acc.escalatorsOut, 'escalera mecánica fuera de servicio', 'escaleras mecánicas fuera de servicio'));
      if (acc.otherOut) bits.push(plural(acc.otherOut, 'otro elemento de accesibilidad averiado', 'otros elementos de accesibilidad averiados'));
      parts.push('Atención, accesibilidad: ' + bits.join(', ') + '.');
      (board.alerts ?? []).filter((a) => a.category === 'accessibility').slice(0, 2).forEach((a) => parts.push(clean(a.text, 220)));
    } else parts.push('No constan avisos de ascensores o escaleras averiados.');

    const lines = new Set([...(board.departures ?? []), ...(board.arrivals ?? [])].map((r) => r.line).filter(Boolean));
    const stationNorm = norm(station.name), seen = new Set(), spoken = [];
    const add = (cat, text) => {
      const k = norm(text).slice(0, 80); if (seen.has(k)) return; seen.add(k);
      spoken.push([PRIO[cat] ?? 4, (LEAD[cat] ?? LEAD.other) + clean(text)]);
    };
    (board.alerts ?? []).filter((a) => a.category !== 'accessibility').forEach((a) => add(a.category, a.text));
    const region = station.region;
    (alerts ?? []).filter((a) => a.active !== false && a.category !== 'accessibility' && (a.severity !== 'info' || a.category !== 'other') &&
      (!region || !(a.regions ?? []).length || a.regions.includes(region)) &&
      ((a.lines ?? []).some((l) => lines.has(l)) || (a.stationNames ?? []).some((nm) => { const n = norm(nm); return n && (stationNorm.includes(n) || n.includes(stationNorm)); })))
      .forEach((a) => add(a.category, a.text));
    const ordered = spoken.sort((x, y) => x[0] - y[0]).map((x) => x[1]);
    if (!ordered.length) parts.push('No hay otros avisos de huelgas, obras, autobuses o incidencias para esta estación.');
    else {
      parts.push(plural(ordered.length, 'aviso que puede afectar a esta estación.', 'avisos que pueden afectar a esta estación.'));
      ordered.slice(0, 5).forEach((t) => parts.push(t));
      if (ordered.length > 5) parts.push('Hay ' + (ordered.length - 5) + ' avisos más en la pestaña Avisos.');
    }

    const upcoming = (board.departures ?? []).filter((r) => !r.expectedEpoch || r.expectedEpoch >= nowEpoch - 120).slice(0, 10);
    if (!upcoming.length) parts.push(board.scheduleReady === false ? 'Los horarios de esta estación se están cargando.' : 'No hay salidas publicadas para esta estación ahora mismo.');
    else {
      const f = upcoming[0];
      const state = f.status === 'cancelled' ? ', cancelado' : (f.delayMin ?? 0) >= 5 ? ', con ' + plural(f.delayMin, 'minuto', 'minutos') + ' de retraso' : ', a su hora';
      parts.push('Próxima salida: ' + (f.line ? 'línea ' + f.line : 'tren') + (f.otherEnd ? ' con destino ' + f.otherEnd : '') + ', a las ' + f.expectedTime + state + '.');
      const cancelled = upcoming.filter((r) => r.status === 'cancelled').length;
      const late = upcoming.filter((r) => r.status !== 'cancelled' && (r.delayMin ?? 0) >= 5);
      if (!cancelled && !late.length) parts.push('Las próximas ' + upcoming.length + ' salidas no tienen retrasos importantes.');
      else {
        const bits = [];
        if (cancelled) bits.push(plural(cancelled, 'cancelada', 'canceladas'));
        if (late.length) bits.push(late.length + ' con retraso de 5 minutos o más, el mayor de ' + Math.max(...late.map((r) => r.delayMin ?? 0)) + ' minutos');
        parts.push('De las próximas ' + upcoming.length + ' salidas: ' + bits.join(', ') + '.');
      }
    }
    parts.push('Información orientativa: consulta siempre los avisos del operador.');
    return parts.join(' ');
  }

  // ───────── Interfaz ─────────
  const live = document.createElement('div');
  live.id = 'voz-live'; live.setAttribute('role', 'status'); live.setAttribute('aria-live', 'polite'); live.className = 'sr-only';
  document.body.appendChild(live);
  let liveTimer = null;
  const say = (msg) => { live.textContent = ''; clearTimeout(liveTimer); liveTimer = setTimeout(() => (live.textContent = msg), 50); };

  const TUTORIAL = [
    'Andén te lee en voz alta las incidencias de una estación y contesta a tus preguntas sobre trenes.',
    'Enciende Control por voz e Información por audio en este panel, o pulsa Activar ahora.',
    'Pulsa el botón amarillo del micrófono (o la tecla V), abajo a la derecha, acepta el permiso la primera vez, espera el pitido y habla. Mira abajo qué puedes decir.',
  ];

  const COMMANDS = [
    ['🚉', 'Atocha', 'Abre la estación'],
    ['🕒', 'Salidas · Llegadas', 'Próximos trenes'],
    ['⚠️', 'Retrasos', 'Solo trenes con problemas'],
    ['🛗', 'Ascensores', 'Escaleras y accesibilidad'],
    ['📢', 'Avisos', 'Huelgas, obras, autobuses'],
    ['🎯', 'Salidas a Alcalá · Línea C3', 'Filtra por destino o línea'],
    ['➕', 'Más · Repite', 'Sigue la lista o repite'],
    ['⭐', 'Guardar como mi estación', 'Después: «Mi estación». Repítelo con otra para cambiarla'],
    ['🔔', 'Avísame · No me avises', 'Aviso si hay retraso grave'],
    ['❓', 'Ayuda · Para · Salir', 'Comandos, callar, terminar'],
  ];

  const mic = document.createElement('button');
  mic.id = 'voz-mic'; mic.type = 'button'; mic.hidden = true;
  mic.setAttribute('aria-label', 'Conversación por voz. Pulsa, espera el pitido y pregunta, por ejemplo: salidas de Atocha. Púlsalo de nuevo para terminar.'); mic.setAttribute('aria-keyshortcuts', 'V');
  const MIC_SVG = '<svg viewBox="0 0 24 24" width="30" height="30" aria-hidden="true"><path fill="currentColor" d="M12 15a3 3 0 0 0 3-3V6a3 3 0 0 0-6 0v6a3 3 0 0 0 3 3zm5-3a5 5 0 0 1-10 0H5a7 7 0 0 0 6 6.92V22h2v-3.08A7 7 0 0 0 19 12z"/></svg>';
  mic.innerHTML = MIC_SVG;
  document.body.appendChild(mic);

  const btn = document.createElement('button');
  btn.id = 'voz-btn'; btn.type = 'button'; btn.className = 'voz-open';
  btn.setAttribute('aria-haspopup', 'dialog'); btn.setAttribute('aria-label', 'Voz para personas invidentes: abrir ajustes de voz y tutorial');
  btn.innerHTML = '🎙️ <span>Voz</span>';
  const hdr = $v('.hdr-r');
  if (hdr) hdr.insertBefore(btn, hdr.firstChild);

  const panel = document.createElement('div');
  panel.id = 'voz-panel'; panel.hidden = true; panel.setAttribute('role', 'dialog'); panel.setAttribute('aria-modal', 'true'); panel.setAttribute('aria-labelledby', 'voz-title');
  document.body.appendChild(panel);

  function renderPanel(first) {
    const srOk = !!SR, ttsOk = !!synth;
    panel.innerHTML =
      '<div class="voz-box"><h2 id="voz-title">Voz para personas invidentes</h2>' +
      '<ol>' + TUTORIAL.map((t, i) => '<li>' + (i === 2 ? '<span class="voz-micico" aria-hidden="true">' + MIC_SVG + '</span>' : '') + esc2(t) + '</li>').join('') + '</ol>' +
      '<h3 class="voz-h3">Qué puedes decir</h3><ul class="voz-cards">' + COMMANDS.map(([i, p, d]) => '<li><span class="vi" aria-hidden="true">' + i + '</span><span><b>«' + esc2(p) + '»</b><small>' + esc2(d) + '</small></span></li>').join('') + '</ul>' +
      '<label class="voz-sw"><input type="checkbox" role="switch" id="voz-c"' + (prefs.control ? ' checked' : '') + (srOk ? '' : ' disabled') + '> <span><b>Control por voz</b><small>' +
        (srOk ? 'Aparece un botón de micrófono: pregunta por salidas, llegadas, retrasos o avisos de una estación y la web te contesta.' : 'Tu navegador no admite el reconocimiento de voz. Usa Chrome, Edge o Safari.') + '</small></span></label>' +
      '<label class="voz-sw"><input type="checkbox" role="switch" id="voz-a"' + (prefs.audio ? ' checked' : '') + (ttsOk ? '' : ' disabled') + '> <span><b>Información por audio</b><small>' +
        (ttsOk ? 'Al abrir una estación, la web lee en voz alta ascensores averiados, retrasos, obras, huelgas y autobuses.' : 'Tu navegador no admite la lectura en voz alta.') + '</small></span></label>' +
      '<p class="voz-note">El reconocimiento de voz lo hace tu navegador (en Chrome y Edge, mediante el servicio de voz de Google o Microsoft): Andén solo recibe el texto de lo que dices y no guarda tu voz. El navegador te pedirá permiso para usar el micrófono.</p>' +
      '<div class="voz-actions"><button type="button" id="voz-cmds" class="btn2">🔊 Escuchar los comandos</button><button type="button" id="voz-hear" class="btn2">🔊 Escuchar este tutorial</button>' +
      (first ? '<button type="button" id="voz-now" class="btn2 main">Activar ahora</button><button type="button" id="voz-no" class="btn2">Ahora no</button>' : '<button type="button" id="voz-close" class="btn2 main">Cerrar</button>') + '</div></div>';
    $v('#voz-c').onchange = (e) => { prefs.control = e.target.checked; save(); apply(); };
    $v('#voz-a').onchange = (e) => { prefs.audio = e.target.checked; save(); if (!prefs.audio) stopSpeaking(); };
    $v('#voz-cmds').onclick = () => speak(HELP);
    $v('#voz-hear').onclick = () => speak('Tutorial de voz para personas invidentes. ' + TUTORIAL.join(' '));
    if (first) {
      $v('#voz-now').onclick = () => { if (SR) prefs.control = true; if (synth) prefs.audio = true; prefs.seen = true; save(); apply(); closePanel(); };
      $v('#voz-no').onclick = () => { prefs.seen = true; save(); closePanel(); };
    } else $v('#voz-close').onclick = closePanel;
  }
  let lastFocus = null;
  function openPanel(first) {
    lastFocus = document.activeElement; renderPanel(first); panel.hidden = false;
    const h = $v('#voz-title'); if (h) { h.tabIndex = -1; h.focus({ preventScroll: true }); }
    const bx = panel.querySelector('.voz-box'); if (bx) bx.scrollTop = 0;
  }
  function closePanel() { stopSpeaking(); panel.hidden = true; prefs.seen = true; save(); if (lastFocus && lastFocus.focus) lastFocus.focus(); }
  btn.onclick = () => openPanel(false);
  panel.addEventListener('keydown', (e) => { if (e.key === 'Escape') closePanel(); });

  function apply() { mic.hidden = !(prefs.control && SR); }
  apply();

  // ───────── Conversación por voz (misma lógica que la app Android) ─────────
  const STOP_WORDS = new Set(['para', 'calla', 'callate', 'silencio', 'basta', 'cancela', 'cancelar', 'detente', 'alto']);
  const MORE_WORDS = new Set(['mas', 'siguiente', 'continua', 'continuar', 'sigue', 'adelante', 'venga']);

  /** Qué quiere la persona, según las alternativas del reconocedor (se usa la primera que se entienda). */
  function parseIntent(phrases) {
    for (const ph of phrases) {
      const t = norm(ph);
      const w = t.split(' ').filter(Boolean);
      if (!w.length) continue;
      const has = (...stems) => w.some((x) => stems.some((s) => x.startsWith(s)));
      const phrase = (p) => (' ' + t + ' ').includes(' ' + p + ' ');
      let r = null;
      if (phrase('no me avises') || phrase('no avises') || phrase('deja de avisar') || phrase('sin avisos') || phrase('no quiero avisos')) r = 'watchoff';
      else if (has('avisame', 'avisar', 'avisa') && !has('aviso')) r = 'watchon';
      else if ((has('guard', 'record', 'memoriz', 'establec', 'defin', 'fij') || phrase('esta es') || phrase('pon')) &&
        (phrase('mi estacion') || phrase('favorita') || phrase('esta estacion'))) r = 'sethome';
      else if (w.some((x) => ['adios', 'salir', 'terminar', 'finalizar'].includes(x)) || phrase('hasta luego') || phrase('nada mas')) r = 'exit';
      else if (w.some((x) => STOP_WORDS.has(x))) r = 'stop';
      else if (has('repit') || phrase('otra vez') || phrase('de nuevo')) r = 'repeat';
      else if (has('ayuda') || phrase('que puedo decir') || phrase('que puedo pedir') || phrase('que te puedo')) r = 'help';
      else if (phrase('otra estacion') || phrase('cambiar de estacion') || phrase('cambia de estacion') || phrase('otra parada')) r = 'other';
      else if (has('retras', 'cancelad', 'problem')) r = 'delays';
      else if (has('ascensor', 'escalera', 'accesib', 'minusval', 'silla')) r = 'access';
      else if (has('aviso', 'huelga', 'obra', 'mantenim', 'incidenc', 'autobus') || w.includes('bus')) r = 'alerts';
      else if (has('llegada', 'llega', 'procedente')) r = 'arrivals';
      else if (has('salida', 'sale', 'salen', 'proxim', 'horario') || phrase('siguiente tren') || phrase('a que hora')) r = 'departures';
      else if (w.length <= 3 && w.some((x) => MORE_WORDS.has(x))) r = 'more';
      if (r) return r;
    }
    return 'unknown';
  }

  const NOISE = new Set(['salida', 'salidas', 'sale', 'salen', 'llegada', 'llegadas', 'llega', 'llegan', 'retraso', 'retrasos', 'retrasado', 'retrasados', 'cancelado', 'cancelados',
    'tren', 'trenes', 'proximo', 'proximos', 'proxima', 'proximas', 'siguiente', 'siguientes', 'primer', 'cuando', 'cuanto', 'hay', 'ascensor', 'ascensores',
    'escalera', 'escaleras', 'aviso', 'avisos', 'huelga', 'huelgas', 'obra', 'obras', 'horario', 'horarios', 'informacion', 'dime', 'dame', 'quiero', 'saber',
    'ver', 'consulta', 'consultar', 'ponme', 'abre', 'abrir', 'estado', 'como', 'esta', 'estan', 'funcionan', 'funciona', 'que', 'hora', 'ahora', 'me',
    'puedes', 'decir', 'decirme', 'mi', 'guarda', 'guardar', 'guardala', 'recuerda', 'recordar', 'favorita', 'casa', 'es', 'pon',
    'linea', 'problemas', 'problema', 'mecanicas', 'mecanica', 'accesibilidad', 'incidencias', 'incidencia', 'autobuses', 'autobus']);
  const ARTICLES = new Set(['de', 'del', 'la', 'el', 'los', 'las', 'en', 'un', 'una', 'por', 'favor', 'al', 'estacion', 'para', 'con']);
  const PLACE_MARKERS = new Set(['hacia', 'destino', 'desde', 'procedente', 'procedentes', 'origen']);
  const LINE_RX = /\b(?:linea )?((?:c|r|rg|ld|md|av|mi)) ?(\d{1,2}[a-z]?)\b/;
  const QUESTIONS = new Set(['departures', 'arrivals', 'delays', 'access', 'alerts']);

  /** Descompone lo que ha dicho la persona: pregunta, estación, destino/origen, línea y «mi estación». */
  function parseRequest(phrases) {
    let fallback = null;
    for (const ph of phrases) {
      const intent = parseIntent([ph]);
      let t = ' ' + norm(ph) + ' ';
      let line = null;
      const m = LINE_RX.exec(t);
      if (m) { line = m[1] + m[2]; t = t.replace(m[0], ' '); }
      const singular = /( el)? (proximo|siguiente|primer) (tren|salida)/.test(t) && !t.includes('proximos') && !t.includes('siguientes');
      const w = t.split(' ').filter(Boolean);
      let cut = -1;
      for (let i = 0; i < w.length; i++) {
        const nx = w[i + 1];
        if (PLACE_MARKERS.has(w[i]) || (w[i] === 'a' && nx && !['que', 'las', 'la', 'los', 'el', 'ver', 'saber'].includes(nx))) { cut = i; break; }
      }
      const stTokens = (cut >= 0 ? w.slice(0, cut) : w).filter((x) => !NOISE.has(x) && !ARTICLES.has(x));
      const plTokens = cut >= 0 ? w.slice(cut + 1).filter((x) => !NOISE.has(x) && !ARTICLES.has(x) && !PLACE_MARKERS.has(x)) : [];
      const home = t.includes(' mi estacion ') || t.includes(' mi parada ') || t.includes(' de casa ') || t.includes(' mia ');
      const req = { intent, home, station: stTokens.join(' ') || null, place: plTokens.join(' ') || null, line, singular };
      if (intent !== 'unknown' || home || req.station || req.place || line) return req;
      if (!fallback) fallback = req;
    }
    return fallback || { intent: 'unknown', home: false, station: null, place: null, line: null, singular: false };
  }
  const isQuestion = (r) => QUESTIONS.has(r.intent) || !!r.place || !!r.line;
  const effective = (r) => (r.intent === 'unknown' && (r.place || r.line) ? 'departures' : r.intent);

  const lineKey = (l) => norm(l).replace(/ /g, '');
  function placeMatches(query, name) {
    const q = norm(query).split(' ').filter((x) => x && !['de', 'la', 'el', 'los', 'las', 'del', 'estacion'].includes(x));
    const n = norm(name).split(' ').filter(Boolean);
    if (!q.length || !n.length) return false;
    return q.every((x) => n.some((y) => y === x || (x.length >= 4 && y.startsWith(x)) || lev(x, y) <= Math.max(1, Math.floor(x.length / 4))));
  }
  const upcomingRows = (rows, now) => (rows ?? []).filter((r) => !r.expectedEpoch || r.expectedEpoch >= now - 120);
  function filteredRows(rows, now, place, line) {
    let r = upcomingRows(rows, now);
    if (line) r = r.filter((x) => x.line && lineKey(x.line) === lineKey(line));
    if (place) r = r.filter((x) => x.otherEnd && placeMatches(place, x.otherEnd));
    return r;
  }
  function filterLabel(place, line, arrival) {
    const bits = [];
    if (line) bits.push('de la línea ' + line.toUpperCase());
    if (place) bits.push((arrival ? 'procedentes de ' : 'a ') + place.split(' ').map((x) => x.charAt(0).toUpperCase() + x.slice(1)).join(' '));
    return bits.join(' ');
  }
  function rowSentence(r, arrival) {
    const line = r.line ? 'línea ' + r.line : 'tren';
    const place = r.otherEnd ? (arrival ? ', procedente de ' : ' con destino ') + r.otherEnd : '';
    const state = r.status === 'cancelled' ? ', cancelado' : (r.delayMin ?? 0) >= 5 ? ', con ' + plural(r.delayMin, 'minuto', 'minutos') + ' de retraso' : ', a su hora';
    return 'A las ' + r.expectedTime + ', ' + line + place + state + '.';
  }

  /** Respuesta con varias frases que se leen por páginas («más» lee la siguiente). */
  function makeTopic(intro, items, none, pageSize = 3) {
    return {
      page(offset) {
        if (!items.length) return [none, false];
        const end = Math.min(offset + pageSize, items.length);
        return [(offset === 0 && intro ? intro + ' ' : '') + items.slice(offset, end).join(' '), end < items.length];
      },
      next: (offset) => Math.min(offset + pageSize, items.length),
    };
  }
  const scheduleNone = (b, what) => (b.scheduleReady === false ? 'Los horarios de esta estación se están cargando.' : 'No hay ' + what + ' publicadas para esta estación ahora mismo.');
  function departuresTopic(b, now, place, line, size = 3) {
    const label = filterLabel(place, line, false);
    return makeTopic('Próximas salidas' + (label ? ' ' + label : '') + '.', filteredRows(b.departures, now, place, line).map((r) => rowSentence(r, false)),
      label ? 'No hay salidas ' + label + ' en las próximas horas.' : scheduleNone(b, 'salidas'), size);
  }
  function arrivalsTopic(b, now, place, line, size = 3) {
    const label = filterLabel(place, line, true);
    return makeTopic('Próximas llegadas' + (label ? ' ' + label : '') + '.', filteredRows(b.arrivals, now, place, line).map((r) => rowSentence(r, true)),
      label ? 'No hay llegadas ' + label + ' en las próximas horas.' : scheduleNone(b, 'llegadas'), size);
  }
  function delaysTopic(b, now, place, line) {
    const next = filteredRows(b.departures, now, place, line).slice(0, 10);
    const bad = next.filter((r) => r.status === 'cancelled' || (r.delayMin ?? 0) >= 5);
    const label = filterLabel(place, line, false), of = label ? ' ' + label : '';
    const none = !next.length ? 'No hay salidas' + of + ' publicadas ahora mismo, así que no puedo decirte los retrasos.' : 'Las próximas ' + next.length + ' salidas' + of + ' no tienen retrasos importantes.';
    return makeTopic('De las próximas ' + next.length + ' salidas' + of + ', ' + plural(bad.length, 'tiene problemas', 'tienen problemas') + '.', bad.map((r) => rowSentence(r, false)), none);
  }
  function accBits(acc) {
    const bits = [];
    if (acc.stationInaccessible) bits.push('la estación está inaccesible para personas con movilidad reducida');
    if (acc.elevatorsOut) bits.push(plural(acc.elevatorsOut, 'ascensor fuera de servicio', 'ascensores fuera de servicio'));
    if (acc.escalatorsOut) bits.push(plural(acc.escalatorsOut, 'escalera mecánica fuera de servicio', 'escaleras mecánicas fuera de servicio'));
    if (acc.otherOut) bits.push(plural(acc.otherOut, 'otro elemento de accesibilidad averiado', 'otros elementos de accesibilidad averiados'));
    return bits;
  }
  function accessibilityTopic(b) {
    const bits = accBits(b.accessibility ?? {});
    const items = bits.length ? ['Atención, accesibilidad: ' + bits.join(', ') + '.'].concat((b.alerts ?? []).filter((a) => a.category === 'accessibility').slice(0, 2).map((a) => clean(a.text, 220))) : [];
    return makeTopic('', items, 'No constan avisos de ascensores o escaleras averiados.');
  }
  function alertList(station, board, alerts) {
    const lines = new Set([...(board.departures ?? []), ...(board.arrivals ?? [])].map((r) => r.line).filter(Boolean));
    const stationNorm = norm(station.name), seen = new Set(), spoken = [];
    const add = (cat, text) => { const k = norm(text).slice(0, 80); if (seen.has(k)) return; seen.add(k); spoken.push([PRIO[cat] ?? 4, (LEAD[cat] ?? LEAD.other) + clean(text)]); };
    (board.alerts ?? []).filter((a) => a.category !== 'accessibility').forEach((a) => add(a.category, a.text));
    const region = station.region;
    (alerts ?? []).filter((a) => a.active !== false && a.category !== 'accessibility' && (a.severity !== 'info' || a.category !== 'other') &&
      (!region || !(a.regions ?? []).length || a.regions.includes(region)) &&
      ((a.lines ?? []).some((l) => lines.has(l)) || (a.stationNames ?? []).some((nm) => { const n = norm(nm); return n && (stationNorm.includes(n) || n.includes(stationNorm)); })))
      .forEach((a) => add(a.category, a.text));
    return spoken.sort((x, y) => x[0] - y[0]).map((x) => x[1]);
  }
  function alertsTopic(station, board, alerts) {
    const items = alertList(station, board, alerts);
    return makeTopic(plural(items.length, 'aviso que puede afectar a esta estación.', 'avisos que pueden afectar a esta estación.'), items,
      'No hay otros avisos de huelgas, obras, autobuses o incidencias para esta estación.', 2);
  }
  const PROMPT = 'Puedes decir: salidas, llegadas, retrasos, ascensores, avisos, o ayuda.';
  const HELP = 'Puedes decir: salidas, para las próximas salidas. Llegadas. Retrasos, para ver solo los trenes con problemas. Ascensores. ' +
    'Avisos, para huelgas, obras y autobuses. También puedes concretar: salidas a Alcalá, llegadas desde Guadalajara, o línea C3. ' +
    'Avísame, para que te avise de nuevos retrasos graves mientras escuchas; no me avises, para dejar de hacerlo. ' +
    'Guardar como mi estación, y después: salidas de mi estación. Más, para seguir con la lista. Repite. Otra estación. Y salir, para terminar.';
  function briefText(station, board, alerts, now) {
    const parts = ['Estación de ' + station.name + '.'];
    const bits = accBits(board.accessibility ?? {});
    if (bits.length) parts.push('Atención: ' + bits.join(', ') + '.');
    const n = alertList(station, board, alerts).length;
    if (n) parts.push(plural(n, 'aviso puede afectar a la estación.', 'avisos pueden afectar a la estación.'));
    const first = upcomingRows(board.departures, now)[0];
    if (first) parts.push('Próxima salida: a las ' + rowSentence(first, false).replace(/^A las /, ''));
    else if (board.scheduleReady === false) parts.push('Los horarios se están cargando.');
    return parts.join(' ');
  }

  // Avisos espontáneos: salidas (de las próximas 10) canceladas o con 10 min o más de retraso
  const rowKey = (r) => (r.tripId ?? (r.line + '|' + r.scheduledTime + '|' + r.otherEnd)) + '|' + r.status + '|' + Math.floor((r.delayMin ?? 0) / 5);
  function problemRows(b, now) {
    return (b.departures ?? []).filter((r) => !r.expectedEpoch || r.expectedEpoch >= now - 60).sort((x, y) => (x.expectedEpoch ?? 0) - (y.expectedEpoch ?? 0)).slice(0, 10)
      .filter((r) => r.status === 'cancelled' || (r.delayMin ?? 0) >= 10);
  }
  const problemKeys = (b, now) => new Set(problemRows(b, now).map(rowKey));

  // ───────── Estado de la conversación ─────────
  const conv = { active: false, station: null, board: null, awaitingId: null, pending: null, topic: null, offset: 0, more: false, last: '', idle: 0, retries: 0, watch: true, seen: new Set(), busy: false };
  let sayId = 0, rec = null, listening = false, watchTimer = null, audioCtx = null;
  const nowSec = () => Math.floor(Date.now() / 1000);
  const stationById = (id) => (id ? S.stops.find((s) => s.id === id) : null);

  /** Habla y, al terminar, vuelve a escuchar (salvo que otra frase haya cortado esta). */
  function convSay(text, then) {
    const id = ++sayId;
    say(text); conv.busy = true;
    speak(text, () => { if (id !== sayId) return; conv.busy = false; if (!conv.active) return; if (then) then(); else listen(); });
  }
  function beep() {
    try {
      audioCtx = audioCtx || new (window.AudioContext || window.webkitAudioContext)();
      const o = audioCtx.createOscillator(), g = audioCtx.createGain();
      o.frequency.value = 880; g.gain.value = 0.15; o.connect(g); g.connect(audioCtx.destination); o.start(); o.stop(audioCtx.currentTime + 0.12);
    } catch (_) { /* sin pitido */ }
  }
  function endConversation(msg) {
    conv.active = false; conv.busy = false; sayId++; clearInterval(watchTimer); watchTimer = null;
    mic.classList.remove('on'); mic.setAttribute('aria-pressed', 'false');
    if (rec) { try { rec.abort(); } catch (_) { /* ya parado */ } }
    if (msg) { say(msg); speak(msg); } else stopSpeaking();
  }

  function listen() {
    if (!conv.active || listening || !SR) return;
    beep();
    setTimeout(() => {
      if (!conv.active || listening) return;
      rec = new SR(); rec.lang = 'es-ES'; rec.maxAlternatives = 5; rec.interimResults = false; rec.continuous = false;
      let done = false;
      rec.onstart = () => { listening = true; mic.classList.add('on'); };
      rec.onresult = (e) => { done = true; conv.retries = 0; const ph = Array.from(e.results[0] ?? []).map((a) => a.transcript); onHeard(ph); };
      rec.onerror = (e) => { done = true; onFail(e.error); };
      rec.onend = () => { listening = false; mic.classList.remove('on'); if (!done && conv.active) onFail('no-speech'); };
      try { rec.start(); } catch (_) { listening = false; onFail('start'); }
    }, 260);
  }
  function onFail(err) {
    if (!conv.active) return;
    if (err === 'no-speech' || err === 'aborted') {
      if (++conv.idle >= 2) convSay('No te oigo. Pulsa el botón del micrófono cuando quieras seguir.', () => endConversation());
      else convSay('¿Sigues ahí? Puedes decir ayuda, o salir.');
    } else if (err === 'not-allowed' || err === 'service-not-allowed') endConversation('No tengo permiso para usar el micrófono. Actívalo en los ajustes del navegador para este sitio.');
    else if (err === 'audio-capture') endConversation('No se detecta ningún micrófono.');
    else if (conv.retries++ < 2) setTimeout(listen, 900);
    else endConversation('El reconocimiento de voz no está disponible ahora (' + err + '). Pulsa el botón del micrófono para intentarlo de nuevo.');
  }

  function onHeard(phrases) {
    conv.idle = 0;
    const req = parseRequest(phrases);
    const st = conv.station, b = conv.board;
    switch (req.intent) {
      case 'exit': return convSay('De acuerdo, hasta luego.', () => endConversation());
      case 'stop': stopSpeaking(); return listen();
      case 'help': return convSay(HELP);
      case 'watchon': conv.watch = true; return convSay('Vale, te aviso si se cancela o se retrasa mucho algún tren de esta estación. ' + PROMPT);
      case 'watchoff': conv.watch = false; return convSay('De acuerdo, no te avisaré. ' + PROMPT);
      case 'other': conv.station = null; conv.board = null; conv.topic = null; conv.pending = null; return convSay('¿Qué estación?');
      case 'repeat': return convSay(conv.last || PROMPT);
      case 'more': {
        if (!conv.topic || !conv.more) return convSay('No hay más. ' + PROMPT);
        conv.offset = conv.topic.next(conv.offset); return readPage();
      }
      default:
    }
    const named = req.station ? matchStation([req.station], S.stops) : null;
    if (req.intent === 'sethome') {
      const target = named || st;
      if (!target) return convSay('¿Qué estación quieres guardar? Dime su nombre, o ábrela y di: guardar como mi estación.');
      prefs.home = target.id; save();
      return convSay('Guardada ' + target.name + ' como tu estación. Puedes decir: salidas de mi estación.');
    }
    const home = req.home ? stationById(prefs.home) : null;
    if (req.home && !named && !home) {
      return convSay(!S.stops.length ? 'Los datos de las estaciones todavía se están cargando. Inténtalo de nuevo en unos segundos.' : 'Todavía no has guardado tu estación. Abre una y di: guardar como mi estación.');
    }
    const target = named || home;
    if (target && (!st || target.id !== st.id)) { conv.pending = isQuestion(req) ? req : null; return openForConv(target); }
    if (!st && !target && isQuestion(req) && !req.station) {
      const last = stationById(prefs.last);
      if (last) { conv.pending = req; return openForConv(last); }
    }
    if (st && b) {
      if (isQuestion(req)) return answer(req, st, b, null);
      if (target) return convSay(briefText(st, b, S.alerts, nowSec()) + ' ' + PROMPT);
      return convSay('No te he entendido. ' + PROMPT);
    }
    const heard = phrases[0] ?? '';
    convSay(!S.stops.length ? 'Los datos de las estaciones todavía se están cargando. Inténtalo de nuevo en unos segundos.'
      : !heard ? 'No te he entendido. ¿Qué estación?'
      : req.station ? 'No he encontrado la estación ' + req.station + '. Dime otra vez el nombre de la estación.'
      : isQuestion(req) ? '¿De qué estación? Dime su nombre.' : 'No te he entendido. ¿Qué estación?');
  }

  function openForConv(s) {
    conv.station = s; conv.board = null; conv.topic = null; conv.awaitingId = s.id;
    setTab('map'); openStation(s);
  }
  function answer(req, st, b, header) {
    const now = nowSec(), size = req.singular ? 1 : 3;
    const eff = effective(req);
    const t = eff === 'departures' ? departuresTopic(b, now, req.place, req.line, size)
      : eff === 'arrivals' ? arrivalsTopic(b, now, req.place, req.line, size)
      : eff === 'delays' ? delaysTopic(b, now, req.place, req.line)
      : eff === 'access' ? accessibilityTopic(b) : alertsTopic(st, b, S.alerts);
    conv.topic = t; conv.offset = 0; readPage(header);
  }
  function readPage(header) {
    if (!conv.topic) return;
    const [text, more] = conv.topic.page(conv.offset);
    conv.more = more;
    convSay((header ? header + ' ' : '') + text + (more ? ' ¿Quieres más?' : ' ' + PROMPT));
    conv.last = text;
  }
  /** Llega el tablero de la estación que se pidió por voz. */
  function onConvBoard(station, board) {
    conv.station = station; conv.board = board; conv.awaitingId = null;
    prefs.last = station.id; save();
    conv.topic = null; conv.offset = 0; conv.more = false;
    conv.seen = problemKeys(board, nowSec());
    const req = conv.pending; conv.pending = null;
    if (req) answer(req, station, board, 'Estación de ' + station.name + '.');
    else convSay(briefText(station, board, S.alerts, nowSec()) + ' ' + PROMPT);
  }
  /** Cada 30 s se mira la estación abierta: si hay novedades graves y no se está hablando ni escuchando, se avisa. */
  async function watchTick() {
    const st = conv.station;
    if (!conv.active || !conv.watch || !st || conv.awaitingId || conv.busy || listening) return;
    let b; try { b = await j('api/v1/stations/' + (st.key ?? st.id) + '/board.json'); } catch (_) { return; }
    if (!conv.active || conv.station !== st || conv.busy || listening || conv.awaitingId) return;
    const now = nowSec(), fresh = problemRows(b, now).filter((r) => !conv.seen.has(rowKey(r)));
    conv.board = b; conv.seen = problemKeys(b, now);
    if (!fresh.length) return;
    convSay('Novedad en ' + st.name + '. ' + fresh.slice(0, 2).map((r) => rowSentence(r, false)).join(' ') + (fresh.length > 2 ? ' Y ' + (fresh.length - 2) + ' más; di retrasos para oírlos.' : ''));
  }

  function startConversation() {
    if (!SR) { say('Tu navegador no admite el reconocimiento de voz.'); return; }
    if (!synth) { say('Tu navegador no admite la lectura en voz alta, necesaria para la conversación.'); return; }
    Object.assign(conv, { active: true, station: null, board: null, awaitingId: null, pending: null, topic: null, offset: 0, more: false, last: '', idle: 0, retries: 0, watch: true, seen: new Set(), busy: false });
    mic.setAttribute('aria-pressed', 'true');
    clearInterval(watchTimer); watchTimer = setInterval(watchTick, 30000);
    prefs.sessions = (prefs.sessions ?? 0) + 1; save();
    convSay(stationById(prefs.home) ? '¿Qué estación? Puedes decir: mi estación.' : prefs.sessions <= 3 ? '¿Qué estación? Puedes decir, por ejemplo: salidas de Atocha.' : '¿Qué estación?');
  }
  function askStation() {
    if (conv.active) { endConversation('Conversación terminada.'); return; }
    startConversation();
  }
  mic.onclick = askStation;
  document.addEventListener('keydown', (e) => {
    if (!prefs.control || e.ctrlKey || e.metaKey || e.altKey || !panel.hidden) return;
    const t = e.target, tag = (t && t.tagName) || '';
    if (/INPUT|SELECT|TEXTAREA/.test(tag) || (t && t.isContentEditable)) return;
    if (e.key === 'v' || e.key === 'V') { e.preventDefault(); askStation(); }
  });

  // ───────── Al abrir una estación: botón «Escuchar», conversación y lectura automática ─────────
  window.addEventListener('station-board', (ev) => {
    const { station, board } = ev.detail;
    if (conv.active) {
      if (conv.awaitingId === station.id) onConvBoard(station, board);
      return; // con la conversación abierta no se lee el resumen largo
    }
    const text = summary(station, board, S.alerts, nowSec());
    if (prefs.audio) {
      const body = $v('#detail-body');
      if (body) {
        const b = document.createElement('button');
        b.type = 'button'; b.className = 'voz-listen'; b.textContent = '🔊 Escuchar la información de la estación';
        b.onclick = () => speak(text);
        const h = body.querySelector('h3'); if (h && h.nextSibling) body.insertBefore(b, h.nextSibling); else body.appendChild(b);
      }
      speak(text);
    }
  });
  const d = $v('#detail-close'); if (d) d.addEventListener('click', () => { if (!conv.active) stopSpeaking(); });

  // Primera visita: se ofrece el tutorial (solo una vez)
  if (!prefs.seen && (SR || synth)) setTimeout(() => openPanel(true), 1200);

  // Para pruebas y para quien quiera usarlo desde fuera
  window.AndenVoz = { matchStation, summary, speak, prefs, parseRequest, parseIntent, departuresTopic, delaysTopic, briefText, onHeard, conv };
})();
