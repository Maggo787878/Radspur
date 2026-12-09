'use strict';
if (location.search) history.replaceState(null, '', location.pathname);

const api = async (path, opts = {}) => {
  const res = await fetch(path, { ...opts, headers: { 'X-Radspur': '1', 'Content-Type': 'application/json', ...(opts.headers || {}) } });
  if (res.status === 401) { location.href = '/login'; throw new Error('unauthorized'); }
  if (!res.ok) throw new Error(await res.text());
  return res.status === 204 ? null : res.json();
};

const fmtTime = ts => new Date(ts).toLocaleString('de-AT');
const ago = ts => {
  const s = Math.round((Date.now() - ts) / 1000);
  if (s < 60) return `vor ${s} s`;
  if (s < 3600) return `vor ${Math.round(s / 60)} min`;
  if (s < 86400) return `vor ${Math.round(s / 3600)} h`;
  return `vor ${Math.round(s / 86400)} Tagen`;
};
const fmtDur = s => `${Math.floor(s / 3600)}:${String(Math.floor(s / 60) % 60).padStart(2, '0')} h`;
const sportLabel = t => ({ run: 'Laufen', zwift: 'Zwift' })[t.type] || 'Rad';
const isRun = t => t.type === 'run';
const pace = (m, s) => { if (!m || !s) return '–'; const spk = Math.round(s / (m / 1000)); return `${Math.floor(spk / 60)}:${String(spk % 60).padStart(2, '0')} /km`; };
const esc = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

// Linienfarbe auf der Karte = gewählte Buttonfarbe
const accentColor = () => getComputedStyle(document.documentElement).getPropertyValue('--accent').trim() || '#1f6feb';

const tiles = () => L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
  maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>-Mitwirkende',
  referrerPolicy: 'strict-origin-when-cross-origin' // OSM-Kachelserver verlangen einen Referer
});

// ---------- tabs ----------
let tourMap;
document.querySelectorAll('nav button').forEach(b => b.addEventListener('click', () => {
  document.querySelectorAll('nav button').forEach(x => x.classList.toggle('active', x === b));
  document.querySelectorAll('.tab').forEach(t => t.hidden = t.id !== 'tab-' + b.dataset.tab);
  const tab = b.dataset.tab;
  if (tab === 'tours') { initTourMap(); loadTours(); }
  else if (tab === 'routes') initRoutes();
  else if (tab === 'stats') loadStats();
  else if (tab === 'account') loadAccount();
  else if (tab === 'users') loadUsers();
  else phoneMap.invalidateSize();
}));

// ---------- phone ----------
const phoneMap = L.map('map-phone').setView([47.5, 13.5], 7);
tiles().addTo(phoneMap);
let marker, circle, trail, centered = false;

async function refreshPhone() {
  const st = await api('/api/web/status');
  const info = document.getElementById('phone-info');
  const l = st.last;
  if (l) {
    const pos = [l.lat, l.lon];
    if (!marker) { marker = L.marker(pos).addTo(phoneMap); circle = L.circle(pos, { radius: l.acc || 0 }).addTo(phoneMap); }
    marker.setLatLng(pos); circle.setLatLng(pos); circle.setRadius(l.acc || 0);
    if (!centered) { phoneMap.setView(pos, 16); centered = true; }
    info.innerHTML = `<dl>
      <dt>Zuletzt</dt><dd>${fmtTime(l.ts)} (${ago(l.ts)})</dd>
      <dt>Genauigkeit</dt><dd>${l.acc != null ? Math.round(l.acc) + ' m' : '–'}</dd>
      <dt>Akku</dt><dd>${l.battery != null ? l.battery + ' %' + (l.charging ? ' (lädt)' : '') : '–'}</dd>
      <dt>Quelle</dt><dd>${esc(l.source || '–')}</dd>
      <dt>Koordinaten</dt><dd><a href="https://www.openstreetmap.org/?mlat=${l.lat}&mlon=${l.lon}#map=17/${l.lat}/${l.lon}" target="_blank" rel="noopener">${l.lat.toFixed(5)}, ${l.lon.toFixed(5)}</a></dd>
    </dl>`;
  }
  const names = { ring: 'Klingeln', stop_ring: 'Klingeln stoppen', locate: 'Position anfordern' };
  document.getElementById('pending').textContent = st.pending.length
    ? 'Wartet auf Handy: ' + st.pending.map(c => names[c.type] + (c.delivered ? ' (zugestellt)' : '')).join(', ')
    : '';
}

async function refreshHistory() {
  const h = +document.getElementById('history').value;
  if (trail) { trail.remove(); trail = null; }
  if (!h) return;
  const pts = await api('/api/web/locations?since=' + (Date.now() - h * 3600e3));
  trail = L.polyline(pts.map(p => [p.lat, p.lon]), { color: accentColor(), weight: 3, opacity: .6 }).addTo(phoneMap);
}

const sendCmd = type => api('/api/web/commands', { method: 'POST', body: JSON.stringify({ type }) }).then(refreshPhone).catch(e => alert(e.message));
document.getElementById('btn-locate').onclick = () => sendCmd('locate');
document.getElementById('btn-ring').onclick = () => confirm('Handy jetzt mit voller Lautstärke klingeln lassen?') && sendCmd('ring');
document.getElementById('btn-stop').onclick = () => sendCmd('stop_ring');
document.getElementById('history').onchange = refreshHistory;

refreshPhone(); refreshHistory();
setInterval(refreshPhone, 15000);

// ---------- tours ----------
let tourLine;
function initTourMap() {
  if (tourMap) { tourMap.invalidateSize(); return; }
  tourMap = L.map('map-tour').setView([47.5, 13.5], 7);
  tiles().addTo(tourMap);
}

async function loadTours() {
  const tours = await api('/api/web/tours');
  const list = document.getElementById('tour-list');
  if (!tours.length) { list.innerHTML = '<p class="muted">Noch keine Touren hochgeladen.</p>'; return; }
  list.innerHTML = tours.map(t => `<div class="tour" data-id="${t.id}">
      <div><span class="badge ${isRun(t) ? 'run' : 'bike'}">${sportLabel(t)}</span> ${esc(t.name)} ${srcTag(t)}</div>
      <small>${fmtTime(t.startTs)} · ${(t.distanceM / 1000).toFixed(1)} km · ${fmtDur(t.movingS)}${isRun(t) ? ' · ' + pace(t.distanceM, t.movingS) : ''}</small>
    </div>`).join('');
  list.querySelectorAll('.tour').forEach(el => el.onclick = () => showTour(el.dataset.id));
}
const srcTag = t => (t.source === 'gpx' ? '<span class="src">GPX</span>' : t.source === 'manual' ? '<span class="src">manuell</span>' : '')
  + (t.edited ? ' <span class="src">bearbeitet</span>' : '');

