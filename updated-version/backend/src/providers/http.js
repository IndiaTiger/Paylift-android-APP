'use strict';
// Outbound HTTP for provider adapters: always time-bounded, never logs URLs, headers or bodies
// (they can contain keys, phone numbers or OTPs).
const { ApiError } = require('../util');

class UpstreamError extends ApiError {
  constructor(code, message, upstreamStatus = null, upstreamBody = null) {
    super(502, code, message);
    this.upstreamStatus = upstreamStatus;
    this.upstreamBody = upstreamBody; // for adapters only: never logged or returned to clients
  }
}

/**
 * Sends a request and parses the JSON response. Only GETs are retried (once), because repeating a
 * POST could create a second order, SMS or refund.
 */
async function requestJson(url, { errorCode, timeoutMs = 8000, ...init } = {}) {
  const attempts = !init.method || init.method === 'GET' ? 2 : 1;
  for (let attempt = 1; ; attempt++) {
    const last = attempt >= attempts;
    let res;
    let body;
    try {
      res = await fetch(url, { ...init, signal: AbortSignal.timeout(timeoutMs) });
      body = await res.json().catch((e) => { if (e instanceof SyntaxError) return null; throw e; });
    } catch {
      if (!last) continue;
      throw new UpstreamError(errorCode, 'Provider is unreachable or timed out');
    }
    if (res.ok && body) return body;
    if (!last && res.status >= 500) continue;
    throw new UpstreamError(errorCode, res.ok ? 'Provider returned an invalid response' : `Provider HTTP ${res.status}`, res.status, body);
  }
}

const basicAuth = (user, pass) => `Basic ${Buffer.from(`${user}:${pass}`).toString('base64')}`;

module.exports = { requestJson, basicAuth, UpstreamError };
