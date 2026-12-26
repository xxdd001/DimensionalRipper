package dev.modzuozhi.core.dimthread;

import java.util.concurrent.locks.ReentrantLock;

/**
 * 区块 ticket / 玩家距离状态全局锁。
 * <p>
 * 保护 {@code DistanceManager} 的 ticket、{@code playersPerChunk}、{@code chunksToUpdateFutures}
 * 等非线程安全状态。除 {@code DistanceManager} 自身的写操作外，{@code ServerLevel$EntityCallbacks}
 * 中会间接进入 {@code DistanceManager} 的玩家追踪回调也必须遵守固定加锁顺序：
 * <b>先 {@link #LOCK}，再 EntityCallbacks 监视器</b>。
 * <p>
 * 原因：维度 worker 的 {@code DistanceManager.runAllUpdates} 持有本锁执行区块降级，期间会回调
 * {@code EntityCallbacks.onTrackingEnd}；若另一线程先持有 EntityCallbacks 监视器再等待本锁
 * （玩家跨维度传送/断线移除时 {@code onTrackingEnd → ChunkMap.removeEntity →
 * DistanceManager.removePlayer}），即形成 AB-BA 死锁。把本锁作为外层锁可保证全局锁顺序一致。
 */
public final class DistanceManagerLock {
    public static final ReentrantLock LOCK = new ReentrantLock();

    private DistanceManagerLock() {
    }
}
