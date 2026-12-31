package dev.modzuozhi.core.dimthread;

import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** 一次诊断窗口。重置仅切换引用，已提交的任务记在旧窗口内。 */
public final class PerfStats {
    private static volatile PerfStats active;
    private static PerfStats last = new PerfStats();
    long start = System.nanoTime();
    long end = start;
    final LongAdder queues = new LongAdder(), queueNs = new LongAdder();
    final LongAdder barriers = new LongAdder(), barrierNs = new LongAdder();
    final LongAdder locks = new LongAdder(), contended = new LongAdder(), waitNs = new LongAdder();
    final LongAdder sorts = new LongAdder(), overlaps = new LongAdder();
    final LongAdder machines = new LongAdder(), chunks = new LongAdder(), lanes = new LongAdder();
    final LongAdder distance = new LongAdder(), distanceBusy = new LongAdder(), distanceNs = new LongAdder();
    final LongAdder grows = new LongAdder(), shrinks = new LongAdder();
    public final LongAdder doorRequests = new LongAdder(), doorSkipped = new LongAdder(), blockNotices = new LongAdder();
    final LongAdder drainNs = new LongAdder(), drains = new LongAdder();
    final LongAdder idle = new LongAdder();
    private final ConcurrentHashMap<Object,Integer> sensing = new ConcurrentHashMap<>();

