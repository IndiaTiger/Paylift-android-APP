'use strict';
// SOS: records the event, then tries to text the user's emergency contact.
//
// PayLift has no link to 112 or any emergency service, so emergencyServicesContacted is always
// false. Contact status only reports what is known:
//   SENDING / UNKNOWN : attempted, no confirmed outcome (never treated as sent)
//   ACCEPTED          : the SMS provider queued it (not proof of delivery)
//   DELIVERED         : the provider reported delivery to the handset
//   FAILED, NO_CONTACT, INVALID_CONTACT, RATE_LIMITED, NOT_CONFIGURED : nothing was delivered
//   SIMULATED         : test mode, nothing was sent
const { ApiError, id, requireLatLng, requireString } = require('./util');
const { requestJson, basicAuth } = require('./providers/http');

const MAX_SMS = 5;
const WINDOW_MS = 10 * 60 * 1000;

const twilioUrl = (cfg) => `${cfg.twilioMessagingUrl}/Accounts/${encodeURIComponent(cfg.twilioAccountSid)}/Messages`;
const twilioAuth = (cfg) => ({ Authorization: basicAuth(cfg.twilioAccountSid, cfg.twilioAuthToken) });

function mapTwilio(status) {
  if (status === 'delivered' || status === 'read') return 'DELIVERED';
  if (['failed', 'undelivered', 'canceled'].includes(status)) return 'FAILED';
  return 'ACCEPTED';
}

/** E.164 number; a bare 10-digit Indian mobile number gets +91. Null if unusable. */
function normalizeContact(phone) {
  const p = (phone || '').replace(/[\s-]/g, '');
  if (/^[6-9]\d{9}$/.test(p)) return `+91${p}`;
  return /^\+[1-9]\d{7,14}$/.test(p) ? p : null;
}

const getEvent = (db, sosId) => db.prepare('SELECT * FROM sos_events WHERE id = ?').get(sosId);

function toDto(e) {
  return {
    sosId: e.id,
    recorded: true,
    emergencyServicesContacted: false,
    contactStatus: e.outcome,
    contactPhoneEnding: e.contact_phone ? e.contact_phone.slice(-4) : null,
    acknowledgedAt: e.acknowledged_at,
    createdAt: e.created_at,
  };
}

function setOutcome(db, sosId, outcome, ref = null) {
  db.prepare('UPDATE sos_events SET outcome = ?, provider_ref = COALESCE(?, provider_ref), updated_at = ? WHERE id = ?')
    .run(outcome, ref, Date.now(), sosId);
}

