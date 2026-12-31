package dev.modzuozhi.core.dimthread;

import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import net.minecraft.server.level.ServerLevel;

/**
 * 跨线程延迟执行队列（借鉴 MCMT 的 PostExecutePool 思路，写我们自己的实现）。
 * <p>
 * 细粒度并行下，子任务（如方块实体 tick）运行在其它 worker 线程上，可能触发对
 * {@code Level} 内部非线程安全结构（如 {@code pendingBlockEntityTickers}、
 * {@code pendingFreshBlockEntities}）的写入。为保证安全，这些写入不直接发生，
 * 而是投递到本队列，由<b>维度 worker 线程</b>在本维度 tick 的收口处串行执行
 * （此时所有并行子任务已 {@code await} 完成、无并发）。
 * <p>
 * 线程安全：{@link ConcurrentLinkedQueue} 支持多线程并发投递；{@link #drain()}
 * 只由维度 worker 调用一次。
 */
public final class PostExecuteQueue {
    private final Object dimension;
    public PostExecuteQueue() { this(null); }
    PostExecuteQueue(Object dimension) { this.dimension = dimension; }

    /** Never commit a foreign world mutation on the source dimension thread. */
    public void postWorld(net.minecraft.server.level.ServerLevel level, Runnable action) {
        if (dimension == level.dimension()) {
            enqueue(level, action);
        } else {
            post(() -> {
                LevelTickLoop loop = DimThreadCore.MANAGER.getLoop(level);
                if (loop != null) loop.tryExecute(action);
            });
        }
    }
    private volatile boolean failed;
    void fail() { failed = true; }
    boolean failed() { return failed; }

    // One node per action. Publish via CAS, then reverse the detached batch on
    // the owner to preserve FIFO. Only the owning barrier drains after join.
    private static final class Entry {
        final ServerLevel level;
        final Runnable action;
        Entry next;
        Entry(ServerLevel level, Runnable action) {
            this.level = level;
            this.action = java.util.Objects.requireNonNull(action);
        }
    }
    private volatile Entry head;
    private static final AtomicReferenceFieldUpdater<PostExecuteQueue,Entry> HEAD =
            AtomicReferenceFieldUpdater.newUpdater(PostExecuteQueue.class, Entry.class, "head");

    public void post(Runnable action) { enqueue(null, action); }

    private void enqueue(ServerLevel level, Runnable action) {
        Entry item = new Entry(level, action);
        do { item.next = head; } while (!HEAD.compareAndSet(this, item.next, item));
    }

    private Entry detach() {
        Entry stack = HEAD.getAndSet(this, null), first = null;
        while (stack != null) {
            Entry next = stack.next;
            stack.next = first;
            first = stack;
            stack = next;
        }
        return first;
    }

    /** 串行执行并清空队列（仅维度 worker 在收口处调用）。 */
    public void drain() {
        if (head == null) return;
        PerfStats stats = PerfStats.current();
        long start = stats == null ? 0 : System.nanoTime();
        while (head != null) {
            for (Entry e = detach(); e != null; e = e.next) {
                try {
                    if (e.level == null || !DimThreadCore.MANAGER.retired(e.level)) e.action.run();
                } catch (Throwable t) {
                    fail();
                    DimThreadCore.LOGGER.error("[FineGrain] 延迟回调失败", t);
                }
            }
        }
        if (stats != null) {
            stats.drainNs.add(System.nanoTime() - start);
            stats.drains.increment();
        }
    }

    public boolean isEmpty() {
        return head == null;
    }
}
