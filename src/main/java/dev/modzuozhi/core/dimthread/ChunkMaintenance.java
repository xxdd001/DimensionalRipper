package dev.modzuozhi.core.dimthread;

import dev.modzuozhi.mixin.ChunkMapUnloadInvoker;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;

import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;

/**
 * 区块卸载/保存/发送的维护切片调度。
 * <p>
 * 原版低 TPS 时 {@code hasTime} 在维度 tick 超过 50ms 后即为 false：
 * {@code ChunkMap.processUnloads(hasTime)} 只会做最小的 200 条 toDrop 处理，
 * {@code saveChunkIfNeeded} 几乎不执行，{@code unloadQueue} 也要积压超过 2000 才排空；
 * 区块发送则在每 tick 末尾的 {@code sendNextChunks} 中按 tick 频率推进。
 * <p>
 * 本类让维度循环在固定 2ms 维护切片里：
 * <ul>
 *     <li>用独立预算调用 {@code processUnloads}，让区块卸载、异步保存与卸载队列排空不再依赖 tick 余量；</li>
 *     <li>在维护切片里按连接推进 {@code sendNextChunks}，让区块发送不再被低 TPS 的 tick 频率限制；</li>
 * </ul>
 * 所有操作仍在维度线程上执行（与原版相同的线程亲和性），只是不再受世界 tick 预算/频率约束。
 * 可通过 {@code -Ddimensionalripper.disableChunkMaintenance=true} 关闭。
 */
public final class ChunkMaintenance {
    public interface Demand { boolean modzuozhi$maintain(BooleanSupplier budget,boolean spare); }
    public static final boolean ENABLED = !Boolean.getBoolean("dimensionalripper.disableChunkMaintenance");

    private static final LongAdder UNLOAD_CALLS = new LongAdder();
    private static final LongAdder UNLOAD_NANOS = new LongAdder();
    private static final LongAdder SEND_CALLS = new LongAdder();
    private static final LongAdder SEND_NANOS = new LongAdder();

    private ChunkMaintenance() {
    }

    /**
     * 在给定时间预算内推进区块卸载/保存队列。
     *
     * @return 是否实际调用了 processUnloads
     */
    public static boolean processUnloads(ServerLevel level, BooleanSupplier budget) {
        return processUnloads(level,false,budget);
    }

    static boolean processUnloads(ServerLevel level,boolean spare,BooleanSupplier budget) {
        if (!ENABLED || level == null) {
            return false;
        }
        ServerChunkCache source = level.getChunkSource();
        if (!(source.chunkMap instanceof ChunkMapUnloadInvoker invoker)) {
            return false;
        }
        long start = System.nanoTime();
        if (UnloadBudget.ENABLED && (Object)invoker instanceof Demand demand) {
            if (!demand.modzuozhi$maintain(budget,spare)) return false;
        } else invoker.modzuozhi$processUnloads(budget);
        UNLOAD_CALLS.increment();
        UNLOAD_NANOS.add(System.nanoTime() - start);
        return true;
    }

    public static void recordSend(long nanos) {
        SEND_CALLS.increment();
        SEND_NANOS.add(nanos);
    }

    public static void reset() {
        UNLOAD_CALLS.reset();
        UNLOAD_NANOS.reset();
        SEND_CALLS.reset();
        SEND_NANOS.reset();
        LightPulse.reset(); SendWindow.reset();
        TerrainIO.reset(); UnloadBudget.reset(); LayerMachine.reset(); LightLayers.reset(); SendPlan.reset(); HolderMachine.reset(); HolderLife.reset(); PacketWork.reset(); PacketBody.reset(); MoveGrid.reset();
    }

    public static String report() {
        long calls = Math.max(1L, UNLOAD_CALLS.sum());
        long sends = Math.max(1L, SEND_CALLS.sum());
        return String.format(Locale.ROOT,
                "区块维护切片：%s（卸载/保存调用 %d，均值 %.1f µs，累计 %.1f ms；维护切片发送 %d，均值 %.1f µs，累计 %.1f ms）",
                ENABLED ? "开启" : "关闭",
                UNLOAD_CALLS.sum(), UNLOAD_NANOS.sum() / 1000.0 / calls, UNLOAD_NANOS.sum() / 1_000_000.0,
                SEND_CALLS.sum(), SEND_NANOS.sum() / 1000.0 / sends, SEND_NANOS.sum() / 1_000_000.0)
                +"\n"+LightPulse.report()+"\n"+SendWindow.report()
                +"\n"+TerrainIO.report()+"\n"+UnloadBudget.report()+"\n"+LayerMachine.report()
                +"\n"+LightLayers.report()+"\n"+SendPlan.report()+"\n"+HolderMachine.report()+"\n"+HolderLife.report()+"\n"+PacketWork.report()+"\n"+PacketBody.report()+"\n"+MoveGrid.report();
    }
}