async function showTour(id) {
  clearTrimLayers();
  document.querySelectorAll('.tour').forEach(el => el.classList.toggle('sel', el.dataset.id === id));
  const t = await api('/api/web/tours/' + id);
  const avg = t.movingS ? t.distanceM / t.movingS * 3.6 : 0;
  document.getElementById('tour-detail').innerHTML = `<div class="stats">
      <strong>${esc(t.name)}</strong>
      <span><b>${(t.distanceM / 1000).toFixed(2)}</b> km</span>
      <span><b>${fmtDur(t.movingS)}</b> in Bewegung</span>
      <span class="badge ${isRun(t) ? 'run' : 'bike'}">${sportLabel(t)}</span>
      ${isRun(t) ? `<span>Ø <b>${pace(t.distanceM, t.movingS)}</b></span>` : `<span>Ø <b>${avg.toFixed(1)}</b> km/h</span>`}
      ${t.maxSpeed > 0 ? `<span>max <b>${(t.maxSpeed * 3.6).toFixed(1)}</b> km/h</span>` : ''}
      <span>↑ <b>${Math.round(t.elevGain)}</b> m</span>
      ${t.points && t.points.length ? `<a href="/tours/${t.id}/gpx">GPX</a>` : '<span class="muted">ohne Streckenverlauf</span>'}
      <span class="tour-edit"><select id="tour-sport"><option value="bike">Rad</option><option value="run">Laufen</option><option value="zwift">Zwift</option></select>
        <button id="ren-tour" class="link">Umbenennen</button></span>
      <button id="edit-tour" class="link">Bearbeiten</button>
      <button id="del-tour" class="link">Löschen</button>
    </div>
    <div id="tour-editor" class="tour-editor" hidden></div>`;
  document.getElementById('edit-tour').onclick = () => openTourEditor(t);
  const patch = async (name, type) => {
    try { await api('/api/web/tours/' + t.id, { method: 'PATCH', body: JSON.stringify({ name, type }) }); }
    catch (e) { alert(e.message); }
    await loadTours(); showTour(String(t.id));
  };
  document.getElementById('tour-sport').value = t.type || 'bike';
  document.getElementById('tour-sport').onchange = e => patch(t.name, e.target.value);
  document.getElementById('ren-tour').onclick = () => { const n = prompt('Neuer Name:', t.name); if (n && n.trim()) patch(n.trim(), t.type); };
  document.getElementById('del-tour').onclick = async () => {
    if (!confirm('Tour wirklich löschen? Sie wird auch auf den Handys entfernt (beim nächsten Abgleich).')) return;
    await api('/api/web/tours/' + t.id, { method: 'DELETE' });
    if (tourLine) tourLine.remove();
    document.getElementById('tour-detail').textContent = 'Tour auswählen.';
    loadTours();
  };
  if (tourLine) { tourLine.remove(); tourLine = null; }
  if (t.points && t.points.length > 1) {
    tourLine = L.polyline(t.points.map(p => [p.lat, p.lon]), { color: '#c62828', weight: 4 }).addTo(tourMap);
    tourMap.fitBounds(tourLine.getBounds(), { padding: [20, 20] });
  }
}

// ---------- Konto ----------
let me = null;
api('/api/web/me').then(u => {
  me = u;
  document.getElementById('whoami').textContent = u.username + (u.role === 'admin' ? ' (Admin)' : '');
  document.getElementById('nav-users').hidden = u.role !== 'admin';
});

const fmtDate = ts => ts ? new Date(ts).toLocaleString('de-AT', { dateStyle: 'short', timeStyle: 'short' }) : '–';

async function loadAccount() {
  const devs = await api('/api/web/me/devices');
  const el = document.getElementById('device-list');
  if (!devs.length) { el.innerHTML = '<p class="muted">Noch kein Handy angemeldet.</p>'; return; }
  el.innerHTML = `<table class="list"><tr><th>Handy</th><th class="hide-sm">angemeldet</th><th>zuletzt aktiv</th><th></th></tr>` +
    devs.map(d => `<tr><td>${esc(d.name)}</td><td class="hide-sm">${fmtDate(d.created)}</td><td>${fmtDate(d.lastSeen)}</td>
      <td class="actions-cell"><button data-dev="${d.id}">Entfernen</button></td></tr>`).join('') + '</table>';
  el.querySelectorAll('[data-dev]').forEach(btn => btn.onclick = async () => {
    if (!confirm('Dieses Handy abmelden? Es muss sich danach neu anmelden.')) return;
    await api('/api/web/me/devices/' + btn.dataset.dev, { method: 'DELETE' }).catch(e => alert(e.message));
    loadAccount();
  });
}

document.getElementById('pw-form').onsubmit = async e => {
  e.preventDefault();
  const f = e.target, msg = document.getElementById('pw-msg');
  if (f.new.value !== f.new2.value) { msg.className = 'error'; msg.textContent = 'Die neuen Passwörter stimmen nicht überein.'; return; }
  try {
    await api('/api/web/me/password', { method: 'POST', body: JSON.stringify({ current: f.current.value, new: f.new.value }) });
    f.reset(); msg.className = 'ok'; msg.textContent = 'Passwort geändert. Andere Browser wurden abgemeldet.';
  } catch (err) { msg.className = 'error'; msg.textContent = err.message.trim(); }
};

// ---------- Benutzer (Admin) ----------
async function loadUsers() {
  const [users, invites] = await Promise.all([api('/api/web/admin/users'), api('/api/web/admin/invites')]);

  const il = document.getElementById('invite-list');
  il.innerHTML = invites.length ? `<table class="list"><tr><th>Offener Link</th><th>gültig bis</th><th></th></tr>` +
    invites.map(i => `<tr><td>${i.purpose === 'reset' ? 'Neues Passwort: ' + esc(i.target) : 'Einladung'}${i.note && i.purpose !== 'reset' ? ' – ' + esc(i.note) : ''}</td>
      <td>${fmtDate(i.expires)}</td><td class="actions-cell"><button data-inv="${i.id}">Widerrufen</button></td></tr>`).join('') + '</table>' : '';
  il.querySelectorAll('[data-inv]').forEach(btn => btn.onclick = async () => {
    await api('/api/web/admin/invites/' + btn.dataset.inv, { method: 'DELETE' }); loadUsers();
  });

  const ul = document.getElementById('user-list');
  ul.innerHTML = `<table class="list"><tr><th>Benutzer</th><th class="hide-sm">seit</th><th>zuletzt aktiv</th><th class="hide-sm">Handys</th><th></th></tr>` +
    users.map(u => {
      const self = me && u.id === me.id;
      return `<tr><td>${esc(u.username)} ${u.role === 'admin' ? '<span class="tag">Admin</span>' : ''} ${u.disabled ? '<span class="tag off">gesperrt</span>' : ''}</td>
      <td class="hide-sm">${fmtDate(u.created)}</td><td>${fmtDate(u.lastActive)}</td><td class="hide-sm">${u.devices}</td>
      <td class="actions-cell">${self ? '<span class="muted">du</span>' : `
        <button data-act="reset" data-id="${u.id}" data-name="${esc(u.username)}">Passwort-Link</button>
        <button data-act="${u.disabled ? 'enable' : 'disable'}" data-id="${u.id}" data-name="${esc(u.username)}">${u.disabled ? 'Entsperren' : 'Sperren'}</button>
        <button data-act="delete" data-id="${u.id}" data-name="${esc(u.username)}" class="danger">Löschen</button>`}</td></tr>`;
    }).join('') + '</table>';
  ul.querySelectorAll('[data-act]').forEach(btn => btn.onclick = () => userAction(btn.dataset.act, btn.dataset.id, btn.dataset.name));
}

