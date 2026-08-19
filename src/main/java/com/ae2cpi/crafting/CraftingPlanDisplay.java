package com.ae2cpi.crafting;

import com.ae2cpi.crafting.graph.CraftingGraphDisplaySnapshot;
import com.ae2cpi.crafting.graph.CraftingGraphDisplaySource;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Replays display metadata only when a caller requests it.
 */
public final class CraftingPlanDisplay {
    private static final AtomicInteger THREAD_IDS = new AtomicInteger();
    private static final ThreadPoolExecutor EXECUTOR = new ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8), task -> {
        var thread = new Thread(task, "AE2 CPI plan metadata " + THREAD_IDS.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    private @Nullable CraftingMetadataReplayContext replayContext;
    private @Nullable CraftingGraphDisplaySnapshot.Builder legacyBuilder;
    private final CraftingAttemptMetrics attemptMetrics;
    private final AtomicReference<CompletableFuture<CraftingPlanMetadata>> metadata = new AtomicReference<>();

    public CraftingPlanDisplay(@Nullable CraftingMetadataReplayContext replayContext,
                               CraftingAttemptMetrics attemptMetrics) {
        this.replayContext = replayContext;
        this.legacyBuilder = null;
        this.attemptMetrics = attemptMetrics;
    }

    /** Compatibility constructor for tests that directly exercise a frozen builder. */
    public CraftingPlanDisplay(@Nullable CraftingGraphDisplaySnapshot.Builder builder,
                               CraftingAttemptMetrics attemptMetrics,
                               @Nullable ImprovedCraftingCalculation ignoredCalculation) {
        this.replayContext = null;
        this.legacyBuilder = builder;
        this.attemptMetrics = attemptMetrics;
    }

    public CompletableFuture<CraftingPlanMetadata> requestMetadata() {
        var current = metadata.get();
        if (current != null) {
            return current;
        }
        var created = new CompletableFuture<CraftingPlanMetadata>();
        if (!metadata.compareAndSet(null, created)) {
            return metadata.get();
        }
        try {
            EXECUTOR.execute(() -> materialize(created));
        } catch (RuntimeException failure) {
            replayContext = null;
            legacyBuilder = null;
            created.completeExceptionally(failure);
        }
        return created;
    }

    private void materialize(CompletableFuture<CraftingPlanMetadata> target) {
        long start = System.nanoTime();
        try {
            Optional<CraftingGraphDisplaySnapshot> graph;
            var context = replayContext;
            var builder = legacyBuilder;
            if (context == null && builder == null) {
                graph = Optional.empty();
            } else if (builder != null) {
                graph = Optional.of(builder.buildSource().materialize());
            } else {
                    var calculation = context.createCalculation();
                    builder = calculation.replayDisplay();
                    if (builder == null) {
                        graph = Optional.empty();
                    } else {
                        graph = Optional.of(builder.buildSource(calculation::getMachineInfo).materialize());
                    }

            }
            attemptMetrics.recordDisplayMaterialization(System.nanoTime() - start);
            target.complete(new CraftingPlanMetadata(graph, attemptMetrics.snapshot()));
        } catch (RuntimeException | InterruptedException failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            attemptMetrics.recordDisplayMaterialization(System.nanoTime() - start);
            target.completeExceptionally(failure);
        } finally {
            replayContext = null;
            legacyBuilder = null;
        }
    }
}
