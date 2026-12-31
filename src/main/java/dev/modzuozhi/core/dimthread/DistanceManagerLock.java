package dev.modzuozhi.core.dimthread;

import java.util.concurrent.locks.ReentrantLock;

/** 同一个 DistanceManager、区块源及其所属世界的追踪回调共用一个可重入锁。
 * 迁移不能带着源世界的锁进入目标世界。记录嵌套深度，不在线程里保存世界引用。
 */
public final class DistanceManagerLock {
    public interface Owner {
        DistanceManagerLock modzuozhi_distanceLock();
    }

    private static final boolean GLOBAL = Boolean.getBoolean("dimensionalripper.globalDistanceLock");
    private static final DistanceManagerLock SHARED = new DistanceManagerLock();
    private static final ThreadLocal<int[]> DEPTH = ThreadLocal.withInitial(() -> new int[1]);
    private final ReentrantLock mutex = new ReentrantLock();

    private DistanceManagerLock() {}

    public static DistanceManagerLock create() {
        return GLOBAL ? SHARED : new DistanceManagerLock();
    }

    public static DistanceManagerLock of(Object owner) {
        return ((Owner) owner).modzuozhi_distanceLock();
    }

    public static boolean held() { return DEPTH.get()[0] != 0; }

    /** Extra slices must never wait behind real ticket propagation. */
    public boolean tryMaintenance() {
        if (!mutex.tryLock()) return false;
        DEPTH.get()[0]++;
        return true;
    }

    public void lock() {
        int[] depth = DEPTH.get();
        PerfStats p = PerfStats.current();
        if (p == null) {
            mutex.lock();
        } else {
            p.distance.increment();
            if (!mutex.tryLock()) {
                p.distanceBusy.increment();
                long start = System.nanoTime();
                mutex.lock();
                p.distanceNs.add(System.nanoTime() - start);
            }
        }
        depth[0]++;
    }

    public void unlock() {
        mutex.unlock();
        DEPTH.get()[0]--;
    }
}
