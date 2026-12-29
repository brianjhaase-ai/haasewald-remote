const { spawn, execFileSync } = require('child_process'), fs = require('fs'), path = require('path'), os = require('os'), assert = require('assert'), readline = require('readline');
const root = path.join(__dirname, '..'), tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'hr-')), save = path.join(tmp, 'state.json');
const core = path.join(root, 'app/src/main/java/com/haasewald/remote/core');
execFileSync('javac', ['--release', '17', '-encoding', 'UTF-8', '-d', tmp, ...fs.readdirSync(core).map(f => path.join(core, f)), path.join(__dirname, 'Harness.java')], { stdio: ['ignore', 'ignore', 'inherit'] });
function app() {
  const p = spawn('java', ['-cp', tmp, 'Harness', path.join(root, 'app/src/main/assets/lg_pairing.json'), save, '127.0.0.9/24'], { stdio: ['pipe', 'pipe', 'inherit'] });
  let n = 0; const w = {};
  readline.createInterface({ input: p.stdout }).on('line', l => { const m = JSON.parse(l); w[m.n](m.r); });
  const raw = (method, args = {}, extra = {}) => new Promise(r => { w[++n] = r; p.stdin.write(JSON.stringify({ n, method, args, ...extra }) + '\n'); });
  const api = async (m, a) => { const r = await raw(m, a); assert(r.ok, m + ': ' + r.error); return r.value; };
  return { raw, api, stop: () => p.kill() };
}
module.exports = { app, save };
if (require.main === module) (async () => {
  const pre = await require('./pretend').start(), tv = await pre.tv(), L = pre.log;
  let a = app(), r; const t = async (name, f) => { await f(); console.log('ok  ' + name); };
  let s, l;
  await t('addresses outside the home are refused', async () => { for (const ip of ['8.8.8.8', 'evil.com', '192.168.1.999']) assert(!(await a.raw('add', { type: 'lg-webos', ip, name: 'x' })).ok); });
  await t('Sony pairs with the code, not a wrong one', async () => {
    s = await a.api('add', { type: 'sony-bdp', ip: '127.0.0.1', name: 'Blu-ray', testPorts: pre.ports });
    assert((await a.raw('press', { id: s, key: 'Play' })).pair);
    assert.equal(await a.api('pairStart', { id: s }), 'pin');
    assert(!(await a.raw('pairFinish', { id: s, pin: '1111' })).ok);
    await a.api('pairStart', { id: s }); await a.api('pairFinish', { id: s, pin: '4321' });
    assert.equal((await a.api('state')).devices[0].mac, '88:c9:e8:61:66:c5');
  });
  await t('every Sony button matches the published code', async () => {
    const want = { Confirm: 'AAAAAwAAHFoAAAA9Aw==', Up: 'AAAAAwAAHFoAAAA5Aw==', Home: 'AAAAAwAAHFoAAABCAw==', Num1: 'AAAAAwAAHFoAAAAAAw==', Play: 'AAAAAwAAHFoAAAAaAw==', Pause: 'AAAAAwAAHFoAAAAZAw==', PopUpMenu: 'AAAAAwAAHFoAAAApAw==', TopMenu: 'AAAAAwAAHFoAAAAsAw==', Eject: 'AAAAAwAAHFoAAAAWAw==', Power: 'AAAAAwAAHFoAAAAVAw==', SubTitle: 'AAAAAwAAHFoAAABjAw==', Audio: 'AAAAAwAAHFoAAABkAw==', Red: 'AAAAAwAAHFoAAABnAw==', Next: 'AAAAAwAAHFoAAABWAw==' };
    for (const [k, v] of Object.entries(want)) { await a.api('press', { id: s, key: k }); assert.equal(L.pop(), 'sony ' + v, k); }
  });
  await t('LG: denied, then accepted', async () => {
    l = await a.api('add', { type: 'lg-webos', ip: '127.0.0.1', name: 'LG C4', testPort: tv.port });
    pre.st.deny = true; assert(!(await a.raw('pairStart', { id: l })).ok);
    pre.st.deny = false; assert.equal(await a.api('pairStart', { id: l }), 'done');
    assert.equal((await a.api('state')).devices[1].mac, 'aa:bb:cc:00:11:22,aa:bb:cc:00:11:23');
  });
  await t('LG with the 2026 update that rejects the old certificate', async () => {
    pre.st.blacklist = true; await a.api('pairStart', { id: l }); await a.api('press', { id: l, key: 'UP' }); tv.drop(); await a.api('press', { id: l, key: 'VolumeUp' });
    pre.st.deny = true; const r = await a.raw('pairStart', { id: l }); assert(/denied/.test(r.error), r.error); pre.st.deny = false; await a.api('pairStart', { id: l });
  });
  await t('search finds an LG with only port 3001 open, and the Sony', async () => {
    await pre.tv(3001, '127.0.0.40'); await pre.sonyAt('127.0.0.41'); const r = await a.api('scan');
    assert.deepEqual(r.devices, [{ ip: '127.0.0.40', type: 'lg-webos' }, { ip: '127.0.0.41', type: 'sony-bdp' }]); assert(r.others > 200, r.report);
  });
  await t('LG buttons, volume, mute both ways', async () => {
    L.length = 0;
    for (const k of ['UP', 'ENTER', 'VolumeUp', 'Mute', 'Mute']) await a.api('press', { id: l, key: k });
    await new Promise(r => setTimeout(r, 100));
    for (const x of ['lg UP', 'lg ENTER', 'lg audio/volumeUp', 'lg audio/setMute {"mute":true}', 'lg audio/setMute {"mute":false}']) assert(L.includes(x), x);
  });
  await t('inputs, and a long app list', async () => {
    assert.equal((await a.api('list', { id: l, what: 'inputs' }))[1].name, 'HDMI 2 <b>é</b>');
    assert.equal((await a.api('list', { id: l, what: 'apps' })).length, 900);
  });
  await t('a dropped TV connection recovers by itself', async () => { tv.drop(); await a.api('press', { id: l, key: 'DOWN' }); tv.drop(); await a.api('press', { id: l, key: 'VolumeUp' }); });
  await t('devices survive an app restart (as after an update)', async () => {
    a.stop(); a = app(); await a.api('press', { id: s, key: 'Play' }); await a.api('press', { id: l, key: 'UP' });
    assert(!JSON.stringify(await a.api('state')).match(/4321|KEY/), 'secrets must stay out of the screen');
  });
  await t('Movie night switches the input; all off turns both off', async () => {
    await a.api('setMovie', { tv: l, player: s, input: 'HDMI_1' }); L.length = 0; await a.api('movieOn');
    assert(L.includes('lg tv/switchInput {"inputId":"HDMI_1"}'));
    await a.api('allOff'); assert(L.includes('lg system/turnOff')); assert(L.includes('sony AAAAAwAAHFoAAAAVAw=='));
  });
  await t('forgotten pairing asks to pair again', async () => { pre.st.forget = true; assert((await a.raw('press', { id: s, key: 'Play' })).pair); });
  await t('a different TV at the same address is refused until paired', async () => {
    await tv.stop(); assert((await a.raw('press', { id: l, key: 'UP' })).offline);
    const tv2 = await pre.tv(tv.port); r = await a.raw('press', { id: l, key: 'UP' }); assert(r.pair, r.error); await a.api('pairStart', { id: l }); await a.api('press', { id: l, key: 'UP' }); await tv2.stop();
  });
  await t('updates only from our own page', async () => {
    const j = u => JSON.stringify({ tag_name: 'v1.0.0-build7', assets: [{ browser_download_url: u, size: 5 }] });
    assert.equal((await a.raw('release', {}, { json: j('https://github.com/me/app/releases/download/x/a.apk') })).value, 7);
    assert(!(await a.raw('release', {}, { json: j('https://github.com/bad/app/releases/download/x/a.apk') })).ok);
  });
  await t('editing and removing', async () => { assert(!(await a.raw('edit', { id: s, name: 'P', ip: '192.168.1.4', mac: 'zz' })).ok); await a.api('edit', { id: s, name: 'P', ip: '192.168.1.4', mac: '' }); await a.api('remove', { id: s }); assert.equal((await a.api('state')).devices.length, 1); });
  a.stop(); process.exit(0);
})().catch(e => { console.error(e); process.exit(1); });
