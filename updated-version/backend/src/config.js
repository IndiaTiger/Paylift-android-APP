'use strict';
// Server configuration. All secrets come from the environment (see backend/.env.example).
// Nothing secret is hard-coded; for local test runs ephemeral random secrets are generated
// per process and a warning is recorded.
const crypto = require('node:crypto');
const { loadServiceAccount } = require('./providers/fcm');

const PUBLIC_PHOTON = 'https://photon.komoot.io';
const PUBLIC_OSRM = 'https://router.project-osrm.org';
const SUPPORTED = {
  AUTH_PROVIDER: ['', 'dev', 'twilio-verify'],
  PAYMENT_PROVIDER: ['', 'test', 'razorpay'],
  MAPS_PROVIDER: ['', 'dev', 'osm', 'google'],
  NOTIFICATION_PROVIDER: ['', 'fcm'],
  SOS_PROVIDER: ['', 'simulated', 'twilio-sms'],
};

const TEST_ONLY = { authProvider: 'dev', paymentProvider: 'test', mapsProvider: 'dev', sosProvider: 'simulated' };

function load(env = process.env) {
  const nodeEnv = env.NODE_ENV || 'development';
  const isProd = nodeEnv === 'production';
  const warnings = [];
  const secret = (name) => {
    if (env[name]) return env[name];
    if (isProd) throw new Error(`${name} must be set in production`);
    warnings.push(`${name} not set - using an ephemeral random value (test/dev only)`);
    return crypto.randomBytes(32).toString('hex');
  };
  const int = (name, fallback, min = 0) => {
    if (env[name] === undefined || env[name] === '') return fallback;
    const n = Number(env[name]);
    if (!Number.isSafeInteger(n) || n < min) throw new Error(`${name} must be an integer >= ${min}`);
    return n;
  };
  const coord = (name, fallback, limit) => {
    const n = env[name] ? Number(env[name]) : fallback;
    if (!Number.isFinite(n) || Math.abs(n) > limit) throw new Error(`${name} must be a valid coordinate`);
    return n;
  };
  const cfg = {
    nodeEnv,
    isProd,
    port: int('PORT', 8080),
    host: env.HOST || '127.0.0.1',
    dbFile: env.DATABASE_FILE || 'data/paylift-test.db',
    jwtSecret: secret('JWT_SECRET'),
    otpPepper: secret('OTP_PEPPER'),
    accessTokenTtlSec: int('ACCESS_TOKEN_TTL_SEC', 900),
    refreshTokenTtlSec: int('REFRESH_TOKEN_TTL_SEC', 30 * 24 * 3600),
    authProvider: (env.AUTH_PROVIDER || '').toLowerCase(),
    // Demo login (presentations): a fixed phone + code, honoured ONLY by the dev OTP adapter.
    demoLoginPhone: env.DEMO_LOGIN_PHONE || '',
    demoLoginOtp: env.DEMO_LOGIN_OTP || '',
    paymentProvider: (env.PAYMENT_PROVIDER || '').toLowerCase(),
    paymentKeyId: env.PAYMENT_KEY_ID || '',
    paymentKeySecret: env.PAYMENT_KEY_SECRET || '',
    paymentWebhookSecret: env.PAYMENT_WEBHOOK_SECRET || '',
    mapsProvider: (env.MAPS_PROVIDER || '').toLowerCase(),
    mapsServerKey: env.MAPS_SERVER_KEY || '',
    adminToken: env.ADMIN_API_TOKEN || '',
    devPilotSimulator: env.DEV_PILOT_SIMULATOR === 'true',
    devSimStepMs: int('DEV_SIM_STEP_MS', 4000),
    searchTimeoutSec: int('SEARCH_TIMEOUT_SEC', 120),
    quoteTtlSec: int('QUOTE_TTL_SEC', 300),
    startOtpMaxAttempts: int('START_OTP_MAX_ATTEMPTS', 5),
    startOtpLockSec: int('START_OTP_LOCK_SEC', 300),
    cancellationFeePaise: int('CANCELLATION_FEE_PAISE', 0),
    minTopupPaise: int('MIN_TOPUP_PAISE', 100),
    maxTopupPaise: int('MAX_TOPUP_PAISE', 1000000),
    notificationProvider: (env.NOTIFICATION_PROVIDER || '').toLowerCase(),
    fcmAccount: null,
    fcmTokenUrl: 'https://oauth2.googleapis.com/token',
    fcmApiUrl: 'https://fcm.googleapis.com/v1',
    sosProvider: (env.SOS_PROVIDER || '').toLowerCase(),
    sosSmsFrom: env.SOS_SMS_FROM || '',
    twilioMessagingUrl: 'https://api.twilio.com/2010-04-01',
    demoDriverPhone: env.DEMO_DRIVER_PHONE || '',
    offerTimeoutSec: int('OFFER_TIMEOUT_SEC', 30, 5),
    pilotLocationMaxAgeSec: int('PILOT_LOCATION_MAX_AGE_SEC', 120, 10),
    razorpayApiUrl: 'https://api.razorpay.com/v1',
    twilioApiUrl: 'https://verify.twilio.com/v2',
    twilioAccountSid: env.TWILIO_ACCOUNT_SID || '',
    twilioAuthToken: env.TWILIO_AUTH_TOKEN || '',
    twilioVerifyServiceSid: env.TWILIO_VERIFY_SERVICE_SID || '',
    photonUrl: (env.PHOTON_URL || PUBLIC_PHOTON).replace(/\/+$/, ''),
    osrmUrl: (env.OSRM_URL || PUBLIC_OSRM).replace(/\/+$/, ''),
    osmUserAgent: env.OSM_USER_AGENT || 'ride-backend/1.0',
    mapsBiasLat: coord('MAPS_BIAS_LAT', 30.3255, 90),
    mapsBiasLng: coord('MAPS_BIAS_LNG', 78.0436, 180),
    authIpMax: int('AUTH_IP_MAX', 100, 1),
    authIpWindowSec: int('AUTH_IP_WINDOW_SEC', 900, 1),
    // Only enable behind a proxy that overwrites/appends X-Forwarded-For.
    trustProxy: env.TRUST_PROXY === 'true',
    warnings,
  };
  for (const [name, allowed] of Object.entries(SUPPORTED)) {
    if (!allowed.includes((env[name] || '').toLowerCase())) throw new Error(`${name}=${env[name]} is not supported`);
  }
  const requireAll = (provider, names) => {
    const missing = names.filter((n) => !env[n]);
    if (missing.length) throw new Error(`${provider} requires ${missing.join(', ')}`);
  };
  if (cfg.authProvider === 'twilio-verify') {
    requireAll('AUTH_PROVIDER=twilio-verify', ['TWILIO_ACCOUNT_SID', 'TWILIO_AUTH_TOKEN', 'TWILIO_VERIFY_SERVICE_SID']);
  }
  if (cfg.paymentProvider === 'razorpay') {
    requireAll('PAYMENT_PROVIDER=razorpay', ['PAYMENT_KEY_ID', 'PAYMENT_KEY_SECRET', 'PAYMENT_WEBHOOK_SECRET']);
    const prefix = isProd ? 'rzp_live_' : 'rzp_test_';
    if (!cfg.paymentKeyId.startsWith(prefix)) throw new Error(`PAYMENT_KEY_ID must start with ${prefix} when NODE_ENV=${nodeEnv}`);
  }
  if (cfg.sosProvider === 'twilio-sms') {
    requireAll('SOS_PROVIDER=twilio-sms', ['TWILIO_ACCOUNT_SID', 'TWILIO_AUTH_TOKEN', 'SOS_SMS_FROM']);
  }
  if (cfg.notificationProvider === 'fcm') {
    requireAll('NOTIFICATION_PROVIDER=fcm', ['FCM_SERVICE_ACCOUNT_FILE']);
    cfg.fcmAccount = loadServiceAccount(env.FCM_SERVICE_ACCOUNT_FILE);
  }
  if (isProd && cfg.demoDriverPhone) throw new Error('DEMO_DRIVER_PHONE is forbidden in production');
  if (cfg.mapsProvider === 'google') requireAll('MAPS_PROVIDER=google', ['MAPS_SERVER_KEY']);
  if (isProd && cfg.mapsProvider === 'osm' && (cfg.photonUrl === PUBLIC_PHOTON || cfg.osrmUrl === PUBLIC_OSRM)) {
    throw new Error('MAPS_PROVIDER=osm in production requires your own PHOTON_URL and OSRM_URL (public demo servers are not allowed)');
  }
  for (const [key, testValue] of Object.entries(TEST_ONLY)) {
    if (isProd && cfg[key] === testValue) throw new Error(`${key}=${testValue} is a test adapter and is forbidden in production`);
  }
  if (isProd && (cfg.demoLoginPhone || cfg.demoLoginOtp)) throw new Error('DEMO_LOGIN_* is forbidden in production');
  if (cfg.demoLoginOtp && !/^\d{6}$/.test(cfg.demoLoginOtp)) throw new Error('DEMO_LOGIN_OTP must be 6 digits');
  if (isProd && cfg.devPilotSimulator) throw new Error('DEV_PILOT_SIMULATOR is forbidden in production');
  for (const name of ['JWT_SECRET', 'OTP_PEPPER', 'ADMIN_API_TOKEN']) {
    if (isProd && env[name] && env[name].length < 32) throw new Error(`${name} must be at least 32 characters in production`);
  }
  if (cfg.paymentProvider === 'test') {
    // Test gateway credentials are generated per process: they are never real and never persisted.
    cfg.paymentKeySecret = cfg.paymentKeySecret || crypto.randomBytes(32).toString('hex');
    cfg.paymentWebhookSecret = cfg.paymentWebhookSecret || crypto.randomBytes(32).toString('hex');
    cfg.paymentKeyId = cfg.paymentKeyId || 'test_key_public';
  }
  return cfg;
}

module.exports = { load };