    final ConcurrentHashMap<Object,Stages> dimensions = new ConcurrentHashMap<>();
    static final ThreadLocal<Stages> OWNER = new ThreadLocal<>();
    public static Stages owner() { return active == null ? null : OWNER.get(); }
    public static volatile boolean trackingCache = !Boolean.getBoolean("dimensionalripper.disableTrackingCache");
    public static final class Stages {
        public final PipelineSample pipeline;
        Stages(PerfStats owner) { pipeline=new PipelineSample(owner); }
        private static final class Kind {
            final LongAdder count = new LongAdder(), nanos = new LongAdder();
            void record(long duration) { count.increment(); nanos.add(duration); }
        }
        private final ConcurrentHashMap<Class<?>,Kind> kinds = new ConcurrentHashMap<>();
        public final LongAdder moveNs = new LongAdder(), moves = new LongAdder();
        public final LongAdder scans = new LongAdder(), cached = new LongAdder();
        public void packet(Class<?> type, long start) {
            long duration = System.nanoTime() - start;
            kinds.computeIfAbsent(type, k -> new Kind()).record(duration);
        }
        private String details(long ticks) {
            var top = new StringBuilder();
            kinds.entrySet().stream()
                    .map(e -> new Cost(e.getKey(),e.getValue().count.sum(),e.getValue().nanos.sum()))
                    .sorted(java.util.Comparator.comparingLong(Cost::ns).reversed()).limit(5).forEach(c ->
                        top.append(String.format(Locale.ROOT, "%n%s  %d 次，%.3f ms/拍，%.1f µs/次",
                            c.type().getName().substring(c.type().getName().lastIndexOf('.')+1),c.count(),
                            c.ns()/(ticks*1e6),c.ns()/(1000.0*Math.max(1,c.count())))));
            return String.format(Locale.ROOT, "%n包内 ChunkMap.move %d 次，%.3f ms/拍，", moves.sum(), moveNs.sum()/(ticks*1e6)) + "移动追踪快照命中/请求 " + cached.sum()+"/"+scans.sum()+top;
        }
        private record Cost(Class<?> type, long count, long ns) {}
        public final LongAdder entityNs = new LongAdder(), distanceWorkNs = new LongAdder();
        final LongAdder workNs = new LongAdder(), ticks = new LongAdder(), packetNs = new LongAdder(), worldNs = new LongAdder(),
                connectionNs = new LongAdder(), sendNs = new LongAdder(), maintenanceNs = new LongAdder(),
                packets = new LongAdder(), backlogs = new LongAdder(), tickets = new LongAdder();
        final LongAdder fixedJobs = new LongAdder();
        private final LongAdder[] batches = {new LongAdder(), new LongAdder(), new LongAdder()};
        private final LongAdder[] batchNs = {new LongAdder(), new LongAdder(), new LongAdder()};
        private final LongAdder[] items = {new LongAdder(), new LongAdder(), new LongAdder()};
        public final LongAdder machineBatchNs = new LongAdder(), envBatchNs = new LongAdder();
        void entityBatch(boolean direct, boolean split, int size, long elapsed) {
            int i = direct ? 0 : split ? 1 : 2;
            batches[i].increment();
            items[i].add(size);
            batchNs[i].add(elapsed);
        }
        private String batchSummary(int i) {
            return String.format(Locale.ROOT, "%d 批，均量 %.1f，%.3f ms/批", batches[i].sum(),
                    items[i].sum()/(double)Math.max(1,batches[i].sum()),
                    batchNs[i].sum()/(1e6*Math.max(1,batches[i].sum())));
        }
        final LongAdder collected = new LongAdder(), shardJobs = new LongAdder(),
                joinNs = new LongAdder(), commitNs = new LongAdder(), sensorNs = new LongAdder(),
                candidates = new LongAdder(), sensorCalls = new LongAdder();
        public final LongAdder indexSkipped=new LongAdder(),pruned=new LongAdder(), nearby=new LongAdder();
        final LongAdder fastTasks=new LongAdder(),emptyPolls=new LongAdder(),queueMiss=new LongAdder();
        final LongAdder fullQueueCount=new LongAdder(),fullQueueNs=new LongAdder(),
                checkpoints=new LongAdder(),earlyFull=new LongAdder(),progressNs=new LongAdder(),
                earlyPumps=new LongAdder(),earlySends=new LongAdder(),packetCuts=new LongAdder();
        final java.util.concurrent.atomic.AtomicLong fullPeak=new java.util.concurrent.atomic.AtomicLong();
        final LongAdder betweenNs=new LongAdder(),omittedPumps=new LongAdder();
        final LongAdder sendScans=new LongAdder(),skippedScans=new LongAdder(),maintenanceSlices=new LongAdder();
        final LongAdder polls=new LongAdder(),pollNs=new LongAdder(),maintenanceCpuNs=new LongAdder(),cpuSamples=new LongAdder();
        final LongAdder unloadCalls = new LongAdder(), unloadNs = new LongAdder(),
                sendMaintCalls = new LongAdder(), sendMaintNs = new LongAdder();
        String summary() {
            long count = ticks.sum();
            if (count == 0) return "当前维度暂无样本";
            double divisor = count * 1e6;
            return String.format(Locale.ROOT,
                    "当前维度 %d 拍，平均 ms/拍：世界 %.3f，玩家包 %.3f，连接 %.3f，发区块及刷新 %.3f，区块维护 %.3f%n内含实体阶段 %.3f ms，距离更新 %.3f ms%n累计处理包 %d，包队列未清空 %d 次，额外预取票 %d",
                    count, worldNs.sum()/divisor, packetNs.sum()/divisor, connectionNs.sum()/divisor,
                    sendNs.sum()/divisor, maintenanceNs.sum()/divisor, entityNs.sum()/divisor, distanceWorkNs.sum()/divisor, packets.sum(), backlogs.sum(), tickets.sum()) + String.format(Locale.ROOT,
                    "%n每拍收集实体 %.1f，提交实体分片 %.1f，等待分片 %.3f ms，回调收口 %.3f ms"
                    + "%n每拍感知排序 %.1f 次，候选 %.0f 个，排序线程累计 %.3f ms（并行重叠，不与实体阶段相加）",
                    collected.sum()/(double)count, shardJobs.sum()/(double)count, joinNs.sum()/divisor,
                    commitNs.sum()/divisor, sensorCalls.sum()/(double)count, candidates.sum()/(double)count,
                    sensorNs.sum()/divisor) + String.format(Locale.ROOT,
                    "%n维护切片：区块卸载/保存调用 %d 次，%.3f ms/拍；区块发送 %d 次，%.3f ms/拍",
                    unloadCalls.sum(), unloadNs.sum()/divisor, sendMaintCalls.sum(), sendMaintNs.sum()/divisor)
                    + String.format(Locale.ROOT,"%n维护内轮询 %d 次，%.3f ms/拍，维护线程 CPU %s",
                        polls.sum(),pollNs.sum()/divisor,cpuSamples.sum()==0?"不可用":String.format(Locale.ROOT,"%.3f ms/拍",maintenanceCpuNs.sum()/divisor))
                    + "\n完整轮询返回空 "+emptyPolls.sum()+"，直接执行队头 "+fastTasks.sum()+"，直接未取到 "+queueMiss.sum()
                    + "\n移动追踪远距跳过 "+pruned.sum()+"，距离预检保留 "+nearby.sum()+"，网格剔除 "+indexSkipped.sum()
                    + String.format(Locale.ROOT,"%nFULL 构建后等注册 %d 项，均值 %.3f ms，最大 %.3f ms",
                        fullQueueCount.sum(),fullQueueNs.sum()/(1e6*Math.max(1,fullQueueCount.sum())),fullPeak.get()/1e6)
                    + String.format(Locale.ROOT,"%n维度推进点 %d 次，额外维护 %.3f ms/拍，提前注册 %d，队列推进 %d，发送轮次 %d，玩家包让出 %d",
                        checkpoints.sum(),progressNs.sum()/divisor,earlyFull.sum(),earlyPumps.sum(),earlySends.sum(),packetCuts.sum())
                    + "\n额外维护切片 "+maintenanceSlices.sum()+"，发送扫描 "+sendScans.sum()+"，空闲免扫描 "+skippedScans.sum()
                    + String.format(Locale.ROOT,"%n工作分解 主拍 %.3f ms/拍，拍间 %.3f ms/拍，拍间免轮询 %d 次（已计入总工作）",
                        (workNs.sum()-betweenNs.sum())/divisor,betweenNs.sum()/divisor,omittedPumps.sum())
                    + "\n实体执行（包含等待与回调） 直跑 "+batchSummary(0)+"，分片 "+batchSummary(1)+"，固定批量 "+batchSummary(2)
                    + String.format(Locale.ROOT,"%n固定批量任务 %.1f 个/拍，方块实体批次 %.3f ms/拍，区块环境批次 %.3f ms/拍（均已计入世界）",
                        fixedJobs.sum()/(double)count,machineBatchNs.sum()/divisor,envBatchNs.sum()/divisor)
                    + details(count);
        }
    }
    Stages stages(Object key) { return dimensions.computeIfAbsent(key, ignored -> new Stages(this)); }
    public static synchronized String forWorld(Object key) {
        Stages s = last.dimensions.get(key);
        return s == null ? "当前维度暂无样本" : s.summary();
    }

