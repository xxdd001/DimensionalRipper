package dev.modzuozhi.core.dimthread;

import java.util.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Ready dimensions rotate after each dequeue. No worker reservation or preemption.
 * Only queued jobs hold a key. Empty lanes are removed immediately.
 */
final class DimensionQueue extends AbstractQueue<Runnable> implements BlockingQueue<Runnable> {
    interface Job extends Runnable { Object dimension(); }

    private static final class Lane {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        Object key;
        int peak;
    }

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition ready = lock.newCondition();
    private final ArrayDeque<Lane> ring = new ArrayDeque<>();
    private final Map<Object,Lane> lanes = new HashMap<>();
    private final ArrayDeque<Lane> spare = new ArrayDeque<>();
    private int count;

    @Override public boolean offer(Runnable r) {
        Objects.requireNonNull(r);
        Object key = r instanceof Job job ? job.dimension() : null;
        lock.lock();
        try {
            Lane lane = lanes.get(key);
            if (lane == null) {
                lane = spare.pollFirst();
                if (lane == null) lane = new Lane();
                lane.key = key;
                lanes.put(key, lane);
                ring.addLast(lane);
            }
            lane.jobs.addLast(r);
            lane.peak = Math.max(lane.peak, lane.jobs.size());
            count++;
            ready.signal();
            return true;
        } finally { lock.unlock(); }
    }

    private void retire(Lane lane) {
        lanes.remove(lane.key);
        lane.key = null;
        if (lane.peak <= 256 && spare.size() < 16) spare.addLast(lane);
    }

    private Runnable nextJob() {
        Lane lane = ring.pollFirst();
        if (lane == null) return null;
        Runnable job = lane.jobs.removeFirst();
        count--;
        if (lane.jobs.isEmpty()) retire(lane);
        else ring.addLast(lane);
        return job;
    }

    @Override public Runnable take() throws InterruptedException {
        lock.lockInterruptibly();
        try {
            while (count == 0) ready.await();
            return nextJob();
        } finally { lock.unlock(); }
    }

    @Override public Runnable poll(long timeout, TimeUnit unit) throws InterruptedException {
        long left = unit.toNanos(timeout);
        lock.lockInterruptibly();
        try {
            while (count == 0) {
                if (left <= 0) return null;
                left = ready.awaitNanos(left);
            }
            return nextJob();
        } finally { lock.unlock(); }
    }

    @Override public Runnable poll() {
        lock.lock();
        try { return nextJob(); }
        finally { lock.unlock(); }
    }

    @Override public Runnable peek() {
        lock.lock();
        try { return count == 0 ? null : ring.getFirst().jobs.peekFirst(); }
        finally { lock.unlock(); }
    }

    @Override public int size() {
        lock.lock();
        try { return count; }
        finally { lock.unlock(); }
    }

    @Override public void put(Runnable r) { offer(r); }
    @Override public boolean offer(Runnable r, long timeout, TimeUnit unit) { return offer(r); }
    @Override public int remainingCapacity() { return Integer.MAX_VALUE; }
    @Override public int drainTo(Collection<? super Runnable> out) { return drainTo(out, Integer.MAX_VALUE); }

    @Override public int drainTo(Collection<? super Runnable> out, int max) {
        Objects.requireNonNull(out);
        if (out == this) throw new IllegalArgumentException();
        lock.lock();
        try {
            int n = Math.max(0, Math.min(count, max));
            for (int i = 0; i < n; i++) {
                out.add(ring.getFirst().jobs.getFirst());
                nextJob();
            }
            return n;
        } finally { lock.unlock(); }
    }

    @Override public boolean remove(Object r) {
        lock.lock();
        try {
            for (Iterator<Lane> it = ring.iterator(); it.hasNext();) {
                Lane lane = it.next();
                if (!lane.jobs.removeFirstOccurrence(r)) continue;
                count--;
                if (lane.jobs.isEmpty()) {
                    it.remove();
                    retire(lane);
                }
                return true;
            }
            return false;
        } finally { lock.unlock(); }
    }

    @Override public Iterator<Runnable> iterator() {
        lock.lock();
        try {
            List<Runnable> snapshot = new ArrayList<>(count);
            ArrayDeque<Iterator<Runnable>> active = new ArrayDeque<>();
            for (Lane lane : ring) active.addLast(lane.jobs.iterator());
            while (!active.isEmpty()) {
                Iterator<Runnable> it = active.removeFirst();
                snapshot.add(it.next());
                if (it.hasNext()) active.addLast(it);
            }
            return Collections.unmodifiableList(snapshot).iterator();
        } finally { lock.unlock(); }
    }
}
