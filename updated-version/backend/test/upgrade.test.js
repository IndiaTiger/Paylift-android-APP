'use strict';
// Driver workflow, push notifications, SOS and reliability. FCM and Twilio are LOCAL STUBS:
// these tests do not prove that real provider accounts work.
const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const { startApp } = require('./helpers');
const { createApp } = require('../src/server');
const { load } = require('../src/config');
const rides = require('../src/rides');
const pilots = require('../src/pilots');
const ledger = require('../src/ledger');
const notifications = require('../src/notifications');
const { fcmSender } = require('../src/providers/fcm');
const { UpstreamError } = require('../src/providers/http');
const { normalizeContact } = require('../src/sos');

async function stub(handler) {
  const calls = [];
  const server = http.createServer((req, res) => {
    let raw = '';
    req.on('data', (c) => { raw += c; });
    req.on('end', () => {
      calls.push({ method: req.method, url: req.url, headers: req.headers, raw });
      const [status, body] = handler(calls.at(-1));
      res.writeHead(status, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(body));
    });
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  return { calls, url: `http://127.0.0.1:${server.address().port}`, close: () => new Promise((r) => { server.close(r); server.closeAllConnections(); }) };
}

async function onboard(t, phone, name = 'Real Driver') {
  const r = await t.call('POST', '/pilots', {
    headers: t.admin,
    body: { phone, name, vehicleIds: ['cab_mini'], vehicleModel: 'Dzire', vehicleColor: 'White', licensePlate: 'UK07-0001' },
  });
  assert.equal(r.status, 201, JSON.stringify(r.body));
  return { ...(await t.login(phone)), pilotId: r.body.pilotId };
}

async function goOnline(t, driver) {
  await t.call('POST', '/pilots/me/location', { token: driver.accessToken, body: { lat: 30.3256, lng: 78.0437 } });
  return t.call('POST', '/pilots/me/availability', { token: driver.accessToken, body: { status: 'AVAILABLE' } });
}

async function rider(t, phone) {
  const s = await t.login(phone);
  await t.topUp(s.accessToken, 100000);
  return s;
}

// ------------------------------------------------------------------------------ Drivers

test('driver and passenger stay in sync through a whole trip', async () => {
  const t = await startApp({ seedDevPilots: false });
  try {
    const d = await onboard(t, '+919500000001');
    const s = await rider(t, '+919500000002');
    const act = (step, body = {}) => t.call('POST', `/rides/${rideId}/${step}`, { token: d.accessToken, body });
    assert.equal((await t.call('POST', '/pilots/me/availability', { token: d.accessToken, body: { status: 'AVAILABLE' } })).body.error.code, 'LOCATION_REQUIRED');
    assert.equal((await goOnline(t, d)).status, 200);
    await t.call('PATCH', '/users/me', { token: s.accessToken, body: { name: 'Asha' } });

    const { ride } = await t.requestRide(s.accessToken);
    const rideId = ride.body.rideId;
    const offer = (await t.call('GET', '/rides/active', { token: d.accessToken })).body.ride;
    assert.equal(offer.rideId, rideId);
    assert.equal(offer.status, 'ASSIGNED');
    assert.equal(offer.riderName, 'Asha');
    assert.equal(offer.startOtp, null, 'the driver must get the code from the passenger');

    const expected = [['accept', 'PILOT_ACCEPTED'], ['arriving', 'PILOT_ARRIVING'], ['arrived', 'ARRIVED'], ['verify-otp', 'OTP_VERIFIED'], ['start', 'IN_PROGRESS'], ['complete', 'COMPLETED']];
    for (const [step, status] of expected) {
      assert.equal((await act(step, step === 'verify-otp' ? { otp: ride.body.startOtp } : {})).status, 200, step);
      const seen = (await t.call('GET', `/rides/${rideId}`, { token: s.accessToken })).body;
      assert.equal(seen.status, status);
      assert.equal(seen.pilot.location === null, status === 'COMPLETED', 'location is shared only during the ride');
    }
    const h = (await t.call('GET', '/pilots/me/rides', { token: d.accessToken })).body.rides;
    assert.equal(h[0].earningPaise, ride.body.fare.pilotEarningPaise);
    const profile = (await t.call('GET', '/pilots/me', { token: d.accessToken })).body;
    assert.equal(profile.status, 'AVAILABLE');
    assert.equal(profile.totalTrips, 1);
    assert.ok(ledger.audit(t.app.db).ok);
  } finally { await t.close(); }
});

test('a rejected ride goes to another driver, never back, and the hold is unchanged', async () => {
  const t = await startApp({ seedDevPilots: false });
  try {
    const a = await onboard(t, '+919500000011', 'Driver A');
    const b = await onboard(t, '+919500000012', 'Driver B');
    await goOnline(t, a);
    const s = await rider(t, '+919500000013');
    const { ride } = await t.requestRide(s.accessToken);
    const id = ride.body.rideId;
    const held = (await t.call('GET', '/wallet', { token: s.accessToken })).body.heldPaise;
    assert.equal((await t.call('POST', `/rides/${id}/reject`, { token: b.accessToken, body: {} })).status, 404, 'not their offer');
    assert.equal((await t.call('POST', `/rides/${id}/reject`, { token: a.accessToken, body: {} })).status, 200);
    rides.tick(t.app.db, t.app.cfg);
    assert.equal(rides.getRide(t.app.db, id).status, 'SEARCHING', 'not offered to the driver who rejected it');
    await goOnline(t, b);
    rides.tick(t.app.db, t.app.cfg);
    assert.equal(rides.getRide(t.app.db, id).pilot_id, b.pilotId);
    await t.call('POST', `/rides/${id}/accept`, { token: b.accessToken, body: {} });
    assert.equal((await t.call('POST', `/rides/${id}/reject`, { token: b.accessToken, body: {} })).status, 409, 'too late to reject');
    assert.equal((await t.call('GET', '/wallet', { token: s.accessToken })).body.heldPaise, held);
    // Backing out after accepting is a cancel. It also excludes the driver.
    await t.call('POST', `/rides/${id}/cancel`, { token: b.accessToken, body: {} });
    rides.tick(t.app.db, t.app.cfg);
    assert.equal(rides.getRide(t.app.db, id).status, 'SEARCHING');
    assert.ok(ledger.audit(t.app.db).ok);
  } finally { await t.close(); }
});

test('an ignored offer expires, and accept and reject cannot both win', async () => {
  const t = await startApp({ seedDevPilots: false });
  try {
    const d = await onboard(t, '+919500000021');
    await goOnline(t, d);
    const s = await rider(t, '+919500000022');
    const first = (await t.requestRide(s.accessToken)).ride.body.rideId;
    t.app.db.prepare('UPDATE rides SET assigned_at = 1 WHERE id = ?').run(first);
    rides.tick(t.app.db, t.app.cfg);
    assert.equal(rides.getRide(t.app.db, first).status, 'SEARCHING');
    await t.call('POST', `/rides/${first}/cancel`, { token: s.accessToken, body: {} });

    const second = (await t.requestRide(s.accessToken)).ride.body.rideId;
    const results = await Promise.all(['accept', 'reject'].map((x) => t.call('POST', `/rides/${second}/${x}`, { token: d.accessToken, body: {} })));
    assert.equal(results.filter((r) => r.status === 200).length, 1);
  } finally { await t.close(); }
});

test('drivers with stale locations get no offers, and real drivers come before simulated ones', async () => {
  const t = await startApp();
  try {
    const d = await onboard(t, '+919500000031');
    await goOnline(t, d);
    t.app.db.prepare('UPDATE pilots SET location_updated_at = 1 WHERE id = ?').run(d.pilotId);
    const s1 = await rider(t, '+919500000032');
    const stale = (await t.requestRide(s1.accessToken)).ride.body;
    assert.notEqual(stale.pilot.pilotId, d.pilotId);
    await t.call('POST', `/rides/${stale.rideId}/cancel`, { token: s1.accessToken, body: {} });

    await goOnline(t, d);
    const s2 = await rider(t, '+919500000033');
    const real = (await t.requestRide(s2.accessToken)).ride.body;
    assert.equal(real.pilot.pilotId, d.pilotId);
    for (let i = 0; i < 10; i++) pilots.simulatorStep(t.app.db);
    assert.equal(rides.getRide(t.app.db, real.rideId).status, 'ASSIGNED', 'the simulator never drives for a real driver');
  } finally { await t.close(); }
});

test('driver sign-in refuses other numbers without creating an account', async () => {
  const t = await startApp({ seedDevPilots: false });
  try {
    const phone = '+919500000044';
    const otp = (await t.call('POST', '/auth/request-otp', { body: { phone } })).body;
    const body = { phone, requestId: otp.requestId, otp: otp.devOtp, app: 'driver' };
    assert.equal((await t.call('POST', '/auth/verify-otp', { body })).body.error.code, 'NOT_A_DRIVER');
    assert.equal((await t.call('POST', '/auth/verify-otp', { body: { ...body, app: undefined } })).body.error.code, 'OTP_EXPIRED');
    assert.equal((await onboard(t, phone)).user.role, 'pilot', 'the number can still be onboarded');
  } finally { await t.close(); }
});

test('driver endpoints check roles, and only operators can onboard drivers', async () => {
  const t = await startApp({ seedDevPilots: false });
  try {
    const s = await t.login('+919500000041');
    for (const url of ['/pilots/me', '/pilots/me/rides']) assert.equal((await t.call('GET', url, { token: s.accessToken })).status, 403);
    assert.equal((await t.call('POST', '/pilots', { token: s.accessToken, body: {} })).status, 403);
    const bad = await t.call('POST', '/pilots', { headers: t.admin, body: { phone: '+919500000042', name: 'X', vehicleIds: ['constructor'] } });
    assert.equal(bad.status, 400);
    const d = await onboard(t, '+919500000043');
    const dup = await t.call('POST', '/pilots', {
      headers: t.admin,
      body: { phone: '+919500000041', name: 'X', vehicleIds: ['cab_mini'], vehicleModel: 'M', vehicleColor: 'C', licensePlate: 'P' },
    });
    assert.equal(dup.body.error.code, 'PHONE_IN_USE');
    const q = await t.quote(d.accessToken);
    const r = await t.call('POST', '/rides', { token: d.accessToken, body: { quoteId: q.body.quoteId }, headers: { 'Idempotency-Key': 'x' } });
    assert.equal(r.body.error.code, 'RIDER_ONLY');
  } finally { await t.close(); }
});

// ------------------------------------------------------------------------------ Push

function serviceAccountFile() {
  const { privateKey, publicKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 });
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'paylift-fcm-'));
  const file = path.join(dir, 'account.json');
  fs.writeFileSync(file, JSON.stringify({ client_email: 'stub@example.com', project_id: 'stub', private_key: privateKey.export({ type: 'pkcs8', format: 'pem' }) }));
  return { file, publicKey, cleanup: () => fs.rmSync(dir, { recursive: true }) };
}

