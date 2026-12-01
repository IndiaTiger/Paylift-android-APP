'use strict';
// Firebase Cloud Messaging (HTTP v1). The service account file stays on the server.
const crypto = require('node:crypto');
const fs = require('node:fs');
const { requestJson } = require('./http');

const SCOPE = 'https://www.googleapis.com/auth/firebase.messaging';

/** Reads and validates the service account file. Errors never include its contents. */
function loadServiceAccount(file) {
  let account;
  try {
    account = JSON.parse(fs.readFileSync(file, 'utf8'));
    crypto.createPrivateKey(account.private_key);
  } catch {
    throw new Error('FCM_SERVICE_ACCOUNT_FILE is not a readable service account key file');
  }
  if (!account.client_email || !account.project_id) throw new Error('FCM_SERVICE_ACCOUNT_FILE is missing client_email or project_id');
  return { clientEmail: account.client_email, projectId: account.project_id, privateKey: account.private_key };
}

function fcmSender(cfg) {
  const account = cfg.fcmAccount;
  let cached = null;

  async function accessToken() {
    if (cached && cached.expires > Date.now() + 60000) return cached.token;
    const now = Math.floor(Date.now() / 1000);
    const enc = (o) => Buffer.from(JSON.stringify(o)).toString('base64url');
    const unsigned = `${enc({ alg: 'RS256', typ: 'JWT' })}.${enc({ iss: account.clientEmail, scope: SCOPE, aud: 'https://oauth2.googleapis.com/token', iat: now, exp: now + 3600 })}`;
    const assertion = `${unsigned}.${crypto.sign('RSA-SHA256', Buffer.from(unsigned), account.privateKey).toString('base64url')}`;
    const r = await requestJson(cfg.fcmTokenUrl, {
      method: 'POST',
      errorCode: 'PUSH_UPSTREAM_ERROR',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion }).toString(),
    });
    cached = { token: r.access_token, expires: Date.now() + (r.expires_in || 0) * 1000 };
    return cached.token;
  }

  return {
    name: 'fcm',
    /** Returns 'ACCEPTED' (by FCM; not proof of display) or 'UNREGISTERED'. Throws otherwise. */
    async send(deviceToken, data) {
      try {
        await requestJson(`${cfg.fcmApiUrl}/projects/${encodeURIComponent(account.projectId)}/messages:send`, {
          method: 'POST',
          errorCode: 'PUSH_UPSTREAM_ERROR',
          headers: { Authorization: `Bearer ${await accessToken()}`, 'Content-Type': 'application/json' },
          // Data-only: the app builds the notification, so it can respect permission and sign-out.
          body: JSON.stringify({ message: { token: deviceToken, data, android: { priority: 'HIGH', ttl: '300s' } } }),
        });
        return 'ACCEPTED';
      } catch (e) {
        if (e.upstreamStatus === 401) cached = null;
        if (e.upstreamBody?.error?.details?.some((d) => d.errorCode === 'UNREGISTERED')) return 'UNREGISTERED';
        throw e;
      }
    },
  };
}

module.exports = { fcmSender, loadServiceAccount };