async function userAction(act, id, name) {
  try {
    if (act === 'delete') {
      if (prompt(`Benutzer „${name}“ mit ALLEN Positionen und Touren endgültig löschen?\nZur Bestätigung den Benutzernamen eingeben:`) !== name) return;
      await api('/api/web/admin/users/' + id, { method: 'DELETE' });
    } else if (act === 'disable') {
      if (!confirm(`„${name}“ sperren? Anmeldung und Handy funktionieren dann sofort nicht mehr.`)) return;
      await api(`/api/web/admin/users/${id}/disable`, { method: 'POST' });
    } else if (act === 'enable') {
      await api(`/api/web/admin/users/${id}/enable`, { method: 'POST' });
    } else if (act === 'reset') {
      const r = await api(`/api/web/admin/users/${id}/reset`, { method: 'POST' });
      showLink(r.url);
    }
  } catch (e) { alert(e.message); }
  loadUsers();
}

function showLink(url) {
  document.getElementById('invite-result').hidden = false;
  const inp = document.getElementById('invite-url');
  inp.value = url; inp.select();
}

document.getElementById('invite-form').onsubmit = async e => {
  e.preventDefault();
  try {
    const r = await api('/api/web/admin/invites', { method: 'POST', body: JSON.stringify({ note: e.target.note.value }) });
    e.target.reset(); showLink(r.url); loadUsers();
  } catch (err) { alert(err.message); }
};
document.getElementById('invite-copy').onclick = async () => {
  const inp = document.getElementById('invite-url');
  try { await navigator.clipboard.writeText(inp.value); } catch { inp.select(); document.execCommand('copy'); }
  document.getElementById('invite-copy').textContent = 'Kopiert ✓';
  setTimeout(() => document.getElementById('invite-copy').textContent = 'Kopieren', 2000);
};

// ---------- Statistik ----------
const tz = Intl.DateTimeFormat().resolvedOptions().timeZone || 'Europe/Vienna';
let statsSport = '', statsUnit = 'weeks', statsData = null;
const km1 = m => (m / 1000).toLocaleString('de-AT', { maximumFractionDigits: m >= 100000 ? 0 : 1 }) + ' km';
const hm = s => s >= 3600 ? `${Math.floor(s / 3600)}:${String(Math.floor(s / 60) % 60).padStart(2, '0')} h` : `${Math.floor(s / 60)} min`;
const touren = n => n + (n === 1 ? ' Tour' : ' Touren');

document.getElementById('stats-xlsx').href = '/api/web/stats.xlsx?tz=' + encodeURIComponent(tz);
document.querySelectorAll('#stats-sport button').forEach(b => b.onclick = () => {
  statsSport = b.dataset.sport;
  document.querySelectorAll('#stats-sport button').forEach(x => x.classList.toggle('active', x === b));
  loadStats();
});
document.querySelectorAll('#stats-unit button').forEach(b => b.onclick = () => {
  statsUnit = b.dataset.unit;
  document.querySelectorAll('#stats-unit button').forEach(x => x.classList.toggle('active', x === b));
  renderChart();
});

async function loadStats() {
  statsData = await api(`/api/web/stats?tz=${encodeURIComponent(tz)}&sport=${statsSport}`);
  const d = statsData, run = statsSport === 'run';
  document.getElementById('stats-tiles').innerHTML = [['Diese Woche', d.week], ['Dieser Monat', d.month], ['Dieses Jahr', d.year], ['Gesamt', d.total]]
    .map(([l, t]) => `<div class="tile"><div class="t-label">${l}</div><div class="t-value">${km1(t.distanceM)}</div>
      <div class="t-sub">${touren(t.count)} · ${hm(t.movingS)}</div></div>`).join('');
  document.getElementById('stats-avg').innerHTML = d.total.count ? `
    <dt>pro Woche</dt><dd>${km1(d.perWeekM)}</dd>
    <dt>pro Tour</dt><dd>${km1(d.perTourM)}</dd>
    <dt>${run ? 'Ø Tempo' : 'Ø Geschwindigkeit'}</dt><dd>${run ? pace(d.total.distanceM, d.total.movingS) : (d.avgSpeed * 3.6).toFixed(1).replace('.', ',') + ' km/h'}</dd>
    <dt>Höhenmeter gesamt</dt><dd>${Math.round(d.total.elevGain).toLocaleString('de-AT')} m</dd>` : '<dd class="muted">Noch keine Touren.</dd>';
  const r = d.records, recs = [];
  if (r.longest) recs.push(['Längste', r.longest, km1(r.longest.distanceM)]);
  if (r.fastest) recs.push(['Schnellste (Ø)', r.fastest, isRun(r.fastest) ? pace(r.fastest.distanceM, r.fastest.movingS)
    : (r.fastest.distanceM / r.fastest.movingS * 3.6).toFixed(1).replace('.', ',') + ' km/h']);
  if (r.mostClimb) recs.push(['Meiste Höhenmeter', r.mostClimb, Math.round(r.mostClimb.elevGain) + ' m']);
  const rl = document.getElementById('stats-records');
  rl.innerHTML = recs.length ? recs.map(([l, t, v]) => `<div class="rec"><div><div class="r-sub">${l}</div>
      <a href="#" data-tour="${t.id}">${esc(t.name)}</a> <span class="badge ${isRun(t) ? 'run' : 'bike'}">${sportLabel(t)}</span></div>
      <div class="r-val">${v}</div></div>`).join('') : '<p class="muted">Noch keine Touren.</p>';
  rl.querySelectorAll('[data-tour]').forEach(a => a.onclick = async e => {
    e.preventDefault();
    document.querySelector('nav button[data-tab=tours]').click();
    await loadTours(); showTour(a.dataset.tour);
  });
  renderChart();
}