    private PerfStats() {}
    private static PerfStats capture, previous;

    static synchronized PerfStats beginSample(Iterable<?> keys) {
        PerfStats next = new PerfStats();
        for (Object key : keys) next.stages(key);
        previous = active;
        next.start = System.nanoTime();
        return active = last = capture = next;
    }

    static synchronized void finishSample(PerfStats window) {
        if (capture != window) return;
        window.end = System.nanoTime();
        if (previous != null) {
            previous.start += window.end - window.start;
            last = previous;
        }
        active = previous;
        capture = previous = null;
    }

    public static PerfStats current() { return active; }

    Runnable timed(Runnable task) {
        long submitted = System.nanoTime();
        return () -> {
            queueNs.add(System.nanoTime() - submitted);
            queues.increment();
            task.run();
        };
    }

    void enter(Object sensor) {
        sorts.increment();
        if (sensing.merge(sensor, 1, Integer::sum) > 1) overlaps.increment();
    }

    void leave(Object sensor) {
        sensing.computeIfPresent(sensor, (k, n) -> n == 1 ? null : n - 1);
    }

    private static double avg(LongAdder ns, LongAdder count) {
        return ns.sum() / (1000.0 * Math.max(1, count.sum()));
    }

    public static synchronized String command(String op) {
        if (capture != null && !"show".equals(op)) return "自动采样中，暂不能更改诊断窗口";
        switch (op) {
            case "on" -> { if (active == null) active = last = new PerfStats(); }
            case "off" -> { if (active != null) { last.end = System.nanoTime(); active = null; } }
            case "reset" -> { last = new PerfStats(); if (active != null) active = last; }
        }
        PerfStats s = last;
        return String.format(Locale.ROOT,
            "全服诊断 %s %.1fs | 任务 %d 排队均值 %.1fµs | 屏障 %d 平均收口 %.1fµs%n"
            + "区块锁争用 %d/%d 争用平均等待 %.1fµs | 感知排序重叠 %d/%d%n"
            + "分组机器 %d / 区块批 %d / 分片 %d | 空闲退避 %d%n"
            + "距离锁争用 %d/%d 平均等待 %.1fµs | 分片调大 %d / 调小 %d%n"
            + "生物门请求 %d / 失效 %d | 延后方块通知 %d | 非空回调批次 %d 平均耗时 %.1fµs",
            active == null ? "关" : "开", ((active == null ? s.end : System.nanoTime()) - s.start) / 1e9,
            s.queues.sum(), avg(s.queueNs, s.queues), s.barriers.sum(), avg(s.barrierNs, s.barriers),
            s.contended.sum(), s.locks.sum(), avg(s.waitNs, s.contended), s.overlaps.sum(), s.sorts.sum(),
            s.machines.sum(), s.chunks.sum(), s.lanes.sum(), s.idle.sum(),
            s.distanceBusy.sum(), s.distance.sum(), avg(s.distanceNs, s.distanceBusy),
            s.grows.sum(), s.shrinks.sum(),
            s.doorRequests.sum(), s.doorSkipped.sum(), s.blockNotices.sum(), s.drains.sum(), avg(s.drainNs, s.drains));
    }
}
