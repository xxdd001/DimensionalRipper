package dev.modzuozhi.mixin;

import dev.modzuozhi.core.dimthread.ChunkPrefetcher;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 阶段 A（步骤 0）：挂载区块预取到玩家 tick。
 * <p>
 * 维度循环模型下，玩家 {@code doTick()} 由所属维度的 {@code LevelTickLoop.tickConnections()} 驱动
 * （可能运行在维度 worker 线程）。预取逻辑只维护每玩家位置状态并投递线程安全的区块 ticket，
 * 整体是纯增益、全 try/catch，任何异常都不影响玩家 tick。
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerPrefetchMixin {

    @org.spongepowered.asm.mixin.Unique
    private final ChunkPrefetcher.State modzuozhi_prefetchState = new ChunkPrefetcher.State();

    @Inject(method = "doTick", at = @At("HEAD"))
    private void modzuozhi_prefetchChunks(CallbackInfo ci) {
        ChunkPrefetcher.onPlayerTick((ServerPlayer) (Object) this, modzuozhi_prefetchState);
    }
}