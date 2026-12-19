package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import com.ae2cpi.crafting.graph.CraftingGraphDisplaySnapshot;
import com.ae2cpi.crafting.graph.LocalDisplayFragment;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Replays display metadata only when a caller requests it.
 */
public final class CraftingPlanDisplay {
    static CraftingPlanDisplay repaired(CraftingPlan plan, ImprovedCraftingCalculation calculation,
                                        CraftingAttemptMetrics metrics) {
        var display = new CraftingPlanDisplay(null, metrics);
        var machines = calculation.frozenMachineInfo();
        var pseudoPatterns = new ObjectOpenHashSet<IPatternDetails>();
        for (var pattern : plan.patternTimes().keySet()) if (calculation.isPseudo(pattern)) pseudoPatterns.add(pattern);
        display.repairedSnapshot = () -> {
            var missing = new KeyCounter();
            KeyCounterOps.addAll(missing, plan.missingItems());
            var processes = new ObjectArrayList<LocalDisplayFragment.Process>();
            for (var entryIterator2 = Object2LongMaps.fastIterator(plan.patternTimes()); entryIterator2.hasNext(); ) {
                var entry = entryIterator2.next();
                var pattern = entry.getKey();
                var consumed = plan.inputAllocations().get(pattern);
                if (consumed == null) {
                    consumed = new KeyCounter();
                    for (var input : pattern.getInputs()) {
                        var options = input.getPossibleInputs();
                        if (options.length == 0) continue;
                        var key = options[0].what();
                        KeyAmounts.addTo(consumed, key, KeyAmounts.multiply(key, options[0].amount(),
                            KeyAmounts.multiply(key, input.getMultiplier(), entry.getLongValue())));
                    }
                }
                var inputs = new ObjectArrayList<LocalDisplayFragment>();
                for (var inputIterator = KeyCounterOps.fastIterator(consumed); inputIterator.hasNext(); ) {
                    var input = inputIterator.next();
                    long amount = pseudoPatterns.contains(pattern) ? input.getLongValue()
                        : displayInputAmount(pattern, input.getKey(), input.getLongValue(), entry.getLongValue());
                    long lacking = Math.min(amount, missing.get(input.getKey()));
                    missing.remove(input.getKey(), lacking);
                    inputs.add(new LocalDisplayFragment(input.getKey(), amount, lacking, List.of()));
                }
                processes.add(new LocalDisplayFragment.Process(entry.getLongValue(), pattern,
                    List.of(), Map.of(), inputs));
            }
            var unresolved = new ObjectArrayList<LocalDisplayFragment>();
            for (var entryIterator = KeyCounterOps.fastIterator(missing); entryIterator.hasNext(); ) {
                var entry = entryIterator.next();
                if (entry.getLongValue() > 0 && !entry.getKey().equals(plan.finalOutput().what())) {
                    unresolved.add(new LocalDisplayFragment(entry.getKey(), entry.getLongValue(), entry.getLongValue(), List.of()));
                }
            }
            if (!unresolved.isEmpty()) processes.add(new LocalDisplayFragment.Process(1, null, List.of(), Map.of(), unresolved));
            var root = new LocalDisplayFragment(plan.finalOutput().what(), plan.finalOutput().amount(),
                missing.get(plan.finalOutput().what()), processes);
            return CraftingGraphDisplaySnapshot.fromTree(root).buildSource(machines).materialize();
        };
        return display;
    }

    private static long displayInputAmount(IPatternDetails pattern, AEKey key, long consumed, long times) {
        if (pattern instanceof IMolecularAssemblerSupportedPattern) return consumed;
        IPatternDetails.IInput precise = null;
        for (var input : pattern.getInputs()) {
            for (var candidate : input.getPossibleInputs()) {
                if (!candidate.what().equals(key)) continue;
                if (input.getPossibleInputs().length != 1 || precise != null) return consumed;
                precise = input;
            }
        }
        if (precise == null) return consumed;
        long returned = 0;
        var outputList = ListTraversal.randomAccess(pattern.getOutputs());
        Object[] outputElements = ListTraversal.elements(outputList);
        for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
            var output = ListTraversal.get(outputList, outputElements, outputIndex);
            if (output.what().equals(key)) returned = KeyAmounts.add(key, returned, output.amount());
        }
        if (key.equals(precise.getRemainingKey(key))) returned = KeyAmounts.add(key, returned, precise.getMultiplier());
        if (returned == 0) return consumed;
        long perCraft = KeyAmounts.multiply(key, precise.getPossibleInputs()[0].amount(), precise.getMultiplier());
        return KeyAmounts.add(key, perCraft, KeyAmounts.multiply(key, Math.max(0, perCraft - returned), times - 1));
    }
    private static final AtomicInteger THREAD_IDS = new AtomicInteger();
    private static final ThreadPoolExecutor EXECUTOR = new ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8), task -> {
        var thread = new Thread(task, "AE2 CPI plan metadata " + THREAD_IDS.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    private @Nullable CraftingMetadataReplayContext replayContext;
    private @Nullable TemporaryCraftingRoot temporaryRoot;
    private @Nullable Supplier<CraftingGraphDisplaySnapshot> repairedSnapshot;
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

    void setTemporaryRoot(TemporaryCraftingRoot root) {
        this.temporaryRoot = root;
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
            repairedSnapshot = null;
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
            if (repairedSnapshot != null) {
                graph = Optional.of(repairedSnapshot.get());
            } else if (context == null && builder == null) {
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
            if (temporaryRoot != null) graph = graph.map(temporaryRoot::replaceInDisplay);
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
            repairedSnapshot = null;
            legacyBuilder = null;
        }
    }
}