/** Säulendiagramm, eine Reihe (km je Zeitraum); Tooltip beim Überfahren. */
function renderChart() {
  if (!statsData) return;
  const periods = statsData[statsUnit];
  document.getElementById('chart-title').textContent = statsUnit === 'weeks' ? 'Kilometer pro Woche' : 'Kilometer pro Monat';
  const el = document.getElementById('chart'); el.textContent = '';
  // In echter Pixelbreite zeichnen, damit die Schrift auch am Handy lesbar bleibt.
  const W = Math.max(300, Math.round(el.clientWidth || 640)), H = W < 500 ? 200 : 220, L = 36, R = 8, T = 18, B = 34, n = periods.length;
  const maxKm = Math.max(0, ...periods.map(p => p.totals.distanceM / 1000));
  const step = maxKm <= 0 ? 10 : [1, 2, 5, 10, 20, 25, 50, 100, 200, 250, 500, 1000].find(s => maxKm / s <= 4) || 1000;
  const top = Math.max(step, Math.ceil(maxKm / step) * step);
  const x0 = i => L + i * (W - L - R) / n, bw = (W - L - R) / n;
  const y = km => T + (H - T - B) * (1 - km / top);
  const NS = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(NS, 'svg');
  svg.setAttribute('viewBox', `0 0 ${W} ${H}`);
  svg.setAttribute('role', 'img');
  svg.setAttribute('aria-label', (statsUnit === 'weeks' ? 'Kilometer pro Woche' : 'Kilometer pro Monat') + ', letzte 12');
  const add = (tag, attrs, text) => {
    const e = document.createElementNS(NS, tag);
    for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v);
    if (text != null) e.textContent = text;
    svg.appendChild(e); return e;
  };
  for (let v = 0; v <= top; v += step) {
    add('line', { x1: L, x2: W - R, y1: y(v), y2: y(v), class: 'grid' });
    add('text', { x: L - 6, y: y(v) + 4, 'text-anchor': 'end', class: 'axis' }, v);
  }
  const tip = document.createElement('div'); tip.className = 'chart-tip'; tip.hidden = true;
  const maxIdx = periods.findIndex(p => p.totals.distanceM / 1000 === maxKm && maxKm > 0);
  periods.forEach((p, i) => {
    const kmv = p.totals.distanceM / 1000, gap = Math.max(2, bw * 0.28);
    const bx = x0(i) + gap / 2, bwid = bw - gap, by = y(kmv), bh = (H - B) - by;
    let bar = null;
    if (kmv > 0) {
      const r = Math.min(4, bwid / 2, bh);
      // oben abgerundet, unten an der Grundlinie gerade
      bar = add('path', { class: 'bar', d: `M${bx},${H - B} V${by + r} Q${bx},${by} ${bx + r},${by} H${bx + bwid - r} Q${bx + bwid},${by} ${bx + bwid},${by + r} V${H - B} Z` });
    }
    if (i === maxIdx) add('text', { x: bx + bwid / 2, y: by - 5, 'text-anchor': 'middle', class: 'val' }, Math.round(kmv));
    if ((n - 1 - i) % 2 === 0) add('text', { x: bx + bwid / 2, y: H - B + 16, 'text-anchor': 'middle', class: 'axis' }, p.short);
    const hit = add('rect', { x: x0(i), y: T, width: bw, height: H - T - B, class: 'hit' });
    const show = () => {
      if (bar) bar.classList.add('hover');
      tip.textContent = `${p.label}: ${km1(p.totals.distanceM)} · ${touren(p.totals.count)}`;
      const box = el.getBoundingClientRect(), s = box.width / W;
      tip.style.left = Math.min(Math.max((bx + bwid / 2) * s, 70), box.width - 70) + 'px';
      tip.style.top = Math.min(by, H - B - 10) * s + 'px';
      tip.hidden = false;
    };
    const hide = () => { if (bar) bar.classList.remove('hover'); tip.hidden = true; };
    hit.addEventListener('mouseenter', show); hit.addEventListener('mouseleave', hide);
    hit.addEventListener('click', show);
  });
  svg.setAttribute('width', W); svg.setAttribute('height', H);
  if (statsUnit === 'weeks') add('text', { x: (L + W - R) / 2, y: H - 2, 'text-anchor': 'middle', class: 'axis' }, 'Kalenderwoche');
  el.append(svg, tip);
}

let chartResize;
window.addEventListener('resize', () => {
  clearTimeout(chartResize);
  chartResize = setTimeout(() => { if (!document.getElementById('tab-stats').hidden) renderChart(); }, 150);
});

// ---------- Routen planen ----------
const rt = { map: null, wps: [], labels: [], markers: [], line: null, result: null, id: null, dirty: false, ctrl: null, timer: null, hover: null };
const $ = id => document.getElementById(id);

function haversine(a, b) {
  const R = 6371000, toRad = x => x * Math.PI / 180;
  const dLat = toRad(b[0] - a[0]), dLon = toRad(b[1] - a[1]);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(toRad(a[0])) * Math.cos(toRad(b[0])) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(h));
}

async function initRoutes() {
  if (rt.map) { rt.map.invalidateSize(); loadRouteList(); return; }
  rt.map = L.map('map-route').setView([47.6, 13.5], 8);
  tiles().addTo(rt.map);
  rt.map.on('click', e => { addWaypoint([e.latlng.lat, e.latlng.lng]); });
  const profiles = await api('/api/web/route-profiles');
  $('rt-profile').innerHTML = profiles.map(p => `<option value="${esc(p.id)}">${esc(p.label)}</option>`).join('');
  $('rt-profile').onchange = () => { rt.dirty = true; scheduleCalc(); };
  $('rt-undo').onclick = () => { rt.wps.pop(); rt.labels.pop(); changed(); };
  $('rt-reverse').onclick = () => { rt.wps.reverse(); rt.labels.reverse(); changed(); };
  $('rt-loop').onclick = () => { if (rt.wps.length > 1) { rt.wps.push(rt.wps[0]); rt.labels.push(rt.labels[0]); changed(); } };
  $('rt-new').onclick = () => { if (!rt.dirty || confirm('Ungespeicherte Änderungen verwerfen?')) newRoute(); };
  $('rt-save').onclick = () => saveRoute().catch(e => rtStatus(e.message, true));
  const download = fmt => async () => {
    try { if (!rt.id || rt.dirty) await saveRoute(); location.href = `/routes/${rt.id}/gpx${fmt ? '?format=' + fmt : ''}`; }
    catch (e) { rtStatus(e.message, true); }
  };
  $('rt-gpx').onclick = download('');
  $('rt-osmand').onclick = download('osmand');
  $('rt-name').oninput = () => { rt.dirty = true; rt.nameTouched = true; };
  $('rt-search').onsubmit = async e => {
    e.preventDefault();
    const q = e.target.q.value.trim(); if (q.length < 2) return;
    const box = $('rt-results'); box.innerHTML = '<p class="muted">Suche …</p>';
    try {
      const hits = await api('/api/web/geocode?q=' + encodeURIComponent(q));
      box.innerHTML = hits.length ? hits.map((h, i) => `<button type="button" class="hit-item" data-i="${i}">${esc(h.name)}</button>`).join('')
        : '<p class="muted">Nichts gefunden.</p>';
      box.querySelectorAll('.hit-item').forEach(b => b.onclick = () => {
        const h = hits[+b.dataset.i];
        addWaypoint([h.lat, h.lon], h.name.split(',')[0]);
        rt.map.setView([h.lat, h.lon], Math.max(rt.map.getZoom(), 12));
        box.innerHTML = ''; e.target.q.value = '';
      });
    } catch (err) { box.innerHTML = `<p class="error">${esc(err.message)}</p>`; }
  };
  window.addEventListener('resize', () => { if (!$('tab-routes').hidden) drawElevation(); });
  newRoute();
  loadRouteList();
}

