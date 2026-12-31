package dev.modzuozhi.core.dimthread;

import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 第2步：网络包按玩家分派到维度线程的每维度任务队列。
 * <p>
 * 借鉴 Chlorophyll（Unlicense）的 EntityTaskScheduler 思路：把玩家发来的游戏包处理任务
 * 投递到<b>玩家所在维度</b>的队列，由该维度 worker 在维度 tick 收口处统一执行（见
 * {@code ServerLevelPlayerPacketMixin}）。主线程不再逐一执行所有玩家的包 handle，减轻主线程
 * 瓶颈；多维度下各维度的包处理与维度 tick 并行。
 * <p>
 * 线程安全：{@link ConcurrentLinkedQueue} 支持 netty 读线程 / 服务器主线程并发投递；
 * {@link #drain()} 仅由本维度 tick 线程（维度 worker 或单机主线程串行路径）调用一次。
 */
public final class PlayerPacketQueue {
    /** 标记当前线程正在执行玩家包任务（handle 展开中）。 */
    private static final ThreadLocal<Boolean> EXECUTING = new ThreadLocal<>();

    private final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();

    /** 投递一个待处理的玩家包任务（任意线程安全）。 */
    private final java.util.concurrent.atomic.AtomicBoolean signalled = new java.util.concurrent.atomic.AtomicBoolean();

    // Publish before signalling. The consumer clears the flag before polling.
    public void offer(Runnable task) { tasks.add(task); }

    public boolean offerAndSignal(Runnable task) {
        tasks.add(task);
        return signalled.compareAndSet(false, true);
    }

    public void drain() { drainBatch(Integer.MAX_VALUE); }

    int drainBatch(int limit) { return drainBatch(limit,null); }

    int drainBatch(int limit,java.util.function.BooleanSupplier yield) {
        if (isExecuting()) return 0;
        signalled.set(false);
        Runnable task = tasks.poll();
        if (task == null) return 0;
        int count = 0;
        EXECUTING.set(Boolean.TRUE);
        try {
            do {
                try { task.run(); }
                catch (Throwable t) { DimThreadCore.LOGGER.warn("[PlayerPacketQueue] 玩家包处理异常", t); }
                count++;
                // No callback while a packet executes. Revoke its tracking snapshot before yielding.
                if(yield!=null && (count&31)==0 && yield.getAsBoolean())break;
            } while (count < limit && (task = tasks.poll()) != null);
        } finally {
            if(MoveGrid.ENABLED)MoveGrid.clear();
            EXECUTING.remove();
        }
        return count;
    }

    public static boolean isExecuting() {
        return Boolean.TRUE.equals(EXECUTING.get());
    }

    public boolean isEmpty() {
        return tasks.isEmpty();
    }
}
