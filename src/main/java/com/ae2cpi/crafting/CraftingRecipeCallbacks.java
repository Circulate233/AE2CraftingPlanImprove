package com.ae2cpi.crafting;

import net.minecraft.world.level.Level;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/** Recipe callbacks run on the thread driving AE2's simulateFor, while its worker waits for the result. */
public final class CraftingRecipeCallbacks {
    private static final ThreadLocal<CraftingRecipeCallbacks> ACTIVE = new ThreadLocal<>();
    private final Object monitor;
    private final Level level;
    private Runnable pending;

    public CraftingRecipeCallbacks(Object monitor) {
        this.monitor = monitor;
        this.level = null;
    }

    CraftingRecipeCallbacks(Level level) {
        this.monitor = null;
        this.level = level;
    }

    @FunctionalInterface
    interface Calculation<T> {
        T get() throws InterruptedException;
    }

    <T> T compute(Calculation<T> action) throws InterruptedException {
        var previous = ACTIVE.get();
        ACTIVE.set(this);
        try {
            return action.get();
        } finally {
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
    }

    public void awaitCallback() throws InterruptedException {
        // Called with AE2's monitor held, replacing the wait in simulateFor.
        if (pending == null) {
            monitor.wait();
        } else {
            var action = pending;
            pending = null;
            action.run();
        }
    }

    static boolean isActive() {
        return ACTIVE.get() != null;
    }

    static <T> T run(Supplier<T> action) {
        var bridge = ACTIVE.get();
        return bridge == null ? action.get() : bridge.handOff(action);
    }

    static <T> T call(Level level, Supplier<T> action) {
        var bridge = ACTIVE.get();
        if (bridge != null) return bridge.handOff(action);
        var server = level.getServer();
        return server == null || server.isSameThread() ? action.get() : server.submit(action).join();
    }

    private <T> T handOff(Supplier<T> action) {
        if (monitor == null) {
            var server = level.getServer();
            return server == null || server.isSameThread() ? action.get() : server.submit(action).join();
        }
        var result = new CompletableFuture<T>();
        synchronized (monitor) {
            pending = () -> {
                if (result.isCancelled()) return;
                try {
                    result.complete(action.get());
                } catch (Throwable failure) {
                    result.completeExceptionally(failure);
                }
            };
            monitor.notifyAll();
        }
        try {
            return result.get();
        } catch (InterruptedException interrupted) {
            result.cancel(false);
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("Crafting recipe evaluation interrupted");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
            if (failure.getCause() instanceof Error error) throw error;
            throw new CompletionException(failure.getCause());
        }
    }
}
