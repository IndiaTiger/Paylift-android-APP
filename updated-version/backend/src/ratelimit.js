'use strict';
// Fixed-window in-memory limiter. It protects a single server process; a multi-instance
// deployment also needs a shared limit at the load balancer.
const { ApiError } = require('./util');

function createLimiter({ max, windowMs }) {
  const hits = new Map();
  return (key, now = Date.now()) => {
    if (hits.size > 10000) for (const [k, v] of hits) if (v.reset <= now) hits.delete(k);
    let h = hits.get(key);
    if (!h || h.reset <= now) {
      h = { count: 0, reset: now + windowMs };
      hits.set(key, h);
    }
    if (++h.count > max) throw new ApiError(429, 'RATE_LIMITED', 'Too many requests, try again later');
  };
}

module.exports = { createLimiter };