async function pushApp() {
  const key = serviceAccountFile();
  const t = await startApp({ seedDevPilots: false, env: { NOTIFICATION_PROVIDER: 'fcm', FCM_SERVICE_ACCOUNT_FILE: key.file } });
  // Tests drain by hand. Any background send can only reach a closed local port.
  t.app.cfg.fcmTokenUrl = t.app.cfg.fcmApiUrl = 'http://127.0.0.1:9';
  const rows = () => t.app.db.prepare('SELECT * FROM notification_outbox ORDER BY rowid').all();
  const device = (s, token) => t.call('POST', '/devices', { token: s.accessToken, body: { token } });
  const queue = (userId) => notifications.enqueue(t.app.db, userId, 'TEST', null, ['Title', 'Body']);
  return { t, key, rows, device, queue, close: async () => { await t.close(); key.cleanup(); } };
}

test('push: FCM gets a correctly signed login and a data message; dead tokens are recognised', async () => {
  const key = serviceAccountFile();
  let verified = false;
  const provider = await stub(({ url, raw }) => {
    if (url === '/token') {
      const [h, p, sig] = new URLSearchParams(raw).get('assertion').split('.');
      verified = crypto.verify('RSA-SHA256', Buffer.from(`${h}.${p}`), key.publicKey, Buffer.from(sig, 'base64url'));
      return [200, { access_token: 'stub-access', expires_in: 3600 }];
    }
    const token = JSON.parse(raw).message.token;
    if (token === 'gone') return [404, { error: { details: [{ errorCode: 'UNREGISTERED' }] } }];
    if (token === 'wrong-project') return [404, { error: { details: [] } }];
    return [200, { name: 'ok' }];
  });
  try {
    const cfg = load({ NOTIFICATION_PROVIDER: 'fcm', FCM_SERVICE_ACCOUNT_FILE: key.file });
    const sender = fcmSender({ ...cfg, fcmTokenUrl: `${provider.url}/token`, fcmApiUrl: provider.url });
    assert.equal(await sender.send('device', { title: 'Hi' }), 'ACCEPTED');
    assert.ok(verified);
    const sent = provider.calls.find((c) => c.url === '/projects/stub/messages:send');
    assert.equal(sent.headers.authorization, 'Bearer stub-access');
    assert.deepEqual(JSON.parse(sent.raw).message.data, { title: 'Hi' });
    assert.equal(await sender.send('gone', {}), 'UNREGISTERED');
    await assert.rejects(sender.send('wrong-project', {}), /Provider HTTP 404/, 'a config error must not delete devices');
    assert.equal(provider.calls.filter((c) => c.url === '/token').length, 1, 'the access token is cached');
  } finally { await provider.close(); key.cleanup(); }
});