function rtStatus(msg, err) { const el = $('rt-status'); el.textContent = msg || ''; el.className = err ? 'error' : 'muted'; }

function newRoute() {
  rt.wps = []; rt.labels = []; rt.id = null; rt.result = null; rt.dirty = false; rt.nameTouched = false;
  $('rt-name').value = '';
  document.querySelectorAll('.rt-item').forEach(x => x.classList.remove('sel'));
  changed(false);
}

function addWaypoint(ll, label) { rt.wps.push(ll); rt.labels.push(label || ''); changed(); }

function insertWaypoint(ll) {
  // Zwischen die beiden Wegpunkte einfügen, deren Streckenabschnitt am nächsten liegt.
  const t = rt.result ? rt.result.track : null;
  if (!t || rt.wps.length < 2) return addWaypoint(ll);
  const nearestIdx = p => { let bi = 0, bd = Infinity; t.forEach((q, i) => { const d = haversine(p, q); if (d < bd) { bd = d; bi = i; } }); return bi; };
  const idx = nearestIdx(ll), wpIdx = rt.wps.map(nearestIdx);
  let at = rt.wps.length - 1;
  for (let i = 1; i < wpIdx.length; i++) if (idx <= wpIdx[i]) { at = i; break; }
  rt.wps.splice(at, 0, ll); rt.labels.splice(at, 0, '');
  changed();
}

function autoName() {
  if (rt.nameTouched) return;
  const named = rt.labels.filter(Boolean);
  $('rt-name').value = named.length >= 2 ? `${named[0]} – ${named[named.length - 1]}` : named[0] || '';
}

function changed(dirty = true) {
  if (dirty) rt.dirty = true;
  drawMarkers(); autoName(); scheduleCalc();
}

function drawMarkers() {
  rt.markers.forEach(m => m.remove()); rt.markers = [];
  const n = rt.wps.length;
  rt.wps.forEach((ll, i) => {
    const cls = i === 0 ? 'start' : (i === n - 1 && n > 1 ? 'end' : '');
    const icon = L.divIcon({ className: '', html: `<div class="wp-icon ${cls}">${i === 0 ? 'S' : (i === n - 1 ? 'Z' : i)}</div>`, iconSize: [24, 24], iconAnchor: [12, 12] });
    const m = L.marker(ll, { icon, draggable: true, title: rt.labels[i] || `Punkt ${i + 1}` }).addTo(rt.map);
    m.on('dragend', () => { const p = m.getLatLng(); rt.wps[i] = [p.lat, p.lng]; rt.labels[i] = ''; changed(); });
    m.on('click', () => { rt.wps.splice(i, 1); rt.labels.splice(i, 1); changed(); });
    rt.markers.push(m);
  });
}

function scheduleCalc() {
  clearTimeout(rt.timer);
  rt.timer = setTimeout(calcRoute, 250);
}

async function calcRoute() {
  if (rt.ctrl) rt.ctrl.abort();
  if (rt.wps.length < 2) {
    rt.result = null; drawRoute(); rtStatus(rt.wps.length ? 'Weiteren Punkt setzen …' : 'Start auf die Karte klicken oder suchen.'); return;
  }
  rt.ctrl = new AbortController();
  rtStatus('Berechne Route …');
  try {
    rt.result = await api('/api/web/route-calc', {
      method: 'POST', signal: rt.ctrl.signal,
      body: JSON.stringify({ profile: $('rt-profile').value, waypoints: rt.wps }),
    });
    rtStatus(''); drawRoute();
  } catch (e) {
    if (e.name === 'AbortError') return;
    rt.result = null; drawRoute(); rtStatus(e.message.trim(), true);
  }
}

function drawRoute() {
  if (rt.line) { rt.line.remove(); rt.line = null; }
  if (rt.turnLayer) { rt.turnLayer.remove(); rt.turnLayer = null; }
  const r = rt.result, st = $('rt-stats');
  if (!r) { st.innerHTML = ''; $('rt-elev').hidden = true; return; }
  rt.line = L.polyline(r.track.map(p => [p[0], p[1]]), { color: accentColor(), weight: 5, opacity: .85 }).addTo(rt.map);
  rt.line.on('click', e => { L.DomEvent.stopPropagation(e); insertWaypoint([e.latlng.lat, e.latlng.lng]); });
  // Route ganz zeigen, wenn sie aus dem sichtbaren Ausschnitt ragt
  if (!rt.map.getBounds().contains(rt.line.getBounds())) rt.map.fitBounds(rt.line.getBounds(), { padding: [30, 30] });
  // Abbiegehinweise als kleine Punkte; Überfahren zeigt die Ansage
  const turns = (r.turns || []).filter(t => t.cmd !== 'C' && t.cmd !== 'BL' && r.track[t.i]);
  rt.turnLayer = L.layerGroup(turns.map(t => L.circleMarker([r.track[t.i][0], r.track[t.i][1]],
    { radius: 4, color: '#fff', weight: 1.5, fillColor: '#d29922', fillOpacity: 1, bubblingMouseEvents: false })
    .bindTooltip(esc(t.text || ''), { direction: 'top' }))).addTo(rt.map);
  rt.markers.forEach(m => m.bringToFront && m.bringToFront());
  const h = Math.floor(r.timeS / 3600), m = Math.round(r.timeS / 60) % 60;
  st.innerHTML = `<dt>Distanz</dt><dd>${(r.distanceM / 1000).toFixed(1).replace('.', ',')} km</dd>
    <dt>Anstieg</dt><dd>↑ ${Math.round(r.ascendM)} m</dd><dt>Abstieg</dt><dd>↓ ${Math.round(r.descendM)} m</dd>
    <dt>Zeit (geschätzt)</dt><dd>ca. ${h}:${String(m).padStart(2, '0')} h</dd>
    ${r.turns ? `<dt>Abbiegehinweise</dt><dd>${turns.length}</dd>` : ''}`;
  $('rt-elev').hidden = false;
  rt.map.invalidateSize();
  drawElevation();
}

