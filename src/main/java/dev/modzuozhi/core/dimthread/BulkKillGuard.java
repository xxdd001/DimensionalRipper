package dev.modzuozhi.core.dimthread;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.ModZuozhi;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import net.minecraft.world.entity.Entity;

/** Only a large main-thread kill borrows its selected worlds. No periodic task. */
public final class BulkKillGuard {
    private BulkKillGuard() {}
    private static final int MIN = 1024;

    public static int run(CommandSourceStack source, Collection<? extends Entity> targets,
                          Operation<Integer> original) {
        int count = targets.size();
        if (count < MIN) return original.call(source, targets);
        var server = source.getServer();
        var manager = DimThreadCore.MANAGER;
        if (!server.isSameThread() || !manager.isActive(server) || FineGrainScheduler.inSubTask()
                || DimThreadCore.owns(Thread.currentThread()))
            return original.call(source, targets);

        var worlds = new LinkedHashSet<ServerLevel>();
        for (Entity e : targets) {
            if (!(e.level() instanceof ServerLevel level) || level.getServer()!=server)
                return original.call(source,targets);
            worlds.add(level);
        }
        if (worlds.isEmpty() || worlds.stream().noneMatch(manager::isLoopScheduled))
            return original.call(source,targets);
        int skipped = 0;
        long start = System.nanoTime();
        Trace trace = new Trace(Thread.currentThread());
        trace.arm();
        boolean borrowed = false;
        long entered = 0;
        String outcome = "aborted";
        try {
            if (!Boolean.getBoolean("dimensionalripper.bulkKillObserveOnly")) {
                if (manager.isMainThreadChunkWait() || DistanceManagerLock.held()
                        || !manager.beginKillBatch(worlds,2000L)) {
                    source.sendFailure(Component.literal("目标维度忙，批量 kill 未开始，请稍后重试"));
                    return 0;
                }
                borrowed = true;
                for (ServerLevel world : worlds) {
                    if (manager.retired(world) || !server.isRunning() || Thread.currentThread().isInterrupted()
                            || ((IMutableMainThread)(Object)world).dimThreads$getMainThread()!=Thread.currentThread()
                            || ((IMutableMainThread)(Object)world.getChunkSource()).dimThreads$getMainThread()!=Thread.currentThread()) {
                        source.sendFailure(Component.literal("世界已卸载或线程归属变化，批量 kill 未开始"));
                        return 0;
                    }
                }
                // Drops and transient targets can disappear while the in-flight tick finishes.
                // Never expand the original selection or touch a new unowned world.
                ArrayList<Entity> remaining = new ArrayList<>(count);
                for (Entity target : targets) {
                    if (!target.isRemoved() && worlds.contains(target.level())) remaining.add(target);
                }
                skipped=count-remaining.size();
                if (remaining.isEmpty()) {
                    source.sendFailure(Component.literal("本批目标已移除或离开目标维度"));
                    return 0;
                }
                if (skipped!=0) targets=remaining;
            }
            entered = System.nanoTime();
            trace.phase = "execute";
            outcome = "exception";
            int result = original.call(source, targets);
            outcome = "returned";
            return result;
        } finally {
            trace.phase = null;
            long end = System.nanoTime();
            if (borrowed) manager.endKillBatch();
            ModZuozhi.LOGGER.info("[DR-Kill] worlds={} targets={} skipped={} borrowed={} prepareMs={} executeMs={} result={}",
                    worlds.size(), count, skipped, borrowed, ((entered==0?end:entered)-start)/1e6,
                    entered==0?0.0:(end-entered)/1e6, outcome);
        }
    }

    /** Never touch Minecraft objects on the sampler. Bounded and local to this command. */
    private static final class Trace {
        final Thread owner;
        volatile String phase = "handover";
        Trace(Thread owner) { this.owner = owner; }
        void arm() {
            try {
                for (int delay : new int[]{1,5,20}) {
                    CompletableFuture.delayedExecutor(delay,TimeUnit.SECONDS).execute(() -> sample(delay));
                }
            } catch (RuntimeException ignored) { /* diagnostics must not block a command */ }
        }
        void sample(int delay) {
            String state = phase;
            if (state == null) return;
            StackTraceElement[] frames = owner.getStackTrace();
            if (state != phase) return;
            StringBuilder text = new StringBuilder("[DR-Kill] slow ").append(delay)
                    .append("s phase=").append(state);
            for (int i=0;i<Math.min(36,frames.length);i++) text.append("\n  at ").append(frames[i]);
            ModZuozhi.LOGGER.warn(text.toString());
        }
    }
}
