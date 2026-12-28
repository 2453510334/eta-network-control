package com.eta.limiter;

/**
 * 按 uid 的令牌桶。下载、上传各一个桶。
 * 速率单位：字节/秒。0 或负数表示不限。
 */
public final class TokenBucket {

    private final double rate;        // bytes/sec
    private final double burst;       // 桶容量
    private double tokens;
    private long lastNanos;

    public TokenBucket(int bytesPerSec) {
        this.rate = bytesPerSec;
        this.burst = Math.max(bytesPerSec * 0.25, 1500);
        this.tokens = burst;
        this.lastNanos = System.nanoTime();
    }

    public boolean unlimited() {
        return rate <= 0;
    }

    private void refill() {
        long now = System.nanoTime();
        double add = (now - lastNanos) / 1_000_000_000.0 * rate;
        if (add > 0) {
            tokens = Math.min(burst, tokens + add);
            lastNanos = now;
        }
    }

    /** 非阻塞取令牌。 */
    public boolean tryAcquire(int bytes) {
        if (unlimited()) return true;
        refill();
        if (tokens >= bytes) {
            tokens -= bytes;
            return true;
        }
        return false;
    }

    /** 还差多少毫秒才能凑够 bytes；已够返回 0。 */
    public long deficitMillis(int bytes) {
        if (unlimited()) return 0;
        refill();
        if (tokens >= bytes) return 0;
        double need = bytes - tokens;
        return (long) Math.ceil(need / rate * 1000.0);
    }

    /** 阻塞等待（最多 waitMs），用于转发线程节流。 */
    public boolean acquire(int bytes, long maxWaitMs) {
        if (unlimited()) return true;
        long deadline = System.currentTimeMillis() + Math.max(0, maxWaitMs);
        while (true) {
            if (tryAcquire(bytes)) return true;
            if (System.currentTimeMillis() >= deadline) return false;
            long d = deficitMillis(bytes);
            long sleep = Math.min(Math.max(d, 5), 200);
            try {
                Thread.sleep(sleep);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }
}
