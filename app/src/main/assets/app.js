'use strict';
// ---- talking to the phone side ----
let seq = 0;
const waiting = new Map();
function api(method, args) {
  return new Promise((ok, no) => {
    const id = ++seq;
    waiting.set(id, r => r.ok ? ok(r.value) : no(Object.assign(new Error(r.error), r)));
    Native.call(id, method, JSON.stringify(args || {}));
  });
}
function onReply(id, r) { const f = waiting.get(id); waiting.delete(id); if (f) f(r); }

// ---- small helpers ----
const page = document.getElementById('page');
function el(tag, props, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (k === 'on') e.onclick = v; else if (k === 'cls') e.className = v; else if (k in e) e[k] = v; else e.setAttribute(k, v);
  }
  for (const k of kids.flat()) if (k != null) e.append(k);
  return e;
}
let toastTimer;
function toast(text) {
  const t = document.getElementById('toast');
  t.textContent = text; t.className = 'show';
  clearTimeout(toastTimer); toastTimer = setTimeout(() => t.className = '', Math.max(2500, text.length * 60));
}
const btn = (text, on, cls, label) => el('button', { on, cls: cls || '', 'aria-label': label || text }, text);
async function busy(b, text, job) {
  const old = b.textContent; b.disabled = true; b.textContent = text;
  try { return await job(); } catch (e) { toast(e.message); } finally { b.disabled = false; b.textContent = old; }
}

// ---- button layouts, one per kind of device. Each key is [what to send, what to show, spoken name] ----
const LAYOUTS = {
  'sony-bdp': {
    kind: 'Sony Blu-ray player', back: ['Return', 'Back'],
    pad: { up: 'Up', down: 'Down', left: 'Left', right: 'Right', ok: 'Confirm' },
    top: [['Eject', '⏏ Eject'], ['Home', 'Home'], ['Return', 'Back']],
    rows: [
      [['Prev', '⏮︎', 'Previous chapter'], ['Rewind', '⏪︎', 'Rewind'], ['Forward', '⏩︎', 'Fast forward'], ['Next', '⏭︎', 'Next chapter']],
      [['Play', '▶︎', 'Play'], ['Pause', '⏸︎', 'Pause'], ['Stop', '⏹︎', 'Stop']],
      [['TopMenu', 'Disc menu'], ['PopUpMenu', 'Pop-up'], ['Options', 'Options']],
      [['SubTitle', 'Subtitles'], ['Audio', 'Audio'], ['Display', 'Info']]],
    num: n => 'Num' + n, colors: { Red: 'Red', Green: 'Green', Yellow: 'Yellow', Blue: 'Blue' }
  },
  'lg-webos': {
    kind: 'LG TV', lists: true,
    pad: { up: 'UP', down: 'DOWN', left: 'LEFT', right: 'RIGHT', ok: 'ENTER' },
    top: [['HOME', 'Home'], ['BACK', 'Back'], ['MENU', 'Settings']],
    rows: [
      [['REWIND', '⏪︎', 'Rewind'], ['PLAY', '▶︎', 'Play'], ['PAUSE', '⏸︎', 'Pause'], ['FASTFORWARD', '⏩︎', 'Fast forward']],
      [['CHANNELDOWN', 'CH −', 'Channel down'], ['CHANNELUP', 'CH +', 'Channel up'], ['INFO', 'Info'], ['EXIT', 'Exit']]],
    num: n => String(n), colors: { Red: 'RED', Green: 'GREEN', Yellow: 'YELLOW', Blue: 'BLUE' }
  }
};

// ---- state and navigation ----
let S = { devices: [], movie: {} }, view = null, update = null, version = null;
async function refresh() { S = await api('state'); }
function show(fn, back) {
  view = { fn, back }; stopHold(); Native.volumeKeys(false);
  page.replaceChildren(); fn(); window.scrollTo(0, 0);
}
function onBack() { if (view && view.back) view.back(); else Native.leave(); }
const head = (title, back, ...extra) => el('header', {}, back ? btn('‹', back, 'icon', 'Back') : null, el('h1', {}, title), ...extra);
const dev = id => S.devices.find(d => d.id === id);
const tv = () => dev(S.movie.tv) || S.devices.find(d => d.type === 'lg-webos' && d.paired);

