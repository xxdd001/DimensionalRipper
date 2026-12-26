package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.SectionTracker;
import org.spongepowered.asm.mixin.Mixin;

/**
 * POI 距离追踪器更新入口并发加固。
 * <p>
 * {@code PoiManager.setDirty / onSectionLoad} 会通过 {@code DistanceTracker.update(...)}
 * （定义在父类 {@code SectionTracker}）修改 {@code DynamicGraphMinFixedPoint} 的
 * {@code computedLevels} 与优先队列；此前只锁了 {@code runAllUpdates}，两路并发会破坏图状态，
 * 导致 {@code runUpdates} 无法收敛。这里用与 {@code PoiManagerDistanceTrackerMixin} 相同的
 * 实例监视器锁定 {@code update}，保证所有状态读写单线程互斥。
 */
@Mixin(SectionTracker.class)
public abstract class SectionTrackerMixin {

    @WrapMethod(method = "update")
    private void modzuozhi_syncUpdate(long pos, int level, boolean isDecrease, Operation<Void> original) {
        synchronized (this) {
            original.call(pos, level, isDecrease);
        }
    }
}