/** Höhenprofil: Fläche über der Distanz; Überfahren zeigt km/Höhe und markiert die Stelle auf der Karte. */
function drawElevation() {
  const el = $('rt-elev'), r = rt.result;
  if (!r || el.hidden) return;
  el.textContent = '';
  const dist = [0];
  for (let i = 1; i < r.track.length; i++) dist.push(dist[i - 1] + haversine(r.track[i - 1], r.track[i]));
  const total = dist[dist.length - 1] || 1, eles = r.track.map(p => p[2]);
  let lo = Math.min(...eles), hi = Math.max(...eles);
  const step = [10, 20, 50, 100, 200, 250, 500, 1000].find(s => (hi - lo) / s <= 4) || 1000;
  lo = Math.floor(lo / step) * step; hi = Math.max(lo + step, Math.ceil(hi / step) * step);
  const W = Math.max(300, el.clientWidth - 16), H = 140, L0 = 44, R0 = 8, T0 = 8, B0 = 22;
  const x = d => L0 + (W - L0 - R0) * d / total, y = e => T0 + (H - T0 - B0) * (1 - (e - lo) / (hi - lo));
  const NS = 'http://www.w3.org/2000/svg', svg = document.createElementNS(NS, 'svg');
  svg.setAttribute('width', W); svg.setAttribute('height', H);
  svg.setAttribute('role', 'img'); svg.setAttribute('aria-label', `Höhenprofil von ${lo} bis ${hi} m`);
  const add = (tag, attrs, text) => { const e = document.createElementNS(NS, tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v); if (text != null) e.textContent = text; svg.appendChild(e); return e; };
  for (let v = lo; v <= hi; v += step) { add('line', { x1: L0, x2: W - R0, y1: y(v), y2: y(v), class: 'grid' }); add('text', { x: L0 - 6, y: y(v) + 4, 'text-anchor': 'end', class: 'axis' }, v + ' m'); }
  const kmStep = [1, 2, 5, 10, 20, 25, 50, 100].find(s => total / 1000 / s <= 8) || 100;
  for (let k = 0; k <= total / 1000; k += kmStep) add('text', { x: x(k * 1000), y: H - 6, 'text-anchor': 'middle', class: 'axis' }, k + ' km');
  // Für die Linie höchstens ~1 Punkt pro Pixel
  const every = Math.max(1, Math.floor(r.track.length / W));
  let d = '';
  for (let i = 0; i < r.track.length; i += every) d += (d ? 'L' : 'M') + x(dist[i]).toFixed(1) + ',' + y(eles[i]).toFixed(1);
  d += 'L' + x(total).toFixed(1) + ',' + y(eles[eles.length - 1]).toFixed(1);
  add('path', { d: d + `L${x(total)},${H - B0}L${L0},${H - B0}Z`, class: 'area' });
  add('path', { d, class: 'line' });
  const cursor = add('line', { y1: T0, y2: H - B0, class: 'cursor', visibility: 'hidden' });
  const tip = document.createElement('div'); tip.className = 'tip'; tip.hidden = true;
  const hit = add('rect', { x: L0, y: T0, width: W - L0 - R0, height: H - T0 - B0, fill: 'transparent' });
  const move = ev => {
    const bx = svg.getBoundingClientRect(), px = ev.clientX - bx.left;
    const target = Math.max(0, Math.min(total, (px - L0) / (W - L0 - R0) * total));
    let i = dist.findIndex(v => v >= target); if (i < 0) i = dist.length - 1;
    cursor.setAttribute('x1', x(dist[i])); cursor.setAttribute('x2', x(dist[i])); cursor.setAttribute('visibility', 'visible');
    tip.textContent = `${(dist[i] / 1000).toFixed(1).replace('.', ',')} km · ${Math.round(eles[i])} m`;
    tip.style.left = Math.min(Math.max(x(dist[i]) + 8, 60), W - 50) + 'px'; tip.hidden = false;
    const ll = [r.track[i][0], r.track[i][1]];
    if (!rt.hover) rt.hover = L.circleMarker(ll, { radius: 7, color: '#fff', weight: 2, fillColor: accentColor(), fillOpacity: 1 }).addTo(rt.map);
    else rt.hover.setLatLng(ll);
  };
  const leave = () => { cursor.setAttribute('visibility', 'hidden'); tip.hidden = true; if (rt.hover) { rt.hover.remove(); rt.hover = null; } };
  hit.addEventListener('mousemove', move); hit.addEventListener('mouseleave', leave);
  hit.addEventListener('touchmove', e => { move(e.touches[0]); e.preventDefault(); }, { passive: false });
  hit.addEventListener('touchend', leave);
  el.append(svg, tip);
}

async function saveRoute() {
  if (rt.wps.length < 2) throw new Error('Mindestens Start und Ziel setzen');
  const body = JSON.stringify({ name: $('rt-name').value, profile: $('rt-profile').value, waypoints: rt.wps });
  rtStatus('Speichere …');
  const res = rt.id ? await api('/api/web/routes/' + rt.id, { method: 'PUT', body })
                    : await api('/api/web/routes', { method: 'POST', body });
  rt.id = res.id; rt.dirty = false;
  rtStatus('Gespeichert.');
  await loadRouteList();
}

async function loadRouteList() {
  const list = await api('/api/web/routes'), el = $('rt-list');
  if (!list.length) { el.innerHTML = '<p class="muted">Noch keine Routen gespeichert.</p>'; return; }
  el.innerHTML = list.map(r => `<div class="rt-item${r.id === rt.id ? ' sel' : ''}" data-id="${r.id}">
      <div class="rt-main"><div>${esc(r.name)}</div><small>${(r.distanceM / 1000).toFixed(1).replace('.', ',')} km · ↑ ${Math.round(r.ascendM)} m</small></div>
      <a class="button" href="/routes/${r.id}/gpx" title="GPX herunterladen">GPX</a>
      <button type="button" class="link" data-del="${r.id}" title="Löschen">✕</button></div>`).join('');
  el.querySelectorAll('.rt-item').forEach(item => item.onclick = async e => {
    if (e.target.closest('a')) return;
    const del = e.target.closest('[data-del]');
    if (del) {
      if (!confirm('Route löschen?')) return;
      await api('/api/web/routes/' + del.dataset.del, { method: 'DELETE' });
      if (rt.id === +del.dataset.del) newRoute();
      return loadRouteList();
    }
    if (rt.dirty && !confirm('Ungespeicherte Änderungen verwerfen?')) return;
    const r = await api('/api/web/routes/' + item.dataset.id);
    clearTimeout(rt.timer); if (rt.ctrl) rt.ctrl.abort(); // ausstehende Berechnung verwerfen
    rt.id = r.id; rt.wps = r.waypoints; rt.labels = r.waypoints.map(() => ''); rt.nameTouched = true;
    $('rt-name').value = r.name; $('rt-profile').value = r.profile;
    rt.result = { track: r.track, distanceM: r.distanceM, ascendM: r.ascendM, descendM: r.descendM, timeS: r.timeS, turns: r.turns };
    rt.dirty = false;
    drawMarkers(); drawRoute(); rtStatus('');
    rt.map.fitBounds(L.latLngBounds(r.track.map(p => [p[0], p[1]])), { padding: [30, 30] });
    el.querySelectorAll('.rt-item').forEach(x => x.classList.toggle('sel', x === item));
  });
}

