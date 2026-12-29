// Pretend Sony player and LG TV, for testing without the real things.
const http = require('http'), https = require('https'), { WebSocketServer } = require('ws'), selfsigned = require('selfsigned');
exports.start = async () => {
  const log = [], st = { blacklist: false, forget: false, deny: false, muted: false };
  const cers = http.createServer((q, s) => {
    const u = new URL(q.url, 'http://x');
    if (u.pathname === '/getSystemInformation') return s.end('<systemInformation><function name="WOL"><functionItem field="MAC" value="88-c9-e8-61-66-c5"/></function></systemInformation>');
    if (u.pathname === '/register') {
      st.client = u.searchParams.get('deviceId');
      if (q.headers.authorization === 'Basic ' + Buffer.from(':4321').toString('base64') && q.headers['x-cers-device-id'] === st.client) return s.end();
      s.writeHead(401, { 'WWW-Authenticate': 'Basic realm="Sony-BDP registration"' }); return s.end();
    }
    s.writeHead(404); s.end();
  });
  const ircc = http.createServer((q, s) => {
    let b = ''; q.on('data', d => b += d).on('end', () => {
      if (st.forget || q.headers.authorization !== 'Basic ' + Buffer.from(':4321').toString('base64') || q.headers['x-cers-device-id'] !== st.client) { s.writeHead(401, { 'WWW-Authenticate': 'Basic realm="x"' }); return s.end(); }
      if (q.headers.soapaction !== '"urn:schemas-sony-com:service:IRCC:1#X_SendIRCC"') { s.writeHead(500); return s.end(); }
      log.push('sony ' + /<IRCCCode>(.*?)</.exec(b)[1]); s.end('<ok/>');
    });
  });
  const listen = (s, p, h) => new Promise(r => s.listen(p || 0, h || '127.0.0.1', () => r(s.address().port)));
  const ports = [await listen(ircc), await listen(cers)];
  const tv = async (port, host) => {
    const c = await selfsigned.generate([{ name: 'commonName', value: 'lg' }], { keySize: 2048 });
    const srv = https.createServer({ key: c.private, cert: c.cert }), wss = new WebSocketServer({ server: srv });
    wss.on('connection', (w, q) => {
      const P = srv.address().port;
      if (q.url === '/pointer') return w.on('message', m => log.push('lg ' + /name:(\w+)\n\n$/.exec(m)[1]));
      let ok = false, info = false; w.ping();
      w.on('message', raw => {
        const m = JSON.parse(raw), rep = p => w.send(JSON.stringify({ type: 'response', id: m.id, payload: { returnValue: true, ...p } }));
        if (m.type === 'hello') return w.send(JSON.stringify({ type: 'hello', id: m.id, payload: { deviceOS: 'webOS' } }));
        if (m.uri === 'ssap://system/getSystemInfo') { info = true; return rep({ modelName: 'OLED65C4' }); }
        if (m.type === 'register') {
          if (!info) return w.send(JSON.stringify({ type: 'error', id: m.id, error: '403 too early' }));
          if (st.blacklist && (m.payload.manifest.signatures || m.payload.manifest.signed || !m.payload.manifest.permissions.includes('CONTROL_MOUSE_AND_KEYBOARD'))) return w.send(JSON.stringify({ type: 'error', id: m.id, error: '403 Pairing rejected: blacklisted certificate detected' }));
          if (m.payload['client-key'] === 'KEY') { ok = true; return w.send(JSON.stringify({ type: 'registered', id: m.id, payload: { 'client-key': 'KEY' } })); }
          rep({ pairingType: 'PROMPT' });
          return setTimeout(() => { if (st.deny) return w.send(JSON.stringify({ type: 'error', id: m.id, error: '403 User denied access' })); ok = true; w.send(JSON.stringify({ type: 'registered', id: m.id, payload: { 'client-key': 'KEY' } })); }, 200);
        }
        if (!ok) return w.send(JSON.stringify({ type: 'error', id: m.id, error: '401 insufficient permissions' }));
        const cmd = m.uri.replace('ssap://', ''); log.push('lg ' + cmd + (m.payload ? ' ' + JSON.stringify(m.payload) : ''));
        if (cmd.endsWith('getPointerInputSocket')) return rep({ socketPath: `wss://127.0.0.1:${P}/pointer` });
        if (cmd.endsWith('getinfo')) return rep({ wiredInfo: { macAddress: 'AA:BB:CC:00:11:22' }, wifiInfo: { macAddress: 'AA:BB:CC:00:11:23' } });
        if (cmd === 'audio/getVolume') return rep({ volumeStatus: { muteStatus: st.muted, volume: 9 } });
        if (cmd === 'audio/setMute') st.muted = m.payload.mute;
        if (cmd === 'tv/getExternalInputList') return rep({ devices: [{ id: 'HDMI_1', label: 'Blu-ray', connected: true }, { id: 'HDMI_2', label: 'HDMI 2 <b>é</b>', connected: false }] });
        if (cmd.endsWith('listLaunchPoints')) return rep({ launchPoints: Array.from({ length: 900 }, (_, i) => ({ id: 'app' + i, title: 'App ' + i, pad: 'x'.repeat(100) })) });
        rep({});
      });
    });
    const p = await listen(srv, port, host);
    return { port: p, drop: () => wss.clients.forEach(c => c.terminate()), stop: () => new Promise(r => { wss.clients.forEach(c => c.terminate()); srv.close(r); }) };
  };
  return { log, st, ports, tv, sonyAt: async h => { await listen(http.createServer(cers.listeners('request')[0]), 50002, h); await listen(http.createServer(ircc.listeners('request')[0]), 50001, h); } };
};