// ---- sending buttons ----
const inFlight = {};
async function press(d, key) {
  if ((inFlight[d.id] || 0) > 3) return; // don't pile up presses if the device is slow
  inFlight[d.id] = (inFlight[d.id] || 0) + 1;
  try { await api('press', { id: d.id, key }); }
  catch (e) { stopHold(); toast(e.message); }
  finally { inFlight[d.id]--; }
}
let holdT;
function stopHold() { clearTimeout(holdT); document.querySelectorAll('.down').forEach(b => b.classList.remove('down')); }
function key(d, code, text, label, opt = {}) {
  const b = el('button', { cls: opt.cls || '', 'aria-label': label || text }, text);
  const go = () => press(d, code);
  if (opt.repeat) {
    b.onpointerdown = () => {
      Native.haptic(); b.classList.add('down'); go();
      const again = () => { go(); holdT = setTimeout(again, 180); };
      holdT = setTimeout(again, 450);
    };
    b.onpointerup = b.onpointerleave = b.onpointercancel = stopHold;
    b.oncontextmenu = e => e.preventDefault();
    b.onclick = e => { if (e.detail === 0) go(); }; // screen readers and keyboards
  } else b.onclick = () => { Native.haptic(); go(); };
  return b;
}
function onVolumeKey(up) { const t = tv(); if (t) press(t, up ? 'VolumeUp' : 'VolumeDown'); }
async function power(d) {
  Native.haptic();
  try { if (await api('power', { id: d.id }) === 'waking') toast('Turning on ' + d.name + '…'); } catch (e) { toast(e.message); }
}

// ---- screens ----
function home() {
  const paired = S.devices.filter(d => d.paired);
  page.append(head('Haasewald Remote', null, btn('⚙︎', () => show(settings, goHome), 'icon', 'Settings')));
  updateNote();
  if (!S.devices.length) {
    page.append(el('p', {}, 'Turn on your TV and Blu-ray player, and make sure this phone is on the same Wi-Fi.'), btn('Find my devices', () => show(addDevice, goHome), 'main wide'));
    return;
  }
  if (S.movie.tv && S.movie.player) {
    const b = btn('Movie night', () => busy(b, 'Turning everything on…', async () => { Native.haptic(); await api('movieOn'); toast('Ready.'); show(() => remote(S.movie.player), goHome); }), 'main wide big');
    page.append(b);
  } else if (paired.some(d => d.type === 'lg-webos') && paired.some(d => d.type !== 'lg-webos'))
    page.append(btn('Set up Movie night', () => show(movieSetup, goHome), 'main wide'));
  if (paired.length > 1) { const b = btn('Turn everything off', () => busy(b, 'Turning off…', () => api('allOff')), 'wide off'); page.append(b); }
  page.append(el('h2', {}, 'Devices'));
  for (const d of S.devices) page.append(el('button', { cls: 'card', on: () => show(() => d.paired ? remote(d.id) : pair(d.id), goHome) },
    el('span', {}, d.name, el('small', {}, d.paired ? (LAYOUTS[d.type] || {}).kind || d.type : 'Tap to finish pairing')), '›'));
  page.append(btn('+ Add a device', () => show(addDevice, goHome), 'wide'));
}
const goHome = () => show(home);

function remote(id) {
  const d = dev(id), L = LAYOUTS[d.type];
  const ready = S.devices.filter(x => x.paired);
  page.append(head(d.name, goHome, btn('⏻', () => power(d), 'icon off', 'Power')));
  if (ready.length > 1) page.append(el('div', { cls: 'tabs' }, ready.map(x => btn(x.name, () => show(() => remote(x.id), goHome), x.id === id ? 'on' : ''))));
  const keys = r => el('div', { cls: 'row' }, r.map(k => key(d, k[0], k[1], k[2])));
  page.append(keys(L.top));
  const p = (k, t, l) => key(d, L.pad[k], t, l, { repeat: true });
  page.append(el('div', { cls: 'pad' }, el('i'), p('up', '▲', 'Up'), el('i'), p('left', '◀︎', 'Left'), key(d, L.pad.ok, 'OK', 'OK', { cls: 'ok' }), p('right', '▶︎', 'Right'), el('i'), p('down', '▼', 'Down'), el('i')));
  L.rows.forEach(r => page.append(keys(r)));
  const t = d.type === 'lg-webos' ? d : tv();
  if (t) {
    Native.volumeKeys(true);
    page.append(el('div', { cls: 'row' }, key(t, 'VolumeDown', 'Vol −', 'Volume down', { repeat: true }), key(t, 'Mute', 'Mute'), key(t, 'VolumeUp', 'Vol +', 'Volume up', { repeat: true })));
  }
  if (L.lists) page.append(el('div', { cls: 'row' }, btn('Inputs', () => show(() => picker(id, 'inputs'), () => show(() => remote(id), goHome))), btn('Apps', () => show(() => picker(id, 'apps'), () => show(() => remote(id), goHome)))));
  const more = el('div', { hidden: true });
  for (const r of [[1, 2, 3], [4, 5, 6], [7, 8, 9], [0]]) more.append(el('div', { cls: 'row' }, r.map(n => key(d, L.num(n), String(n)))));
  more.append(el('div', { cls: 'row' }, Object.entries(L.colors).map(([n, c]) => key(d, c, n, n + ' button', { cls: 'c-' + n }))));
  const m = btn('Numbers and colors', () => { more.hidden = !more.hidden; m.setAttribute('aria-expanded', !more.hidden); }, 'wide');
  page.append(m, more);
}

