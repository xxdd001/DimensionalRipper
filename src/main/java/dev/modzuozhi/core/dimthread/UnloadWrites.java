package dev.modzuozhi.core.dimthread;

import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Per ChunkMap. Never release readers on a failed or unfinished write. */
public final class UnloadWrites {
    private final ConcurrentHashMap<Long, CompletableFuture<Void>> tails = new ConcurrentHashMap<>();

    public void enqueue(long key, Executor owner, Consumer<CompletableFuture<Void>> action) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        CompletableFuture<Void> previous = tails.put(key, done);
        // Identity removal: an older completion must not remove its successor.
        done.whenComplete((v, error) -> {
            if (error == null) tails.remove(key, done);
        });
        Runnable start = () -> {
            try { owner.execute(() -> {
                try { action.accept(done); }
                catch (Throwable failure) { done.completeExceptionally(failure); }
            }); }
            catch (Throwable failure) { done.completeExceptionally(failure); }
        };
        if (previous == null) start.run();
        else previous.whenComplete((v, error) -> {
            if (error == null) start.run();
            else done.completeExceptionally(error);
        });
    }

    public CompletableFuture<Void> pending(long key) { return tails.get(key); }

    public <T> CompletableFuture<T> after(long key, Executor owner, Supplier<CompletableFuture<T>> read) {
        var tail = pending(key);
        if (tail == null) return read.get();
        return tail.thenComposeAsync(v -> {
            var latest = pending(key);
            if (latest != null && latest != tail) return after(key, owner, read);
            return read.get();
        }, owner);
    }

    // Called at flush/close only. Pump owner callbacks instead of joining their own queue.
    public void drain(Consumer<BooleanSupplier> pump) {
        while (!tails.isEmpty()) {
            var snapshot = CompletableFuture.allOf(tails.values().toArray(CompletableFuture<?>[]::new));
            pump.accept(snapshot::isDone);
            snapshot.join();
        }
    }
}
