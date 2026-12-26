package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.DistanceManagerLock;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * 第14步（对齐 Async 零锁路线）：{@code ServerLevel$EntityCallbacks} 的可见性/生命周期回调加
 * {@code synchronized(this)}，替代原全局写锁 {@code SECTION_LOCK} 对这些共享状态的串行保护。
 * <p>
 * 移除全局写锁后，实体 tick 并行子任务会<b>并发</b>触发这些回调（经
 * {@code startTracking/stopTracking/onDestroyed/onSectionChange}）：
 * <ul>
 *     <li>{@code onTrackingStart/onTrackingEnd}：写 {@code ServerChunkCache} 实体追踪表、玩家表、
 *         {@code dragonParts}、游戏事件监听器、NeoForge 事件——非线程安全，需串行；</li>
 *     <li>{@code onDestroyed}：写记分板；</li>
 *     <li>{@code onSectionChange}：更新游戏事件监听器位置。</li>
 * </ul>
 * 用 {@code synchronized(this)}（同一 {@code EntityCallbacks} 实例，即每 ServerLevel 一把轻量锁）
 * 把这些<b>快速</b>回调串行化，锁持有时长远小于整段 onMove，实体移动/生成本体仍无锁并行。
 * {@code onTickingStart/onTickingEnd}（EntityTickList 增删）已在 {@link EntityTickListMixin}
 * 中按子任务上下文延迟执行，此处一并加同步兜底。
 * <p>
 * 服务器线程与维度 worker 的其它区块追踪访问不经过本回调，与移除前一致（本回调原本也未与之互斥），
 * 不引入新的竞争面。
 */
@Mixin(targets = "net.minecraft.server.level.ServerLevel$EntityCallbacks")
public abstract class ServerLevelEntityCallbacksMixin {

    @WrapMethod(method = "onTrackingStart")
    private void modzuozhi_syncTrackingStart(Entity entity, Operation<Void> original) {
        if (entity instanceof ServerPlayer) {
            modzuozhi_runPlayerCallbackWithDistanceLock(entity, original);
        } else {
            synchronized (this) {
                original.call(entity);
            }
        }
    }

    @WrapMethod(method = "onTrackingEnd")
    private void modzuozhi_syncTrackingEnd(Entity entity, Operation<Void> original) {
        if (entity instanceof ServerPlayer) {
            modzuozhi_runPlayerCallbackWithDistanceLock(entity, original);
        } else {
            synchronized (this) {
                original.call(entity);
            }
        }
    }

    /**
     * 玩家追踪回调会经 {@code ChunkMap.removeEntity/addEntity → updatePlayerStatus} 进入
     * {@code DistanceManager.removePlayer/addPlayer}（需要 {@link DistanceManagerLock#LOCK}）。
     * 维度 worker 的 {@code runAllUpdates} 持有该锁时也会回调 {@code EntityCallbacks}：
     * 若本回调先拿 EntityCallbacks 监视器再等该锁，就会与 worker 形成 AB-BA 死锁。
     * <p>
     * 因此玩家回调必须先拿 {@link DistanceManagerLock#LOCK} 再进入 {@code synchronized(this)}，
     * 与 worker 的加锁顺序（DistanceManager LOCK → EntityCallbacks）一致。
     * 仅玩家登录/退出/跨维度时触发，非玩家实体的并行追踪回调完全不走这把全局锁，
     * 不损失实体并行与维度并行优化力度。
     */
    @Unique
    private void modzuozhi_runPlayerCallbackWithDistanceLock(Entity entity, Operation<Void> original) {
        DistanceManagerLock.LOCK.lock();
        try {
            synchronized (this) {
                original.call(entity);
            }
        } finally {
            DistanceManagerLock.LOCK.unlock();
        }
    }

    @WrapMethod(method = "onDestroyed")
    private void modzuozhi_syncDestroyed(Entity entity, Operation<Void> original) {
        synchronized (this) {
            original.call(entity);
        }
    }

    @WrapMethod(method = "onSectionChange")
    private void modzuozhi_syncSectionChange(Entity entity, Operation<Void> original) {
        synchronized (this) {
            original.call(entity);
        }
    }

    @WrapMethod(method = "onTickingStart")
    private void modzuozhi_syncTickingStart(Entity entity, Operation<Void> original) {
        synchronized (this) {
            original.call(entity);
        }
    }

    @WrapMethod(method = "onTickingEnd")
    private void modzuozhi_syncTickingEnd(Entity entity, Operation<Void> original) {
        synchronized (this) {
            original.call(entity);
        }
    }
}
