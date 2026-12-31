package dev.modzuozhi.core.dimthread;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static java.util.Locale.ROOT;

/** One server-wide timed window. No world access or file IO on dimension workers. */
public final class TickSample {
    private TickSample() {}
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1, r -> {
        Thread thread = new Thread(r, "DimensionalRipper-report");
        thread.setDaemon(true);
        return thread;
    });
    static { TIMER.setRemoveOnCancelPolicy(true); }
    private static ScheduledFuture<?> job;
    private static PerfStats window;

    public record Row(String name, long ticks, double tps, double ms, double world, double packet,
                      double connection, double send, double maintenance, double move, String details) {
        public String label() {
            return switch (name) {
                case "minecraft:overworld" -> "主世界";
                case "minecraft:the_nether" -> "下界";
                case "minecraft:the_end" -> "末地";
                default -> name;
            };
        }
    }
    public record Report(List<Row> rows, double seconds, Path folder, String warning) {}

    public static String start(Iterable<?> dimensions, String settings, Consumer<Report> done) {
        return start(dimensions, settings, done, 60000, Path.of("dimensionalripper","reports"));
    }

    static synchronized String start(Iterable<?> dimensions, String settings, Consumer<Report> done,
                                      long millis, Path root) {
        if (job != null) {
            long left = job.getDelay(TimeUnit.MILLISECONDS);
            return left <= 0 ? "正在生成报告" : "采样已在进行，还剩 " + ((left+999)/1000) + " 秒";
        }
        PerfStats sample = window = PerfStats.beginSample(dimensions);
        job = TIMER.schedule(() -> finish(sample, settings, root, done), millis, TimeUnit.MILLISECONDS);
        return "已开始全维度采样，请等待 " + millis/1000 + " 秒，完成后自动发送结果图";
    }

    public static synchronized void cancel() {
        if (job == null) return;
        job.cancel(false);
        PerfStats.finishSample(window);
        window = null;
        job = null;
    }

    private static void finish(PerfStats sample, String settings, Path root, Consumer<Report> done) {
        synchronized (TickSample.class) {
            if (window != sample) return;
            PerfStats.finishSample(sample);
        }
        double seconds = (sample.end - sample.start) / 1e9;
        List<Row> rows = new ArrayList<>();
        String warning = "";
        Path folder = null;
        try {
            sample.dimensions.forEach((key,s) -> {
                String name = key instanceof net.minecraft.resources.ResourceKey<?> k
                        ? k.location().toString() : key.toString();
                long n = s.ticks.sum();
                double unit = n == 0 ? Double.POSITIVE_INFINITY : n*1e6;
                rows.add(new Row(name,n,n/seconds,s.workNs.sum()/unit,s.worldNs.sum()/unit,
                        s.packetNs.sum()/unit,s.connectionNs.sum()/unit,s.sendNs.sum()/unit,
                        s.maintenanceNs.sum()/unit,s.moveNs.sum()/unit,s.summary()+s.pipeline.report(seconds)));
            });
            rows.sort(Comparator.comparingDouble(Row::ms).reversed().thenComparing(Row::name));
            StringBuilder detail = new StringBuilder(String.format(ROOT,"全维度采样 %.3f s  %s%n",seconds,settings));
            for (Row r : rows) {
                detail.append("\n").append(r.name()).append("\n");
                if (r.ticks()>0) detail.append(String.format(ROOT,"%.2f TPS  %.3f ms/拍%n",r.tps(),r.ms()));
                detail.append(r.details()).append("\n");
            }
            detail.append("\n全局调度累计（进程启动或重置后，非本窗口增量）\n");
            detail.append(ChunkDriver.report()).append("\n");
            detail.append(TerrainScheduler.report()).append("\n");
            detail.append(FullChunkConversion.report()).append("\n");
            detail.append(ChunkUnloadOffload.report()).append("\n");
            detail.append(TerrainCompute.report()).append("\n");
            detail.append(ChunkMaintenance.report()).append("\n");
            Files.createDirectories(root);
            folder = Files.createDirectory(root.resolve("tick-"+System.currentTimeMillis()));
            Files.writeString(folder.resolve("details.txt"),detail);
            TickChart.write(rows,seconds,folder,settings);
        } catch (Exception | LinkageError | java.awt.AWTError ex) {
            warning = "报告导出不完整，" + ex;
        } finally {
            synchronized (TickSample.class) {
                if (window != sample) return;
                job = null;
                window = null;
            }
        }
        done.accept(new Report(List.copyOf(rows),seconds,folder,warning));
    }
}
