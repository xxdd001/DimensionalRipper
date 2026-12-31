package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.ModZuozhi;
import dev.modzuozhi.core.dimthread.DimThreadCore;
import dev.modzuozhi.core.dimthread.FaultGuard;
import dev.modzuozhi.core.dimthread.SaveBatch;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.ServerLevelData;
import net.minecraft.world.level.storage.WorldData;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.ArrayList;
import java.util.List;

/** Nested save entry points share a single pause owned by the server thread. */
@Mixin(value = MinecraftServer.class, priority = 1010)
public abstract class MinecraftServerSaveMixin {
    @Shadow
    @Final
    protected WorldData worldData;
    @Shadow
    @Final
    protected LevelStorageSource.LevelStorageAccess storageSource;

    @WrapMethod(method = "saveEverything")
    private boolean modzuozhi_pauseLoopsDuringSave(boolean suppressLog, boolean flush, boolean forced,
                                                   Operation<Boolean> original) {
        MinecraftServer self = (MinecraftServer) (Object) this;
        if (!DimThreadCore.MANAGER.isActive(self)) return original.call(suppressLog, flush, forced);
        if (!self.isSameThread() || !DimThreadCore.MANAGER.freeze(FaultGuard.AWAIT_TIMEOUT_MS)) return false;
        try {
            return original.call(suppressLog, flush, forced);
        } catch (SaveBatch.Failure | java.util.concurrent.RejectedExecutionException failure) {
            ModZuozhi.LOGGER.error("保存未成功", failure);
            return false;
        } finally {
            DimThreadCore.MANAGER.thaw();
        }
    }

    @WrapMethod(method = "saveAllChunks")
    private boolean modzuozhi_parallelSaveAllChunks(boolean suppressLog, boolean flush, boolean forced,
                                                    Operation<Boolean> original) {
        MinecraftServer self = (MinecraftServer) (Object) this;
        if (!DimThreadCore.MANAGER.isActive(self)) return original.call(suppressLog, flush, forced);
        if (!self.isSameThread() || !DimThreadCore.MANAGER.freeze(FaultGuard.AWAIT_TIMEOUT_MS)) return false;
        try {
            List<ServerLevel> levels = new ArrayList<>();
            self.getAllLevels().forEach(levels::add);
            try (SaveBatch batch = new SaveBatch(DimThreadCore.getThreadPool(self)::execute)) {
                for (ServerLevel level : levels) {
                    batch.submit(level.dimension(), () -> {
                        DimThreadCore.attach(Thread.currentThread(), level);
                        DimThreadCore.swapThreadsAndRun(
                                () -> level.save(null, flush, level.noSave && !forced),
                                level, level.getChunkSource());
                    });
                }
            }
            ServerLevel overworld = self.overworld();
            ServerLevelData data = this.worldData.overworldData();
            data.setWorldBorder(overworld.getWorldBorder().createSettings());
            this.worldData.setCustomBossEvents(self.getCustomBossEvents().save(self.registryAccess()));
            this.storageSource.saveDataTag(self.registryAccess(), this.worldData,
                    self.getPlayerList().getSingleplayerData());
            return true;
        } catch (SaveBatch.Failure | java.util.concurrent.RejectedExecutionException failure) {
            ModZuozhi.LOGGER.error("区块保存未成功", failure);
            return false;
        } finally {
            DimThreadCore.MANAGER.thaw();
        }
    }
}
