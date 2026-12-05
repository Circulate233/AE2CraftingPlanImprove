package com.ae2cpi.crafting;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(5)
final class CraftingRecipeCallbacksTest {
    @Test
    void waitingTickThreadEvaluatesTheWorkersRecipeWithoutAnExecutorDeadlock() throws Exception {
        var monitor = new Object();
        var bridge = new CraftingRecipeCallbacks(monitor);
        var evaluated = new java.util.concurrent.atomic.AtomicBoolean();
        var tickThread = Thread.currentThread();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = executor.submit(() -> bridge.compute(() -> CraftingRecipeCallbacks.run(() -> { evaluated.set(true); return Thread.currentThread(); })));
            while (!evaluated.get()) synchronized (monitor) { bridge.awaitCallback(); }
            assertSame(tickThread, result.get(1, TimeUnit.SECONDS));
        }
    }

    @Test
    void recipeFailureReachesTheWorkerAndTheContextIsCleared() throws Exception {
        var monitor = new Object();
        var bridge = new CraftingRecipeCallbacks(monitor);
        var evaluated = new java.util.concurrent.atomic.AtomicBoolean();
        var failure = new IllegalStateException("recipe failed");
        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = executor.submit(() -> bridge.compute(() -> CraftingRecipeCallbacks.run(() -> { evaluated.set(true); throw failure; })));
            while (!evaluated.get()) synchronized (monitor) { bridge.awaitCallback(); }
            var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> result.get(1, TimeUnit.SECONDS));
            assertSame(failure, error.getCause());
        }
        assertFalse(CraftingRecipeCallbacks.isActive());
    }
}
