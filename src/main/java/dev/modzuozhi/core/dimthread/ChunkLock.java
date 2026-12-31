package dev.modzuozhi.core.dimthread;

import net.minecraft.core.BlockPos;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.ReentrantLock;

/** 每个 Level 独占一张有界条带锁表。碰撞只会额外串行，不会替换持有中的锁。 */
public final class ChunkLock {
    public interface Owner { ChunkLock modzuozhi_chunkLocks(); }
    public static ChunkLock of(Object level) { return ((Owner)level).modzuozhi_chunkLocks(); }

    static final int LIMIT = 2048;
    private final AtomicReferenceArray<ReentrantLock> table = new AtomicReferenceArray<>(LIMIT);

    public static long key(BlockPos pos) {
        return pack(pos.getX() >> 4, pos.getZ() >> 4);
    }
    private static long pack(int x, int z) {
        return (x & 0xffffffffL) | ((long)z << 32);
    }
    static int mix(long k) {
        k = (k ^ (k >>> 33)) * 0xff51afd7ed558ccdL;
        return (int)(k ^ (k >>> 33));
    }
    public ReentrantLock acquire(long key) {
        return acquireSlot(mix(key) & (LIMIT - 1));
    }
    private ReentrantLock acquireSlot(int slot) {
        ReentrantLock lock = table.get(slot);
        if (lock == null) {
            lock = new ReentrantLock();
            if (!table.compareAndSet(slot, null, lock)) lock = table.get(slot);
        }
        PerfStats p = PerfStats.current();
        if (p == null) {
            lock.lock();
        } else {
            p.locks.increment();
            if (!lock.tryLock()) {
                p.contended.increment();
                long start = System.nanoTime();
                lock.lock();
                p.waitNs.add(System.nanoTime() - start);
            }
        }
        return lock;
    }

    /** 多区块按实际锁槽去重、升序获取，逆序释放。 */
    public AutoCloseable lock(BlockPos pos, int radius) {
        return lock(pos.getX() >> 4, pos.getZ() >> 4, radius);
    }
    public AutoCloseable lock(int x, int z, int radius) {
        if (radius < 0) throw new IllegalArgumentException("radius");
        int side = Math.addExact(Math.multiplyExact(radius, 2), 1);
        int[] slots = new int[Math.multiplyExact(side, side)];
        int n = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                slots[n++] = mix(pack(x + dx, z + dz)) & (LIMIT - 1);
            }
        }
        Arrays.sort(slots);
        int held = 0;
        try {
            for (int slot : slots) {
                if (held > 0 && slots[held - 1] == slot) continue;
                acquireSlot(slot);
                slots[held++] = slot;
            }
            int count = held;
            return () -> release(slots, count);
        } catch (RuntimeException | Error t) {
            release(slots, held);
            throw t;
        }
    }
    private void release(int[] slots, int count) {
        while (count > 0) table.get(slots[--count]).unlock();
    }
}
