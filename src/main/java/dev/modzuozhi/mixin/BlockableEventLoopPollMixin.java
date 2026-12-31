package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.ChunkPump;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.Queue;

/**
 * 修复 {@link BlockableEventLoop#pollTask()} 的 peek→remove 并发竞态。
 * <p>
 * 原版 {@code pollTask()} 先 {@code peek()}（非空判断）再 {@code remove()}，两步<b>非原子</b>。
 * 维度 loop 模型下，本模组维度 worker（{@code LevelTickLoop.drainChunkTasks} 每拍、以及
 * {@code managedBlock}）与服务器主线程 {@code pollTaskInternal}（瞬态窗口内）可能并发 poll
 * 同一维度的 {@code pendingRunnables}：线程 A {@code peek()} 到元素后、{@code remove()} 前，
 * 线程 B 已 {@code remove()}，A 的 {@code remove()} 空队列抛 {@code NoSuchElementException}
 * （实测：下界维度 tick 异常，{@code FaultGuard} 计数 1 次）。
 * <p>
 * 此外 {@code ServerChunkCache.pollTask()} 直接委托给同一 {@code MainThreadExecutor.pollTask()}，
 * 因此 Server 线程（等待区块 future 的 {@code managedBlock}）与维度 worker 会同时 poll 同一个
 * {@code MainThreadExecutor} 队列；原先仅 worker 走安全路径，Server 线程仍可能抛
 * {@code NoSuchElementException} 导致传送命令失败。
 * <p>
 * 现对所有线程统一用 {@code poll()}（空返回 null，不抛异常）替代非原子的 {@code peek()+remove()}：
 * 被并发抢走时返回 false，下一拍自愈；单线程时语义与原版完全一致。
 */
@Mixin(BlockableEventLoop.class)
public abstract class BlockableEventLoopPollMixin<R extends Runnable> implements ChunkPump.Queue {

    @Shadow
    @Final
    private Queue<R> pendingRunnables;

    @Shadow
    private int blockingCount;

    @Shadow
    protected abstract boolean shouldRun(R runnable);

    @Shadow
    protected abstract void doRunTask(R task);

    @WrapMethod(method = "pollTask")
    private boolean modzuozhi_safePollTask(Operation<Boolean> original) {
        return modzuozhi$runHead();
    }

    @Override public boolean modzuozhi$queued(){return pendingRunnables.peek()!=null;}

    @Override public boolean modzuozhi$runHead() {
        R r = this.pendingRunnables.peek();
        if (r == null) {
            return false;
        } else if (this.blockingCount == 0 && !this.shouldRun(r)) {
            return false;
        } else {
            R removed = this.pendingRunnables.poll();
            if (removed == null) {
                return false; // 并发被抢走，跳过本拍（自愈）
            }
            this.doRunTask(removed);
            return true;
        }
    }
}
