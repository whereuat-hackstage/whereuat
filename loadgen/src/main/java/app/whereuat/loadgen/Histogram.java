package app.whereuat.loadgen;

import java.util.concurrent.atomic.AtomicLongArray;

/** Millisecond histogram up to 60 s (anything slower lands in the last bucket); exact percentiles, lock-free. */
final class Histogram {
    private static final int MAX_MS = 60_000;
    private final AtomicLongArray buckets = new AtomicLongArray(MAX_MS + 1);

    void record(long millis) {
        buckets.incrementAndGet((int) Math.clamp(millis, 0, MAX_MS));
    }

    long count() {
        long count = 0;
        for (int i = 0; i <= MAX_MS; i++) {
            count += buckets.get(i);
        }
        return count;
    }

    /** {@code p} in 0–100; -1 when empty. */
    long percentile(double p) {
        long count = count();
        if (count == 0) {
            return -1;
        }
        long rank = Math.max(1, (long) Math.ceil(count * p / 100));
        long seen = 0;
        for (int i = 0; i <= MAX_MS; i++) {
            seen += buckets.get(i);
            if (seen >= rank) {
                return i;
            }
        }
        return MAX_MS;
    }

    String summary() {
        return count() == 0 ? "-" : "p50=%d p95=%d p99=%d ms".formatted(percentile(50), percentile(95), percentile(99));
    }
}
