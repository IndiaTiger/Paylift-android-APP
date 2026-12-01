'use strict';
// Contract tests for the external provider adapters. They send real HTTP to a LOCAL STUB that
// follows the providers' documented formats. They do not prove that live accounts work.
const test = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const { startApp } = require('./helpers');
const { load } = require('../src/config');
const { hmacHex } = require('../src/util');
const ledger = require('../src/ledger');

const KEY_SECRET = 'stub-key-secret';
const HOOK_SECRET = 'stub-hook-secret';

async function stub(handler) {
  const calls = [];
  const server = http.createServer((req, res) => {
    let raw = '';
    req.on('data', (c) => { raw += c; });
    req.on('end', () => {
      const call = { method: req.method, url: req.url, headers: req.headers, raw };
      calls.push(call);
      const [status, body] = handler(call);
      res.writeHead(status, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(body));
    });
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  return {
    calls,
    url: `http://127.0.0.1:${server.address().port}`,
    close: () => new Promise((r) => { server.close(r); server.closeAllConnections(); }),
  };
}

async function razorpayApp() {
  const state = { payments: {}, failRefund: false, orders: 0, refunds: {} };
  const provider = await stub(({ method, url, headers, raw }) => {
    if (headers.authorization !== `Basic ${Buffer.from(`rzp_test_stub:${KEY_SECRET}`).toString('base64')}`) return [401, {}];
    if (method === 'POST' && url === '/orders') {
      const b = JSON.parse(raw);
      return [200, { id: `order_${++state.orders}`, amount: b.amount, currency: b.currency }];
    }
    let m = /^\/orders\/(.+)\/payments$/.exec(url);
    if (m) return [200, { items: state.payments[m[1]] || [] }];
    m = /^\/payments\/(.+)\/refund$/.exec(url);
    if (m) {
      if (state.failRefund) return [500, {}];
      const key = headers['x-refund-idempotency'];
      state.refunds[key] ??= { id: `rfnd_${Object.keys(state.refunds).length + 1}`, amount: JSON.parse(raw).amount, status: 'processed' };
      return [200, state.refunds[key]];
    }
    return [404, {}];
  });
  const t = await startApp({
    env: { PAYMENT_PROVIDER: 'razorpay', PAYMENT_KEY_ID: 'rzp_test_stub', PAYMENT_KEY_SECRET: KEY_SECRET, PAYMENT_WEBHOOK_SECRET: HOOK_SECRET },
  });
  t.app.cfg.razorpayApiUrl = provider.url;
  const order = async (token, amountPaise = 50000, key = `k-${Math.random()}`) =>
    (await t.call('POST', '/payments/orders', { token, body: { amountPaise }, headers: { 'Idempotency-Key': key } })).body;
  const capture = (o, over = {}) => {
    state.payments[o.providerOrderId] = [{ id: `pay_${o.providerOrderId}`, order_id: o.providerOrderId, status: 'captured', amount: o.amountPaise, currency: 'INR', ...over }];
  };
  const verify = (token, o) => {
    const providerPaymentId = `pay_${o.providerOrderId}`;
    return t.call('POST', '/payments/verify', {
      token,
      body: { paymentId: o.paymentId, providerPaymentId, signature: hmacHex(KEY_SECRET, `${o.providerOrderId}|${providerPaymentId}`) },
    });
  };
  const hook = (o, eventId, { type = 'payment.captured', secret = HOOK_SECRET, ...entity } = {}) => {
    const raw = JSON.stringify({
      event: type,
      payload: { payment: { entity: { id: `pay_${o.providerOrderId}`, order_id: o.providerOrderId, amount: o.amountPaise, currency: 'INR', ...entity } } },
    });
    return t.call('POST', '/payments/webhook', { raw, headers: { 'X-Razorpay-Signature': hmacHex(secret, raw), 'X-Razorpay-Event-Id': eventId } });
  };
  const balance = async (token) => (await t.call('GET', '/wallet', { token })).body.balancePaise;
  return { t, provider, state, order, capture, verify, hook, balance, close: async () => { await t.close(); await provider.close(); } };
}

test('razorpay: a valid signature credits only after the provider confirms capture', async () => {
  const r = await razorpayApp();
  try {
    const { accessToken } = await r.t.login('+919700000001');
    const o = await r.order(accessToken);
    assert.equal(o.provider, 'razorpay');
    assert.equal(o.publicKey, 'rzp_test_stub');
    assert.ok(!JSON.stringify(o).includes(KEY_SECRET));
    r.capture(o, { status: 'authorized' });
    assert.equal((await r.verify(accessToken, o)).body.payment.status, 'PENDING');
    assert.equal(await r.balance(accessToken), 0);
    r.capture(o);
    assert.equal((await r.verify(accessToken, o)).body.payment.status, 'SUCCESS');
    assert.equal((await r.verify(accessToken, o)).status, 200);
    assert.equal(await r.balance(accessToken), 50000);
    const forged = await r.order(accessToken);
    const bad = await r.t.call('POST', '/payments/verify', {
      token: accessToken, body: { paymentId: forged.paymentId, providerPaymentId: 'pay_x', signature: 'f'.repeat(64) },
    });
    assert.equal(bad.body.error.code, 'INVALID_SIGNATURE');
  } finally { await r.close(); }
});

test('razorpay: a payment captured after the user cancelled is still credited exactly once', async () => {
  const r = await razorpayApp();
  try {
    const { accessToken } = await r.t.login('+919700000002');
    const o = await r.order(accessToken);
    const cancelled = await r.t.call('POST', '/payments/verify', { token: accessToken, body: { paymentId: o.paymentId, outcome: 'CANCELLED' } });
    assert.equal(cancelled.body.payment.status, 'PENDING');
    assert.equal((await r.hook(o, 'evt_failed_attempt', { type: 'payment.failed' })).body.outcome, 'IGNORED');
    assert.equal((await r.hook(o, 'evt_late')).body.outcome, 'CREDITED');
    assert.equal((await r.hook(o, 'evt_late')).body.duplicate, true);
    assert.equal((await r.hook(o, 'evt_late_2')).body.outcome, 'ALREADY_SETTLED');
    assert.equal(await r.balance(accessToken), 50000);
  } finally { await r.close(); }
});

test('razorpay: webhook signature, amount and currency are checked', async () => {
  const r = await razorpayApp();
  try {
    const { accessToken } = await r.t.login('+919700000003');
    const o = await r.order(accessToken);
    assert.equal((await r.hook(o, 'e1', { secret: 'wrong' })).status, 401);
    assert.equal((await r.hook(o, 'e2', { currency: 'USD' })).body.outcome, 'REJECTED_CURRENCY_MISMATCH');
    assert.equal((await r.hook(o, 'e3', { amount: undefined })).status, 400, 'a missing amount never skips the amount check');
    assert.equal((await r.hook(o, 'e4', { amount: 1 })).body.outcome, 'REJECTED_AMOUNT_MISMATCH');
    assert.equal(await r.balance(accessToken), 0);
  } finally { await r.close(); }
});

test('razorpay: a status check recovers a payment whose webhook was lost', async () => {
  const r = await razorpayApp();
  try {
    const { accessToken } = await r.t.login('+919700000004');
    const o = await r.order(accessToken);
    assert.equal((await r.t.call('GET', `/payments/${o.paymentId}`, { token: accessToken })).body.status, 'PENDING');
    r.capture(o);
    assert.equal((await r.t.call('GET', `/payments/${o.paymentId}`, { token: accessToken })).body.status, 'SUCCESS');
    assert.equal(await r.balance(accessToken), 50000);
  } finally { await r.close(); }
});

test('razorpay: parallel order requests with one key return one payment', async () => {
  const r = await razorpayApp();
  try {
    const { accessToken } = await r.t.login('+919700000005');
    const orders = await Promise.all([1, 2, 3, 4].map(() => r.order(accessToken, 10000, 'same-key')));
    assert.equal(new Set(orders.map((o) => o.paymentId)).size, 1);
  } finally { await r.close(); }
});

test('razorpay: a failed refund keeps funds reserved and a retry cannot refund twice', async () => {
  const r = await razorpayApp();
  try {
    const { accessToken, user } = await r.t.login('+919700000006');
    const o = await r.order(accessToken);
    r.capture(o);
    await r.verify(accessToken, o);
    const refund = (body) => r.t.call('POST', `/payments/${o.paymentId}/refund`, { headers: r.t.admin, body });
    r.state.failRefund = true;
    assert.equal((await refund({ refundId: 'r1' })).status, 502);
    assert.equal(await r.balance(accessToken), 0);
    assert.equal((await r.t.call('GET', `/payments/${o.paymentId}`, { token: accessToken })).body.status, 'SUCCESS', 'not REFUNDED until confirmed');
    assert.equal((await refund({ refundId: 'r2' })).status, 409, 'a new id cannot refund reserved money again');
    assert.equal((await refund({ refundId: 'r1', amountPaise: 1 })).body.error.code, 'IDEMPOTENCY_CONFLICT');
    r.state.failRefund = false;
    assert.equal((await refund({ refundId: 'r1' })).body.status, 'REFUNDED');
    assert.equal((await refund({ refundId: 'r1' })).body.status, 'REFUNDED');
    const refundCalls = r.provider.calls.filter((c) => c.url.endsWith('/refund'));
    assert.equal(refundCalls.length, 2);
    assert.equal(new Set(refundCalls.map((c) => c.headers['x-refund-idempotency'])).size, 1);
    assert.ok(ledger.reconcile(r.t.app.db, user.userId).ok);
  } finally { await r.close(); }
});

test('razorpay: the test checkout endpoint does not exist', async () => {
  const r = await razorpayApp();
  try {
    const { accessToken } = await r.t.login('+919700000007');
    const o = await r.order(accessToken);
    const res = await r.t.call('POST', '/payments/test/checkout', { token: accessToken, body: { paymentId: o.paymentId, outcome: 'SUCCESS' } });
    assert.equal(res.status, 404);
  } finally { await r.close(); }
});

async function twilioApp(handler) {
  const provider = await stub(handler);
  const t = await startApp({
    env: { AUTH_PROVIDER: 'twilio-verify', TWILIO_ACCOUNT_SID: 'AC_stub', TWILIO_AUTH_TOKEN: 'stub', TWILIO_VERIFY_SERVICE_SID: 'VA_stub' },
  });
  t.app.cfg.twilioApiUrl = provider.url;
  return { t, provider, close: async () => { await t.close(); await provider.close(); } };
}

test('twilio: the code is never returned, checks work, codes are single use and attempts limited', async () => {
  const r = await twilioApp(({ url, raw }) => {
    if (url.endsWith('/Verifications')) return [201, { sid: 'VE_1', status: 'pending' }];
    const form = new URLSearchParams(raw);
    return [200, { status: form.get('VerificationSid') === 'VE_1' && form.get('Code') === '246810' ? 'approved' : 'pending' }];
  });
  try {
    const phone = '+919700000010';
    const start = async () => (await r.t.call('POST', '/auth/request-otp', { body: { phone } })).body;
    const check = (requestId, otp) => r.t.call('POST', '/auth/verify-otp', { body: { phone, requestId, otp } });
    const a = await start();
    assert.equal(a.devOtp, undefined);
    assert.equal((await check(a.requestId, '000000')).body.error.code, 'OTP_INVALID');
    const ok = await check(a.requestId, '246810');
    assert.equal(ok.status, 200);
    assert.ok(ok.body.accessToken);
    assert.equal((await check(a.requestId, '246810')).body.error.code, 'OTP_EXPIRED');

    const b = await start();
    const before = r.provider.calls.length;
    const guesses = await Promise.all(Array.from({ length: 10 }, () => check(b.requestId, '111111')));
    assert.equal(guesses.filter((g) => g.body.error.code === 'OTP_INVALID').length, 5);
    assert.equal(guesses.filter((g) => g.body.error.code === 'OTP_LOCKED').length, 5);
    assert.equal(r.provider.calls.length - before, 5, 'parallel guesses cannot exceed the limit');
  } finally { await r.close(); }
});

test('twilio: provider failures are reported and still count towards the SMS limit', async () => {
  const r = await twilioApp(() => [500, {}]);
  try {
    const req = () => r.t.call('POST', '/auth/request-otp', { body: { phone: '+919700000011' } });
    for (let i = 0; i < 5; i++) assert.equal((await req()).body.error.code, 'OTP_UPSTREAM_ERROR');
    assert.equal((await req()).status, 429);
    assert.equal(r.provider.calls.length, 5);
  } finally { await r.close(); }
});

test('osm: search and routes are parsed, attributed, cached, and errors never become fake data', async () => {
  let fail = false;
  const provider = await stub(({ url }) => {
    if (fail) return [500, {}];
    if (url.startsWith('/route/')) return [200, { code: 'Ok', routes: [{ distance: 5479.1, duration: 408.2, geometry: '_p~iF~ps|U_ulLnnqC' }] }];
    return [200, { features: [{ properties: { name: 'Ghanta Ghar', city: 'Dehradun', osm_value: 'tower' }, geometry: { coordinates: [78.04, 30.32] } }] }];
  });
  const t = await startApp({ env: { MAPS_PROVIDER: 'osm', PHOTON_URL: provider.url, OSRM_URL: provider.url } });
  try {
    const token = (await t.login('+919700000020')).accessToken;
    const search = () => t.call('POST', '/locations/geocode', { token, body: { query: 'ghanta' } });
    const place = (await search()).body.results[0];
    assert.equal(place.lat, 30.32);
    assert.equal(place.source, 'openstreetmap');
    assert.match(place.subtitle, /© OpenStreetMap contributors/);
    await search();
    assert.equal(provider.calls.length, 1, 'identical searches are cached');
    const q = await t.quote(token);
    assert.equal(q.body.distanceMeters, 5479);
    assert.equal(q.body.durationMinutes, 7);
    assert.equal(q.body.route.source, 'openstreetmap');
    fail = true;
    const down = await t.call('POST', '/locations/reverse-geocode', { token, body: { lat: 1, lng: 1 } });
    assert.equal(down.body.error.code, 'MAPS_UPSTREAM_ERROR');
  } finally { await t.close(); await provider.close(); }
});

test('auth endpoints are rate limited per client; X-Forwarded-For is ignored unless trusted', async () => {
  const run = async (env, headersFor) => {
    const t = await startApp({ env: { AUTH_IP_MAX: '2', ...env } });
    try {
      const out = [];
      for (let i = 0; i < 3; i++) out.push((await t.call('POST', '/auth/refresh', { body: { refreshToken: 'x' }, headers: headersFor(i) })).status);
      return out;
    } finally { await t.close(); }
  };
  assert.deepEqual(await run({}, (i) => ({ 'X-Forwarded-For': `10.0.0.${i}` })), [401, 401, 429]);
  assert.deepEqual(await run({ TRUST_PROXY: 'true' }, (i) => ({ 'X-Forwarded-For': `10.0.0.${i}, 10.0.0.9` })), [401, 401, 429]);
  assert.deepEqual(await run({ TRUST_PROXY: 'true' }, (i) => ({ 'X-Forwarded-For': `10.0.0.${i}` })), [401, 401, 401]);
});

test('malformed URLs are a 400, not a server error', async () => {
  const t = await startApp();
  try {
    assert.equal((await t.call('GET', '/rides/%E0%A4%A')).status, 400);
  } finally { await t.close(); }
});

test('configuration fails fast for unsafe or incomplete provider settings', () => {
  const s = 'x'.repeat(32);
  const prod = { NODE_ENV: 'production', JWT_SECRET: s, OTP_PEPPER: s };
  const rzp = { PAYMENT_PROVIDER: 'razorpay', PAYMENT_KEY_SECRET: 'a', PAYMENT_WEBHOOK_SECRET: 'b' };
  assert.doesNotThrow(() => load(prod), 'boots without providers; features report NOT_CONFIGURED');
  assert.throws(() => load({ ...prod, JWT_SECRET: 'short' }), /32 characters/);
  assert.throws(() => load({ PAYMENT_PROVIDER: 'razorpay' }), /requires PAYMENT_KEY_ID/);
  assert.throws(() => load({ ...prod, ...rzp, PAYMENT_KEY_ID: 'rzp_test_x' }), /rzp_live_/);
  assert.throws(() => load({ ...rzp, PAYMENT_KEY_ID: 'rzp_live_x' }), /rzp_test_/);
  assert.throws(() => load({ AUTH_PROVIDER: 'twilio-verify' }), /TWILIO_ACCOUNT_SID/);
  assert.throws(() => load({ ...prod, MAPS_PROVIDER: 'osm' }), /your own PHOTON_URL/);
  assert.throws(() => load({ MAPS_PROVIDER: 'typo' }), /not supported/);
  assert.throws(() => load({ NOTIFICATION_PROVIDER: 'fcm' }), /FCM_SERVICE_ACCOUNT_FILE/);
  assert.throws(() => load({ MAX_TOPUP_PAISE: 'lots' }), /integer/);
});