// ---------- Touren nachtragen ----------
(() => {
  const box = document.getElementById('add-tour'), gpxForm = document.getElementById('gpx-form'), manForm = document.getElementById('manual-form');
  document.getElementById('add-tour-btn').onclick = () => {
    box.hidden = !box.hidden;
    const now = new Date();
    if (!manForm.date.value) manForm.date.value = now.toLocaleDateString('sv-SE'); // JJJJ-MM-TT, lokal
    if (!manForm.time.value) manForm.time.value = `${String(now.getHours()).padStart(2, '0')}:00`;
  };
  document.querySelectorAll('#add-mode button').forEach(b => b.onclick = () => {
    document.querySelectorAll('#add-mode button').forEach(x => x.classList.toggle('active', x === b));
    gpxForm.hidden = b.dataset.mode !== 'gpx'; manForm.hidden = b.dataset.mode !== 'manual';
  });

  gpxForm.onsubmit = async e => {
    e.preventDefault();
    const out = document.getElementById('gpx-result'), btn = gpxForm.querySelector('button[type=submit]');
    out.textContent = ''; btn.disabled = true;
    let last = null;
    for (const f of gpxForm.files.files) {
      const line = document.createElement('div'); line.textContent = f.name + ' …'; out.appendChild(line);
      try {
        const r = await api(`/api/web/tours/import-gpx?sport=${gpxForm.sport.value}&tz=${encodeURIComponent(tz)}`,
          { method: 'POST', body: await f.text(), headers: { 'Content-Type': 'application/gpx+xml' } });
        line.className = r.existed ? 'dup' : 'ok';
        line.textContent = `${f.name}: ${r.existed ? 'bereits vorhanden' : r.name + ', ' + (r.distanceM / 1000).toFixed(1).replace('.', ',') + ' km'}`;
        last = r.id;
      } catch (err) { line.className = 'error'; line.textContent = `${f.name}: ${err.message.trim()}`; }
    }
    btn.disabled = false; gpxForm.files.value = '';
    await loadTours();
    if (last) showTour(String(last));
  };

  manForm.onsubmit = async e => {
    e.preventDefault();
    const f = manForm, msg = document.getElementById('manual-msg');
    const [h, m] = f.dur.value.split(':').map(Number);
    const body = {
      name: f.name.value, type: f.type.value,
      startTs: new Date(`${f.date.value}T${f.time.value}`).getTime(),
      distanceM: Math.round(parseFloat(f.km.value) * 1000), movingS: h * 3600 + m * 60,
      elevGain: Number(f.elev.value || 0),
    };
    try {
      const r = await api('/api/web/tours/manual', { method: 'POST', body: JSON.stringify(body) });
      msg.className = 'ok'; msg.textContent = 'Gespeichert.';
      f.name.value = ''; f.km.value = ''; f.dur.value = ''; f.elev.value = '0';
      await loadTours(); showTour(String(r.id));
    } catch (err) { msg.className = 'error'; msg.textContent = err.message.trim(); }
  };
})();

// ---------- Tour nachbearbeiten ----------
let trimLayers = [];
function clearTrimLayers() { trimLayers.forEach(l => l.remove()); trimLayers = []; if (tourLine) tourLine.setStyle({ opacity: 1 }); }

function openTourEditor(t) {
  const ed = document.getElementById('tour-editor');
  const pts = t.points || [], n = pts.length;
  // Karte an die geänderte Höhe anpassen und die ganze Tour zeigen
  const refit = () => setTimeout(() => {
    tourMap.invalidateSize();
    if (n > 1) tourMap.fitBounds(L.latLngBounds(pts.map(p => [p.lat, p.lon])), { padding: [20, 20] });
  }, 0);
  if (!ed.hidden) { ed.hidden = true; clearTrimLayers(); refit(); return; }
  ed.hidden = false;
  const h = Math.floor(t.movingS / 3600), m = Math.round(t.movingS / 60) % 60;
  ed.innerHTML = `
    ${n > 1 ? `<section>
      <h4>Zuschneiden</h4>
      <p class="muted">Anfang und Ende verschieben – z. B. wenn die Aufzeichnung zu spät beendet wurde. Rot bleibt, grau fällt weg.</p>
      <label>Anfang <input type="range" id="trim-from" min="0" max="${n - 1}" value="0"></label>
      <label>Ende <input type="range" id="trim-to" min="0" max="${n - 1}" value="${n - 1}"></label>
      <p id="trim-info" class="muted"></p>
      <button type="button" id="trim-save">Zuschneiden &amp; neu berechnen</button>
    </section>
    <section>
      <h4>GPS-Ausreißer filtern</h4>
      <p class="muted">Berechnet Distanz, Zeit, Höchstgeschwindigkeit und Höhenmeter mit der verbesserten GPS-Filterung neu${t.source !== 'gpx' ? ' und entfernt Zickzack-Punkte aus der Strecke' : ''}.</p>
      <button type="button" id="recalc-save">Neu berechnen</button>
    </section>` : ''}
    <section>
      <h4>Werte korrigieren</h4>
      <div class="row4">
        <label>km <input type="number" id="ev-km" min="0.1" max="1000" step="0.01" value="${(t.distanceM / 1000).toFixed(2)}"></label>
        <label>Zeit (h:mm) <input id="ev-dur" value="${h}:${String(m).padStart(2, '0')}" pattern="\\d{1,2}:[0-5]\\d"></label>
        <label>Höhenmeter <input type="number" id="ev-elev" min="0" max="20000" value="${Math.round(t.elevGain)}"></label>
        <label>max km/h <input type="number" id="ev-max" min="0" max="108" step="0.1" value="${(t.maxSpeed * 3.6).toFixed(1)}"></label>
      </div>
      <button type="button" id="values-save">Werte speichern</button>
    </section>
    <p id="edit-msg"></p>
    <p class="muted small-note">Bearbeitungen gelten am Server (Weboberfläche, Statistik, Excel). Ein erneuter Upload vom Handy überschreibt sie nicht; die Tour am Handy selbst bleibt unverändert.</p>`;
  refit();
  const msg = (text, err) => { const el = document.getElementById('edit-msg'); el.textContent = text; el.className = err ? 'error' : 'ok'; };
  const done = async () => { clearTrimLayers(); await loadTours(); showTour(String(t.id)); };

  if (n > 1) {
    const from = document.getElementById('trim-from'), to = document.getElementById('trim-to');
    const fmtT = ts => new Date(ts).toLocaleTimeString('de-AT', { hour: '2-digit', minute: '2-digit' });
    const update = () => {
      let a = +from.value, b = +to.value;
      if (a >= b) { if (document.activeElement === from) a = from.value = Math.max(0, b - 1); else b = to.value = Math.min(n - 1, a + 1); }
      clearTrimLayers();
      if (tourLine) tourLine.setStyle({ opacity: 0 });
      const ll = pts.map(p => [p.lat, p.lon]);
      const grey = { color: '#9aa1a8', weight: 4, opacity: .7, dashArray: '6 6' };
      if (a > 0) trimLayers.push(L.polyline(ll.slice(0, a + 1), grey).addTo(tourMap));
      if (b < n - 1) trimLayers.push(L.polyline(ll.slice(b), grey).addTo(tourMap));
      trimLayers.push(L.polyline(ll.slice(a, b + 1), { color: '#c62828', weight: 4 }).addTo(tourMap));
      trimLayers.push(L.circleMarker(ll[a], { radius: 7, color: '#fff', weight: 2, fillColor: '#2e7d32', fillOpacity: 1 }).addTo(tourMap));
      trimLayers.push(L.circleMarker(ll[b], { radius: 7, color: '#fff', weight: 2, fillColor: '#c62828', fillOpacity: 1 }).addTo(tourMap));
      const mins = Math.round((pts[b].ts - pts[a].ts) / 60000);
      document.getElementById('trim-info').textContent =
        `${fmtT(pts[a].ts)} – ${fmtT(pts[b].ts)} Uhr (${Math.floor(mins / 60)}:${String(mins % 60).padStart(2, '0')} h), ${b - a + 1} von ${n} Punkten`;
    };
    from.oninput = update; to.oninput = update; update();
    document.getElementById('trim-save').onclick = async () => {
      if (+from.value === 0 && +to.value === n - 1) return msg('Nichts abgeschnitten.', true);
      if (!confirm('Abgeschnittene Teile werden endgültig entfernt. Fortfahren?')) return;
      try { await api(`/api/web/tours/${t.id}/trim`, { method: 'POST', body: JSON.stringify({ from: +from.value, to: +to.value }) }); await done(); }
      catch (e) { msg(e.message.trim(), true); }
    };
    document.getElementById('recalc-save').onclick = async () => {
      try {
        const r = await api(`/api/web/tours/${t.id}/recalc`, { method: 'POST' });
        await done();
        alert(`Neu berechnet: ${(r.before / 1000).toFixed(2).replace('.', ',')} km → ${(r.distanceM / 1000).toFixed(2).replace('.', ',')} km, max ${(r.maxSpeed * 3.6).toFixed(1).replace('.', ',')} km/h`);
      } catch (e) { msg(e.message.trim(), true); }
    };
  }
  document.getElementById('values-save').onclick = async () => {
    const dur = document.getElementById('ev-dur').value.match(/^(\d{1,2}):([0-5]\d)$/);
    if (!dur) return msg('Zeit bitte als h:mm angeben, z. B. 1:45', true);
    const body = {
      distanceM: Math.round(parseFloat(document.getElementById('ev-km').value) * 1000),
      movingS: (+dur[1]) * 3600 + (+dur[2]) * 60,
      elevGain: Number(document.getElementById('ev-elev').value || 0),
      maxSpeed: Number(document.getElementById('ev-max').value || 0) / 3.6,
    };
    try { await api(`/api/web/tours/${t.id}/values`, { method: 'POST', body: JSON.stringify(body) }); await done(); }
    catch (e) { msg(e.message.trim(), true); }
  };
}