async function picker(id, what) {
  const back = view.back, mine = view;
  page.append(head(what === 'apps' ? 'Apps' : 'Inputs', back));
  const wait = el('p', {}, 'Asking the TV…'); page.append(wait);
  try {
    const list = await api('list', { id, what });
    if (view !== mine) return;
    wait.remove();
    if (!list.length) page.append(el('p', {}, 'The TV didn’t list any.'));
    for (const x of list) page.append(el('button', { cls: 'card', on: async () => { try { await api('open', { id, what, item: x.id }); back(); } catch (e) { toast(e.message); } } },
      el('span', {}, x.name, x.connected === false ? el('small', {}, 'Nothing connected') : null)));
  } catch (e) { wait.textContent = e.message; }
}

const nick = t => t === 'lg-webos' ? 'LG TV' : 'Blu-ray';
function addDevice() {
  const mine = view;
  page.append(head('Find my devices', goHome));
  const note = el('p'), list = el('div'), after = el('div');
  page.append(note, list, after);
  async function find() {
    after.replaceChildren(); list.replaceChildren();
    // Look up to three times by itself: gadgets on Wi-Fi often doze and miss the first try.
    let r = null, fresh = [];
    for (let n = 1; n <= 3 && !fresh.length; n++) {
      note.textContent = n === 1 ? 'Looking for your TV and Blu-ray player. Keep both turned on.' : `Still looking (try ${n} of 3)…`;
      try { r = await api('scan'); } catch (e) { note.textContent = e.message; break; }
      if (view !== mine) return;
      fresh = r.devices.filter(f => !S.devices.some(d => d.ip === f.ip));
      if (!r.phone) break;
    }
    if (fresh.length) {
      note.textContent = 'Found. Tap one to connect it.';
      for (const f of fresh) list.append(el('button', { cls: 'card', on: () => add(f.type, f.ip, nick(f.type)) }, el('span', {}, LAYOUTS[f.type].kind, el('small', {}, 'Ready to connect')), 'Connect'));
    } else if (r) {
      note.textContent = !r.phone ? 'This phone isn’t connected to Wi-Fi right now.'
        : !r.others ? 'Nothing on your Wi-Fi answered, not even your router. A VPN on this phone or a guest network usually causes that.'
        : `Your phone can see ${r.others} gadgets, but none of them answered as the TV or the player.`;
      list.append(el('pre', {}, r.report));
    }
    after.append(btn('Search again', find, 'wide'));
    if (r && r.report) after.append(btn('Send this to Claude', () => Native.share(r.report), 'wide'));
    after.append(btn('Advanced', () => show(byAddress, () => show(addDevice, goHome)), 'wide'));
  }
  find();
}
function byAddress() {
  const type = el('select', {}, Object.entries(LAYOUTS).map(([k, l]) => el('option', { value: k }, l.kind))), ip = el('input', { inputMode: 'decimal', placeholder: '192.168.1.50' });
  page.append(head('Add by address', view.back), el('label', {}, 'Kind', type), el('label', {}, 'IP address', ip), btn('Add', () => add(type.value, ip.value, nick(type.value)), 'wide'));
}
async function add(type, ip, name) {
  try { const id = await api('add', { type, ip, name }); await refresh(); show(() => pair(id), goHome); } catch (e) { toast(e.message); }
}

function pair(id) {
  const d = dev(id), lg = d.type === 'lg-webos';
  page.append(head('Pair ' + d.name, goHome));
  page.append(el('p', {}, lg ? 'Turn the TV on. A message appears on the TV in a moment. Use the TV’s own remote to choose Accept.'
    : 'On the player, open Setup > Network Settings and turn on Remote Start and Auto Home Network Access Permission. A code then appears on the TV. If it doesn’t, tap Try again.'));
  const done = async () => { await refresh(); toast('Paired.'); show(() => remote(id), goHome); };
  const box = el('div');
  const start = () => busy(b, lg ? 'Waiting for Accept on the TV…' : 'Asking the player…', async () => {
    if (await api('pairStart', { id }) === 'done') return done();
    const pin = el('input', { inputMode: 'numeric', autocomplete: 'off' });
    const go = btn('Finish', () => busy(go, 'Checking…', async () => { await api('pairFinish', { id, pin: pin.value }); await done(); }), 'main wide');
    box.replaceChildren(el('label', {}, 'Code shown on the TV', pin), go); pin.focus();
  });
  const b = btn('Try again', start, 'main wide');
  page.append(b, box, btn('Edit or remove', () => show(() => edit(id), goHome), 'wide'));
  if (!d.paired) start();
}

