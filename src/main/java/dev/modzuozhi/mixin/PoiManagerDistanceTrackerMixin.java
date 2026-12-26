package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.spongepowered.asm.mixin.Mixin;

/**
 * POI 距离追踪器并发访问加固（村民 POI 并发访问加固）。
 * <p>
 * {@code PoiManager.DistanceTracker}（继承 {@code SectionTracker → DynamicGraphMinFixedPoint →
 * LeveledPriorityQueue}）内部用普通 {@code LongLinkedOpenHashSet} 队列。细粒度并行下：
 * <ul>
 *     <li>服务器线程每 tick 调用 {@code PoiManager.tick → distanceTracker.runAllUpdates()}；</li>
 *     <li>子任务线程的村民传感器调用 {@code PoiManager.sectionsToVillage → distanceTracker.runAllUpdates()}。</li>
 * </ul>
 * 两路并发改写同一队列，fastutil 哈希表 rehash 时损坏（实测抛
 * {@code ArrayIndexOutOfBoundsException: Index -1 out of bounds ... rehash}），导致崩溃。
 * 另外 {@code PoiManager.setDirty / onSectionLoad} 还会调用继承自 {@code SectionTracker} 的
 * {@code update(...)} 修改同一份 {@code computedLevels}/优先队列，若与 {@code runAllUpdates}
 * 并发会破坏图状态，导致 {@code DynamicGraphMinFixedPoint.runUpdates} 长时间无法收敛（实测
 * 单子任务持续占用 CPU 170s+ 并持有 DistanceTracker 监视器，引发细粒度屏障超时与降级）。
 * <p>
 * 修复：把 {@code runAllUpdates / getLevel / getLevelFromSource} 与 {@code SectionTracker.update}
 * 全部统一锁定到同一个 DistanceTracker 实例监视器上（{@code synchronized(this)}），保证内部
 * 队列/距离图单线程访问；锁粒度小、无嵌套，稳态开销可忽略。
 */
@Mixin(targets = "net.minecraft.world.entity.ai.village.poi.PoiManager$DistanceTracker")
public abstract class PoiManagerDistanceTrackerMixin {

    @WrapMethod(method = "runAllUpdates")
    private void modzuozhi_runAllUpdates(Operation<Void> original) {
        synchronized (this) {
            original.call();
        }
    }

    /** {@code PoiManager.sectionsToVillage} 在 runAllUpdates 后读取等级，必须与 update 互斥。 */
    @WrapMethod(method = "getLevel")
    private int modzuozhi_getLevel(long pos, Operation<Integer> original) {
        synchronized (this) {
            return original.call(pos);
        }
    }

    /** {@code PoiManager.setDirty / onSectionLoad} 在 update 前读取源等级，需与内部处理互斥。 */
    @WrapMethod(method = "getLevelFromSource")
    private int modzuozhi_getLevelFromSource(long pos, Operation<Integer> original) {
        synchronized (this) {
            return original.call(pos);
        }
    }
}