test('push: ride changes notify the right people without private details', async () => {
  const p = await pushApp();
  try {
    const d = await onboard(p.t, '+919500000051');
    await goOnline(p.t, d);
    const s = await rider(p.t, '+919500000052');
    await p.device(d, 'driver-device-token');
    await p.device(s, 'rider-device-token');
    const { ride } = await p.t.requestRide(s.accessToken);
    const id = ride.body.rideId;
    await p.t.call('POST', `/rides/${id}/messages`, { token: s.accessToken, body: { body: 'private words' } });
    await p.t.call('POST', `/rides/${id}/cancel`, { token: s.accessToken, body: {} });
    const types = (userId) => p.rows().filter((r) => r.user_id === userId).map((r) => JSON.parse(r.payload_json).type);
    assert.deepEqual(types(d.user.userId), ['RIDE_ASSIGNED', 'RIDE_MESSAGE', 'RIDE_CANCELLED']);
    assert.ok(types(s.user.userId).includes('RIDE_ASSIGNED'));
    const all = JSON.stringify(p.rows());
    assert.ok(!all.includes('private words'));
    assert.ok(!p.rows().some((r) => r.payload_json.includes(`"${ride.body.startOtp}"`)));
  } finally { await p.close(); }
});

test('push: retries, expiry, dead tokens, and shared devices are handled', async () => {
  const p = await pushApp();
  try {
    const { db } = p.t.app;
    const a = await p.t.login('+919500000061');
    const b = await p.t.login('+919500000062');
    const later = () => Date.now() + 5 * 60 * 1000;
    const clear = () => db.exec('DELETE FROM notification_outbox');

    await p.device(a, 'shared-device-token');
    p.queue(a.user.userId);
    const fail = { send: async () => { throw new UpstreamError('X', 'down', 503); } };
    for (let i = 0; i < notifications.MAX_ATTEMPTS; i++) {
      db.exec('UPDATE notification_outbox SET next_attempt_at = 0');
      await notifications.drain(db, fail);
    }
    assert.equal(p.rows()[0].status, 'FAILED');

    clear();
    p.queue(a.user.userId);
    db.exec('UPDATE notification_outbox SET created_at = 1');
    const sent = [];
    const ok = { send: async (token) => { sent.push(token); return 'ACCEPTED'; } };
    await notifications.drain(db, ok);
    assert.equal(sent.length, 0, 'old updates are not sent');

    clear();
    p.queue(a.user.userId);
    await p.device(b, 'shared-device-token');
    await notifications.drain(db, ok, later());
    assert.equal(sent.length, 0, "the previous user's message never reaches the new user");
    assert.equal((await p.t.call('POST', '/devices/unregister', { token: a.accessToken, body: { token: 'shared-device-token' } })).status, 200);
    assert.equal(db.prepare('SELECT COUNT(*) c FROM devices').get().c, 1, "a user cannot remove another user's device");

    p.queue(b.user.userId);
    await notifications.drain(db, { send: async () => 'UNREGISTERED' }, later());
    assert.equal(db.prepare('SELECT COUNT(*) c FROM devices').get().c, 0);
  } finally { await p.close(); }
});

