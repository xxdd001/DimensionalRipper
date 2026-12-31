package dev.modzuozhi.mixin;

import dev.modzuozhi.core.dimthread.SensorSort;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Comparator;
import java.util.List;

@Mixin(NearestLivingEntitySensor.class)
public abstract class NearestLivingEntitySensorMixin {
    // 捕获本次 doTick 的参数，避免相邻或重入调用覆盖实例字段。
    @Redirect(method = "doTick",
            at = @At(value = "INVOKE", target = "Ljava/util/List;sort(Ljava/util/Comparator;)V"))
    private void modzuozhi_snapshotSort(List<LivingEntity> list, Comparator<LivingEntity> comparator,
                                        ServerLevel level, LivingEntity anchor) {
        SensorSort.sort(this, anchor, list);
    }
}
