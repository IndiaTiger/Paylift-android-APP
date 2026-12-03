'use strict';
// Push notifications through a transactional outbox. A ride change and its notifications commit
// together, and a worker sends them afterwards, so a crash or provider outage cannot lose them or
// block a ride. Delivery is at-least-once and best effort: apps still poll the backend, which is
// the source of truth, and a push only tells them to refresh sooner.
const { ApiError, id, requireString } = require('./util');

const MAX_ATTEMPTS = 5;
const LEASE_MS = 60 * 1000;
const EXPIRE_MS = 10 * 60 * 1000; // an old ride update would only mislead
const RETENTION_MS = 7 * 24 * 3600 * 1000;
const MAX_DEVICES = 5;

const RIDER_TEXT = {
  ASSIGNED: ['Pilot found', 'Waiting for your pilot to accept.'],
  PILOT_ACCEPTED: ['Pilot accepted', 'Your pilot accepted the ride.'],
  PILOT_ARRIVING: ['Pilot on the way', 'Your pilot is heading to the pickup point.'],
  ARRIVED: ['Pilot arrived', 'Open PayLift to see your start code.'],
  IN_PROGRESS: ['Trip started', 'Your trip is in progress.'],
  COMPLETED: ['Trip completed', 'Open PayLift to see your receipt.'],
  SEARCHING: ['Finding another pilot', 'We are looking for another pilot.'],
  NO_PILOT_FOUND: ['No pilot found', 'Your held fare was released.'],
  FAILED: ['Ride ended', 'The ride could not be completed. Your held fare was released.'],
};
const PILOT_TEXT = {
  ASSIGNED: ['New ride request', 'Open PayLift Driver to accept or reject it.'],
  CANCELLED: ['Ride cancelled', 'The passenger cancelled the ride.'],
  FAILED: ['Ride ended', 'This ride was ended by support.'],
  SEARCHING: ['Ride reassigned', 'This ride is no longer assigned to you.'],
};

function register(db, cfg, user, body) {
  if (cfg.notificationProvider !== 'fcm') throw new ApiError(503, 'PUSH_PROVIDER_NOT_CONFIGURED', 'Push notifications are not configured');
  const token = requireString(body.token, 'token', { min: 10, max: 4096 });
  db.tx(() => {
    // A device belongs to whoever signed in last, and unsent messages for the previous user are dropped.
    db.prepare("DELETE FROM notification_outbox WHERE device_token = ? AND user_id != ?").run(token, user.id);
    db.prepare(`INSERT INTO devices (token, user_id, updated_at) VALUES (?, ?, ?)
                ON CONFLICT(token) DO UPDATE SET user_id = excluded.user_id, updated_at = excluded.updated_at`)
      .run(token, user.id, Date.now());
    db.prepare(`DELETE FROM devices WHERE user_id = ? AND token NOT IN
                (SELECT token FROM devices WHERE user_id = ? ORDER BY updated_at DESC, rowid DESC LIMIT ${MAX_DEVICES})`).run(user.id, user.id);
  });
  return { ok: true };
}

function unregister(db, user, body) {
  const token = requireString(body.token, 'token', { max: 4096 });
  db.tx(() => {
    db.prepare('DELETE FROM notification_outbox WHERE device_token = ? AND user_id = ?').run(token, user.id);
    db.prepare('DELETE FROM devices WHERE token = ? AND user_id = ?').run(token, user.id);
  });
  return { ok: true };
}

/** Queues a message for each of the user's devices. Call inside the transaction that caused it. */
function enqueue(db, userId, type, rideId, [title, body]) {
  const now = Date.now();
  for (const d of db.prepare('SELECT token FROM devices WHERE user_id = ?').all(userId)) {
    const messageId = id('ntf');
    db.prepare(`INSERT INTO notification_outbox (id, user_id, device_token, payload_json, status, next_attempt_at, created_at)
                VALUES (?, ?, ?, ?, 'PENDING', ?, ?)`)
      .run(messageId, userId, d.token, JSON.stringify({ messageId, userId, type, rideId, title, body }), now, now);
  }
}

/** `before` is the ride as it was; `pilotId` is the pilot after the change. */
function rideChanged(db, before, to, pilotId, actor) {
  const riderText = RIDER_TEXT[to];
  if (riderText) enqueue(db, before.rider_id, `RIDE_${to}`, before.id, riderText);
  const affected = pilotId || before.pilot_id;
  if (!PILOT_TEXT[to] || !affected || actor === 'pilot') return;
  const pilot = db.prepare('SELECT user_id FROM pilots WHERE id = ?').get(affected);
  if (pilot?.user_id) enqueue(db, pilot.user_id, `RIDE_${to}`, before.id, PILOT_TEXT[to]);
}

/** Sends due messages. A lease lets another run pick up messages after a crash. */
async function drain(db, sender, now = Date.now()) {
  db.prepare("UPDATE notification_outbox SET status = 'EXPIRED' WHERE status = 'PENDING' AND created_at < ?").run(now - EXPIRE_MS);
  db.prepare("DELETE FROM notification_outbox WHERE status != 'PENDING' AND created_at < ?").run(now - RETENTION_MS);
  const batch = db.tx(() => {
    const rows = db.prepare("SELECT * FROM notification_outbox WHERE status = 'PENDING' AND next_attempt_at <= ? ORDER BY created_at, rowid LIMIT 50").all(now);
    for (const r of rows) {
      db.prepare('UPDATE notification_outbox SET attempts = attempts + 1, next_attempt_at = ? WHERE id = ?').run(now + LEASE_MS, r.id);
    }
    return rows;
  });
  await Promise.all(batch.map(async (r) => {
    const finish = (status) => db.prepare("UPDATE notification_outbox SET status = ? WHERE id = ? AND status = 'PENDING'").run(status, r.id);
    // The device may have been signed out or reassigned since the message was queued.
    const owner = db.prepare('SELECT user_id FROM devices WHERE token = ?').get(r.device_token)?.user_id;
    if (owner !== r.user_id) return finish('DROPPED');
    try {
      const result = await sender.send(r.device_token, JSON.parse(r.payload_json));
      if (result === 'UNREGISTERED') {
        db.prepare('DELETE FROM devices WHERE token = ? AND user_id = ?').run(r.device_token, r.user_id);
        return finish('UNREGISTERED');
      }
      return finish('ACCEPTED');
    } catch (e) {
      if (!(e instanceof ApiError)) throw e;
      const attempts = r.attempts + 1;
      if (attempts >= MAX_ATTEMPTS) return finish('FAILED');
      return db.prepare("UPDATE notification_outbox SET next_attempt_at = ? WHERE id = ? AND status = 'PENDING'")
        .run(now + 5000 * 2 ** attempts, r.id);
    }
  }));
  return batch.length;
}

module.exports = { register, unregister, enqueue, rideChanged, drain, MAX_ATTEMPTS };
