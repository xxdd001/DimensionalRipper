package dev.modzuozhi.core.dimthread;

import dev.modzuozhi.ModZuozhi;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;

/** Wait even if submission fails partway through a save. */
public final class SaveBatch implements AutoCloseable {
    private final Executor executor;
    private final WorkFence fence = new WorkFence();
    private final AtomicReference<Throwable> error = new AtomicReference<>();

    public SaveBatch(Executor executor) { this.executor = executor; }

    public void submit(Object dimension, Runnable action) {
        fence.register();
        try {
            executor.execute(() -> {
                try {
                    action.run();
                } catch (Throwable failure) {
                    error.compareAndSet(null, failure);
                    ModZuozhi.LOGGER.error("维度 {} 保存异常", dimension, failure);
                } finally {
                    fence.complete();
                }
            });
        } catch (RuntimeException | Error failure) {
            fence.complete();
            throw failure;
        }
    }

    @Override public void close() {
        fence.finish(FaultGuard.AWAIT_TIMEOUT_MS, () -> {
            error.compareAndSet(null, new IllegalStateException("Save deadline exceeded"));
            ModZuozhi.LOGGER.error("保存超时，等待全部写入结束后返回失败");
        });
        if (error.get() != null) throw new Failure(error.get());
    }

    public static final class Failure extends RuntimeException {
        public Failure(Throwable cause) { super("Parallel save failed", cause); }
    }
}
