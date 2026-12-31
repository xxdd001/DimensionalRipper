package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.ChunkDriver;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;

import java.util.concurrent.Executor;

/**
 * {@code DistanceManager.mainThreadExecutor} 被替换为 ticket 内联执行器后，
 * {@code ChunkHolder.updateFutures} 用它来调度 FULL / TICKING 区块提升（promoteFullChunk），
 * 这些提升仍必须回到维度线程的 mainThreadProcessor 队列，不能跟着 ticket 一起内联到完成线程。
 */
@Mixin(ChunkHolder.class)
public abstract class ChunkHolderDriverMixin {
    @WrapMethod(method = "updateFutures")
    private void modzuozhi_useOriginalMainExecutor(
            ChunkMap chunkMap, Executor executor, Operation<Void> original) {
        Executor actual = executor instanceof ChunkDriver.TicketExecutor ticket
                ? ticket.original() : executor;
        original.call(chunkMap, actual);
    }
}
