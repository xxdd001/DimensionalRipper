package dev.modzuozhi.core.dimthread;

import dev.modzuozhi.ModZuozhi;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class FaultGuard {
    public static final long AWAIT_TIMEOUT_MS = 30_000L;
    private static final ThreadLocal<Boolean> failedStage = new ThreadLocal<>();
    private static final Set<Object> serialDimensions = ConcurrentHashMap.newKeySet();
    private static final Set<Object> isolatedTypes = ConcurrentHashMap.newKeySet();
    private static volatile String reason = "正常";
    private static volatile boolean pendingFallback;
    private static volatile boolean dimDegraded;
    private static volatile long generation;
    private FaultGuard() {}

    public static long generation() { return generation; }
    public static boolean allows(Object dimension) { return !serialDimensions.contains(dimension); }
    public static boolean isolated(Object type) { return isolatedTypes.contains(type); }

    public static void isolate(Object type) {
        if (type != null && isolatedTypes.add(type)) {
            reason = "异常类型转串行：" + type;
            ModZuozhi.LOGGER.warn("[FaultGuard] {}", reason);
        }
        onSubTaskFailure();
    }

    public static void onSubTaskFailure() {
        PostExecuteQueue queue = FineGrainScheduler.currentQueue();
        if (queue != null) queue.fail();
        else markFailedStage();
    }

    static void markFailedStage() { failedStage.set(true); }

    static boolean consumeFailedStage() {
        boolean failed = failedStage.get() != null;
        if (failed) failedStage.remove();
        return failed;
    }

    static void disableFine(Object dimension) {
        if (serialDimensions.add(dimension)) {
            reason = dimension + " 连续 5 拍子任务异常，该维度内部转串行";
            ModZuozhi.LOGGER.error("[FaultGuard] {}", reason);
        }
    }

    static void requestFallback(String cause) {
        reason = cause;
        pendingFallback = true;
        ModZuozhi.LOGGER.error("[FaultGuard] {}", cause);
    }

    public static void onBarrierTimeout() {
        requestFallback("子任务等待超过 10 秒，等待完成后回退");
    }

    public static void flushPendingFallback() {
        if (!pendingFallback || DimThreadCore.MANAGER.isMainThreadChunkWait()) return;
        // Only the server thread may switch owners, after all loop writers exit.
        if (!DimThreadCore.MANAGER.freeze(AWAIT_TIMEOUT_MS)) return;
        try {
            FineGrainScheduler.setEnabled(false);
            DimThreadCore.MANAGER.killAllLoops();
            ModZuozhi.ENABLED = false;
            dimDegraded = true;
            pendingFallback = false;
            reason += "，已回退全局串行";
            DimensionChangeQueue.flush();
        } finally {
            DimThreadCore.MANAGER.thaw();
        }
    }

    public static boolean isFineDegraded() {
        return dimDegraded || !serialDimensions.isEmpty() || !isolatedTypes.isEmpty();
    }
    public static boolean isDimDegraded() { return dimDegraded; }
    public static String getReason() { return reason; }
    public static boolean pending() { return pendingFallback; }

    public static void reset() {
        serialDimensions.clear();
        isolatedTypes.clear();
        dimDegraded = false;
        pendingFallback = false;
        reason = "正常";
        generation++;
    }
    static void forget(Object key) { serialDimensions.remove(key); }
}