// ---------- Einstellungen: Darstellung ----------
const ui = { s: { theme: 'system', style: 'standard', accent: '' }, timer: null };
const ACCENTS = [['#1f6feb', 'Blau'], ['#3537c4', 'Radspur-Indigo'], ['#7048e8', 'Lila'], ['#d6336c', 'Pink'],
  ['#e8590c', 'Orange'], ['#2f9e44', 'Grün'], ['#0c8599', 'Türkis'], ['#495057', 'Grau']];

function renderSettings() {
  const s = ui.s;
  document.querySelectorAll('#set-theme button').forEach(b => b.classList.toggle('active', b.dataset.v === s.theme));
  document.querySelectorAll('#set-style button').forEach(b => b.classList.toggle('active', b.dataset.v === s.style));
  const box = document.getElementById('set-accent');
  if (!box.children.length) {
    const def = document.createElement('button');
    def.type = 'button'; def.className = 'swatch-default'; def.dataset.c = ''; def.textContent = 'Standard';
    def.title = 'Farbe des gewählten Stils';
    def.onclick = () => setUI({ accent: '' });
    box.append(def);
    for (const [c, name] of ACCENTS) {
      const b = document.createElement('button');
      b.type = 'button'; b.className = 'swatch'; b.dataset.c = c; b.title = name; b.setAttribute('aria-label', name);
      b.style.background = c;
      box.append(b);
    }
    const custom = document.createElement('label');
    custom.className = 'swatch custom'; custom.title = 'Eigene Farbe';
    custom.innerHTML = '<input type="color" id="set-accent-custom" aria-label="Eigene Farbe">';
    box.append(custom);
    box.querySelectorAll('button.swatch').forEach(b => b.onclick = () => setUI({ accent: b.dataset.c }));
    const inp = custom.querySelector('input');
    inp.oninput = () => setUI({ accent: inp.value.toLowerCase() }, false);   // Vorschau beim Ziehen
    inp.onchange = () => setUI({ accent: inp.value.toLowerCase() });
  }
  const preset = ACCENTS.some(([c]) => c === s.accent) || !s.accent;
  box.querySelectorAll('button.swatch').forEach(b => b.classList.toggle('sel', b.dataset.c === s.accent));
  box.querySelector('.swatch-default').classList.toggle('active', !s.accent);
  const custom = box.querySelector('.swatch.custom');
  custom.classList.toggle('sel', !preset);
  if (!preset) { custom.style.background = s.accent; custom.querySelector('input').value = s.accent; }
  else { custom.style.background = ''; custom.querySelector('input').value = s.accent || accentColor(); }
}

function setUI(change, save = true) {
  ui.s = { ...ui.s, ...change };
  window.radspurUI.save(ui.s);
  renderSettings();
  // vorhandene Kartenlinien umfärben
  const c = accentColor();
  if (typeof rt !== 'undefined' && rt.line) rt.line.setStyle({ color: c });
  if (typeof trail !== 'undefined' && trail) trail.setStyle({ color: c });
  if (!save) return;
  clearTimeout(ui.timer);
  ui.timer = setTimeout(async () => {
    const msg = document.getElementById('set-msg');
    try { ui.s = await api('/api/web/me/settings', { method: 'PUT', body: JSON.stringify(ui.s) }); msg.textContent = 'Gespeichert.'; msg.className = 'muted'; }
    catch (e) { msg.textContent = 'Nicht gespeichert: ' + e.message; msg.className = 'error'; }
    setTimeout(() => { if (msg.textContent === 'Gespeichert.') msg.textContent = ''; }, 2000);
  }, 300);
}

document.querySelectorAll('#set-theme button').forEach(b => b.onclick = () => setUI({ theme: b.dataset.v }));
document.querySelectorAll('#set-style button').forEach(b => b.onclick = () => setUI({ style: b.dataset.v }));
renderSettings();
// Stand vom Server übernehmen (gilt auf allen Geräten), Kopie im Browser für den nächsten Seitenaufruf
api('/api/web/me/settings').then(s => { ui.s = s; window.radspurUI.save(s); renderSettings(); }).catch(() => {});