async function trigger(db, cfg, user, body, idempotencyKey) {
  const key = idempotencyKey === undefined ? null : requireString(idempotencyKey, 'Idempotency-Key', { max: 100 });
  let point = null;
  try { point = requireLatLng(body, 'location'); } catch { /* SOS must work without a location */ }
  // Only attach a ride the user is part of.
  const ride = typeof body.rideId === 'string'
    ? db.prepare(`SELECT r.id FROM rides r LEFT JOIN pilots p ON p.id = r.pilot_id
                  WHERE r.id = ? AND (r.rider_id = ? OR p.user_id = ?)`).get(body.rideId, user.id, user.id)
    : null;

  const { event, created } = db.tx(() => {
    const existing = key && db.prepare('SELECT * FROM sos_events WHERE user_id = ? AND idempotency_key = ?').get(user.id, key);
    if (existing) return { event: existing, created: false };
    const now = Date.now();
    const phone = normalizeContact(user.emergency_contact_phone);
    const recent = db.prepare(`SELECT COUNT(*) c FROM sos_events WHERE user_id = ? AND created_at > ?
                               AND outcome IN ('SENDING','UNKNOWN','ACCEPTED','DELIVERED','FAILED')`).get(user.id, now - WINDOW_MS).c;
    let outcome = 'SENDING';
    if (!cfg.sosProvider) outcome = 'NOT_CONFIGURED';
    else if (!user.emergency_contact_phone) outcome = 'NO_CONTACT';
    else if (!phone) outcome = 'INVALID_CONTACT';
    else if (cfg.sosProvider === 'simulated') outcome = 'SIMULATED';
    else if (recent >= MAX_SMS) outcome = 'RATE_LIMITED'; // the event itself is still recorded
    const sosId = id('sos');
    db.prepare(`INSERT INTO sos_events (id, user_id, ride_id, lat, lng, outcome, contact_phone, idempotency_key, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`)
      .run(sosId, user.id, ride?.id ?? null, point?.lat ?? null, point?.lng ?? null, outcome, phone, key, now, now);
    return { event: getEvent(db, sosId), created: true };
  });

  if (event.outcome === 'NOT_CONFIGURED') {
    throw new ApiError(503, 'SOS_NOT_CONFIGURED', 'Your alert was recorded, but nobody was contacted. Call 112 directly.', { sosId: event.id, recorded: true });
  }
  if (!created || event.outcome !== 'SENDING') return toDto(event);

  const where = point ? ` Last known location: https://maps.google.com/?q=${point.lat},${point.lng}` : ' Location unavailable.';
  const who = user.name ? user.name.replace(/[\r\n]+/g, ' ') : 'A PayLift user';
  try {
    const r = await requestJson(`${twilioUrl(cfg)}.json`, {
      method: 'POST',
      errorCode: 'SOS_UPSTREAM_ERROR',
      headers: { ...twilioAuth(cfg), 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        To: event.contact_phone,
        From: cfg.sosSmsFrom,
        Body: `PayLift SOS: ${who} asked for help and listed you as emergency contact.${where} Please call them. Emergency services have NOT been contacted by PayLift.`,
      }).toString(),
    });
    setOutcome(db, event.id, r.sid ? mapTwilio(r.status) : 'UNKNOWN', r.sid);
  } catch (e) {
    if (!(e instanceof ApiError)) throw e;
    // 4xx is a definite rejection. After a timeout or 5xx the SMS may still have gone out, so it
    // is not resent automatically.
    setOutcome(db, event.id, e.upstreamStatus >= 400 && e.upstreamStatus < 500 ? 'FAILED' : 'UNKNOWN');
  }
  return toDto(getEvent(db, event.id));
}

async function status(db, cfg, user, sosId) {
  const e = getEvent(db, sosId);
  if (!e || e.user_id !== user.id) throw new ApiError(404, 'NOT_FOUND', 'SOS event not found');
  if (e.outcome === 'ACCEPTED' && e.provider_ref && cfg.sosProvider === 'twilio-sms') {
    try {
      const r = await requestJson(`${twilioUrl(cfg)}/${encodeURIComponent(e.provider_ref)}.json`, { errorCode: 'SOS_UPSTREAM_ERROR', headers: twilioAuth(cfg) });
      setOutcome(db, sosId, mapTwilio(r.status));
    } catch (err) {
      if (!(err instanceof ApiError)) throw err; // keep the last confirmed status
    }
  }
  return toDto(getEvent(db, sosId));
}

/** Operator view of recent events, newest first. */
function list(db) {
  return db.prepare('SELECT * FROM sos_events ORDER BY created_at DESC LIMIT 100').all()
    .map((e) => ({ ...toDto(e), userId: e.user_id, rideId: e.ride_id, lat: e.lat, lng: e.lng }));
}

/** Records that an operator saw the event. It does not mean help was sent. */
function acknowledge(db, sosId) {
  if (!getEvent(db, sosId)) throw new ApiError(404, 'NOT_FOUND', 'SOS event not found');
  db.prepare('UPDATE sos_events SET acknowledged_at = COALESCE(acknowledged_at, ?) WHERE id = ?').run(Date.now(), sosId);
  return toDto(getEvent(db, sosId));
}

/** After a restart, interrupted sends have an unknown outcome. */
function recover(db) {
  db.exec("UPDATE sos_events SET outcome = 'UNKNOWN' WHERE outcome = 'SENDING'");
}

module.exports = { trigger, status, list, acknowledge, recover, normalizeContact };