function movieSetup() {
  page.append(head('Movie night', goHome), el('p', {}, 'One tap turns on the TV and the player, then switches the TV to the player.'));
  const tvs = S.devices.filter(d => d.paired && d.type === 'lg-webos'), pl = S.devices.filter(d => d.paired && d.type !== 'lg-webos');
  if (!tvs.length || !pl.length) { page.append(el('p', {}, 'Pair a TV and a player first.')); return; }
  const opts = l => l.map(d => el('option', { value: d.id }, d.name));
  const a = el('select', {}, opts(tvs)), b = el('select', {}, opts(pl)), c = el('select', {}, el('option', { value: '' }, 'Loading from the TV…'));
  if (dev(S.movie.tv)) a.value = S.movie.tv;
  if (dev(S.movie.player)) b.value = S.movie.player;
  const save = btn('Save', async () => { await api('setMovie', { tv: a.value, player: b.value, input: c.value }); await refresh(); toast('Saved.'); goHome(); }, 'main wide');
  page.append(el('label', {}, 'TV', a), el('label', {}, 'Player', b), el('label', {}, 'The player is plugged into', c), save);
  const load = async () => {
    save.disabled = true;
    try { const l = await api('list', { id: a.value, what: 'inputs' }); c.replaceChildren(el('option', { value: '' }, 'Don’t switch inputs'), ...l.map(x => el('option', { value: x.id }, x.name))); if (S.movie.input) c.value = S.movie.input; save.disabled = false; }
    catch (e) { c.replaceChildren(el('option', { value: '' }, 'Turn the TV on, then reopen this')); toast(e.message); }
  };
  a.onchange = load; load();
}

function edit(id) {
  const d = dev(id), name = el('input', { value: d.name, maxLength: 40 }), ip = el('input', { value: d.ip, inputMode: 'decimal' }), mac = el('input', { value: d.mac || '', placeholder: 'Found automatically when paired' });
  page.append(head('Edit ' + d.name, () => show(settings, goHome)), el('label', {}, 'Name', name), el('label', {}, 'IP address', ip), el('label', {}, 'MAC address (needed to turn it on)', mac),
    btn('Save', async () => { try { await api('edit', { id, name: name.value, ip: ip.value, mac: mac.value }); await refresh(); show(settings, goHome); } catch (e) { toast(e.message); } }, 'main wide'),
    btn('Pair again', () => show(() => pair(id), goHome), 'wide'));
  let sure = false;
  const r = btn('Remove this device', async () => { if (!sure) { sure = true; r.textContent = 'Tap again to remove'; return; } await api('remove', { id }); await refresh(); show(settings, goHome); }, 'wide off');
  page.append(r);
}

function settings() {
  page.append(head('Settings', goHome));
  updateNote();
  const u = btn('Check for updates', () => busy(u, 'Checking…', async () => { update = await api('updateCheck'); if (update) show(settings, goHome); else toast('You have the newest version.'); }), 'wide');
  if (!update) page.append(u);
  page.append(el('p', {}, version ? `Version ${version.name}, build ${version.build}. Updates keep your devices and settings.` : ''), el('h2', {}, 'Devices'));
  for (const d of S.devices) page.append(el('button', { cls: 'card', on: () => show(() => edit(d.id), () => show(settings, goHome)) }, el('span', {}, d.name, el('small', {}, d.ip)), '›'));
  page.append(btn('+ Add a device', () => show(addDevice, goHome), 'wide'), btn('Movie night setup', () => show(movieSetup, goHome), 'wide'));
}

// ---- updates ----
function updateNote() {
  if (!update) return;
  const b = btn('Update now', () => { b.id = 'upd'; busy(b, 'Downloading…', async () => { await api('updateInstall'); toast('Android will finish the update. If it asks, tap Update.'); }); }, 'main wide');
  page.append(el('div', { cls: 'note' }, el('p', {}, `Version ${update.version} (build ${update.build}) is ready. Your devices and settings stay put.`), b));
}
function onUpdateProgress(p) { const b = document.getElementById('upd'); if (b) b.textContent = 'Downloading… ' + p + '%'; }

(async () => {
  try { await refresh(); version = await api('version'); } catch (e) { toast(e.message); }
  goHome();
  if (!S.devices.length) show(addDevice, goHome);
  try { update = await api('updateCheck', { auto: true }); if (update && view.fn === home) goHome(); } catch (e) { /* offline: the button in Settings explains */ }
})();