test('push: registration reports when push is not configured', async () => {
  const t = await startApp();
  try {
    const s = await t.login('+919500000071');
    const r = await t.call('POST', '/devices', { token: s.accessToken, body: { token: 'some-device-token' } });
    assert.equal(r.body.error.code, 'PUSH_PROVIDER_NOT_CONFIGURED');
  } finally { await t.close(); }
});

// ------------------------------------------------------------------------------ SOS

async function sosApp(handler) {
  const provider = await stub(handler);
  const t = await startApp({ env: { SOS_PROVIDER: 'twilio-sms', TWILIO_ACCOUNT_SID: 'AC_stub', TWILIO_AUTH_TOKEN: 'stub', SOS_SMS_FROM: '+15005550006' } });
  t.app.cfg.twilioMessagingUrl = provider.url;
  const press = (s, key, body = { lat: 30.1, lng: 78.2 }) =>
    t.call('POST', '/safety/sos', { token: s.accessToken, body, headers: key ? { 'Idempotency-Key': key } : {} });
  const withContact = async (phone, contact = '98765 43210') => {
    const s = await t.login(phone);
    if (contact) await t.call('PATCH', '/users/me', { token: s.accessToken, body: { emergencyContactPhone: contact } });
    return s;
  };
  return { t, provider, press, withContact, close: async () => { await t.close(); await provider.close(); } };
}

