package dev.modzuozhi.mixin;

import dev.modzuozhi.core.dimthread.DimThreadCore;
import dev.modzuozhi.core.dimthread.FineGrainScheduler;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.levelgen.feature.EndPlatformFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 末地传送门平台重建的线程收敛。
 * <p>
 * 原版 {@code EndPortalBlock.getPortalDestination} 对所有进入末地门的实体（含牛、鸡等非玩家）
 * 都会调用 {@code EndPlatformFeature.createEndPlatform(serverLevel, pos, true)}，对出生点
 * 5×5×3 区域执行 {@code destroyBlock(..., true)}（掉落物品）并重建黑曜石平台。
 * <p>
 * 本模组中实体可能在维度 worker 或细粒度子任务线程并行 tick，若多个实体同时触发该调用，
 * 会并发读写末地区块并重复掉落方块。这里把此类平台重建延后到末地维度自己的
 * {@code LevelTickLoop} 任务队列中执行（与末地 tick 串行、同一线程上下文），并按目标平台去重。
 */
@Mixin(EndPlatformFeature.class)
public abstract class EndPlatformFeatureMixin {

    @Unique
    private static final Set<String> modzuozhi_pendingPlatforms = ConcurrentHashMap.newKeySet();

    @Unique
    private static final ThreadLocal<Boolean> modzuozhi_executing = new ThreadLocal<>();

    @Inject(method = "createEndPlatform", at = @At("HEAD"), cancellable = true)
    private static void modzuozhi_deferParallelPlatformRebuild(
            ServerLevelAccessor level, BlockPos pos, boolean destroy, CallbackInfo ci) {
        // 世界生成路径传 destroy=false，保持原样；仅拦截传送门触发的重建（destroy=true）。
        if (!destroy || !(level instanceof ServerLevel serverLevel)) {
            return;
        }
        if (Boolean.TRUE.equals(modzuozhi_executing.get())) {
            return;
        }
        if (!DimThreadCore.MANAGER.isActive(serverLevel.getServer())) {
            return;
        }
        Thread thread = Thread.currentThread();
        if (!DimThreadCore.owns(thread) && !FineGrainScheduler.inSubTask()) {
            return;
        }

        String key = serverLevel.dimension().location() + "@" + pos.asLong();
        if (modzuozhi_pendingPlatforms.add(key)) {
            DimThreadCore.MANAGER.getLoop(serverLevel).execute(() -> {
                modzuozhi_pendingPlatforms.remove(key);
                modzuozhi_executing.set(Boolean.TRUE);
                try {
                    EndPlatformFeature.createEndPlatform(serverLevel, pos, true);
                } catch (Throwable t) {
                    DimThreadCore.LOGGER.error("[EndPlatform] 延迟重建末地平台异常", t);
                } finally {
                    modzuozhi_executing.remove();
                }
            });
        }
        ci.cancel();
    }
}
