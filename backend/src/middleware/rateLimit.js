/**
 * Zero-dependency in-memory fixed-window rate limiter with automatic expiry cleanup.
 */
export function createRateLimitRegistry() {
  const timers = new Set();

  function limiter({ windowMs = 60_000, max = 60, disabled = false, keyPrefix = 'rl' } = {}) {
    if (disabled) {
      return (_req, _res, next) => next();
    }
    const hits = new Map();
    const sweep = setInterval(() => {
      const now = Date.now();
      for (const [k, entry] of hits.entries()) {
        if (entry.resetAt <= now) hits.delete(k);
      }
    }, Math.min(windowMs, 60_000));
    sweep.unref?.();
    timers.add(sweep);

    return (req, res, next) => {
      const ip = req.ip || req.socket?.remoteAddress || 'unknown';
      const bucketKey = `${keyPrefix}:${ip}`;
      const now = Date.now();
      let entry = hits.get(bucketKey);
      if (!entry || entry.resetAt <= now) {
        entry = { count: 0, resetAt: now + windowMs };
        hits.set(bucketKey, entry);
      }
      entry.count += 1;

      const remaining = Math.max(0, max - entry.count);
      res.setHeader('X-RateLimit-Limit', String(max));
      res.setHeader('X-RateLimit-Remaining', String(remaining));

      if (entry.count > max) {
        const retryAfterSec = Math.max(1, Math.ceil((entry.resetAt - now) / 1000));
        res.setHeader('Retry-After', String(retryAfterSec));
        return res.status(429).json({
          error: 'Too many requests, please retry later',
          retryAfterSeconds: retryAfterSec,
        });
      }
      next();
    };
  }

  function close() {
    for (const t of timers) clearInterval(t);
    timers.clear();
  }

  return { limiter, close };
}