test('sos: accepted and delivered are different, retries text once, and 112 is never claimed', async () => {
  let status = 'queued';
  const a = await sosApp(({ method }) => [method === 'POST' ? 201 : 200, { sid: 'SM_1', status }]);
  try {
    const s = await a.withContact('+919500000081');
    const first = await a.press(s, 'k1');
    assert.equal(first.status, 201);
    assert.equal(first.body.contactStatus, 'ACCEPTED');
    assert.equal(first.body.emergencyServicesContacted, false);
    assert.equal(first.body.contactPhoneEnding, '3210');
    assert.equal((await a.press(s, 'k1')).body.sosId, first.body.sosId);
    const texts = a.provider.calls.filter((c) => c.method === 'POST');
    assert.equal(texts.length, 1);
    const form = new URLSearchParams(texts[0].raw);
    assert.equal(form.get('To'), '+919876543210');
    assert.match(form.get('Body'), /30\.1,78\.2.*NOT been contacted/);

    const read = (who) => a.t.call('GET', `/safety/sos/${first.body.sosId}`, { token: who.accessToken });
    assert.equal((await read(s)).body.contactStatus, 'ACCEPTED');
    status = 'delivered';
    assert.equal((await read(s)).body.contactStatus, 'DELIVERED');
    assert.equal((await read(await a.t.login('+919500000082'))).status, 404);

    assert.equal((await a.t.call('GET', '/admin/sos', { token: s.accessToken })).status, 403);
    assert.equal((await a.t.call('GET', '/admin/sos', { headers: a.t.admin })).body.events.length, 1);
    const ack = await a.t.call('POST', `/admin/sos/${first.body.sosId}/acknowledge`, { headers: a.t.admin, body: {} });
    assert.ok(ack.body.acknowledgedAt);
    assert.equal(ack.body.emergencyServicesContacted, false);
  } finally { await a.close(); }
});

test('sos: rejections, uncertain results, missing contacts and the SMS limit are reported truthfully', async () => {
  let code = 400;
  const a = await sosApp(() => [code, {}]);
  try {
    assert.equal((await a.press(await a.withContact('+919500000083', null))).body.contactStatus, 'NO_CONTACT');
    assert.equal((await a.press(await a.withContact('+919500000084', '12345678'))).body.contactStatus, 'INVALID_CONTACT');
    const s = await a.withContact('+919500000085');
    assert.equal((await a.press(s)).body.contactStatus, 'FAILED');
    code = 500;
    const unknown = await a.press(s, 'u', {});
    assert.equal(unknown.body.contactStatus, 'UNKNOWN');
    assert.equal((await a.press(s, 'u')).body.sosId, unknown.body.sosId, 'an uncertain SMS is not resent');
    for (let i = 0; i < 3; i++) await a.press(s);
    const limited = await a.press(s);
    assert.equal(limited.status, 201, 'still recorded');
    assert.equal(limited.body.contactStatus, 'RATE_LIMITED');
  } finally { await a.close(); }
});

test('sos: simulated mode says so, and an unconfigured provider still records the event', async () => {
  const sim = await startApp({ env: { SOS_PROVIDER: 'simulated' } });
  try {
    const s = await sim.login('+919500000086');
    await sim.call('PATCH', '/users/me', { token: s.accessToken, body: { emergencyContactPhone: '+919876543210' } });
    const r = await sim.call('POST', '/safety/sos', { token: s.accessToken, body: {} });
    assert.equal(r.body.contactStatus, 'SIMULATED');
    const c = (await sim.call('GET', '/config')).body;
    assert.deepEqual([c.sosAvailable, c.sosSimulated, c.otpDelivery], [false, true, 'simulated']);
  } finally { await sim.close(); }
  const none = await startApp();
  try {
    const s = await none.login('+919500000087');
    const r = await none.call('POST', '/safety/sos', { token: s.accessToken, body: {} });
    assert.equal(r.status, 503);
    assert.equal(r.body.error.details.recorded, true);
    assert.equal((await none.call('GET', '/admin/sos', { headers: none.admin })).body.events.length, 1);
  } finally { await none.close(); }
  assert.equal(normalizeContact('98765-43210'), '+919876543210');
  assert.equal(normalizeContact('112'), null);
});

