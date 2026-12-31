package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.modzuozhi.core.dimthread.TerrainCompute;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.concurrent.ExecutorService;

/**
 * 把原版 NOISE / BIOMES 生成阶段的执行器从共享的 {@code Util.backgroundExecutor()}
 * 重定向到专用低优先级地形计算池，使地形计算既不影响维度 tick 线程的 CPU 调度，
 * 也不与其他后台任务（光照、IO 等）互相排队。
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class NoiseBasedChunkGeneratorTerrainPoolMixin {
    @WrapOperation(method = {"createBiomes", "fillFromNoise"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/Util;backgroundExecutor()Ljava/util/concurrent/ExecutorService;"))
    private ExecutorService modzuozhi$useTerrainPool(Operation<ExecutorService> original) {
        return TerrainCompute.executorService();
    }
}
