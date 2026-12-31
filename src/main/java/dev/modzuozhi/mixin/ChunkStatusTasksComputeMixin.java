package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.FullChunkConversion;
import dev.modzuozhi.core.dimthread.TerrainCompute;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;

import java.util.concurrent.CompletableFuture;

/**
 * 把原版同步执行的 SURFACE / CARVERS（以及可选 FEATURES）阶段交给 {@link TerrainCompute}
 * 投递到 CPU 后台执行器，使同一维度内多个区块的阶段可以并行。
 * <p>
 * 只对原版 {@link NoiseBasedChunkGenerator} 生效；其它生成器保持原版同步路径。
 */
@Mixin(ChunkStatusTasks.class)
public abstract class ChunkStatusTasksComputeMixin {
    @WrapMethod(method = "generateSurface")
    private static CompletableFuture<ChunkAccess> modzuozhi$computeSurface(
            WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk, Operation<CompletableFuture<ChunkAccess>> original) {
        if (!TerrainCompute.enabled() || !(ctx.generator() instanceof NoiseBasedChunkGenerator)) {
            return original.call(ctx, step, cache, chunk);
        }
        return TerrainCompute.run(ctx.level(), chunk.getPos(), "surface", 1,
                () -> original.call(ctx, step, cache, chunk));
    }

    @WrapMethod(method = "generateCarvers")
    private static CompletableFuture<ChunkAccess> modzuozhi$computeCarvers(
            WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk, Operation<CompletableFuture<ChunkAccess>> original) {
        if (!TerrainCompute.enabled() || !(ctx.generator() instanceof NoiseBasedChunkGenerator)) {
            return original.call(ctx, step, cache, chunk);
        }
        return TerrainCompute.run(ctx.level(), chunk.getPos(), "carvers", 1,
                () -> original.call(ctx, step, cache, chunk));
    }

    @WrapMethod(method = "generateFeatures")
    private static CompletableFuture<ChunkAccess> modzuozhi$computeFeatures(
            WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk, Operation<CompletableFuture<ChunkAccess>> original) {
        if (!TerrainCompute.featuresEnabled() || !(ctx.generator() instanceof NoiseBasedChunkGenerator)) {
            return original.call(ctx, step, cache, chunk);
        }
        return TerrainCompute.run(ctx.level(), chunk.getPos(), "features", 1,
                () -> original.call(ctx, step, cache, chunk));
    }

    /**
     * FULL 阶段：把 ProtoChunk → LevelChunk 的构建下放到独立池，注册阶段仍回维度线程，
     * 避免低 TPS 时 FULL 转换在维度主线程队列里排队。
     */
    @WrapMethod(method = "full")
    private static CompletableFuture<ChunkAccess> modzuozhi$offloadFull(
            WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk, Operation<CompletableFuture<ChunkAccess>> original) {
        if (FullChunkConversion.enabled(ctx.level())
                && chunk instanceof ProtoChunk proto && !(chunk instanceof ImposterProtoChunk)) {
            ChunkPos pos = chunk.getPos();
            GenerationChunkHolder holder = cache.get(pos.x, pos.z);
            return FullChunkConversion.convert(ctx, pos, holder, proto);
        }
        return original.call(ctx, step, cache, chunk);
    }
}