// ------------------------------------------------------------------------------ Twilio Verify / reliability

test('twilio verify: invalid numbers and provider rate limits have clear errors; delivery is labelled', async () => {
  let reply = [400, { code: 60200 }];
  const provider = await stub(() => reply);
  const t = await startApp({ env: { AUTH_PROVIDER: 'twilio-verify', TWILIO_ACCOUNT_SID: 'AC_stub', TWILIO_AUTH_TOKEN: 'stub', TWILIO_VERIFY_SERVICE_SID: 'VA_stub' } });
  t.app.cfg.twilioApiUrl = provider.url;
  try {
    const req = () => t.call('POST', '/auth/request-otp', { body: { phone: '+919500000091' } });
    assert.equal((await req()).body.error.code, 'INVALID_PHONE');
    reply = [429, {}];
    assert.equal((await req()).body.error.code, 'OTP_RATE_LIMITED');
    reply = [201, { sid: 'VE_1' }];
    const ok = (await req()).body;
    assert.equal(ok.delivery, 'sms');
    assert.equal(ok.devOtp, undefined);
  } finally { await t.close(); await provider.close(); }
});

test('production refuses demo settings and databases that contain demo drivers', async () => {
  const s = 'x'.repeat(32);
  const prod = { NODE_ENV: 'production', JWT_SECRET: s, OTP_PEPPER: s };
  assert.throws(() => load({ ...prod, SOS_PROVIDER: 'simulated' }), /forbidden/);
  assert.throws(() => load({ ...prod, DEMO_DRIVER_PHONE: '+910000000105' }), /forbidden/);
  assert.throws(() => load({ NOTIFICATION_PROVIDER: 'fcm', FCM_SERVICE_ACCOUNT_FILE: 'missing.json' }), /not a readable/);

  for (const demo of [{ seedDevPilots: true, env: {} }, { seedDevPilots: false, env: { DEMO_DRIVER_PHONE: '+910000000105' } }]) {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'paylift-db-'));
    const dbFile = path.join(dir, 'demo.db');
    try {
      const app = createApp({ env: { NODE_ENV: 'test', ...demo.env }, dbFile, seedDevPilots: demo.seedDevPilots, quiet: true });
      await app.listen(0, '127.0.0.1');
      await app.close();
      assert.throws(() => createApp({ env: prod, dbFile, quiet: true }), /demo drivers/);
    } finally { fs.rmSync(dir, { recursive: true }); }
  }
});

test('money audit finds mismatches, and ledger pages skip nothing', async () => {
  const t = await startApp();
  try {
    const s = await t.login('+919500000101');
    for (let i = 0; i < 5; i++) await t.topUp(s.accessToken, 1000);
    const all = (await t.call('GET', '/wallet/transactions', { token: s.accessToken })).body.transactions;
    const paged = [];
    for (let cursor = ''; ;) {
      const page = (await t.call('GET', `/wallet/transactions?limit=2${cursor}`, { token: s.accessToken })).body.transactions;
      if (!page.length) break;
      paged.push(...page);
      cursor = `&before=${page.at(-1).createdAt}&beforeId=${page.at(-1).id}`;
    }
    assert.deepEqual(paged.map((e) => e.id), all.map((e) => e.id));

    const audit = () => t.call('GET', '/admin/ledger-audit', { headers: t.admin });
    assert.equal((await audit()).body.ok, true);
    t.app.db.prepare('UPDATE wallets SET balance_paise = balance_paise + 1 WHERE user_id = ?').run(s.user.userId);
    assert.deepEqual((await audit()).body.problems, [{ userId: s.user.userId, problem: 'WALLET_LEDGER_MISMATCH' }]);
    assert.equal((await t.call('GET', '/admin/ledger-audit', { token: s.accessToken })).status, 403);
  } finally { await t.close(); }
});
