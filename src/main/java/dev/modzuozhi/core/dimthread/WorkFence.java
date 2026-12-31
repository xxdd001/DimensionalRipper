package dev.modzuozhi.core.dimthread;

import java.util.concurrent.TimeUnit;

/** Single producer. Zero is final only once the producer closes registration. */
final class WorkFence {
    private int pending;
    private boolean sealed;

    synchronized void register() {
        if (sealed) throw new IllegalStateException("Late submission");
        pending++;
    }

    // Only read by the producer after finish() returns.
    private long sumNs, peakNs;
    private int samples;

    void complete() { complete(0L); }

    synchronized void complete(long nanos) {
        if (nanos > 0) {
            samples++;
            sumNs += nanos;
            peakNs = Math.max(peakNs, nanos);
        }
        if (--pending < 0) throw new IllegalStateException("Unbalanced completion");
        if (sealed && pending == 0) notifyAll();
    }

    void report(ShardTuner tuner, int size, int planned) {
        tuner.observe(size, planned, samples, sumNs, peakNs);
    }

    // Neither interruption nor a watchdog deadline permits concurrent world access.
    void finish(long timeoutMs, Runnable watchdog) {
        boolean interrupted = false;
        boolean warned = false;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        try {
            while (true) {
                synchronized (this) {
                    sealed = true;
                    if (pending == 0) return;
                    long remaining = deadline - System.nanoTime();
                    if (warned || remaining > 0) {
                        try {
                            if (warned) wait();
                            else TimeUnit.NANOSECONDS.timedWait(this, remaining);
                        } catch (InterruptedException e) {
                            interrupted = true;
                        }
                        continue;
                    }
                }
                warned = true;
                watchdog.run();
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
