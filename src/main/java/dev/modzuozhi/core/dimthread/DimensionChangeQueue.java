package dev.modzuozhi.core.dimthread;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.portal.DimensionTransition;
import org.jetbrains.annotations.Nullable;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/** 维度线程、分片和持有距离锁的回调在此登记，主线程在不持有距离锁时执行。
 * 维度循环独立运行。传送期间不能锁住源世界和目标世界，也不能暂停区块推进。
 */
public final class DimensionChangeQueue {
    /** 多个维度 worker 可同时 schedule，主线程并发 flush，必须使用并发队列。 */
    private static final Queue<PendingChange> queue = new ConcurrentLinkedQueue<>();

    // 只有服务器主线程消费，防止传送事件递归调用 flush。
    private static boolean flushing;

    private DimensionChangeQueue() {
    }

    /** 入队一个待执行的维度变更（由维度 worker 调用）。 */
    public static void schedule(Entity entity, DimensionTransition transition) {
        PendingChange change = new PendingChange(entity, transition, entity.level());
        queue.add(change);
        if (change.stale()) queue.remove(change);
    }

    /** 是否有待处理的维度变更。 */
    public static boolean hasPending() {
        return !queue.isEmpty();
    }

    /**
     * 在主线程上执行所有排队的维度变更（由 {@code tickChildren} 收口处调用）。
     * <p>
     * 直接调用 {@link Entity#changeDimension}，该调用在主线程上执行时不会被
     * {@code EntityChangeDimensionMixin} 拦截（主线程不是维度 worker），
     * 完整的维度变更逻辑（移除旧维度、添加新维度、发数据包）同步完成。
     */
    @Nullable
    public static Entity flush() {
        if (flushing || queue.isEmpty() || DistanceManagerLock.held()) {
            return null;
        }
        PendingChange change;
        Entity result = null;
        // flush 期间 changeDimension 可能同步等待目标维度区块 Future，登记主线程区块等待
        DimThreadCore.MANAGER.beginMainThreadChunkWait();
        flushing = true;
        try {
            // 回调新登记的传送留待下次收口，不能让同一事件在本次循环里无限重投。
            int remaining = queue.size();
            while (remaining-- > 0 && (change = queue.poll()) != null) {
                try {
                    if (!change.stale()) result = change.entity.changeDimension(change.transition);
                } catch (Throwable t) {
                    DimThreadCore.LOGGER.error("[DimensionChangeQueue] 维度变更异常", t);
                }
            }
            return result;
        } finally {
            flushing = false;
            DimThreadCore.MANAGER.endMainThreadChunkWait();
        }
    }

    static void discard(net.minecraft.server.level.ServerLevel world) {
        queue.removeIf(change -> change.source == world || change.transition.newLevel() == world);
    }

    private record PendingChange(Entity entity, DimensionTransition transition, net.minecraft.world.level.Level source) {
        boolean stale() {
            ServerManager manager = DimThreadCore.MANAGER;
            return (source instanceof net.minecraft.server.level.ServerLevel from && manager.retired(from))
                    || manager.retired(transition.newLevel());
        }
    }
}