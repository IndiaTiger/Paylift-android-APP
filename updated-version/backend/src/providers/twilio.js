'use strict';
// Twilio Verify v2. Twilio generates, delivers and checks the code, so PayLift never stores it.
// Local rate limits, expiry, attempt limits and single use (auth.js) still apply.
const { ApiError } = require('../util');
const { requestJson, basicAuth, UpstreamError } = require('./http');

function twilioVerify(cfg) {
  const call = (path, form) => requestJson(
    `${cfg.twilioApiUrl}/Services/${encodeURIComponent(cfg.twilioVerifyServiceSid)}/${path}`, {
      method: 'POST',
      errorCode: 'OTP_UPSTREAM_ERROR',
      headers: {
        Authorization: basicAuth(cfg.twilioAccountSid, cfg.twilioAuthToken),
        'Content-Type': 'application/x-www-form-urlencoded',
      },
      body: new URLSearchParams(form).toString(),
    });

  return {
    async start(phone) {
      let sid;
      try {
        ({ sid } = await call('Verifications', { To: phone, Channel: 'sms' }));
      } catch (e) {
        if (e.upstreamStatus === 429) throw new ApiError(429, 'OTP_RATE_LIMITED', 'Too many OTP requests, try again later');
        // 60200: invalid parameter (the number). 60205: landlines cannot receive SMS.
        if ([60200, 60205].includes(e.upstreamBody?.code)) throw new ApiError(400, 'INVALID_PHONE', 'This number cannot receive SMS codes');
        throw e;
      }
      if (!sid) throw new UpstreamError('OTP_UPSTREAM_ERROR', 'Provider returned an invalid response');
      return sid;
    },
    async check(verificationSid, code) {
      try {
        return (await call('VerificationCheck', { VerificationSid: verificationSid, Code: code })).status === 'approved';
      } catch (e) {
        if (e.upstreamStatus === 404) return false; // expired, already used or too many checks
        throw e;
      }
    },
  };
}

module.exports = { twilioVerify };
