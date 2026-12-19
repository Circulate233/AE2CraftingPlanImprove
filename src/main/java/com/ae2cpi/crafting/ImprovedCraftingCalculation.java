/*
 * This file is part of Applied Energistics 2.
 * Copyright (c) 2013 - 2014, AlgorithmX2, All rights reserved.
 *
 * Applied Energistics 2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Applied Energistics 2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Applied Energistics 2.  If not, see <http://www.gnu.org/licenses/lgpl>.
 */

package com.ae2cpi.crafting;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.networking.crafting.ICraftingService;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.AEKeyFilter;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import appeng.core.AELog;
import appeng.crafting.execution.InputTemplate;
import com.ae2cpi.Config;
import com.ae2cpi.crafting.execution.CraftingSupplierLocation;
import com.ae2cpi.crafting.execution.CraftingSupplierLocator;
import com.ae2cpi.crafting.graph.CraftingGraph;
import com.ae2cpi.crafting.graph.CraftingGraphDisplaySnapshot;
import com.ae2cpi.crafting.graph.CraftingGraphNode;
import com.ae2cpi.crafting.graph.DemandPropagation;
import com.ae2cpi.crafting.graph.GraphBuilder;
import com.ae2cpi.crafting.graph.GraphExecutor;
import com.ae2cpi.crafting.graph.LocalBoundaryChanged;
import com.ae2cpi.crafting.graph.LocalComponentPlan;
import com.ae2cpi.crafting.graph.LocalDisplayFragment;
import com.ae2cpi.crafting.graph.LocalPatternPlan;
import com.ae2cpi.crafting.graph.SccPlan;
import com.ae2cpi.crafting.inv.ChildCraftingSimulationState;
import com.ae2cpi.crafting.inv.CraftingSimulationDiff;
import com.ae2cpi.crafting.inv.CraftingSimulationState;
import com.ae2cpi.crafting.inv.NetworkCraftingSimulationState;
import com.ae2cpi.temporary.TemporaryPseudoCraftingRequester;
import com.ae2cpi.util.CollectionLoops;
import com.ae2cpi.util.ListTraversal;
import com.google.common.base.Stopwatch;
import com.google.common.cache.Cache;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Object2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayFIFOQueue;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import it.unimi.dsi.fastutil.objects.Reference2LongMaps;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

public class ImprovedCraftingCalculation {
    private static final int ALTERNATIVE_ROUNDS = 4;
    private static final int PARTIAL_ALTERNATIVE_ATTEMPTS = 16;
    private static final int MAX_GRAPH_REPLANS = 256;
    private static final int MAX_LOCAL_REPLANS = 1_000_000;
    final @Nullable ICraftingSimulationRequester simRequester;
    private final @Nullable IGrid grid;
    private final @Nullable ICraftingService craftingService;
    private final @Nullable CraftingPlanningSnapshot planningSnapshot;
    private final boolean captureDisplay;
    private final @Nullable Map<AEKey, List<IPatternDetails>> replayAdditionalPatterns;
    private final NetworkCraftingSimulationState networkInv;
    private final Level level;
    private KeyCounter missing = new KeyCounter();
    private final KeyCounter recursiveMissingSeeds = new KeyCounter();
    private final Object monitor = new Object();
    private final CraftingPerformanceListener performanceListener;
    private final @Nullable InterruptiblePauseCallback pauseCallback;
    private final CraftingAttemptMetrics attemptMetrics = new CraftingAttemptMetrics();
    private final Stopwatch watch = Stopwatch.createUnstarted();
    private final AEKey output;
    private final ObjectArrayList<AEKey> requestStack = new ObjectArrayList<>();
    private final ObjectArrayList<AEKey> availabilityStack = new ObjectArrayList<>();
    private final ObjectArrayList<CraftingTreeProcess> processStack = new ObjectArrayList<>();
    private final IntArrayList processHashPrefixes = new IntArrayList();
    private final IntArrayList processHashPowers = new IntArrayList();
    private final List<TimingFrame> timingStack = new ObjectArrayList<>();
    private final Map<AEKey, ObjectList<IPatternDetails>> patternCache = new Object2ObjectOpenHashMap<>();
    private final Reference2ObjectOpenHashMap<IPatternDetails, CraftingPatternStructure> patternStructures =
        new Reference2ObjectOpenHashMap<>();
    private @Nullable Object2ObjectOpenHashMap<AEKey, CraftBranchFailure> unavailableReasons;
    private final Reference2IntMap<IPatternDetails> graphPatternOrder = new Reference2IntOpenHashMap<>();
    private final Object2LongOpenHashMap<AEKey> boundaryCapacities = new Object2LongOpenHashMap<>();
    private final Map<IMolecularAssemblerSupportedPattern, CraftingAssemblerSimulation>
        assemblerSimulations = new Reference2ObjectOpenHashMap<>();
    private CraftingGraph orderedGraph;
    private Reference2LongMap<IPatternDetails> minimumPatternCrafts = Reference2LongMaps.emptyMap();
    private final Map<IPatternDetails, KeyLongMap> expandedPatternNetOutputCache = new Reference2ObjectOpenHashMap<>();
    private final Map<IPatternDetails, CraftingMetadataReplayContext.CompatibilityFlags> compatibilityFlags =
        new Reference2ObjectOpenHashMap<>();
    private boolean graphOptimizationEnabled;
    private boolean greedyAttempt;
    private Map<AEKey, IPatternDetails> patternChoices = Map.of();
    private final Map<IPatternDetails, KeyLongMap> patternOutputCountCache = new Reference2ObjectOpenHashMap<>();
    private final Map<IPatternDetails, KeyLongMap> patternInputCountCache = new Reference2ObjectOpenHashMap<>();
    private final Map<IPatternDetails, Map<AEKey, RecursivePatternBatch>> recursivePatternBatchCache =
        new Reference2ObjectOpenHashMap<>();
    private final Reference2ObjectOpenHashMap<IPatternDetails, Boolean> positiveRecursiveNetCache =
        new Reference2ObjectOpenHashMap<>();
    private final Reference2ObjectOpenHashMap<IPatternDetails, CraftingTreeProcess.MachineInfo> machineInfoCache =
        new Reference2ObjectOpenHashMap<>();
    private final Reference2ObjectOpenHashMap<ICraftingProvider, CraftingSupplierLocation> machineLocationCache =
        new Reference2ObjectOpenHashMap<>();
    private final Map<RecursiveNetKey, RecursiveNet> recursiveNetCache = new Object2ObjectOpenHashMap<>();
    private final RecursiveNetKey recursiveNetLookup = RecursiveNetKey.mutableProbe();
    private final ObjectPool<RecursiveNetKey> recursiveNetKeyPool = new ObjectPool<>(
        RecursiveNetKey::new,
        100
    );
    private final Set<AEKey> realSeededRecursiveRequests = new ObjectOpenHashSet<>();
    private final Set<AEKey> realRecursiveSeeds = new ObjectOpenHashSet<>();
    private final Set<AEKey> realSeededRecursiveKeys = new ObjectOpenHashSet<>();
    private final @Nullable Cache<Object, Object> memoCache;
    private long memoSideEffects;
    private final @Nullable Object graphCacheGeneration;
    private final Set<AEKey> recursiveFinalOutputInputs = new ObjectOpenHashSet<>();
    private final KeyCounter recursiveReserveCandidates = new KeyCounter();
    private final Reference2LongOpenHashMap<CraftingTreeNode> recursiveDisplayRequests = new Reference2LongOpenHashMap<>();
    private final List<ICraftingProvider> temporaryProviders;
    private final @Nullable TemporaryCraftingRoot temporaryRoot;
    private final List<IPatternDetails> additionalPatterns;
    private final long recursiveIngredientReserveAmount;
    // The initially requested amount of "output", may be reduced depending on the strategy used
    private final long requestedAmount;
    private final @Nullable Long replayCalculatedAmount;
    private final CalculationStrategy strategy;
    private final List<CraftAttempt> attempts = AELog.isCraftingLogEnabled() ? new ObjectArrayList<>() : null;
    private int localReplans;
    private long localOperations;
    private long localOperationLimit;
    private @Nullable AEKey stalledMaterial;
    private @Nullable CraftingTreeNode tree;
    private @Nullable Map<AEKey, List<IPatternDetails>> additionalPatternsByOutput;
    private @Nullable IGrid machineLocationCacheGrid;
    private boolean memoReplayEnabled = true;
    private @Nullable CraftingGraph graph;
    private @Nullable CraftingGraphDisplaySnapshot.Builder capturedDisplay;
    private boolean simulate = false;
    private boolean allowMissing = false;
    private int missingSuppression = 0;
    private boolean running = false;
    private boolean done = false;
    private int time = 5;
    private int incTime = Integer.MAX_VALUE;
    private int maxRequestDepth = 0;
    private long intermediateFinalOutputAmount = 0;
    private int recursiveMissingSeedSuppression = 0;
    @Nullable
    private KeyCounter reserveProtectedMissingSeeds = null;
    private boolean applyingRecursiveIngredientReserve = false;
    private boolean preserveGraphForMetadata = false;
    private boolean recursiveReserveBlockedByMissingSeed = false;
    private boolean localUnitMode = false;
    private @Nullable Set<AEKey> localUnitScope;
    private @Nullable KeyCounter localBoundaryDemands;

    public ImprovedCraftingCalculation(Level level, IGrid grid, ICraftingSimulationRequester simRequester,
                                       GenericStack output, CalculationStrategy strategy,
                                       Object sharedMemoCache) {
        this(level, grid, simRequester, output, strategy, createPerformanceListener(), sharedMemoCache, null, null);
    }

    public ImprovedCraftingCalculation(Level level, IGrid grid, ICraftingSimulationRequester simRequester,
                                       GenericStack output, CalculationStrategy strategy, Object sharedMemoCache,
                                       @Nullable InterruptiblePauseCallback pauseCallback) {
        this(level, grid, simRequester, output, strategy, createPerformanceListener(), sharedMemoCache, pauseCallback,
            null);
    }

    ImprovedCraftingCalculation(Level level, IGrid grid, ICraftingSimulationRequester simRequester,
                                GenericStack output, CalculationStrategy strategy,
                                CraftingPerformanceListener performanceListener,
                                @Nullable Object sharedMemoCache,
                                @Nullable InterruptiblePauseCallback pauseCallback,
                                @Nullable NetworkCraftingSimulationState networkInv) {
        this.level = level;
        this.grid = grid;
        this.temporaryRoot = simRequester instanceof TemporaryPseudoCraftingRequester request
            ? new TemporaryCraftingRoot(request.provider().pattern()) : null;
        this.output = temporaryRoot == null ? output.what() : temporaryRoot.getPrimaryOutput().what();
        this.requestedAmount = output.amount();
        this.replayCalculatedAmount = null;
        this.strategy = strategy;
        this.simRequester = simRequester;
        this.performanceListener = performanceListener;
        this.pauseCallback = pauseCallback;
        this.temporaryProviders = List.copyOf(CraftingCompatibilityRegistry.additionalProviders(simRequester));
        var additionalPatterns = new ObjectLinkedOpenHashSet<>(
            CraftingCompatibilityRegistry.additionalPatterns(simRequester));
        var providerList = ListTraversal.randomAccess(this.temporaryProviders);
        Object[] providerElements = ListTraversal.elements(providerList);
        for (int providerIndex = 0, providerCount = providerList.size(); providerIndex < providerCount; providerIndex++) {
            var provider = ListTraversal.get(providerList, providerElements, providerIndex);
            additionalPatterns.addAll(provider.getAvailablePatterns());
        }
        if (temporaryRoot != null) {
            // The placeholder is an execution task only. Its displayed outputs cannot supply dependencies.
            additionalPatterns.remove(temporaryRoot.placeholder());
            additionalPatterns.add(temporaryRoot);
        }
        this.additionalPatterns = List.copyOf(additionalPatterns);

        var serviceState = CraftingServiceExtensionRegistry.state(grid);
        boolean shareNetworkCaches = this.additionalPatterns.isEmpty() && this.temporaryProviders.isEmpty();
        if (shareNetworkCaches && serviceState.memoEnabled() && sharedMemoCache instanceof Cache) {
            @SuppressWarnings("unchecked")
            Cache<Object, Object> cache = (Cache<Object, Object>) sharedMemoCache;
            this.memoCache = cache;
        } else {
            this.memoCache = null;
        }

        this.craftingService = grid.getCraftingService();
        var planningSnapshot = this.craftingService instanceof CraftingServiceIntrospection introspection
            ? introspection.ae2cpi$getPlanningSnapshot()
            : null;
        this.planningSnapshot = planningSnapshot == CraftingPlanningSnapshot.EMPTY
            ? null : planningSnapshot;
        this.captureDisplay = false;
        this.replayAdditionalPatterns = null;
        this.graphOptimizationEnabled = false;
        this.graphCacheGeneration = shareNetworkCaches ? serviceState.cacheGeneration() : null;
        this.networkInv = networkInv != null
            ? networkInv
            : new NetworkCraftingSimulationState(grid.getStorageService().getCachedInventory());
        recordPerformanceCount("inventorySnapshotKeys", this.networkInv.getSnapshotEntryCount());
        this.recursiveIngredientReserveAmount = serviceState.recursiveIngredientReserveAmount();
        this.processHashPrefixes.add(0);
        this.processHashPowers.add(1);

    }

    static ImprovedCraftingCalculation replay(CraftingMetadataReplayContext context) {
        return new ImprovedCraftingCalculation(context);
    }

    private ImprovedCraftingCalculation(CraftingMetadataReplayContext context) {
        this.level = context.level();
        this.grid = null;
        this.output = context.output().what();
        this.requestedAmount = context.output().amount();
        this.replayCalculatedAmount = context.calculatedAmount();
        this.strategy = context.strategy();
        this.simRequester = null;
        this.craftingService = null;
        this.planningSnapshot = context.planningSnapshot();
        this.captureDisplay = true;
        this.replayAdditionalPatterns = indexAdditionalPatterns(context.additionalPatterns());
        this.compatibilityFlags.putAll(context.compatibilityFlags());
        this.graphOptimizationEnabled = context.graphOptimizationEnabled();
        this.performanceListener = CraftingPerformanceListener.NOOP;
        this.pauseCallback = () -> {};
        this.temporaryProviders = context.temporaryProviders();
        this.temporaryRoot = null;
        this.additionalPatterns = context.additionalPatterns();
        this.memoCache = null;
        this.networkInv = context.networkInventory().freshView();
        this.greedyAttempt = context.greedy();
        this.patternChoices = context.choices();
        this.graphCacheGeneration = null;
        this.recursiveIngredientReserveAmount = context.recursiveIngredientReserveAmount();
        this.processHashPrefixes.add(0);
        this.processHashPowers.add(1);
    }

    public static NetworkCraftingSimulationState createNetworkSnapshot(IGrid grid, AEKey output) {
        return createNetworkSnapshot(grid, output, null);
    }

    public static NetworkCraftingSimulationState createNetworkSnapshot(IGrid grid, AEKey output,
            @Nullable ICraftingSimulationRequester requester) {
        var selected = NetworkCraftingSnapshotSelector.select(grid.getStorageService().getCachedInventory(), grid, output, requester);
        return selected.subset() ? NetworkCraftingSimulationState.borrowFrozenInventory(selected.inventory())
            : new NetworkCraftingSimulationState(selected.inventory());
    }

    public static NetworkCraftingSimulationState adaptNetworkSnapshot(KeyCounter frozenInventory, IGrid grid, AEKey output) {
        return adaptNetworkSnapshot(frozenInventory, grid, output, null);
    }

    public static NetworkCraftingSimulationState adaptNetworkSnapshot(KeyCounter frozenInventory, IGrid grid, AEKey output,
            @Nullable ICraftingSimulationRequester requester) {
        return NetworkCraftingSimulationState.borrowFrozenInventory(
            NetworkCraftingSnapshotSelector.select(frozenInventory, grid, output, requester).inventory());
    }

    public static ImprovedCraftingCalculation delegated(Level level, IGrid grid,
                                                        ICraftingSimulationRequester simRequester, GenericStack output, CalculationStrategy strategy,
                                                        Object sharedMemoCache, InterruptiblePauseCallback pauseCallback,
                                                        @Nullable NetworkCraftingSimulationState networkInv) {
        return new ImprovedCraftingCalculation(level, grid, simRequester, output, strategy,
            createPerformanceListener(), sharedMemoCache, pauseCallback, networkInv);
    }

    private static Map<AEKey, List<IPatternDetails>> indexAdditionalPatterns(List<IPatternDetails> additionalPatterns) {
        var patternsByOutput = new Object2ObjectOpenHashMap<AEKey, List<IPatternDetails>>();
        if (additionalPatterns instanceof RandomAccess) {
            var additionalPatternsList = ListTraversal.randomAccess(additionalPatterns);
            Object[] additionalPatternsElements = ListTraversal.elements(additionalPatternsList);
            int additionalPatternsSize = additionalPatternsList.size();
            for (int i = 0, size = additionalPatternsSize; i < size; i++) {
                var pattern = ListTraversal.get(additionalPatternsList, additionalPatternsElements, i);
                var output = pattern.getPrimaryOutput();
                patternsByOutput.computeIfAbsent(output.what(), ignored -> new ObjectArrayList<>()).add(pattern);
            }
        } else {
            var patternList = ListTraversal.randomAccess(additionalPatterns);
            Object[] patternElements = ListTraversal.elements(patternList);
            for (int patternIndex = 0, patternCount = patternList.size(); patternIndex < patternCount; patternIndex++) {
                var pattern = ListTraversal.get(patternList, patternElements, patternIndex);
                var output = pattern.getPrimaryOutput();
                patternsByOutput.computeIfAbsent(output.what(), ignored -> new ObjectArrayList<>()).add(pattern);
            }
        }
        return patternsByOutput;
    }

    private static CraftingPerformanceListener createPerformanceListener() {
        return Config.PERFORMANCE_METRICS_ENABLED.get()
            ? new LoggingCraftingPerformanceListener()
            : CraftingPerformanceListener.NOOP;
    }

    private static long computePatternOutputCount(IPatternDetails pattern, AEKey what) {
        long total = 0;
        var outputs = pattern.getOutputs();
        if (outputs instanceof RandomAccess) {
            var outputsList = ListTraversal.randomAccess(outputs);
            Object[] outputsElements = ListTraversal.elements(outputsList);
            int outputsSize = outputsList.size();
            for (int i = 0, size = outputsSize; i < size; i++) {
                var output = ListTraversal.get(outputsList, outputsElements, i);
                if (what.matches(output)) {
                    total = KeyAmounts.add(what, total, output.amount());
                }
            }
        } else {
            var outputList = ListTraversal.randomAccess(outputs);
            Object[] outputElements = ListTraversal.elements(outputList);
            for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                var output = ListTraversal.get(outputList, outputElements, outputIndex);
                if (what.matches(output)) {
                    total = KeyAmounts.add(what, total, output.amount());
                }
            }
        }
        return total;
    }

    private static long computePatternInputCount(IPatternDetails pattern, AEKey what) {
        long total = 0;
        for (var input : pattern.getInputs()) {
            var possibleInputs = input.getPossibleInputs();
            for (var possibleInput : possibleInputs) {
                if (what.matches(possibleInput)) {
                    total = KeyAmounts.add(what, total,
                        KeyAmounts.multiply(what, possibleInput.amount(), input.getMultiplier()));
                    break;
                }
            }
        }
        return total;
    }

    private static void accumulatePatternNet(KeyCounter netByKey, IPatternDetails pattern) {
        accumulatePatternNet(netByKey, pattern, 1);
    }

    private static void accumulatePatternNet(KeyCounter netByKey, IPatternDetails pattern, long times) {
        accumulatePatternNet(netByKey, null, pattern, times);
    }

    private static void accumulatePatternNet(KeyCounter netByKey, @Nullable Collection<AEKey> inputKeys,
                                             IPatternDetails pattern, long times) {
        var outputs = pattern.getOutputs();
        if (outputs instanceof RandomAccess) {
            var outputsList2 = ListTraversal.randomAccess(outputs);
            Object[] outputsElements2 = ListTraversal.elements(outputsList2);
            int outputsSize2 = outputsList2.size();
            for (int i = 0, size = outputsSize2; i < size; i++) {
                var output = ListTraversal.get(outputsList2, outputsElements2, i);
                KeyAmounts.addTo(netByKey, output.what(), KeyAmounts.multiply(output.what(), output.amount(), times));
            }
        } else {
            var outputList2 = ListTraversal.randomAccess(outputs);
            Object[] outputElements2 = ListTraversal.elements(outputList2);
            for (int outputIndex2 = 0, outputCount2 = outputList2.size(); outputIndex2 < outputCount2; outputIndex2++) {
                var output = ListTraversal.get(outputList2, outputElements2, outputIndex2);
                KeyAmounts.addTo(netByKey, output.what(), KeyAmounts.multiply(output.what(), output.amount(), times));
            }
        }

        for (var input : pattern.getInputs()) {
            var possibleInputs = input.getPossibleInputs();
            if (possibleInputs.length == 0) {
                continue;
            }
            var primaryInput = possibleInputs[0];
            var inputKey = primaryInput.what();
            long inputAmount = KeyAmounts.multiply(inputKey, primaryInput.amount(),
                KeyAmounts.multiply(inputKey, input.getMultiplier(), times));
            KeyAmounts.addTo(netByKey, inputKey, -inputAmount);
            if (inputKeys != null) {
                inputKeys.add(inputKey);
            }
        }
    }

    private static long divideCeil(long dividend, long divisor) {
        long quotient = dividend / divisor;
        if (dividend % divisor == 0) {
            return quotient;
        }
        return quotient + 1;
    }

    private static Set<AEKey> keysOf(KeyCounter counter) {
        var result = new ObjectOpenHashSet<AEKey>();
        for (var entryIterator = KeyCounterOps.fastIterator(counter); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            result.add(entry.getKey());
        }
        return result;
    }

    private static KeyCounter positiveCounterDelta(KeyCounter before, KeyCounter after) {
        var result = new KeyCounter();
        for (var entryIterator2 = KeyCounterOps.fastIterator(after); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            long delta = entry.getLongValue() - before.get(entry.getKey());
            if (delta > 0) {
                result.add(entry.getKey(), delta);
            }
        }
        return result;
    }

    private static KeyCounter increasedCounterTargets(KeyCounter before, KeyCounter after) {
        var result = new KeyCounter();
        for (var entryIterator3 = KeyCounterOps.fastIterator(after); entryIterator3.hasNext(); ) {
            var entry = entryIterator3.next();
            if (entry.getLongValue() > before.get(entry.getKey())) {
                result.add(entry.getKey(), entry.getLongValue());
            }
        }
        return result;
    }

    private static void mergeCounterMaximum(KeyCounter target, KeyCounter additions) {
        for (var entryIterator4 = KeyCounterOps.fastIterator(additions); entryIterator4.hasNext(); ) {
            var entry = entryIterator4.next();
            long current = target.get(entry.getKey());
            if (entry.getLongValue() > current) {
                target.add(entry.getKey(), entry.getLongValue() - current);
            }
        }
    }

    private static <T> Set<T> setDelta(Set<T> before, Set<T> after) {
        Set<T> result = new ObjectOpenHashSet<>();
        result.addAll(after);
        result.removeAll(before);
        return result;
    }

    private static <T> Set<T> removedSet(Set<T> before, Set<T> after) {
        Set<T> result = new ObjectOpenHashSet<>();
        result.addAll(before);
        result.removeAll(after);
        return result;
    }

    private static void extractLocalBoundaries(KeyCounter boundaries,
                                               ChildCraftingSimulationState transaction)
        throws CraftBranchFailure {
        for (var boundaryIterator = KeyCounterOps.fastIterator(boundaries); boundaryIterator.hasNext(); ) {
            var boundary = boundaryIterator.next();
            long extracted = transaction.extract(boundary.getKey(), boundary.getLongValue(), Actionable.MODULATE);
            if (extracted < boundary.getLongValue()) {
                throw CraftBranchFailure.diagnosed(boundary.getKey(), boundary.getLongValue() - extracted,
                    "boundary extraction failed", "required=" + boundary.getLongValue() + ", extracted=" + extracted);
            }
            transaction.addStackBytes(boundary.getKey(), extracted, 1);
        }
    }

    private CraftingTreeNode getOrCreateLegacyTree() {
        var result = this.tree;
        if (result != null) {
            return result;
        }

        if (isPerformanceTrackingEnabled()) {
            long treeStart = System.nanoTime();
            result = new CraftingTreeNode(this, this.output, 1, null, -1);
            recordPerformanceStage("construct-tree", System.nanoTime() - treeStart);

            long preloadStart = System.nanoTime();
            preloadPatternCache(this.output);
            recordPerformanceStage("preload-pattern-cache", System.nanoTime() - preloadStart);
        } else {
            result = new CraftingTreeNode(this, this.output, 1, null, -1);
            preloadPatternCache(this.output);
        }
        this.tree = result;
        return result;
    }

    static void validateAmounts(ICraftingPlan plan) {
        var required = new KeyCounter();
        var counterList = ListTraversal.randomAccess(List.of(plan.usedItems(), plan.missingItems(), plan.emittedItems()));
        Object[] counterElements = ListTraversal.elements(counterList);
        for (int counterIndex = 0, counterCount = counterList.size(); counterIndex < counterCount; counterIndex++) {
            var counter = ListTraversal.get(counterList, counterElements, counterIndex);
            for (var entryIterator7 = KeyCounterOps.fastIterator(counter); entryIterator7.hasNext(); ) {
                var entry = entryIterator7.next();
                KeyAmounts.addTo(required, entry.getKey(), entry.getLongValue());
            }
        }
        var crafted = new KeyCounter();
        for (var entry : KeyCounterOps.longEntries(plan.patternTimes())) {
            var outputList7 = ListTraversal.randomAccess(entry.getKey().getOutputs());
            Object[] outputElements7 = ListTraversal.elements(outputList7);
            for (int outputIndex7 = 0, outputCount7 = outputList7.size(); outputIndex7 < outputCount7; outputIndex7++) {
                var output = ListTraversal.get(outputList7, outputElements7, outputIndex7);
                KeyAmounts.addTo(crafted, output.what(), KeyAmounts.multiply(output.what(), output.amount(), entry.getValue()));
            }
        }
    }

    private Map<AEKey, List<IPatternDetails>> getAdditionalPatternsByOutput() {
        if (this.replayAdditionalPatterns != null) {
            return this.replayAdditionalPatterns;
        }
        var result = this.additionalPatternsByOutput;
        if (result == null) {
            result = indexAdditionalPatterns(this.additionalPatterns);
            this.additionalPatternsByOutput = result;
        }
        return result;
    }

    private long getPatternOutputCount(IPatternDetails pattern, AEKey what) {
        var outputsByKey = this.patternOutputCountCache.computeIfAbsent(pattern,
            ignored -> new KeyLongMap());
        return outputsByKey.computeIfAbsent(what, key -> computePatternOutputCount(pattern, key));
    }

    private long getPatternInputCount(IPatternDetails pattern, AEKey what) {
        var inputsByKey = this.patternInputCountCache.computeIfAbsent(pattern,
            ignored -> new KeyLongMap());
        return inputsByKey.computeIfAbsent(what, key -> computePatternInputCount(pattern, key));
    }

    void unavailable(AEKey what, long amount, @Nullable CraftBranchFailure reason) {
        this.memoSideEffects++;
        if (reason != null) {
            if (unavailableReasons == null) unavailableReasons = new Object2ObjectOpenHashMap<>();
            unavailableReasons.put(what, reason);
        }
        KeyAmounts.addTo(missing, what, amount);
    }

    @Nullable CraftBranchFailure unavailableReason(AEKey what) {
        return unavailableReasons == null ? null : unavailableReasons.get(what);
    }

    public void addMissing(AEKey what, long amount) {
        this.memoSideEffects++;
        if (this.realSeededRecursiveKeys.contains(what) || this.realRecursiveSeeds.contains(what)
            || hasRealSeededRecursiveRequestFor(what)) {
            return;
        }
        KeyAmounts.addTo(missing, what, amount);
    }

    public long minimumCrafts(@Nullable IPatternDetails pattern) {
        return pattern == null ? 0 : minimumPatternCrafts.getLong(pattern);
    }

    public boolean isPseudo(IPatternDetails pattern) {
        var flags = compatibilityFlags.get(pattern);
        if (flags == null) {
            if (this.captureDisplay) {
                throw new IllegalStateException("Display replay encountered an unfrozen pattern");
            }
            flags = new CraftingMetadataReplayContext.CompatibilityFlags(
                CraftingCompatibilityRegistry.isPseudo(pattern),
                CraftingCompatibilityRegistry.isFinalOutputPseudo(pattern));
            compatibilityFlags.put(pattern, flags);
        }
        return flags.pseudo();
    }

    public boolean isFinalOutputPseudo(IPatternDetails pattern) {
        isPseudo(pattern);
        return compatibilityFlags.get(pattern).finalOutputPseudo();
    }

    public boolean canEmitFor(AEKey what) {
        return this.planningSnapshot == null
            ? this.craftingService.canEmitFor(what)
            : this.planningSnapshot.canEmitFor(what);
    }

    public @Nullable AEKey getFuzzyCraftable(AEKey what, AEKeyFilter filter) {
        return this.planningSnapshot == null
            ? this.craftingService.getFuzzyCraftable(what, filter)
            : this.planningSnapshot.getFuzzyCraftable(what, filter);
    }

    int graphPatternOrder(IPatternDetails pattern) {
        if (orderedGraph != graph) {
            orderedGraph = graph;
            graphPatternOrder.clear();
            if (graph != null) {
                var nodeList = ListTraversal.randomAccess(graph.getAllNodes());
                Object[] nodeElements = ListTraversal.elements(nodeList);
                for (int nodeIndex2 = 0, nodeCount = nodeList.size(); nodeIndex2 < nodeCount; nodeIndex2++) {
                    var node = ListTraversal.get(nodeList, nodeElements, nodeIndex2);
                    var candidateList = ListTraversal.randomAccess(node.getPatternCandidates());
                    Object[] candidateElements = ListTraversal.elements(candidateList);
                    for (int candidateIndex = 0, candidateCount = candidateList.size(); candidateIndex < candidateCount; candidateIndex++) {
                        var candidate = ListTraversal.get(candidateList, candidateElements, candidateIndex);
                        if (!graphPatternOrder.containsKey(candidate))
                            graphPatternOrder.put(candidate, graphPatternOrder.size());
                    }
                }
            }
        }
        return graphPatternOrder.getOrDefault(pattern, Integer.MAX_VALUE);
    }

    CraftingTreeProcess.MachineInfo getMachineInfo(ICraftingService craftingService, IPatternDetails pattern) {
        var grid = this.grid;
        updateMachineLocationCacheGrid(grid);

        var machineInfo = this.machineInfoCache.get(pattern);
        if (machineInfo == null) {
            machineInfo = CraftingTreeProcess.collectMachineInfo(this, craftingService, pattern);
            this.machineInfoCache.put(pattern, machineInfo);
        }
        return machineInfo;
    }

    private void preloadPatternCache(AEKey what) {
        var patterns = getCraftingFor(what);
        var patternsList = ListTraversal.randomAccess(patterns);
        Object[] patternsElements = ListTraversal.elements(patternsList);
        int patternsSize = patternsList.size();
        for (int i = 0, size = patternsSize; i < size; i++) {
            var pattern = ListTraversal.get(patternsList, patternsElements, i);
            var inputs = pattern.getInputs();
            for (var input : inputs) {
                var possibleInputs = input.getPossibleInputs();
                for (var possible : possibleInputs) {
                    getCraftingFor(possible.what());
                }
            }
        }
    }

    public CraftingTreeProcess.MachineInfo getMachineInfo(IPatternDetails pattern) {
        if (this.planningSnapshot != null) {
            return this.planningSnapshot.getMachineInfo(pattern);
        }
        return getMachineInfo(this.craftingService, pattern);
    }

    public ObjectList<IPatternDetails> getCraftingFor(AEKey what) {
        return this.patternCache.computeIfAbsent(what, key -> {
            var networkPatterns = this.planningSnapshot == null
                ? this.craftingService.getCraftingFor(key)
                : this.planningSnapshot.getCraftingFor(key);
            var additionalPatterns = this.getAdditionalPatternsByOutput().get(key);
            var preferred = patternChoices.get(key);
            if (planningSnapshot != null && additionalPatterns == null && preferred == null
                && networkPatterns instanceof ObjectList<IPatternDetails> sorted) return sorted;
            var patterns = new ObjectArrayList<IPatternDetails>(networkPatterns.size()
                + (additionalPatterns == null ? 0 : additionalPatterns.size()));
            patterns.addAll(networkPatterns);
            if (additionalPatterns != null) patterns.addAll(additionalPatterns);
            if (preferred != null && patterns.remove(preferred)) patterns.addFirst(preferred);
            return patterns;
        });
    }

    public @Nullable AEKey findFuzzyInputProducer(IPatternDetails.IInput input) {
        var options = input.getPossibleInputs();
        if (options.length == 0 || canEmitFor(options[0].what())
            || !getCraftingFor(options[0].what()).isEmpty()) return null;
        for (var option : options) {
            if (option.amount() != options[0].amount()) continue;
            var fuzzy = getFuzzyCraftable(option.what(), key -> input.isValid(key, this.level));
            if (fuzzy != null) return fuzzy;
        }
        return null;
    }

    Function<IPatternDetails, CraftingTreeProcess.MachineInfo> frozenMachineInfo() {
        var snapshot = planningSnapshot;
        return snapshot == null ? ignored -> new CraftingTreeProcess.MachineInfo(List.of(), Map.of())
            : snapshot::getMachineInfo;
    }

    public LocalPatternPlan previewLocalPattern(AEKey what, IPatternDetails pattern, long craftTimes,
                                                Set<AEKey> scope, CraftingSimulationState parent)
        throws InterruptedException, CraftBranchFailure {
        var localInventory = new ChildCraftingSimulationState(parent);
        var localRoot = new CraftingTreeNode(this, what, 1, null, -1);
        var localProcess = new CraftingTreeProcess(this, pattern, localRoot);
        try (var context = enterLocalUnit(scope)) {
            localProcess.request(localInventory, craftTimes);
            var boundaryDemands = context.boundaryDemands();
            var diff = localInventory.freezeDiff().separateBoundaryInputs(scope, boundaryDemands);
            var displayFragment = captureDisplay
                ? LocalDisplayFragment.capture(localRoot, craftTimes, keysOf(boundaryDemands),
                    new LocalDisplayFragment.CaptureContext(context.missingDelta()))
                : null;
            var calculationDelta = context.calculationDelta();
            context.rollback();
            this.attemptMetrics.recordLocalPatternPlan();
            return new LocalPatternPlan(pattern, craftTimes, boundaryDemands, diff,
                calculationDelta, displayFragment);
        }
    }

    public LocalPatternPlan previewLocalUnit(AEKey what, List<IPatternDetails> candidates, long requestedAmount,
                                             Set<AEKey> scope, CraftingSimulationState parent)
        throws InterruptedException, CraftBranchFailure {
        if (candidates.isEmpty()) throw CraftBranchFailure.diagnosed(what, requestedAmount,
            "no pattern candidates", "stage=previewLocalUnit, key=" + what);
        var fixed = previewFixedAlternatives(what, candidates, requestedAmount, parent);
        if (fixed != null) return fixed;
        var localInventory = new ChildCraftingSimulationState(parent);
        var root = new CraftingTreeNode(this, what, 1, null, -1);
        try (var context = enterLocalUnit(scope)) {
            root.request(localInventory, requestedAmount, null);
            localInventory.insert(what, requestedAmount, Actionable.MODULATE);
            var boundaries = context.boundaryDemands();
            var diff = localInventory.freezeDiff().separateBoundaryInputs(scope, boundaries);
            var display = captureDisplay ? LocalDisplayFragment.capture(root, requestedAmount, keysOf(boundaries),
                new LocalDisplayFragment.CaptureContext(context.missingDelta())) : null;
            long times = 0;
            var candidateList2 = ListTraversal.randomAccess(candidates);
            Object[] candidateElements2 = ListTraversal.elements(candidateList2);
            for (int candidateIndex2 = 0, candidateCount2 = candidateList2.size(); candidateIndex2 < candidateCount2; candidateIndex2++) {
                var candidate = ListTraversal.get(candidateList2, candidateElements2, candidateIndex2);
                times = Math.addExact(times, localInventory.getCrafts().getLong(candidate));
            }
            var delta = context.calculationDelta();
            context.rollback();
            this.attemptMetrics.recordLocalPatternPlan();
            return new LocalPatternPlan(candidates.getFirst(), times, boundaries, diff, delta, display);
        }
    }

    public LocalComponentPlan previewLocalComponent(List<CraftingGraphNode> nodes,
                                                    CraftingSimulationState parent)
        throws InterruptedException, CraftBranchFailure {
        return previewLocalComponent(nodes, null, 0, parent);
    }

    private @Nullable LocalPatternPlan previewFixedAlternatives(AEKey what, List<IPatternDetails> candidates,
                                                                long requested, CraftingSimulationState parent)
        throws InterruptedException {
        if (candidates.size() <= 1) return null;
        var node = graph == null ? null : graph.getNodeFor(what);
        if (node != null && graph.getTopology().isCyclic(node)) return null;
        var extraOutputs = new ObjectOpenHashSet<AEKey>();
        var patternList2 = ListTraversal.randomAccess(candidates);
        Object[] patternElements2 = ListTraversal.elements(patternList2);
        for (int patternIndex2 = 0, patternCount2 = patternList2.size(); patternIndex2 < patternCount2; patternIndex2++) {
            var pattern = ListTraversal.get(patternList2, patternElements2, patternIndex2);
            if (isPseudo(pattern) || pattern instanceof IMolecularAssemblerSupportedPattern) return null;
            var outputList3 = ListTraversal.randomAccess(pattern.getOutputs());
            Object[] outputElements3 = ListTraversal.elements(outputList3);
            for (int outputIndex3 = 0, outputCount3 = outputList3.size(); outputIndex3 < outputCount3; outputIndex3++) {
                var output = ListTraversal.get(outputList3, outputElements3, outputIndex3);
                if (!output.what().equals(what)) extraOutputs.add(output.what());
            }
        }
        var patternList3 = ListTraversal.randomAccess(candidates);
        Object[] patternElements3 = ListTraversal.elements(patternList3);
        for (int patternIndex3 = 0, patternCount3 = patternList3.size(); patternIndex3 < patternCount3; patternIndex3++) {
            var pattern = ListTraversal.get(patternList3, patternElements3, patternIndex3);
            for (var input : pattern.getInputs()) {
                var options = input.getPossibleInputs();
                if (options.length != 1 || options[0].amount() <= 0 || input.getMultiplier() <= 0
                    || options[0].what().equals(what) || extraOutputs.contains(options[0].what())
                    || input.getRemainingKey(options[0].what()) != null || findFuzzyInputProducer(input) != null)
                    return null;
            }
        }
        var inventory = new ChildCraftingSimulationState(parent);
        var boundary = new KeyCounter();
        var processes = new ObjectArrayList<LocalDisplayFragment.Process>();
        long remaining = requested;
        long totalCrafts = 0;
        int candidatesSize = candidates.size();
        for (int index = 0; index <= candidatesSize && remaining > 0; index++) {
            handlePausing();
            var pattern = candidates.get(index == candidates.size() ? 0 : index);
            long made = getPatternOutputCount(pattern, what);
            long crafts = divideCeil(remaining, made);
            var inputs = new KeyCounter();
            for (var input : pattern.getInputs()) {
                var first = input.getPossibleInputs()[0];
                KeyAmounts.addTo(inputs, first.what(), KeyAmounts.multiply(first.what(), first.amount(), input.getMultiplier()));
            }
            if (index == 0) {
                for (var inputIterator = KeyCounterOps.fastIterator(inputs); inputIterator.hasNext(); ) {
                    var input = inputIterator.next();
                    KeyAmounts.multiply(input.getKey(), input.getLongValue(), crafts);
                }
                var outputList4 = ListTraversal.randomAccess(pattern.getOutputs());
                Object[] outputElements4 = ListTraversal.elements(outputList4);
                for (int outputIndex4 = 0, outputCount4 = outputList4.size(); outputIndex4 < outputCount4; outputIndex4++) {
                    var output = ListTraversal.get(outputList4, outputElements4, outputIndex4);
                    KeyAmounts.multiply(output.what(), output.amount(), crafts);
                }
            }
            if (index < candidates.size())
                for (var inputIterator2 = KeyCounterOps.fastIterator(inputs); inputIterator2.hasNext(); ) {
                    var input = inputIterator2.next();
                    long capacity = Math.max(parent.getAvailableAmount(input.getKey()),
                        boundaryCapacity(input.getKey(), new ObjectOpenHashSet<>()));
                    crafts = Math.min(crafts, Math.max(0, capacity - boundary.get(input.getKey())) / input.getLongValue());
                }
            if (crafts <= 0) continue;
            for (var inputIterator3 = KeyCounterOps.fastIterator(inputs); inputIterator3.hasNext(); ) {
                var input = inputIterator3.next();
                long needed = KeyAmounts.multiply(input.getKey(), input.getLongValue(), crafts);
                KeyAmounts.addTo(boundary, input.getKey(), needed);
                inventory.addStackBytes(input.getKey(), needed, 1);
            }
            var outputList5 = ListTraversal.randomAccess(pattern.getOutputs());
            Object[] outputElements5 = ListTraversal.elements(outputList5);
            for (int outputIndex5 = 0, outputCount5 = outputList5.size(); outputIndex5 < outputCount5; outputIndex5++) {
                var output = ListTraversal.get(outputList5, outputElements5, outputIndex5);
                inventory.insert(output.what(),
                    KeyAmounts.multiply(output.what(), output.amount(), crafts), Actionable.MODULATE);
            }
            inventory.addCrafting(pattern, crafts);
            inventory.addBytes(crafts);
            if (captureDisplay)
                processes.add(new LocalDisplayFragment.Process(crafts, pattern, List.of(), Map.of(), List.of()));
            totalCrafts = Math.addExact(totalCrafts, crafts);
            remaining = Math.max(0, remaining - Math.min(remaining, KeyAmounts.multiply(what, crafts, made)));
        }
        inventory.addStackBytes(what, 1, requested);
        attemptMetrics.recordLocalPatternPlan();
        return new LocalPatternPlan(candidates.getFirst(), totalCrafts, boundary, inventory.freezeDiff(),
            createCalculationDelta(createCalculationMarker()),
            captureDisplay ? new LocalDisplayFragment(what, requested, 0, processes) : null);
    }

    @Nullable
    CraftingSupplierLocation resolveMachineLocation(IGrid grid, ICraftingProvider provider) {
        updateMachineLocationCacheGrid(grid);

        var location = this.machineLocationCache.get(provider);
        if (location != null || this.machineLocationCache.containsKey(provider)) {
            return location;
        }

        location = CraftingSupplierLocator.resolveLocation(grid, provider);
        this.machineLocationCache.put(provider, location);
        return location;
    }

    private void updateMachineLocationCacheGrid(@Nullable IGrid grid) {
        if (this.machineLocationCacheGrid != grid) {
            invalidateMachineLocationCaches();
            this.machineLocationCacheGrid = grid;
        }
    }

    private void invalidateMachineLocationCaches() {
        this.machineInfoCache.clear();
        this.machineLocationCache.clear();
    }

    List<InputTemplate> collectValidTemplates(Iterable<InputTemplate> templates) {
        var collected = new ObjectArrayList<InputTemplate>();
        for (var template : templates) {
            collected.add(template);
        }
        return collected;
    }

    private final CraftingEventSimulation craftingEvents = new CraftingEventSimulation();

    private long boundaryCapacity(AEKey key, Set<AEKey> visiting) throws InterruptedException {
        if (boundaryCapacities.containsKey(key)) return boundaryCapacities.getLong(key);
        handlePausing();
        long stocked = getNetworkAmount(key);
        if (!visiting.add(key)) return stocked;
        long capacity = stocked;
        if (canEmitFor(key)) capacity = Long.MAX_VALUE;
        else {
            var patternList4 = ListTraversal.randomAccess(getCraftingFor(key));
            Object[] patternElements4 = ListTraversal.elements(patternList4);
            for (int patternIndex4 = 0, patternCount4 = patternList4.size(); patternIndex4 < patternCount4; patternIndex4++) {
                var pattern = ListTraversal.get(patternList4, patternElements4, patternIndex4);
                if (isPseudo(pattern) || !hasFixedAssemblerResult(pattern)) {
                    capacity = Long.MAX_VALUE;
                    break;
                }
                long made = getPatternOutputCount(pattern, key);
                if (made <= 0) continue;
                long times = Long.MAX_VALUE;
                long feedback = 0;
                for (var input : pattern.getInputs()) {
                    var options = input.getPossibleInputs();
                    if (options.length == 1 && options[0].what().equals(key)) {
                        feedback = KeyAmounts.add(key, feedback, KeyAmounts.multiply(key, options[0].amount(), input.getMultiplier()));
                        continue;
                    }
                    long templates = 0;
                    var seen = new ObjectOpenHashSet<AEKey>();
                    for (var option : options)
                        if (seen.add(option.what())) templates = LongMath.saturatedAdd(templates,
                            boundaryCapacity(option.what(), visiting) / option.amount());
                    times = Math.min(times, templates / input.getMultiplier());
                }
                if (feedback > 0) {
                    if (stocked < feedback || made <= feedback) times = 0;
                    made = Math.max(0, made - feedback);
                }
                capacity = LongMath.saturatedAdd(capacity, LongMath.saturatedMultiply(times, made));
            }
        }
        visiting.remove(key);
        boundaryCapacities.put(key, capacity);
        return capacity;
    }

    private LocalComponentPlan previewLocalComponent(List<CraftingGraphNode> nodes,
                                                     @Nullable CraftingGraphNode requestedNode,
                                                     long requestedAmount,
                                                     CraftingSimulationState parent)
        throws InterruptedException, CraftBranchFailure {
        var fixed = StaticComponentPlanner.tryPlan(this, nodes, requestedNode, requestedAmount, parent);
        if (fixed != null) {
            this.attemptMetrics.recordStaticComponentPlan();
            if (requestedNode == null && this.graph != null && !nodes.isEmpty()) {
                int componentId = this.graph.getTopology().getComponentId(nodes.getFirst());
                var demands = fixed.plan().boundaryDemands();
                nodes.getFirst().includePlannedBoundary(demands);
                this.graph.setSccPlan(componentId, SccPlan.localPlan(componentId, nodes, demands, fixed.delta()));
            }
            this.attemptMetrics.recordLocalComponentPlan();
            return fixed.plan();
        }
        var scope = new ObjectOpenHashSet<AEKey>();
        var nodeList2 = ListTraversal.randomAccess(nodes);
        Object[] nodeElements2 = ListTraversal.elements(nodeList2);
        for (int nodeIndex3 = 0, nodeCount2 = nodeList2.size(); nodeIndex3 < nodeCount2; nodeIndex3++) {
            var node = ListTraversal.get(nodeList2, nodeElements2, nodeIndex3);
            scope.add(node.getWhat());
        }

        var localInventory = new ChildCraftingSimulationState(parent);
        var roots = new Reference2ObjectOpenHashMap<CraftingGraphNode, CraftingTreeNode>();
        try (var context = enterLocalUnit(scope)) {
            var nodesList = ListTraversal.randomAccess(nodes);
            Object[] nodesElements = ListTraversal.elements(nodesList);
            int nodesSize = nodesList.size();
            for (int nodeIndex = 0; nodeIndex < nodesSize; nodeIndex++) {
                var node = ListTraversal.get(nodesList, nodesElements, nodeIndex);
                long nodeDemand = requestedNode == null ? node.getDemandAmount()
                    : node == requestedNode ? requestedAmount : 0;
                if (nodeDemand <= 0 || node.getPattern() == null) continue;
                var root = new CraftingTreeNode(this, node.getWhat(), 1, null, -1);
                var transaction = new ChildCraftingSimulationState(localInventory);
                var marker = createCalculationMarker();
                try {
                    root.request(transaction, nodeDemand, null);
                    transaction.applyDiff(localInventory);
                    roots.put(node, root);
                } catch (CraftBranchFailure failure) {
                    restoreCalculationMarker(marker);
                    if (!failure.isNonProductiveCycle()) throw failure;
                    // A finite/losing component cannot manufacture this extra demand. Report its own
                    // shortfall, preserving the independently planned graph around the component.
                    long supplied = node.getWhat().equals(this.output) ? 0
                        : localInventory.extract(node.getWhat(), nodeDemand, Actionable.MODULATE);
                    addMissing(node.getWhat(), nodeDemand - supplied);
                }
            }
            // Local roots consume their requested deliveries. Publish them only after every internal
            // request has finished, so one outside delivery cannot become another root's cycle seed.
            var nodeList3 = ListTraversal.randomAccess(nodes);
            Object[] nodeElements3 = ListTraversal.elements(nodeList3);
            for (int nodeIndex4 = 0, nodeCount3 = nodeList3.size(); nodeIndex4 < nodeCount3; nodeIndex4++) {
                var node = ListTraversal.get(nodeList3, nodeElements3, nodeIndex4);
                long amount = requestedNode == null ? node.getDemandAmount()
                    : node == requestedNode ? requestedAmount : 0;
                if (amount > 0) localInventory.insert(node.getWhat(), amount, Actionable.MODULATE);
            }
            var boundaryDemands = context.boundaryDemands();
            var diff = localInventory.freezeDiff().separateBoundaryInputs(scope, boundaryDemands);
            var fragmentBoundaries = keysOf(boundaryDemands);
            var entries = new ObjectArrayList<LocalComponentPlan.Entry>();
            var remainingCrafts = new Reference2LongOpenHashMap<IPatternDetails>();
            remainingCrafts.putAll(localInventory.getCrafts());
            var displayContext = captureDisplay
                ? new LocalDisplayFragment.CaptureContext(context.missingDelta())
                : null;
            var nodesList2 = ListTraversal.randomAccess(nodes);
            Object[] nodesElements2 = ListTraversal.elements(nodesList2);
            int nodesSize2 = nodesList2.size();
            for (int nodeIndex = 0; nodeIndex < nodesSize2; nodeIndex++) {
                var node = ListTraversal.get(nodesList2, nodesElements2, nodeIndex);
                IPatternDetails selected = null;
                long times = 0;
                var candidateList3 = ListTraversal.randomAccess(node.getPatternCandidates());
                Object[] candidateElements3 = ListTraversal.elements(candidateList3);
                for (int candidateIndex3 = 0, candidateCount3 = candidateList3.size(); candidateIndex3 < candidateCount3; candidateIndex3++) {
                    var candidate = ListTraversal.get(candidateList3, candidateElements3, candidateIndex3);
                    long candidateTimes = remainingCrafts.getLong(candidate);
                    if (candidateTimes > 0) {
                        selected = candidate;
                        times = candidateTimes;
                        remainingCrafts.removeLong(candidate);
                        break;
                    }
                }
                var root = roots.get(node);
                if (selected == null && root == null) continue;
                long nodeDemand = requestedNode == null ? node.getDemandAmount()
                    : node == requestedNode ? requestedAmount : 0;
                var display = !captureDisplay
                    ? null
                    : root == null
                        ? new LocalDisplayFragment(node.getWhat(), nodeDemand, 0, List.of())
                        : LocalDisplayFragment.capture(root, nodeDemand, fragmentBoundaries, displayContext);
                entries.add(new LocalComponentPlan.Entry(nodeIndex, selected, times, display));
            }
            var calculationDelta = context.calculationDelta();
            if (requestedNode == null && this.graph != null && !nodes.isEmpty()) {
                int componentId = this.graph.getTopology().getComponentId(nodes.getFirst());
                if (componentId >= 0) {
                    var demands = context.boundaryDemands();
                    nodes.getFirst().includePlannedBoundary(demands);
                    this.graph.setSccPlan(componentId, SccPlan.localPlan(
                        componentId, nodes, demands, calculationDelta));
                }
            }
            context.rollback();
            this.attemptMetrics.recordLocalComponentPlan();
            return new LocalComponentPlan(entries, boundaryDemands, diff, calculationDelta);
        }
    }

    CraftingAssemblerSimulation assemblerSimulation(IMolecularAssemblerSupportedPattern pattern) {
        return assemblerSimulations.computeIfAbsent(pattern, p -> new CraftingAssemblerSimulation(p, level, craftingEvents));
    }

    /**
     * Encoded quantities are sufficient for fixed-component planning only when no callback or fuzzy choice is needed.
     */
    public boolean hasFixedFlow(IPatternDetails pattern) {
        if (pattern == null || isPseudo(pattern) || CraftingTreeProcess.emptyInputSlot(pattern) >= 0
            || !hasFixedAssemblerResult(pattern)) return false;
        for (var input : pattern.getInputs()) {
            var options = input.getPossibleInputs();
            if (options.length != 1 || options[0].amount() <= 0 || input.getMultiplier() <= 0
                || input.getRemainingKey(options[0].what()) != null || findFuzzyInputProducer(input) != null)
                return false;
        }
        return true;
    }

    @Nullable CraftingPatternStructure patternStructure(IPatternDetails pattern) {
        if (patternStructures.containsKey(pattern)) return patternStructures.get(pattern);
        CraftingPatternStructure structure;
        if (isPseudo(pattern)) {
            structure = null;
        } else if (memoCache == null) {
            structure = CraftingPatternStructure.capture(pattern);
        } else {
            var cache = (CraftingPatternStructure.Cache) memoCache.asMap().computeIfAbsent(
                CraftingPatternStructure.CACHE_KEY, ignored -> new CraftingPatternStructure.Cache());
            structure = cache.get(pattern);
        }
        patternStructures.put(pattern, structure);
        return structure;
    }

    long getNetworkAmount(AEKey key) {
        return networkInv.getSnapshotAmount(key);
    }

    public boolean hasFixedAssemblerResult(IPatternDetails pattern) {
        return !(PseudoPatternDetails.unwrap(pattern) instanceof IMolecularAssemblerSupportedPattern assembler)
            || assemblerSimulation(assembler).hasFixedResultWithoutRemainders();
    }

    Set<IPatternDetails> getMissingProducers(KeyCounter missing) {
        var result = new ObjectOpenHashSet<IPatternDetails>();
        for (var entryIterator5 = KeyCounterOps.fastIterator(missing); entryIterator5.hasNext(); ) {
            var entry = entryIterator5.next();
            if (entry.getLongValue() > 0) result.addAll(getCraftingFor(entry.getKey()));
        }
        for (var patterns : patternCache.values()) {
            var patternList5 = ListTraversal.randomAccess(patterns);
            Object[] patternElements5 = ListTraversal.elements(patternList5);
            for (int patternIndex5 = 0, patternCount5 = patternList5.size(); patternIndex5 < patternCount5; patternIndex5++) {
                var pattern = ListTraversal.get(patternList5, patternElements5, patternIndex5);
                var outputList6 = ListTraversal.randomAccess(pattern.getOutputs());
                Object[] outputElements6 = ListTraversal.elements(outputList6);
                for (int outputIndex6 = 0, outputCount6 = outputList6.size(); outputIndex6 < outputCount6; outputIndex6++) {
                    var output = ListTraversal.get(outputList6, outputElements6, outputIndex6);
                    if (missing.get(output.what()) > 0) result.add(pattern);
                }
                if (pattern instanceof IMolecularAssemblerSupportedPattern assembler) {
                    var returned = assemblerSimulation(assembler).defaultRemainders();
                    if (returned != null)
                        for (var outputIterator = KeyCounterOps.fastIterator(returned); outputIterator.hasNext(); ) {
                            var output = outputIterator.next();
                        if (missing.get(output.getKey()) > 0) result.add(pattern);
                    }
                }
            }
        }
        return result;
    }

    KeyCounter recursiveReserveTargets() {
        var targets = new KeyCounter();
        if (recursiveIngredientReserveAmount > 0)
            for (var entryIterator6 = KeyCounterOps.fastIterator(recursiveReserveCandidates); entryIterator6.hasNext(); ) {
                var entry = entryIterator6.next();
            targets.set(entry.getKey(), Math.min(getNetworkAmount(entry.getKey()),
                LongMath.saturatedMultiply(recursiveIngredientReserveAmount, entry.getLongValue())));
        }
        return targets;
    }

    private CraftingRecipeCallbacks recipeCallbacks;

    public void setRecipeCallbacks(CraftingRecipeCallbacks callbacks) {
        recipeCallbacks = callbacks;
    }

    public ICraftingPlan computeOnly() throws InterruptedException {
        if (recipeCallbacks == null) recipeCallbacks = new CraftingRecipeCallbacks(level);
        return recipeCallbacks.compute(this::computeOnlyOnWorker);
    }

    static boolean isCalculationThread() {
        return CraftingRecipeCallbacks.isActive();
    }

    static <T> T runOnMainThread(Supplier<T> action) {
        return CraftingRecipeCallbacks.run(action);
    }

    private ICraftingPlan computeOnlyOnWorker() throws InterruptedException {
        startPerformanceListener();
        ICraftingPlan plan = isPerformanceTrackingEnabled()
            ? timed("compute-plan", this::computePlan)
            : computePlan();
        if (plan instanceof CraftingPlan concrete && !captureDisplay) plan = finishPlan(concrete);
        logCraftingJob(plan);
        return plan;
    }

    public ICraftingPlan run() throws InterruptedException {
        try {
            return computeOnly();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw ex;
        } catch (CraftingCalculationFailure failure) {
            AELog.info(failure, "Crafting calculation failed.");
            throw failure;
        } catch (Exception ex) {
            AELog.info(ex, "Exception during crafting calculation.");
            throw new RuntimeException(ex);
        } finally {
            this.finish();
        }
    }

    private void startPerformanceListener() {
        if (this.performanceListener.isEnabled()) {
            this.performanceListener.start(this.output, this.requestedAmount);
        }
    }

    private ICraftingPlan computePlan() throws InterruptedException {
        if (!isPerformanceTrackingEnabled()) {
            return computePlanUnmeasured();
        }

        long calculationStart = System.nanoTime();
        try {
            return computePlanUnmeasured();
        } finally {
            finishPerformanceListener(System.nanoTime() - calculationStart);
        }
    }

    private ICraftingPlan computePlanUnmeasured() throws InterruptedException {
        if (this.captureDisplay) {
            long amount = this.replayCalculatedAmount != null
                ? this.replayCalculatedAmount
                : this.requestedAmount;
            if (this.graphOptimizationEnabled) {
                return runGraphBasedAttempt(amount);
            }
            var plan = greedyAttempt ? runCraftLessAttempt(requestedAmount) : runCraftAttempt(amount, amount);
            if (plan != null && tree != null) {
                capturedDisplay = CraftingGraphDisplaySnapshot.fromTree(LocalDisplayFragment.capture(
                    tree, amount, Set.of(), new LocalDisplayFragment.CaptureContext(plan.missingItems())));
            }
            return plan;
        }
        this.graphOptimizationEnabled = Config.GRAPH_OPTIMIZATION_ENABLED.get();
        return strategy == CalculationStrategy.CRAFT_LESS ? computeCraftLess() : exactAttempt(requestedAmount);
    }

    CraftingPlan computeCraftLess() throws InterruptedException {
        this.memoReplayEnabled = false;
        var greedy = runCraftLessAttempt(requestedAmount);
        if (greedy != null) {
            greedy = repairPlan(greedy);
            if (!greedy.missingItems().isEmpty()) greedy = null;
        }
        if (greedy != null && greedy.finalOutput().amount() == requestedAmount) return greedy;

        // Greedy allocation can spend a shared ingredient on a recipe that has a substitute.
        // Probe the next amount first so a binding stock limit costs just one extra attempt.
        long lower = greedy == null ? 0 : greedy.finalOutput().amount();
        long upper = requestedAmount;
        long probe = lower + 1;
        while (lower < upper) {
            resetAttemptState();
            var candidate = exactAttempt(probe);
            if (candidate != null) candidate = repairPlan(candidate);
            if (candidate != null && candidate.missingItems().isEmpty()) {
                lower = probe;
                greedy = candidate;
            } else {
                upper = probe - 1;
            }
            if (lower < upper) probe = lower + (upper - lower) / 2 + 1;
        }
        if (greedy != null) return greedy;
        resetAttemptState();
        return exactAttempt(requestedAmount);
    }

    CraftingPlan finishPlan(CraftingPlan plan) throws InterruptedException {
        var repaired = repairPlan(plan);
        return temporaryRoot == null ? repaired : repaired.finishTemporary(temporaryRoot);
    }

    CraftingPlan repairPlan(CraftingPlan plan) throws InterruptedException {
        validateAmounts(plan);
        var executionCache = executionCache();
        boolean reusedExecution = false;
        if (!plan.executionValidated() && executionCache != null) {
            var cached = executionCache.repair(plan, this);
            if (cached != null) {
                plan = cached;
                plan.markExecutionValidated();
                reusedExecution = true;
            }
        }
        if (!plan.executionValidated()) {
            boolean hasPseudo = false;
            for (var pattern : plan.patternTimes().keySet())
                if (isPseudo(pattern)) {
                    hasPseudo = true;
                    break;
                }
            boolean unavailable = unavailableReasons != null
                && CollectionLoops.anyMatch(plan.missingItems().keySet(), unavailableReasons::containsKey);
            if ((hasPseudo || unavailable) && CraftingCpuReplay.runs(plan, this)) plan.markExecutionValidated();
        }
        if (!plan.executionValidated()) {
            plan = CraftingPlanCompactor.repair(plan, this);
            validateAmounts(plan);
            if (plan.missingItems().isEmpty()) plan.markExecutionValidated();
        }
        plan = CraftingPlanPruner.optimize(plan, this);
        if (executionCache != null && !reusedExecution) executionCache.remember(plan, this);
        plan.normalizeFinalOutputLedger(this);
        plan.useActualAllocationsForDisplay(this);
        return plan;
    }

    private CraftingPlan exactAttempt(long amount) throws InterruptedException {
        return graphOptimizationEnabled ? runGraphBasedAttempt(amount) : runCraftAttempt(amount, amount);
    }

    private void resetAttemptState() {
        this.stalledMaterial = null;
        boundaryCapacities.clear();
        this.greedyAttempt = false;
        this.simulate = false;
        this.allowMissing = true;
        this.missing = new KeyCounter();
        this.recursiveMissingSeeds.clear();
        for (var key : this.recursiveNetCache.keySet()) {
            this.recursiveNetKeyPool.release(key);
        }
        this.recursiveNetCache.clear();
        this.intermediateFinalOutputAmount = 0;
        this.recursiveMissingSeedSuppression = 0;
        this.realSeededRecursiveRequests.clear();
        this.realRecursiveSeeds.clear();
        this.realSeededRecursiveKeys.clear();
        this.recursiveFinalOutputInputs.clear();
        this.recursiveReserveCandidates.clear();
        this.recursiveDisplayRequests.clear();
        this.tree = null;
        this.capturedDisplay = null;
    }

    CraftingPlan runCraftAttempt(long productionAmount, long finalAmount)
        throws InterruptedException {
        resetAttemptState();
        var tree = getOrCreateLegacyTree();
        if (!this.preserveGraphForMetadata) {
            this.graph = null;
        }
        final boolean logCrafting = AELog.isCraftingLogEnabled();
        final Stopwatch timer = logCrafting ? Stopwatch.createStarted() : null;
        final boolean trackPerformance = isPerformanceTrackingEnabled();
        final String attemptName = trackPerformance
            ? "attempt amount=%d final=%d".formatted(productionAmount, finalAmount)
            : null;
        final long attemptStart = trackPerformance ? System.nanoTime() : 0;

        ChildCraftingSimulationState craftingInventory = new ChildCraftingSimulationState(networkInv);

        // Do the crafting. Throws in case of failure.
        try {
            if (trackPerformance) {
                runTimedCrafting("tree-request " + attemptName,
                    () -> tree.request(craftingInventory, productionAmount, null));
            } else {
                tree.request(craftingInventory, productionAmount, null);
            }
        } catch (CraftBranchFailure failure) {
            if (failure.isNonProductiveCycle()) {
                resetAttemptState();
                addMissing(output, finalAmount);
                var missingPlan = CraftingSimulationState.buildCraftingPlan(
                    new ChildCraftingSimulationState(networkInv), this, finalAmount);
                return missingPlan.withContents(missingPlan.usedItems(), missingPlan.emittedItems(),
                    missingPlan.missingItems(), missingPlan.patternTimes(), this);
            }
            if (failure.hasExplicitMessageKey()) {
                throw failure.asCalculationFailure();
            }
            if (logCrafting) {
                this.attempts.add(new CraftAttempt(productionAmount + " failed", timer));
            }
            if (trackPerformance) {
                recordPerformanceStage(attemptName + " failed", System.nanoTime() - attemptStart);
            }
            return null;
        }
        applyRecursiveIngredientReserve(craftingInventory);
        clearResolvedRecursiveMissingItems(craftingInventory);
        addRecursiveMissingSeedsToPlan();
        craftingInventory.addBytes((double) tree.getNodeCount() * 8);
        CraftingPlan plan;
        if (trackPerformance) {
            plan = timed("build-plan " + attemptName,
                () -> CraftingSimulationState.buildCraftingPlan(craftingInventory, this, finalAmount));
        } else {
            plan = CraftingSimulationState.buildCraftingPlan(craftingInventory, this, finalAmount);
        }
        if (logCrafting) {
            this.attempts.add(new CraftAttempt("%d succeeded (%d bytes)".formatted(productionAmount, plan.bytes()),
                timer));
        }
        if (trackPerformance) {
            recordPerformanceStage(attemptName + " completed", System.nanoTime() - attemptStart);
        }
        return plan;
    }

    CraftingPlan runGraphBasedAttempt(long productionAmount) throws InterruptedException {
        resetAttemptState();
        this.graphOptimizationEnabled = true;
        long graphCalculationStart = System.nanoTime();
        this.simulate = false;
        this.allowMissing = true;

        if (this.captureDisplay) {
            var graph = new GraphBuilder(this).buildGraph(this.output, productionAmount);
            this.graph = graph;
            return planWithRecovery(graph, productionAmount, graphCalculationStart);
        }

        var service = graphCacheGeneration == null ? null
            : CraftingServiceExtensionRegistry.state(Objects.requireNonNull(this.grid));
        var graphLease = service == null ? null : service.takeCachedGraph(this.output, this.graphCacheGeneration);
        var graph = graphLease == null ? null : graphLease.graph();
        if (graph == null || !graph.fixedAssemblersStillValid(this)) {
            var graphBuilder = new GraphBuilder(this);
            graph = timed("buildGraph", () -> graphBuilder.buildGraph(this.output, productionAmount));
        } else {
            // Structural reuse: clear all per-attempt planning state, then re-anchor the root demand.
            graph.resetForReuse();
            var cachedRoot = graph.getRootNode();
            if (cachedRoot == null) {
                throw new IllegalStateException("Cached graph has no root node");
            }
            cachedRoot.setDemandAmount(productionAmount);
            recordPerformanceCount("graphCacheHit", 1);
        }
        this.graph = graph;
        try {
            this.preserveGraphForMetadata = true;
            var plan = planWithRecovery(graph, productionAmount, graphCalculationStart);
            if (plan == null || plan.missingItems().isEmpty() || !(graph.hasAlternatives() || plan.multiplePaths())) {
                return plan;
            }
            return tryAlternatives(plan, productionAmount);
        } finally {
            this.preserveGraphForMetadata = false;
            if (graphLease != null) service.putCachedGraph(this.output, graphLease, graph);
        }
    }

    private static final class UnavailablePath extends RuntimeException {
        private UnavailablePath() {
            super(null, null, false, false);
        }
    }

    private CraftingPlan planWithRecovery(CraftingGraph graph, long amount, long start) throws InterruptedException {
        CraftingPlan plan;
        try {
            plan = runGraphBasedAttemptBody(graph, amount, start);
        } catch (AmountOverflowException overflow) {
            var alternative = tryAcyclicAlternative(graph, amount);
            if (alternative != null) return alternative;
            throw overflow;
        } catch (UnavailablePath failure) {
            return recoverUnavailablePath(graph, amount);
        }
        if (plan.missingItems().get(output) > 0 && graph.hasAlternatives()) {
            var alternative = tryAcyclicAlternative(graph, amount);
            if (alternative != null) return alternative;
        }
        return plan;
    }

    private boolean requiresOutput(IPatternDetails pattern) {
        for (var input : pattern.getInputs()) {
            var options = input.getPossibleInputs();
            boolean required = options.length > 0;
            for (var option : options) {
                if (!option.what().equals(output)) {
                    required = false;
                    break;
                }
            }
            if (required) return true;
        }
        return false;
    }

    private CraftingPlan recoverUnavailablePath(CraftingGraph original, long amount) throws InterruptedException {
        var stalled = this.stalledMaterial;
        var alternative = tryAcyclicAlternative(original, amount);
        if (alternative != null) return alternative;

        if (stalled != null && !stalled.equals(this.output)) {
            var isolated = new Object2ObjectOpenHashMap<AEKey, ObjectList<IPatternDetails>>(1);
            isolated.put(stalled, ObjectList.of());
            var partial = tryRestrictedGraph(original, amount, isolated);
            if (partial != null) return partial;
        }

        // A losing feedback path may still have usable intermediate stock or an independent supplier.
        // Remove producers requiring the final product only for this attempt, keeping all other choices.
        var filtered = new Object2ObjectOpenHashMap<AEKey, ObjectList<IPatternDetails>>();
        var nodes = original.getAllNodes();
        for (int i = 0, size = nodes.size(); i < size; i++) {
            var node = nodes.get(i);
            var candidates = node.getPatternCandidates();
            ObjectArrayList<IPatternDetails> keep = null;
            for (int j = 0, count = candidates.size(); j < count; j++) {
                var candidate = candidates.get(j);
                if (requiresOutput(candidate)) {
                    if (keep == null) keep = new ObjectArrayList<>(candidates);
                    keep.remove(candidate);
                }
            }
            if (keep != null) filtered.put(node.getWhat(), keep);
        }
        if (!filtered.isEmpty()) {
            var partial = tryRestrictedGraph(original, amount, filtered);
            if (partial != null) return partial;
        }
        resetAttemptState();
        var previous = this.patternCache.put(this.output, ObjectList.of());
        CraftingPlan candidate;
        try {
            this.graph = new GraphBuilder(this).buildGraph(this.output, amount);
            candidate = runGraphBasedAttemptBody(this.graph, amount, System.nanoTime());
        } finally {
            if (previous == null) this.patternCache.remove(this.output);
            else this.patternCache.put(this.output, previous);
        }
        var converted = CraftingStockConversion.tryPartialPlan(candidate, this);
        return converted != null ? converted : candidate;
    }

    /**
     * A producer that feeds back into the request can prevent the first plan from reaching tryAlternatives.
     * Make one bounded attempt using producers whose inputs already have a route from external materials.
     * Never turn an unresolved dependency into an external shortage just to break a cycle.
     */
    private @Nullable CraftingPlan tryAcyclicAlternative(CraftingGraph original, long amount)
        throws InterruptedException {
        if (!original.hasAlternatives() || !original.getTopology().isCondensed()) return null;
        var components = original.getTopology().getComponents();
        var ready = new boolean[original.getNodeCount()];
        var choices = new Object2ObjectOpenHashMap<AEKey, ObjectList<IPatternDetails>>();
        // External dependencies have already been visited. Only members of the same cycle may
        // become ready on a subsequent pass. Large unrelated subgraphs need just one visit.
        for (int i = components.size() - 1; i >= 0; i--) {
            var component = components.get(i);
            var nodes = component.nodes();
            int count = nodes.size();
            boolean changed;
            do {
                changed = false;
                for (int j = count - 1; j >= 0; j--) {
                    var node = nodes.get(j);
                    if (node.getPattern() == null || ready[node.getOrdinal()]) continue;
                    handlePausing();
                    var candidates = node.getPatternCandidates();
                    for (int k = 0, size = candidates.size(); k < size; k++) {
                        var candidate = candidates.get(k);
                        if (!inputsReady(original, candidate, ready)) continue;
                        ready[node.getOrdinal()] = true;
                        if (size > 1) choices.put(node.getWhat(), ObjectList.of(candidate));
                        changed = true;
                        break;
                    }
                }
            } while (component.cyclic() && changed);
        }
        if (!ready[original.getRootNode().getOrdinal()]) return null;
        return tryRestrictedGraph(original, amount, choices);
    }

    private @Nullable CraftingPlan tryRestrictedGraph(CraftingGraph original, long amount,
                                                      Object2ObjectOpenHashMap<AEKey, ObjectList<IPatternDetails>> choices)
        throws InterruptedException {
        var marker = createCalculationMarker();
        clearPatternExpansionCaches();
        var saved = new Object2ObjectOpenHashMap<AEKey, ObjectList<IPatternDetails>>(choices.size());
        try {
            for (var it = Object2ObjectMaps.fastIterator(choices); it.hasNext(); ) {
                var entry = it.next();
                saved.put(entry.getKey(), this.patternCache.put(entry.getKey(), entry.getValue()));
            }
            this.boundaryCapacities.clear();
            resetAttemptState();
            this.graph = new GraphBuilder(this).buildGraph(this.output, amount);
            var plan = runGraphBasedAttemptBody(this.graph, amount, System.nanoTime());
            boolean runs = CraftingCpuReplay.runs(plan, this);
            if (!runs) {
                plan = repairPlan(plan);
                runs = CraftingCpuReplay.runs(plan, this);
            }
            if (runs && plan.missingItems().get(this.output) == 0) return plan;
        } catch (UnavailablePath | AmountOverflowException failedChoice) {
            // This restricted set is also unproductive. Restore the previous attempt below.
        } finally {
            clearPatternExpansionCaches();
            this.boundaryCapacities.clear();
            for (var it = Object2ObjectMaps.fastIterator(saved); it.hasNext(); ) {
                var entry = it.next();
                if (entry.getValue() == null) this.patternCache.remove(entry.getKey());
                else this.patternCache.put(entry.getKey(), entry.getValue());
            }
        }
        resetAttemptState();
        restoreCalculationMarker(marker);
        this.graph = original;
        return null;
    }

    private static boolean inputsReady(CraftingGraph graph, IPatternDetails pattern, boolean[] ready) {
        for (var input : pattern.getInputs()) {
            var options = input.getPossibleInputs();
            if (options.length == 0) return false;
            for (var option : options) {
                var dependency = graph.getNodeFor(option.what());
                if (dependency != null && dependency.getPattern() != null && !ready[dependency.getOrdinal()]) return false;
            }
        }
        return true;
    }

    /** A conversion can use spare inventory even if manufacturing its input would lead back to itself. */
    public boolean canSupplyFromSurplus(CraftingGraphNode node, IPatternDetails candidate, long made, CraftingPlan plan) {
        long demand = node.getDemandAmount();
        if (!node.getWhat().equals(output)) demand -= plan.usedItems().get(node.getWhat());
        if (demand <= 0 || plan.patternTimes().getLong(node.getPattern()) == 0
            || candidate instanceof IMolecularAssemblerSupportedPattern || PseudoPatternDetails.isPseudo(candidate)) return false;
        long crafts = divideCeil(demand, made);
        var structure = patternStructure(candidate);
        if (structure != null) {
            return !KeyCounterOps.anyMatch(structure.inputs, (key, perCraft) -> key.equals(node.getWhat())
                || (getNetworkAmount(key) - plan.usedItems().get(key)) / crafts < perCraft);
        }
        // Several slots may draw on the same key. Bound the sum before multiplying so that
        // an oversized speculative conversion never rejects the original valid plan.
        var inputs = candidate.getInputs();
        var reserved = new Object2LongOpenHashMap<AEKey>(inputs.length);
        for (var input : inputs) {
            var options = input.getPossibleInputs();
            if (options.length != 1 || options[0].amount() <= 0 || input.getMultiplier() <= 0) return false;
            var key = options[0].what();
            if (key.equals(node.getWhat()) || input.getRemainingKey(key) != null) return false;
            long available = (getNetworkAmount(key) - plan.usedItems().get(key)) / crafts - reserved.getLong(key);
            if (available / input.getMultiplier() < options[0].amount()) return false;
            reserved.addTo(key, options[0].amount() * input.getMultiplier());
        }
        return true;
    }

    /**
     * A complete alternative may resolve contention even across different priorities. For a partial plan
     * keep the preferred producers unless a tied choice reduces a shortage without increasing any other.
     */
    private CraftingPlan tryAlternatives(CraftingPlan original, long productionAmount) throws InterruptedException {
        var priorityGraph = this.graph;
        var search = new AlternativeSearch(original, productionAmount);
        var scarcity = new Object2DoubleOpenHashMap<AEKey>();
        var pricing = new GraphBuilder(this);
        var plan = original;
        boolean previousMemo = memoReplayEnabled;
        memoReplayEnabled = false;
        try {
            for (int round = 0; round < ALTERNATIVE_ROUNDS; round++) {
                KeyCounterOps.forEach(plan.missingItems(), (key, amount) -> scarcity.addTo(key, 1));
                var choices = timed("choosePatterns", () -> pricing.choosePatterns(priorityGraph, scarcity, original));
                if (choices.isEmpty()) break;
                if (round == 0 && choices.size() > 1) {
                    // First keep switches that do not introduce another scarce input. Aggregate prices
                    // alone can trade away one missing material for a larger shortage of another.
                    var focused = new Object2ObjectLinkedOpenHashMap<AEKey, IPatternDetails>();
                    for (var it = Object2ObjectMaps.fastIterator(choices); it.hasNext(); ) {
                        var entry = it.next();
                        var node = priorityGraph.getNodeFor(entry.getKey());
                        var candidate = entry.getValue();
                        if (!introducesShortage(node, candidate, original.missingItems())) {
                            focused.put(entry.getKey(), candidate);
                        }
                    }
                    if (!focused.isEmpty() && focused.size() < choices.size()) {
                        search.attempt(focused);
                        if (search.best.missingItems().isEmpty()) return search.best;
                    }
                }
                if (choices.size() > 1) {
                    for (var it = Object2ObjectMaps.fastIterator(choices); it.hasNext(); ) {
                        var entry = it.next();
                        search.queue(entry.getKey(), entry.getValue());
                    }
                }
                var alternative = search.attempt(choices);
                if (search.best.missingItems().isEmpty()) return search.best;
                if (alternative != null) plan = alternative;
            }
            search.tryIndividualChoices(priorityGraph);
            if (!search.best.missingItems().isEmpty() && !priorityGraph.hasRecursion()) {
                var joint = CraftingStockAssignment.propose(this, priorityGraph, original);
                if (joint != null) search.attempt(joint);
            }
            return search.best;
        } finally {
            memoReplayEnabled = previousMemo;
            search.restoreBest();
        }
    }

    private boolean introducesShortage(CraftingGraphNode node, IPatternDetails candidate, KeyCounter missing) {
        for (var input : candidate.getInputs()) {
            var options = input.getPossibleInputs();
            if (options.length != 1) continue;
            var key = options[0].what();
            if (missing.get(key) > 0 && getPatternInputCount(node.getPattern(), key) == 0) return true;
        }
        return false;
    }

    private static boolean reducesShortages(KeyCounter missing, KeyCounter previous) {
        return !KeyCounterOps.anyMatch(missing, (key, count) -> count > previous.get(key))
            && KeyCounterOps.anyMatch(previous, (key, count) -> count > missing.get(key));
    }

    private final class AlternativeSearch {
        private final long amount;
        private final ObjectOpenHashSet<Object2ObjectMap<AEKey, IPatternDetails>> tried = new ObjectOpenHashSet<>();
        private final ObjectArrayList<Object2ObjectMap<AEKey, IPatternDetails>> pending = new ObjectArrayList<>();
        private final CraftingPlan originalPlan;
        private CraftingPlan best;
        private Object2ObjectMap<AEKey, IPatternDetails> bestChoices = Object2ObjectMaps.emptyMap();
        private CraftingGraph bestGraph = graph;
        private CraftingTreeNode bestTree = tree;
        private Object2ObjectOpenHashMap<AEKey, CraftBranchFailure> bestReasons = unavailableReasons;
        private CalculationMarker bestState;

        AlternativeSearch(CraftingPlan original, long amount) {
            this.originalPlan = original;
            this.best = original;
            this.amount = amount;
        }

        void queue(AEKey key, IPatternDetails candidate) {
            if (pending.size() >= PARTIAL_ALTERNATIVE_ATTEMPTS) return;
            var choice = Object2ObjectMaps.singleton(key, candidate);
            if (!pending.contains(choice)) pending.add(choice);
        }

        void tryIndividualChoices(CraftingGraph original) throws InterruptedException {
            // A wholesale switch can exhaust the substitute. Bound the number of producer trials, not the
            // number of unrelated single-producer nodes through which the request happened to pass.
            if (best == originalPlan) {
                var nodes = original.getAllNodes();
                for (int i = 0, size = nodes.size(); i < size && pending.size() < PARTIAL_ALTERNATIVE_ATTEMPTS; i++) {
                    var node = nodes.get(i);
                    var candidates = node.getPatternCandidates();
                    if (candidates.size() < 2 || node.getDemandAmount() == 0) continue;
                    // If prices tie, try producers that actually touch the shortage first.
                    var missing = originalPlan.missingItems();
                    if (missing.get(node.getWhat()) == 0
                        && CollectionLoops.noneMatch(node.getInputs(), edge -> missing.get(edge.inputKey()) > 0)) continue;
                    for (int j = 1, count = candidates.size(); j < count && pending.size() < PARTIAL_ALTERNATIVE_ATTEMPTS; j++)
                        queue(node.getWhat(), candidates.get(j));
                }
            }
            Object[] elements = pending.elements();
            for (int i = 0, size = pending.size(); i < size && !best.missingItems().isEmpty(); i++) {
                @SuppressWarnings("unchecked")
                var choice = (Object2ObjectMap<AEKey, IPatternDetails>) elements[i];
                if (bestChoices.isEmpty()) {
                    attempt(choice);
                } else {
                    // Preserve independent gains when the entire set competed for one substitute.
                    var combined = new Object2ObjectLinkedOpenHashMap<>(bestChoices);
                    combined.putAll(choice);
                    attempt(combined);
                }
            }
        }

        @Nullable
        CraftingPlan attempt(Object2ObjectMap<AEKey, IPatternDetails> choices) throws InterruptedException {
            if (!tried.add(choices)) return null;
            if (graph == bestGraph) bestState = createCalculationMarker();
            patternChoices = choices;
            clearPatternExpansionCaches();
            for (var key : choices.keySet()) patternCache.remove(key);
            resetAttemptState();
            graph = null;
            unavailableReasons = null;
            try {
                graph = timed("buildAlternativeGraph",
                    () -> new GraphBuilder(ImprovedCraftingCalculation.this).buildGraph(output, amount));
                var plan = runGraphBasedAttemptBody(graph, amount, System.nanoTime());
                if (best != originalPlan && cannotImprove(plan)) return plan;
                plan = repairPlan(plan);
                if (plan.missingItems().isEmpty() || improves(plan, choices)) {
                    best = plan;
                    bestChoices = choices;
                    bestGraph = graph;
                    bestTree = tree;
                    bestReasons = unavailableReasons;
                }
                return plan;
            } catch (UnavailablePath | CraftingCalculationFailure | AmountOverflowException
                     | IllegalArgumentException | IllegalStateException failure) {
                return null;
            } finally {
                patternChoices = Map.of();
                clearPatternExpansionCaches();
                for (var key : choices.keySet()) patternCache.remove(key);
            }
        }

        private boolean cannotImprove(CraftingPlan plan) {
            // Only reject before replay if the candidate's fixed inputs exceed even the current
            // shortage allowance plus all unused stock, with no producer for the deficit.
            if (!KeyCounterOps.anyMatch(plan.missingItems(), (key, count) -> count > best.missingItems().get(key))) return false;
            var deficits = CraftingCpuReplay.materialDeficits(plan, best.missingItems());
            return deficits != null && KeyCounterOps.anyMatch(deficits, (key, amount) ->
                amount > getNetworkAmount(key) - plan.usedItems().get(key)) && getMissingProducers(deficits).isEmpty();
        }

        private boolean improves(CraftingPlan candidate, Object2ObjectMap<AEKey, IPatternDetails> choices)
            throws InterruptedException {
            if (!reducesShortages(candidate.missingItems(), best.missingItems())) return false;
            if (planningSnapshot == null) return false;
            for (var it = Object2ObjectMaps.fastIterator(choices); it.hasNext(); ) {
                var entry = it.next();
                if (!planningSnapshot.hasTopPriority(entry.getKey(), entry.getValue())) return false;
            }
            if (candidate.executionValidated()) return true;
            if (!CraftingCpuReplay.runs(candidate, ImprovedCraftingCalculation.this)) return false;
            candidate.markExecutionValidated();
            return true;
        }

        void restoreBest() {
            if (graph == bestGraph) return;
            resetAttemptState();
            restoreCalculationMarker(bestState);
            graph = bestGraph;
            tree = bestTree;
            unavailableReasons = bestReasons;
        }
    }

    private void clearPatternExpansionCaches() {
        expandedPatternNetOutputCache.clear();
        recursivePatternBatchCache.clear();
        positiveRecursiveNetCache.clear();
    }

    private CraftingPlan runGraphBasedAttemptBody(CraftingGraph graph, long productionAmount,
                                                  long graphCalculationStart) throws InterruptedException {
        var previousMinimums = minimumPatternCrafts;
        minimumPatternCrafts = new Reference2LongOpenHashMap<>();
        try {
            var boundaryOverrides = new Reference2ObjectOpenHashMap<CraftingGraphNode, KeyCounter>();
            CraftingPlan beforeIncrease = null;
            KeyCounter previousDeficits = null;
            for (int pass = 0; pass < MAX_GRAPH_REPLANS; pass++) {
                if (pass > 0) {
                    resetAttemptState();
                    graph.resetForReuse();
                    graph.getRootNode().setDemandAmount(productionAmount);
                    this.graph = graph;
                }
                boundaryOverrides.forEach(CraftingGraphNode::setPlannedBoundaryDemands);
                CraftingPlan plan;
                try {
                    plan = runGraphBasedAttemptOnce(graph, productionAmount, graphCalculationStart);
                } catch (LocalBoundaryChanged changed) {
                    var consumer = changed.consumer();
                    var demands = boundaryOverrides.computeIfAbsent(consumer, ignored -> new KeyCounter());
                    boolean progressed = false;
                    for (var it = KeyCounterOps.fastIterator(changed.demands()); it.hasNext(); ) {
                        var entry = it.next();
                        var key = entry.getKey();
                        if (entry.getLongValue() <= demands.get(key)) continue;
                        demands.set(key, entry.getLongValue());
                        progressed = true;
                        if (CollectionLoops.noneMatch(consumer.getInputs(), edge -> edge.inputKey().equals(key)))
                            new GraphBuilder(this).addBoundary(graph, consumer, key);
                    }
                    if (!progressed) {
                        stalledMaterial = consumer.getWhat();
                        throw new UnavailablePath();
                    }
                    recordLocalReplan();
                    continue;
                }
                if (plan.executionValidated()) return plan;
                var producers = new Object2ObjectOpenHashMap<AEKey, IPatternDetails>();
                var nodeList4 = ListTraversal.randomAccess(graph.getAllNodes());
                Object[] nodeElements4 = ListTraversal.elements(nodeList4);
                for (int nodeIndex5 = 0, nodeCount4 = nodeList4.size(); nodeIndex5 < nodeCount4; nodeIndex5++) {
                    var node = ListTraversal.get(nodeList4, nodeElements4, nodeIndex5);
                    var pattern = node.getPattern();
                    if (pattern == null || plan.patternTimes().getLong(pattern) <= 0 || node.isLocalUnit() || isPseudo(pattern)
                        || pattern instanceof IMolecularAssemblerSupportedPattern) continue;
                    var outputList8 = ListTraversal.randomAccess(pattern.getOutputs());
                    Object[] outputElements8 = ListTraversal.elements(outputList8);
                    for (int outputIndex8 = 0, outputCount8 = outputList8.size(); outputIndex8 < outputCount8; outputIndex8++) {
                        var output = ListTraversal.get(outputList8, outputElements8, outputIndex8);
                        if (!output.what().equals(node.getWhat()) && getDirectPatternNetOutput(pattern, output.what()) > 0)
                            producers.putIfAbsent(output.what(), pattern);
                    }
                }
                var deficits = CraftingCpuReplay.materialDeficits(plan, producers.keySet(), this);
                if (deficits == null || deficits.isEmpty()) return plan;
                if (beforeIncrease != null && coversMissing(deficits, previousDeficits)
                    && coversMissing(plan.missingItems(), beforeIncrease.missingItems()))
                    return withMaterialDeficits(beforeIncrease);
                beforeIncrease = plan;
                previousDeficits = deficits;
                boolean changed = false;
                for (var deficitIterator = KeyCounterOps.fastIterator(deficits); deficitIterator.hasNext(); ) {
                    var deficit = deficitIterator.next();
                    var producer = producers.get(deficit.getKey());
                    if (producer == null) continue;
                    long required = KeyAmounts.add(deficit.getKey(), plan.patternTimes().getLong(producer),
                        divideCeil(deficit.getLongValue(), getDirectPatternNetOutput(producer, deficit.getKey())));
                    if (required > minimumCrafts(producer)) {
                        minimumPatternCrafts.put(producer, required);
                        changed = true;
                    }
                }
                if (!changed) return withMaterialDeficits(plan);
            }
            throw new UnavailablePath();
        } finally {
            minimumPatternCrafts = previousMinimums;
        }
    }

    private static boolean coversMissing(KeyCounter current, KeyCounter previous) {
        for (var iterator = KeyCounterOps.fastIterator(previous); iterator.hasNext(); ) {
            var entry = iterator.next();
            if (current.get(entry.getKey()) < entry.getLongValue()) return false;
        }
        return true;
    }

    private CraftingPlan withMaterialDeficits(CraftingPlan plan) {
        // Recompute with all previously declared shortages supplied, including byproducts.
        var deficits = CraftingCpuReplay.materialDeficits(plan, Set.of(), this);
        if (deficits == null || deficits.isEmpty()) return plan;
        if (deficits.get(output) >= plan.finalOutput().amount()) throw new UnavailablePath();
        var missing = new KeyCounter();
        KeyCounterOps.addAll(missing, plan.missingItems());
        KeyCounterOps.addAll(missing, deficits);
        return plan.withContents(plan.usedItems(), plan.emittedItems(), missing, plan.patternTimes(), this);
    }

    private CraftingPlan runGraphBasedAttemptOnce(CraftingGraph graph, long productionAmount,
                                                  long graphCalculationStart) throws InterruptedException {
        recordPerformanceCount("graphNodes", graph.getNodeCount());
        recordPerformanceCount("graphEdges", graph.getEdgeCount());
        long sccUnits = 0;
        var topology = graph.getTopology();
        if (topology.isCondensed()) {
            var componentList = ListTraversal.randomAccess(topology.getComponents());
            Object[] componentElements = ListTraversal.elements(componentList);
            for (int componentIndex = 0, componentCount = componentList.size(); componentIndex < componentCount; componentIndex++) {
                var component = ListTraversal.get(componentList, componentElements, componentIndex);
                if (component.cyclic()) {
                    sccUnits++;
                }
            }
        }
        recordPerformanceCount("sccUnits", sccUnits);

        var compiled = graph.compiled(this);
        var indexed = compiled == null ? null : compiled.newAttemptFromSnapshot(this, networkInv);
        timed("propagateDemand", () -> {
            if (indexed == null) new DemandPropagation(this).propagate(graph, new ChildCraftingSimulationState(networkInv));
            else indexed.propagate();
            return null;
        });
        boolean hasLocalComponents = false;
        long localUnits = 0;
        var nodeList5 = ListTraversal.randomAccess(graph.getAllNodes());
        Object[] nodeElements5 = ListTraversal.elements(nodeList5);
        for (int nodeIndex6 = 0, nodeCount5 = nodeList5.size(); nodeIndex6 < nodeCount5; nodeIndex6++) {
            var node = ListTraversal.get(nodeList5, nodeElements5, nodeIndex6);
            if (node.isLocalUnit()) localUnits++;
            if (topology.isCondensed() && node.getLocalComponentId() >= 0) hasLocalComponents = true;
        }
        boolean hasLocalUnits = localUnits > 0;
        recordPerformanceCount("localUnits", localUnits);
        recordPerformanceCount("nativeUnits", graph.getNodeCount() - localUnits);

        if (topology.isCondensed()) {
            var componentList2 = ListTraversal.randomAccess(topology.getComponents());
            Object[] componentElements2 = ListTraversal.elements(componentList2);
            for (int componentIndex2 = 0, componentCount2 = componentList2.size(); componentIndex2 < componentCount2; componentIndex2++) {
                var component = ListTraversal.get(componentList2, componentElements2, componentIndex2);
                if (!component.cyclic()) continue;
                var sccPlan = graph.getSccPlan(component.id());
                if (sccPlan != null && sccPlan.local()) {
                    this.attemptMetrics.recordLocalScc();
                } else {
                    this.attemptMetrics.recordNativeScc();
                }
            }
        }

        var craftingInventory = new ChildCraftingSimulationState(this.networkInv);
        if (indexed != null) {
            this.capturedDisplay = indexed.apply(graph, craftingInventory, captureDisplay);
            recordPerformanceCount("compiledGraph", 1);
        } else {
            this.capturedDisplay = new GraphExecutor(this, graph).applyGraph(craftingInventory, captureDisplay);
            reconcileGraphShortages(craftingInventory);
        }
        applyRecursiveIngredientReserve(craftingInventory);
        // Graph edges and committed component transactions already report actual input shortfalls.
        // Tree closure heuristics can see a positive producer elsewhere and erase that real shortage,
        // even though all of its output was consumed by other graph nodes.
        addRecursiveMissingSeedsToPlan();
        craftingInventory.addBytes((double) graph.getNodeCount() * 8);
        if (this.capturedDisplay != null) {
            this.capturedDisplay.freezePlanningState();
        }
        this.attemptMetrics.recordGraphCalculation(System.nanoTime() - graphCalculationStart);
        var plan = CraftingSimulationState.buildCraftingPlan(craftingInventory, this, productionAmount);
        if (indexed != null && indexed.verifiesOutputAmounts(craftingInventory.getCrafts())) {
            plan.markExecutionValidated();
        } else if (!hasLocalUnits && !hasLocalComponents && CraftingCpuReplay.validatesNativeRecipes(plan, this)
            && CraftingCpuReplay.runs(plan, this)) plan.markExecutionValidated();
        return plan;
    }

    private void reconcileGraphShortages(CraftingSimulationState inventory) {
        var uncertainGroups = new ObjectOpenHashSet<Object>();
        var returnedInputs = new ObjectOpenHashSet<AEKey>();
        for (var pattern : inventory.getCrafts().keySet()) {
            for (var input : pattern.getInputs()) {
                for (var possible : input.getPossibleInputs()) {
                    var productList = ListTraversal.randomAccess(pattern.getOutputs());
                    Object[] productElements = ListTraversal.elements(productList);
                    for (int productIndex = 0, productCount = productList.size(); productIndex < productCount; productIndex++) {
                        var product = ListTraversal.get(productList, productElements, productIndex);
                        if (product.what().equals(possible.what())) {
                            returnedInputs.add(possible.what());
                            break;
                        }
                    }
                }
                if (!(pattern instanceof IMolecularAssemblerSupportedPattern)
                    && input.getPossibleInputs().length == 1) continue;
                for (var possible : input.getPossibleInputs()) uncertainGroups.add(possible.what().getPrimaryKey());
            }
        }
        for (var entryIterator9 = KeyCounterOps.fastIterator(missing); entryIterator9.hasNext(); ) {
            var entry = entryIterator9.next();
            var key = entry.getKey();
            if (entry.getLongValue() <= 0 || key.equals(output) || recursiveMissingSeeds.get(key) > 0
                || returnedInputs.contains(key)
                || uncertainGroups.contains(key.getPrimaryKey())) continue;
            long supplied = inventory.extract(key, entry.getLongValue(), Actionable.MODULATE);
            entry.setValue(entry.getLongValue() - supplied);
        }
        missing.removeZeros();
    }

    private long getDirectPatternNetOutput(IPatternDetails pattern, AEKey key) {
        long amount = getPatternOutputCount(pattern, key);
        for (var input : pattern.getInputs()) {
            var possible = input.getPossibleInputs();
            if (possible.length != 1) return 0;
            if (key.equals(possible[0].what())) amount = KeyAmounts.subtract(key, amount,
                KeyAmounts.multiply(key, possible[0].amount(), input.getMultiplier()));
        }
        return amount;
    }

    /**
     * Executes one already planned compatibility unit after its graph boundaries have been produced.
     */
    public void commitLocalPattern(LocalPatternPlan plan, CraftingSimulationState inventory) {
        plan.commit(this, inventory);
    }

    public void recordLocalReplan() {
        if (++this.localReplans > MAX_LOCAL_REPLANS) {
            throw new IllegalStateException("Local crafting replan limit exceeded: " + MAX_LOCAL_REPLANS);
        }
        this.attemptMetrics.recordLocalReplan();
        recordPerformanceCount("localReplans", 1);
    }

    public void recordNativePatternPlan() {
        this.attemptMetrics.recordNativePatternPlan();
    }

    void recordLocalFixedBatch() {
        this.attemptMetrics.recordLocalFixedBatch(); }

    @Nullable CraftingGraphDisplaySnapshot.Builder replayDisplay() throws InterruptedException {
        if (!this.captureDisplay) {
            throw new IllegalStateException("Display replay is not enabled");
        }
        computeOnly();
        return this.capturedDisplay;
    }

    public CraftingAttemptMetrics getAttemptMetrics() {
        return this.attemptMetrics;
    }

    public @Nullable CraftingMetadataReplayContext metadataReplayContext(long calculatedAmount) {
        if (this.captureDisplay || this.planningSnapshot == null) {
            return null;
        }
        for (var patterns : this.patternCache.values()) {
            var patternsList2 = ListTraversal.randomAccess(patterns);
            Object[] patternsElements2 = ListTraversal.elements(patternsList2);
            int patternsSize2 = patternsList2.size();
            for (int i = 0, size = patternsSize2; i < size; i++) {
                isPseudo(ListTraversal.get(patternsList2, patternsElements2, i));
            }
        }
        var additionalPatternsList2 = ListTraversal.randomAccess(this.additionalPatterns);
        Object[] additionalPatternsElements2 = ListTraversal.elements(additionalPatternsList2);
        int additionalPatternsSize2 = additionalPatternsList2.size();
        for (int i = 0, size = additionalPatternsSize2; i < size; i++) {
            isPseudo(ListTraversal.get(additionalPatternsList2, additionalPatternsElements2, i));
        }
        var graph = this.graph;
        if (graph != null) {
            var nodeList6 = ListTraversal.randomAccess(graph.getAllNodes());
            Object[] nodeElements6 = ListTraversal.elements(nodeList6);
            for (int nodeIndex7 = 0, nodeCount6 = nodeList6.size(); nodeIndex7 < nodeCount6; nodeIndex7++) {
                var node = ListTraversal.get(nodeList6, nodeElements6, nodeIndex7);
                var candidates = node.getPatternCandidates();
                var candidatesList = ListTraversal.randomAccess(candidates);
                Object[] candidatesElements = ListTraversal.elements(candidatesList);
                int candidatesSize2 = candidatesList.size();
                for (int i = 0, size = candidatesSize2; i < size; i++) {
                    isPseudo(ListTraversal.get(candidatesList, candidatesElements, i));
                }
                if (node.getPattern() != null) {
                    isPseudo(node.getPattern());
                }
            }
        }
        return new CraftingMetadataReplayContext(this.level,
            new GenericStack(this.output, this.requestedAmount), this.strategy, this.networkInv,
            this.planningSnapshot == null ? CraftingPlanningSnapshot.EMPTY : this.planningSnapshot,
            this.additionalPatterns, this.temporaryProviders, this.compatibilityFlags,
            this.recursiveIngredientReserveAmount, tree == null && this.graphOptimizationEnabled, calculatedAmount,
            greedyAttempt, patternChoices);
    }

    @Nullable
    private CraftingPlan runCraftLessAttempt(long amount) throws InterruptedException {
        this.greedyAttempt = true;
        var tree = getOrCreateLegacyTree();
        this.simulate = false;
        this.allowMissing = false;
        this.missing.clear();
        this.recursiveMissingSeeds.clear();
        for (var key : this.recursiveNetCache.keySet()) {
            this.recursiveNetKeyPool.release(key);
        }
        this.recursiveNetCache.clear();
        this.intermediateFinalOutputAmount = 0;
        this.realSeededRecursiveRequests.clear();
        this.realRecursiveSeeds.clear();
        this.realSeededRecursiveKeys.clear();
        this.recursiveFinalOutputInputs.clear();
        this.recursiveReserveCandidates.clear();
        this.recursiveDisplayRequests.clear();
        this.graph = null;
        tree.resetPossible();

        final boolean logCrafting = AELog.isCraftingLogEnabled();
        final Stopwatch timer = logCrafting ? Stopwatch.createStarted() : null;
        final boolean trackPerformance = isPerformanceTrackingEnabled();
        final String attemptName = trackPerformance ? "craft-less amount=%d".formatted(amount) : null;
        final long attemptStart = trackPerformance ? System.nanoTime() : 0;

        ChildCraftingSimulationState craftingInventory = new ChildCraftingSimulationState(networkInv);

        long craftableAmount;
        if (trackPerformance) {
            craftableAmount = timed("craft-less-available " + attemptName,
                () -> tree.extractAvailableForCrafting(craftingInventory, amount));
        } else {
            craftableAmount = tree.extractAvailableForCrafting(craftingInventory, amount);
        }
        if (craftableAmount <= 0) {
            if (logCrafting) {
                this.attempts.add(new CraftAttempt(amount + " craft-less failed", timer));
            }
            if (trackPerformance) {
                recordPerformanceStage(attemptName + " failed", System.nanoTime() - attemptStart);
            }
            return null;
        }

        craftingInventory.addBytes((double) tree.getNodeCount() * 8);

        CraftingPlan plan;
        if (trackPerformance) {
            plan = timed("build-plan " + attemptName,
                () -> CraftingSimulationState.buildCraftingPlan(craftingInventory, this, craftableAmount));
        } else {
            plan = CraftingSimulationState.buildCraftingPlan(craftingInventory, this, craftableAmount);
        }
        if (logCrafting) {
            this.attempts.add(new CraftAttempt("%d craft-less (%d bytes)".formatted(craftableAmount, plan.bytes()),
                timer));
        }
        if (trackPerformance) {
            recordPerformanceStage(attemptName + " completed", System.nanoTime() - attemptStart);
        }
        return plan;
    }

    public void handlePausing() throws InterruptedException {
        if (localUnitMode && ++localOperations > localOperationLimit) {
            stalledMaterial = getCurrentRequestKey();
            throw new UnavailablePath();
        }
        if (pauseCallback != null) {
            pauseCallback.pause();
            return;
        }
        if (this.incTime > 100) {
            this.incTime = 0;

            synchronized (this.monitor) {
                if (this.watch.elapsed(TimeUnit.MICROSECONDS) > this.time) {
                    this.running = false;
                    this.watch.stop();
                    this.monitor.notify();
                }

                if (!this.running) {
                    AELog.craftingDebug("crafting job will now sleep");

                    while (!this.running) {
                        this.monitor.wait();
                    }

                    AELog.craftingDebug("crafting job now active");
                }
            }

            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
        }
        this.incTime++;
    }

    private void finish() {
        synchronized (this.monitor) {
            this.running = false;
            this.done = true;
            this.monitor.notify();
        }
    }

    public boolean isSimulation() {
        return this.simulate;
    }

    boolean canUseMissingItems() {
        return (this.simulate || this.allowMissing) && this.missingSuppression == 0;
    }

    void pushMissingSuppression() {
        this.missingSuppression++;
    }

    void popMissingSuppression() {
        this.missingSuppression--;
    }

    boolean isRequesting(AEKey what) {
        var requestStackList = this.requestStack;
        Object[] requestStackElements = requestStackList.elements();
        int requestStackSize = requestStackList.size();
        for (int i = 0; i < requestStackSize; i++) {
            if (requestStackElements[i].equals(what)) {
                return true;
            }
        }
        return false;
    }

    boolean isCheckingAvailability(AEKey what) {
        var availabilityStackList = this.availabilityStack;
        Object[] availabilityStackElements = availabilityStackList.elements();
        int availabilityStackSize = availabilityStackList.size();
        for (int i = 0; i < availabilityStackSize; i++) {
            if (availabilityStackElements[i].equals(what)) {
                return true;
            }
        }
        return false;
    }

    void pushRequest(AEKey what) {
        this.requestStack.add(what);
        this.maxRequestDepth = Math.max(this.maxRequestDepth, this.requestStack.size());
    }

    void popRequest() {
        this.requestStack.removeLast();
    }

    @Nullable
    AEKey getCurrentRequestKey() {
        return this.requestStack.isEmpty() ? null : this.requestStack.getLast();
    }

    void pushAvailabilityCheck(AEKey what) {
        this.availabilityStack.add(what);
    }

    void popAvailabilityCheck() {
        this.availabilityStack.removeLast();
    }

    void pushProcess(CraftingTreeProcess process) {
        this.processStack.add(process);
        int previousHash = this.processHashPrefixes.getInt(this.processHashPrefixes.size() - 1);
        this.processHashPrefixes.add(31 * previousHash + System.identityHashCode(process));
        int previousPower = this.processHashPowers.getInt(this.processHashPowers.size() - 1);
        this.processHashPowers.add(31 * previousPower);
    }

    void popProcess() {
        this.processStack.removeLast();
        this.processHashPrefixes.removeInt(this.processHashPrefixes.size() - 1);
        this.processHashPowers.removeInt(this.processHashPowers.size() - 1);
    }

    public boolean cycleHasNetOutput(AEKey what) {
        if (getCycleNetOutput(what) > 0) return true;
        int requestIndex = findRecursiveRequestIndex(what);
        return requestIndex >= 0 && getCycleBatchRuns(what, requestIndex) != null;
    }

    long getCycleNetOutput(AEKey what) {
        int requestIndex = -1;
        var requestStackList2 = this.requestStack;
        Object[] requestStackElements2 = requestStackList2.elements();
        int requestStackSize2 = requestStackList2.size();
        for (int i = requestStackSize2 - 1; i >= 0; i--) {
            if (requestStackElements2[i].equals(what)) {
                requestIndex = i;
                break;
            }
        }
        if (requestIndex < 0) {
            return 0;
        }

        long netOutput = 0;
        var processStackList = this.processStack;
        Object[] processStackElements = processStackList.elements();
        int processStackSize = processStackList.size();
        for (int i = requestIndex; i < processStackSize; i++) {
            var process = (((CraftingTreeProcess) processStackElements[i]));
            netOutput = LongMath.saturatedAdd(netOutput, process.getOutputCount(what));
            netOutput = LongMath.saturatedSubtract(netOutput, process.getInputCount(what));
        }
        return netOutput;
    }

    boolean resolveRecursiveRequest(AEKey what, CraftingSimulationState inv, long amount) {
        var resolution = getRecursiveResolution(what, inv);
        if (resolution == null) {
            return false;
        }

        if (resolution.seed() != null) {
            if (resolution.missingSeed() != null) {
                clearRecursiveMissingSeed(resolution.missingSeed().what());
            }
            clearRecursiveMissingSeed(resolution.seed().what());
            inv.extract(resolution.seed().what(), resolution.seed().amount(), Actionable.MODULATE);
            inv.insert(what, amount, Actionable.MODULATE);
            return true;
        }

        if (resolution.missingSeeds()) {
            this.recursiveMissingSeedSuppression++;
            try {
                inv.insert(what, amount, Actionable.MODULATE);
                return true;
            } finally {
                this.recursiveMissingSeedSuppression--;
            }
        }

        return false;
    }

    boolean canResolveRecursiveRequest(AEKey what, CraftingSimulationState inv, long locallyExtractedAmount) {
        return getRecursiveResolution(what, inv, locallyExtractedAmount) != null;
    }

    private RecursiveResolution getRecursiveResolution(AEKey what, CraftingSimulationState inv) {
        return getRecursiveResolution(what, inv, 0);
    }

    private RecursiveResolution getRecursiveResolution(AEKey what, CraftingSimulationState inv,
                                                       long locallyExtractedAmount) {
        var recursiveNet = getRecursiveNet(what);
        if (recursiveNet != null) this.memoSideEffects++;
        if (recursiveNet == null || !recursiveNet.canResolve()) {
            return null;
        }

        var seed = getRecursiveSeed(inv, recursiveNet, what, locallyExtractedAmount);
        if (seed != null) {
            this.realSeededRecursiveRequests.add(getRecursiveRootKey(recursiveNet.requestIndex()));
            this.realRecursiveSeeds.add(seed.what());
            addRecursiveReserveCandidates(recursiveNet);
            addRealSeededRecursiveKeys(recursiveNet.netByKey());
            var missingSeed = getMissingRecursiveSeed(recursiveNet, what);
            if (missingSeed != null && recursiveNet.netByKey().get(missingSeed.what()) >= 0) {
                clearRecursiveMissingSeed(missingSeed.what());
            }
            return new RecursiveResolution(seed, false, missingSeed);
        }

        AEKey recursiveRoot = getRecursiveRootKey(recursiveNet.requestIndex());
        if (canUseMissingItems() && this.recursiveMissingSeedSuppression == 0) {
            var missingSeed = getMissingRecursiveSeed(recursiveNet, what);
            if (missingSeed == null) {
                return null;
            }
            if (this.applyingRecursiveIngredientReserve && isReserveProtectedMissingSeed(missingSeed.what())) {
                this.recursiveReserveBlockedByMissingSeed = true;
                return null;
            }
            if (!this.realSeededRecursiveRequests.contains(recursiveRoot)) {
                addRecursiveMissingSeed(missingSeed.what(), missingSeed.amount());
            }
            addRecursiveReserveCandidates(recursiveNet);
            return new RecursiveResolution(null, true, missingSeed);
        }

        return null;
    }

    private AEKey getRecursiveRootKey(int requestIndex) {
        return this.requestStack.get(requestIndex);
    }

    private RecursiveNet getRecursiveNet(AEKey what) {
        int requestIndex = findRecursiveRequestIndex(what);
        if (requestIndex < 0) {
            return null;
        }

        int processCount = this.processStack.size() - requestIndex;
        int processHash = getProcessSuffixHash(requestIndex, processCount);
        this.recursiveNetLookup.reset(what, requestIndex, this.processStack, requestIndex, processCount, processHash);

        var cached = this.recursiveNetCache.get(this.recursiveNetLookup);
        if (cached != null) {
            return cached;
        }

        var frozenKey = this.recursiveNetLookup.freeze(this.recursiveNetKeyPool);
        var computed = computeRecursiveNet(frozenKey, null);
        if (!computed.canResolve() && computed.netByKey().get(what) < 0) {
            long[] runs = getCycleBatchRuns(what, requestIndex);
            if (runs != null && runs[0] > 1) computed = computeRecursiveNet(frozenKey, runs);
        }
        this.recursiveNetCache.put(frozenKey, computed);
        return computed;
    }

    private long[] getCycleBatchRuns(AEKey what, int requestIndex) {
        int count = this.processStack.size() - requestIndex;
        if (count <= 0 || !what.equals(this.processStack.get(requestIndex).getRequestedKey())) {
            return null;
        }

        // Process I crafts for its node from what process i + 1 crafts; the last one takes what itself. The keys come
        // from the processes: not every request in between is on the request stack.
        long[] made = new long[count];
        long[] taken = new long[count];
        var madeProduct = BigInteger.ONE;
        var takenProduct = BigInteger.ONE;
        for (int i = 0; i < count; i++) {
            var process = this.processStack.get(requestIndex + i);
            var input = i + 1 < count ? this.processStack.get(requestIndex + i + 1).getRequestedKey() : what;
            var output = process.getRequestedKey();
            if (input == null || output == null) {
                return null;
            }
            made[i] = process.getOutputCount(output);
            taken[i] = process.getInputCount(input);
            if (made[i] <= 0 || taken[i] <= 0) {
                return null;
            }
            madeProduct = madeProduct.multiply(BigInteger.valueOf(made[i]));
            takenProduct = takenProduct.multiply(BigInteger.valueOf(taken[i]));
        }
        if (madeProduct.compareTo(takenProduct) <= 0) {
            return null;
        }

        // With this many root crafts every process divides evenly into the next, so the gain is exact.
        long evenRootRuns = 1;
        for (int i = 1; i < count; i++) {
            evenRootRuns = LongMath.saturatedMultiply(evenRootRuns, made[i]);
        }
        long[] runs = new long[count];
        long searched = Math.min(evenRootRuns, 1024);
        for (long rootRuns = 1; rootRuns <= searched; rootRuns++) {
            if (fillCycleBatchRuns(what, requestIndex, made, taken, rootRuns, runs)) {
                return runs;
            }
        }
        if (evenRootRuns > searched && evenRootRuns < Long.MAX_VALUE
            && fillCycleBatchRuns(what, requestIndex, made, taken, evenRootRuns, runs)) {
            return runs;
        }
        return null;
    }

    private boolean fillCycleBatchRuns(AEKey what, int requestIndex, long[] made, long[] taken, long rootRuns,
                                       long[] runs) {
        // A topology probe may exceed representable production. Do not accept a saturated witness.
        try {
            runs[0] = rootRuns;
            for (int i = 1; i < runs.length; i++) {
                runs[i] = Math.ceilDiv(Math.multiplyExact(runs[i - 1], taken[i - 1]), made[i]);
            }
            long net = 0;
            for (int i = 0; i < runs.length; i++) {
                var process = this.processStack.get(requestIndex + i);
                net = Math.addExact(net, Math.multiplyExact(runs[i], process.getOutputCount(what)));
                net = Math.subtractExact(net, Math.multiplyExact(runs[i], process.getInputCount(what)));
            }
            return net >= 0;
        } catch (ArithmeticException unavailableBatch) {
            return false;
        }
    }

    private int getProcessSuffixHash(int offset, int length) {
        int endHash = this.processHashPrefixes.getInt(offset + length);
        int startHash = this.processHashPrefixes.getInt(offset);
        return endHash - startHash * this.processHashPowers.getInt(length);
    }

    private int findRecursiveRequestIndex(AEKey what) {
        var requestStackList3 = this.requestStack;
        Object[] requestStackElements3 = requestStackList3.elements();
        int requestStackSize3 = requestStackList3.size();
        for (int i = requestStackSize3 - 1; i >= 0; i--) {
            if (requestStackElements3[i].equals(what)) {
                return i;
            }
        }
        return -1;
    }

    private RecursiveNet computeRecursiveNet(RecursiveNetKey key, long[] runs) {
        recordPerformanceCount("recursive-net-analysis", 1);
        var netByKey = new KeyCounter();
        var inputKeys = new ObjectOpenHashSet<AEKey>();
        var includedPatterns = new ObjectOpenHashSet<IPatternDetails>();
        for (int i = 0; i < key.processCount(); i++) {
            var process = key.processAt(i);
            process.accumulateNet(netByKey, runs == null ? 1 : runs[i]);
            process.accumulateInputKeys(inputKeys);
            includedPatterns.add(process.details);
        }

        expandRecursiveNetClosure(netByKey, inputKeys, includedPatterns);

        boolean hasPositiveNet = false;
        for (var entryIterator10 = KeyCounterOps.fastIterator(netByKey); entryIterator10.hasNext(); ) {
            var entry = entryIterator10.next();
            if (entry.getLongValue() > 0) {
                hasPositiveNet = true;
                break;
            }
        }

        return new RecursiveNet(key.requestIndex(), netByKey, inputKeys,
            hasPositiveNet && netByKey.get(key.what()) >= 0);
    }

    public long getExpandedPatternNetOutput(IPatternDetails pattern, AEKey what) {
        var outputsByKey = this.expandedPatternNetOutputCache.computeIfAbsent(pattern,
            ignored -> new KeyLongMap());
        return outputsByKey.computeIfAbsent(what, key -> computeExpandedPatternNetOutput(pattern, key));
    }

    private long computeExpandedPatternNetOutput(IPatternDetails pattern, AEKey what) {
        long directOutput = getPatternOutputCount(pattern, what);
        if (directOutput <= 0) {
            return 0;
        }

        var netByKey = new KeyCounter();
        var includedPatterns = new ObjectOpenHashSet<IPatternDetails>();
        includedPatterns.add(pattern);
        accumulatePatternNet(netByKey, pattern);
        expandRecursiveNetClosure(netByKey, null, includedPatterns);

        return netByKey.get(what);
    }

    /**
     * Whether the fully expanded recursive closure of the pattern has any positive net output for any key. A closure
     * without any positive net can never grow the simulated inventory by crafting, so the SCC can be served natively
     * from seed inventory without falling back to a legacy transaction.
     */
    public boolean hasPositiveRecursiveNet(IPatternDetails pattern) {
        return this.positiveRecursiveNetCache.computeIfAbsent(pattern, this::computeHasPositiveRecursiveNet);
    }

    private boolean computeHasPositiveRecursiveNet(IPatternDetails pattern) {
        var netByKey = new KeyCounter();
        var includedPatterns = new ObjectOpenHashSet<IPatternDetails>();
        includedPatterns.add(pattern);
        accumulatePatternNet(netByKey, pattern);
        expandRecursiveNetClosure(netByKey, null, includedPatterns);
        for (var entryIterator11 = KeyCounterOps.fastIterator(netByKey); entryIterator11.hasNext(); ) {
            var entry = entryIterator11.next();
            if (entry.getLongValue() > 0) {
                return true;
            }
        }
        return false;
    }

    public RecursivePatternBatch getRecursivePatternBatch(IPatternDetails pattern, AEKey what) {
        var batchesByKey = this.recursivePatternBatchCache.computeIfAbsent(pattern,
            ignored -> new Object2ObjectOpenHashMap<>());
        return batchesByKey.computeIfAbsent(what, key -> computeRecursivePatternBatch(pattern, key));
    }

    private RecursivePatternBatch computeRecursivePatternBatch(IPatternDetails pattern, AEKey what) {
        long directOutput = getPatternOutputCount(pattern, what);
        if (directOutput <= 0) {
            return new RecursivePatternBatch(1, 0);
        }

        // Only the single-root pass is needed for SCC eligibility: a cycle that only turns positive after multiple
        // root crafts can never be native (rootTimes must be 1), so scanning further is wasted work whose result is
        // ignored by the local fallback anyway.
        boolean rootConsumesTarget = getPatternInputCount(pattern, what) > 0;
        var netByKey = new KeyCounter();
        var recursiveUse = new RecursiveUse(rootConsumesTarget);
        accumulatePatternNet(netByKey, pattern, 1);
        boolean expanded;
        try {
            expanded = expandRecursiveBatchNet(netByKey, what, recursiveUse);
        } catch (AmountOverflowException unavailableNativeBatch) {
            // A losing cycle can grow a hypothetical deficit without bound. Actual demand is checked later.
            expanded = false;
        }
        if (!expanded) {
            return new RecursivePatternBatch(1, directOutput);
        }

        if (!recursiveUse.get()) {
            return new RecursivePatternBatch(1, directOutput);
        }

        long netOutput = netByKey.get(what);
        return new RecursivePatternBatch(1, netOutput > 0 ? netOutput : directOutput);
    }

    /**
     * Checks whether a recursive seed is available. Positive-net recursive closures do not net-consume their seed, so
     * the immutable network snapshot remains authoritative even when the current local transaction has already counted
     * the seed in {@code requiredExtract}.
     */
    static boolean hasRecursiveSeedAvailability(CraftingSimulationState networkInventory,
                                                CraftingSimulationState localInventory, AEKey seed,
                                                long requiredAmount, long locallyExtractedAmount,
                                                boolean seedIsRequested) {
        long localAvailable = localInventory.getAvailableNonProducedAmount(seed);
        if (seedIsRequested) {
            localAvailable = LongMath.saturatedAdd(localAvailable, locallyExtractedAmount);
        }
        long networkAvailable = networkInventory.getOriginalAmount(seed);
        return Math.max(networkAvailable, localAvailable) >= requiredAmount;
    }

    private RecursiveSeed getRecursiveSeed(CraftingSimulationState inv, RecursiveNet recursiveNet, AEKey what,
                                           long locallyExtractedAmount) {
        for (AEKey seed : recursiveNet.inputKeys()) {
            if (recursiveNet.netByKey().get(seed) < 0 || isReserveProtectedMissingSeed(seed)) {
                continue;
            }
            long amount = getRecursiveSeedAmount(seed, recursiveNet.requestIndex());
            if (hasRecursiveSeedAvailability(this.networkInv, inv, seed, amount, locallyExtractedAmount,
                seed.equals(what))) {
                return new RecursiveSeed(seed, amount);
            }
        }
        return null;
    }

    private long getRecursiveSeedAmount(AEKey seed, int requestIndex) {
        if (requestIndex >= 0 && requestIndex < this.processStack.size()) {
            var processStackList2 = this.processStack;
            Object[] processStackElements2 = processStackList2.elements();
            int processStackSize2 = processStackList2.size();
            for (int i = requestIndex; i < processStackSize2; i++) {
                var process = (((CraftingTreeProcess) processStackElements2[i]));
                long amount = process.getInputCount(seed);
                if (amount > 0) {
                    return amount;
                }
            }
        }
        return 1;
    }

    private RecursiveSeed getMissingRecursiveSeed(RecursiveNet recursiveNet, AEKey what) {
        int requestIndex = recursiveNet.requestIndex();
        if (requestIndex >= 0 && requestIndex < this.processStack.size()) {
            for (AEKey seed : recursiveNet.inputKeys()) {
                if (seed.equals(what) || recursiveNet.netByKey().get(seed) < 0 || isReserveProtectedMissingSeed(seed)) {
                    continue;
                }
                return new RecursiveSeed(seed, getRecursiveSeedAmount(seed, requestIndex));
            }
        }
        return null;
    }

    void reportMissingRecursiveRequest(AEKey what, long amount) {
        var net = getRecursiveNet(what);
        var seed = net == null ? null : getMissingRecursiveSeed(net, what);
        if (seed == null) addMissing(what, amount);
        else addRecursiveMissingSeed(seed.what(), seed.amount());
    }

    private void addRecursiveMissingSeed(AEKey what, long amount) {
        if (hasRealSeededRecursiveRequestFor(what)) {
            clearRecursiveMissingSeed(what);
            return;
        }
        if (this.realRecursiveSeeds.contains(what)) {
            clearRecursiveMissingSeed(what);
            return;
        }
        long existing = this.recursiveMissingSeeds.get(what);
        if (existing >= amount) {
            return;
        }

        long delta = amount - existing;
        this.recursiveMissingSeeds.add(what, delta);
    }

    /**
     * Records a seed cut resolved by the graph executor in the shared recursive bookkeeping.
     */
    public void recordGraphRecursiveSeed(AEKey recursiveRoot, AEKey what, long required, long allocated,
                                         long missing, long reserve) {
        if (missing > 0) {
            addRecursiveMissingSeed(what, missing);
        } else if (required > 0 && allocated >= required) {
            clearRecursiveMissingSeed(what);
            this.realSeededRecursiveRequests.add(recursiveRoot);
            this.realRecursiveSeeds.add(what);
            this.realSeededRecursiveKeys.add(what);
        }
        if (reserve > 0) {
            long existing = this.recursiveReserveCandidates.get(what);
            if (existing < reserve) {
                this.recursiveReserveCandidates.add(what, reserve - existing);
            }
        }
    }

    private void clearRecursiveMissingSeed(AEKey what) {
        this.recursiveMissingSeeds.remove(what);
        this.missing.remove(what);
    }

    private void applyRecursiveIngredientReserve(CraftingSimulationState inv) throws InterruptedException {
        if (this.recursiveIngredientReserveAmount <= 0 || this.recursiveReserveCandidates.isEmpty()) {
            return;
        }

        var protectedMissingSeeds = getRecursiveMissingSeedsMarker();
        this.reserveProtectedMissingSeeds = protectedMissingSeeds;
        this.applyingRecursiveIngredientReserve = true;
        try {
            var reserveCandidates = new ObjectArrayList<AEKey>();
            for (var entryIterator12 = KeyCounterOps.fastIterator(this.recursiveReserveCandidates); entryIterator12.hasNext(); ) {
                var entry = entryIterator12.next();
                reserveCandidates.add(entry.getKey());
            }
            var reserveCandidatesList = reserveCandidates;
            Object[] reserveCandidatesElements = reserveCandidatesList.elements();
            int reserveCandidatesSize = reserveCandidatesList.size();
            for (int i = 0; i < reserveCandidatesSize; i++) {
                var what = (((AEKey) reserveCandidatesElements[i]));
                if (protectedMissingSeeds.get(what) > 0) {
                    continue;
                }

                long reservePerBatch = this.recursiveReserveCandidates.get(what);
                if (reservePerBatch <= 0) {
                    continue;
                }

                long targetReserve = Math.min(
                    LongMath.saturatedMultiply(this.recursiveIngredientReserveAmount, reservePerBatch),
                    inv.getOriginalAmount(what));
                if (targetReserve <= 0) {
                    continue;
                }

                long available = inv.getAvailableAmount(what);
                if (available >= targetReserve) {
                    continue;
                }

                long deficit = targetReserve - available;
                if (getCraftingFor(what).isEmpty()) {
                    long returned = inv.returnExtractedForReserve(what, deficit);
                    if (returned > 0) {
                        this.missing.add(what, returned);
                    }
                    continue;
                }

                var branchInv = new ChildCraftingSimulationState(inv);
                var branchMarker = createRecursiveReserveBranchMarker();
                this.recursiveReserveBlockedByMissingSeed = false;
                try {
                    reserveLocalBranch(what, deficit, branchInv);
                    if (this.recursiveReserveBlockedByMissingSeed) {
                        restoreRecursiveReserveBranchMarker(branchMarker);
                        continue;
                    }
                    branchInv.applyDiff(inv);
                    addRecursiveReserveDisplayRequest(what, deficit);
                } catch (CraftBranchFailure failure) {
                    if (this.recursiveReserveBlockedByMissingSeed) {
                        restoreRecursiveReserveBranchMarker(branchMarker);
                        continue;
                    }
                    if (failure.hasExplicitMessageKey()) {
                        throw failure.asCalculationFailure();
                    }
                    restoreRecursiveReserveBranchMarker(branchMarker);
                    this.missing.add(what, deficit);
                } finally {
                    this.recursiveReserveBlockedByMissingSeed = false;
                }
            }
        } finally {
            restoreProtectedRecursiveMissingSeeds(protectedMissingSeeds);
            this.applyingRecursiveIngredientReserve = false;
            this.reserveProtectedMissingSeeds = null;
            this.recursiveReserveBlockedByMissingSeed = false;
        }
    }

    private void reserveLocalBranch(AEKey what, long deficit, ChildCraftingSimulationState branchInv)
        throws InterruptedException, CraftBranchFailure {
        var graph = this.graph;
        var node = graph == null ? null : graph.getNodeFor(what);
        if (node != null && node.getLocalComponentId() >= 0) {
            var component = graph.getTopology().getComponents().get(node.getLocalComponentId());
            recordLocalReplan();
            var componentPlan = previewLocalComponent(component.nodes(), node, deficit, branchInv);
            commitLocalPlanWithBoundaries(componentPlan, branchInv);
            return;
        }
        if (node != null && node.isLocalUnit()) {
            var unitPlan = previewLocalUnit(what, node.getPatternCandidates(), deficit,
                Set.of(what), branchInv);
            commitLocalPlanWithBoundaries(unitPlan, branchInv);
            return;
        }

        var patterns = getCraftingFor(what);
        var unitPlan = previewLocalUnit(what, patterns, deficit, Set.of(what), branchInv);
        commitLocalPlanWithBoundaries(unitPlan, branchInv);
    }

    private RecursiveReserveBranchMarker createRecursiveReserveBranchMarker() {
        return new RecursiveReserveBranchMarker(createCalculationMarker());
    }

    private void restoreRecursiveReserveBranchMarker(RecursiveReserveBranchMarker marker) {
        restoreCalculationMarker(marker.calculationMarker());
    }

    /**
     * Captures calculation-global state which is not part of a {@link ChildCraftingSimulationState} diff.
     */
    public CalculationMarker createCalculationMarker() {
        var recursiveFinalOutputInputs = new ObjectOpenHashSet<>(this.recursiveFinalOutputInputs);
        var recursiveReserveCandidates = new KeyCounter();
        KeyCounterOps.addAll(recursiveReserveCandidates, this.recursiveReserveCandidates);
        KeyCounter reserveProtectedMissingSeeds = null;
        if (this.reserveProtectedMissingSeeds != null) {
            reserveProtectedMissingSeeds = new KeyCounter();
            KeyCounterOps.addAll(reserveProtectedMissingSeeds, this.reserveProtectedMissingSeeds);
        }
        KeyCounter boundary = null;
        if (localBoundaryDemands != null && !localBoundaryDemands.isEmpty()) {
            boundary = new KeyCounter();
            KeyCounterOps.addAll(boundary, localBoundaryDemands);
        }
        return new CalculationMarker(
            boundary, getMissingItemsMarker(),
            getRecursiveMissingSeedsMarker(),
            getRealSeededRecursiveRequestsMarker(),
            getRealRecursiveSeedsMarker(),
            getRealSeededRecursiveKeysMarker(),
            recursiveFinalOutputInputs,
            recursiveReserveCandidates,
            getRecursiveDisplayRequestsMarker(),
            getIntermediateFinalOutputMarker(),
            reserveProtectedMissingSeeds,
            this.missingSuppression,
            this.recursiveMissingSeedSuppression,
            this.applyingRecursiveIngredientReserve,
            this.recursiveReserveBlockedByMissingSeed);
    }

    public void restoreCalculationMarker(CalculationMarker marker) {
        if (localBoundaryDemands != null) {
            localBoundaryDemands.clear();
            if (marker.boundary() != null) KeyCounterOps.addAll(localBoundaryDemands, marker.boundary());
        }
        restoreMissingItemsMarker(marker.missingItems());
        restoreRecursiveMissingSeedsMarker(marker.recursiveMissingSeeds());
        restoreRealSeededRecursiveRequestsMarker(marker.realSeededRecursiveRequests());
        restoreRealRecursiveSeedsMarker(marker.realRecursiveSeeds());
        restoreRealSeededRecursiveKeysMarker(marker.realSeededRecursiveKeys());
        this.recursiveFinalOutputInputs.clear();
        this.recursiveFinalOutputInputs.addAll(marker.recursiveFinalOutputInputs());
        this.recursiveReserveCandidates.clear();
        KeyCounterOps.addAll(this.recursiveReserveCandidates, marker.recursiveReserveCandidates());
        restoreRecursiveDisplayRequestsMarker(marker.recursiveDisplayRequests());
        restoreIntermediateFinalOutputMarker(marker.intermediateFinalOutputAmount());
        if (marker.reserveProtectedMissingSeeds() == null) {
            this.reserveProtectedMissingSeeds = null;
        } else {
            this.reserveProtectedMissingSeeds = new KeyCounter();
            this.reserveProtectedMissingSeeds.addAll(marker.reserveProtectedMissingSeeds());
        }
        this.missingSuppression = marker.missingSuppression();
        this.recursiveMissingSeedSuppression = marker.recursiveMissingSeedSuppression();
        this.applyingRecursiveIngredientReserve = marker.applyingRecursiveIngredientReserve();
        this.recursiveReserveBlockedByMissingSeed = marker.recursiveReserveBlockedByMissingSeed();
    }

    public CalculationDelta createCalculationDelta(CalculationMarker before) {
        var displayRequests = new Reference2LongOpenHashMap<CraftingTreeNode>();
        for (var entry : Reference2LongMaps.fastIterable(this.recursiveDisplayRequests)) {
            long delta = entry.getLongValue() - before.recursiveDisplayRequests().getLong(entry.getKey());
            if (delta > 0) {
                displayRequests.put(entry.getKey(), delta);
            }
        }
        return new CalculationDelta(
            positiveCounterDelta(before.missingItems(), this.missing),
            increasedCounterTargets(before.recursiveMissingSeeds(), this.recursiveMissingSeeds),
            setDelta(before.realSeededRecursiveRequests(), this.realSeededRecursiveRequests),
            removedSet(before.realSeededRecursiveRequests(), this.realSeededRecursiveRequests),
            setDelta(before.realRecursiveSeeds(), this.realRecursiveSeeds),
            removedSet(before.realRecursiveSeeds(), this.realRecursiveSeeds),
            setDelta(before.realSeededRecursiveKeys(), this.realSeededRecursiveKeys),
            removedSet(before.realSeededRecursiveKeys(), this.realSeededRecursiveKeys),
            setDelta(before.recursiveFinalOutputInputs(), this.recursiveFinalOutputInputs),
            removedSet(before.recursiveFinalOutputInputs(), this.recursiveFinalOutputInputs),
            increasedCounterTargets(before.recursiveReserveCandidates(), this.recursiveReserveCandidates),
            displayRequests,
            Math.max(0, this.intermediateFinalOutputAmount - before.intermediateFinalOutputAmount()));
    }

    public void mergeCalculationDelta(CalculationDelta delta) {
        KeyCounterOps.addAll(this.missing, delta.missingItems());
        mergeCounterMaximum(this.recursiveMissingSeeds, delta.recursiveMissingSeeds());
        this.realSeededRecursiveRequests.removeAll(delta.removedRealSeededRecursiveRequests());
        this.realSeededRecursiveRequests.addAll(delta.realSeededRecursiveRequests());
        this.realRecursiveSeeds.removeAll(delta.removedRealRecursiveSeeds());
        this.realRecursiveSeeds.addAll(delta.realRecursiveSeeds());
        this.realSeededRecursiveKeys.removeAll(delta.removedRealSeededRecursiveKeys());
        this.realSeededRecursiveKeys.addAll(delta.realSeededRecursiveKeys());
        this.recursiveFinalOutputInputs.removeAll(delta.removedRecursiveFinalOutputInputs());
        this.recursiveFinalOutputInputs.addAll(delta.recursiveFinalOutputInputs());
        mergeCounterMaximum(this.recursiveReserveCandidates, delta.recursiveReserveCandidates());
        for (var entry : Reference2LongMaps.fastIterable(delta.recursiveDisplayRequests())) {
            addRecursiveDisplayRequest(entry.getKey(), entry.getLongValue());
        }
        addIntermediateFinalOutput(delta.intermediateFinalOutputAmount());
    }

    /**
     * Starts a legacy compatibility unit. Requests outside {@code scope} are exposed as graph boundary demands instead
     * of recursively expanding another legacy subtree.
     */
    public LocalUnitContext enterLocalUnit(Set<AEKey> scope) {
        if (this.localUnitMode) {
            throw new IllegalStateException("Nested local crafting units are not supported");
        }
        boolean memoReplayEnabled = this.memoReplayEnabled;
        this.localOperations = 0;
        this.localOperationLimit = Math.max(100_000L, (long) scope.size() * 4096);
        this.localUnitMode = true;
        this.localUnitScope = Set.copyOf(scope);
        this.localBoundaryDemands = new KeyCounter();
        this.memoReplayEnabled = false;
        return new LocalUnitContext(this, createCalculationMarker(), memoReplayEnabled);
    }

    boolean interceptLocalBoundaryRequest(AEKey what, long amount, CraftingSimulationState inventory) {
        var boundaryDemands = this.localBoundaryDemands;
        if (!this.localUnitMode || this.localUnitScope == null || boundaryDemands == null
            || this.localUnitScope.contains(what)) {
            return false;
        }
        if (amount > 0) {
            boundaryDemands.add(what, amount);
            inventory.insertBoundary(what, amount);
        }
        return true;
    }

    boolean interceptLocalBoundaryAvailability(AEKey what) {
        var boundaryDemands = this.localBoundaryDemands;
        return this.localUnitMode && this.localUnitScope != null && boundaryDemands != null
            && !this.localUnitScope.contains(what);
    }

    boolean isLocalUnitMode() {
        return this.localUnitMode;
    }

    private void commitLocalPlanWithBoundaries(LocalPatternPlan plan,
                                               ChildCraftingSimulationState parent)
        throws CraftBranchFailure {
        var marker = createCalculationMarker();
        var transaction = new ChildCraftingSimulationState(parent);
        try {
            extractLocalBoundaries(plan.boundaryDemands(), transaction);
            plan.commit(this, transaction);
            transaction.applyDiff(parent);
        } catch (RuntimeException | Error failure) {
            restoreCalculationMarker(marker);
            throw failure;
        }
    }

    private void commitLocalPlanWithBoundaries(LocalComponentPlan plan,
                                               ChildCraftingSimulationState parent)
        throws CraftBranchFailure {
        var marker = createCalculationMarker();
        var transaction = new ChildCraftingSimulationState(parent);
        try {
            extractLocalBoundaries(plan.boundaryDemands(), transaction);
            plan.commit(this, transaction);
            transaction.applyDiff(parent);
        } catch (RuntimeException | Error failure) {
            restoreCalculationMarker(marker);
            throw failure;
        }
    }

    private KeyCounter exitLocalUnit() {
        if (!this.localUnitMode || this.localBoundaryDemands == null) {
            throw new IllegalStateException("No local crafting unit is active");
        }
        var result = new KeyCounter();
        KeyCounterOps.addAll(result, this.localBoundaryDemands);
        this.localUnitMode = false;
        this.localUnitScope = null;
        this.localBoundaryDemands = null;
        return result;
    }

    private void restoreLocalUnitDefaults(boolean memoReplayEnabled) {
        this.memoReplayEnabled = memoReplayEnabled;
    }

    private void restoreProtectedRecursiveMissingSeeds(KeyCounter protectedSeeds) {
        for (var entryIterator13 = KeyCounterOps.fastIterator(protectedSeeds); entryIterator13.hasNext(); ) {
            var entry = entryIterator13.next();
            long current = this.recursiveMissingSeeds.get(entry.getKey());
            if (current < entry.getLongValue()) {
                this.recursiveMissingSeeds.add(entry.getKey(), entry.getLongValue() - current);
            }
        }
    }

    private void addRecursiveReserveDisplayRequest(AEKey what, long amount) {
        var tree = this.tree;
        if (tree == null) {
            return;
        }
        var displayNode = tree.findDisplayNodeFor(what);
        if (displayNode != null) {
            addRecursiveDisplayRequest(displayNode, amount);
        }
    }

    private void addRecursiveMissingSeedsToPlan() {
        for (var entryIterator14 = KeyCounterOps.fastIterator(this.recursiveMissingSeeds); entryIterator14.hasNext(); ) {
            var entry = entryIterator14.next();
            if (hasRealSeededRecursiveRequestFor(entry.getKey()) || this.realRecursiveSeeds.contains(entry.getKey())
                || this.realSeededRecursiveKeys.contains(entry.getKey())
                || this.missing.get(entry.getKey()) >= entry.getLongValue()) {
                continue;
            }
            this.missing.add(entry.getKey(), entry.getLongValue());
        }
    }

    private void clearResolvedRecursiveMissingItems(CraftingSimulationState inv) {
        if (this.missing.isEmpty()) return;
        var resolved = new ObjectArrayList<AEKey>();
        var net = new AEKey2LongMap.CheckedOpenHashMap(this.missing.size());
        KeyCounterOps.forEach(this.missing, (key, amount) -> {
            if (this.realSeededRecursiveKeys.contains(key) || this.realRecursiveSeeds.contains(key)
                || hasRealSeededRecursiveRequestFor(key)) {
                resolved.add(key);
            } else if (this.recursiveMissingSeeds.get(key) <= 0) {
                net.put(key, 0);
            }
        });
        inv.addNetCraftedAmounts(net);
        net.forEachEntry((key, amount) -> {
            if (amount >= this.missing.get(key)) resolved.add(key);
        });
        Object[] keys = resolved.elements();
        for (int i = 0, size = resolved.size(); i < size; i++) this.missing.remove((AEKey) keys[i]);
    }

    private boolean hasRealSeededRecursiveRequestFor(AEKey seed) {
        if (isReserveProtectedMissingSeed(seed)) {
            return false;
        }
        for (AEKey recursiveRoot : this.realSeededRecursiveRequests) {
            var recursiveNet = getRecursiveNet(recursiveRoot);
            if (recursiveNet != null && recursiveNet.netByKey().get(seed) >= 0) {
                return true;
            }
        }
        return false;
    }

    private boolean isReserveProtectedMissingSeed(AEKey what) {
        return this.reserveProtectedMissingSeeds != null && this.reserveProtectedMissingSeeds.get(what) > 0;
    }

    private void addRealSeededRecursiveKeys(KeyCounter netByKey) {
        for (var entryIterator16 = KeyCounterOps.fastIterator(netByKey); entryIterator16.hasNext(); ) {
            var entry = entryIterator16.next();
            if (entry.getLongValue() >= 0) {
                var key = entry.getKey();
                if (isReserveProtectedMissingSeed(key)) {
                    continue;
                }
                this.realSeededRecursiveKeys.add(key);
                clearRecursiveMissingSeed(key);
            }
        }
    }

    private void addRecursiveReserveCandidates(RecursiveNet recursiveNet) {
        for (var entryIterator17 = KeyCounterOps.fastIterator(recursiveNet.netByKey()); entryIterator17.hasNext(); ) {
            var entry = entryIterator17.next();
            AEKey key = entry.getKey();
            if (entry.getLongValue() < 0 || isReserveProtectedMissingSeed(key)) {
                continue;
            }

            long reservePerBatch = entry.getLongValue();
            if (reservePerBatch <= 0 && recursiveNet.inputKeys().contains(key)) {
                reservePerBatch = getRecursiveSeedAmount(key, recursiveNet.requestIndex());
            }
            if (reservePerBatch <= 0) {
                continue;
            }

            long existing = this.recursiveReserveCandidates.get(key);
            if (existing < reservePerBatch) {
                this.recursiveReserveCandidates.add(key, reservePerBatch - existing);
            }
        }
    }

    private void expandRecursiveNetClosure(KeyCounter netByKey, @Nullable Collection<AEKey> inputKeys,
                                           Set<IPatternDetails> includedPatterns) {
        // Collect all currently negative keys once, then expand each until it turns positive or has no new pattern.
        // Newly negative keys introduced by an expansion are appended to the queue, so the whole net table is only
        // scanned once instead of on every closure round.
        var pending = new ObjectArrayFIFOQueue<AEKey>();
        var queued = new ObjectOpenHashSet<AEKey>();
        for (var entryIterator18 = KeyCounterOps.fastIterator(netByKey); entryIterator18.hasNext(); ) {
            var entry = entryIterator18.next();
            if (entry.getLongValue() < 0 && queued.add(entry.getKey())) {
                pending.enqueue(entry.getKey());
            }
        }

        while (!pending.isEmpty()) {
            var key = pending.dequeue();
            while (netByKey.get(key) < 0) {
                var patterns = this.getCraftingFor(key);
                IPatternDetails selected = null;
                var patternsList3 = ListTraversal.randomAccess(patterns);
                Object[] patternsElements3 = ListTraversal.elements(patternsList3);
                int patternsSize3 = patternsList3.size();
                for (int j = 0, size = patternsSize3; j < size; j++) {
                    var pattern = ListTraversal.get(patternsList3, patternsElements3, j);
                    if (includedPatterns.add(pattern)) {
                        selected = pattern;
                        break;
                    }
                }
                if (selected == null) {
                    break;
                }
                accumulatePatternNet(netByKey, inputKeys, selected, 1);
                // Only consumed keys can become newly negative. Scanning the accumulated closure here made
                // each recursive analysis quadratic in the size of the entire reachable recipe network.
                for (var input : selected.getInputs()) {
                    var possible = input.getPossibleInputs();
                    if (possible.length == 0) continue;
                    var consumed = possible[0].what();
                    if (netByKey.get(consumed) < 0 && queued.add(consumed)) {
                        pending.enqueue(consumed);
                    }
                }
            }
        }
    }

    private boolean expandRecursiveBatchNet(KeyCounter netByKey, AEKey target, RecursiveUse recursiveUse) {
        for (int guard = 0; guard < 128; guard++) {
            AEKey missingKey = null;
            long missingAmount = 0;
            for (var entryIterator19 = KeyCounterOps.fastIterator(netByKey); entryIterator19.hasNext(); ) {
                var entry = entryIterator19.next();
                if (entry.getLongValue() < 0) {
                    missingKey = entry.getKey();
                    missingAmount = LongMath.saturatedSubtract(0, entry.getLongValue());
                    break;
                }
            }

            if (missingKey == null) {
                return true;
            }

            IPatternDetails selectedPattern = null;
            long outputAmount = 0;
            var candidates = this.getCraftingFor(missingKey);
            var candidatesList2 = ListTraversal.randomAccess(candidates);
            Object[] candidatesElements2 = ListTraversal.elements(candidatesList2);
            int candidatesSize3 = candidatesList2.size();
            for (int i = 0, size = candidatesSize3; i < size; i++) {
                var candidate = ListTraversal.get(candidatesList2, candidatesElements2, i);
                outputAmount = getPatternOutputCount(candidate, missingKey);
                if (outputAmount > 0) {
                    selectedPattern = candidate;
                    break;
                }
            }

            if (selectedPattern == null) {
                return recursiveUse.get() && netByKey.get(target) > 0;
            }

            if (getPatternInputCount(selectedPattern, target) > 0) {
                recursiveUse.set();
            }
            long times = divideCeil(missingAmount, outputAmount);
            accumulatePatternNet(netByKey, selectedPattern, times);
        }

        return false;
    }

    public AEKey getOutput() {
        return output;
    }

    public KeyCounter getMissingItems() {
        return missing;
    }

    public boolean circulatesFinalOutput() {
        if (tree != null || graph == null) return false;
        var root = graph.getRootNode();
        return root != null && root.getCraftTimes() > 0 && graph.getTopology().isCyclic(root)
            && root.getLocalComponentId() < 0;
    }

    public @Nullable CraftingTreeNode getTree() {
        return tree;
    }

    public List<ICraftingProvider> getTemporaryProviders() {
        return temporaryProviders;
    }

    public long getIntermediateFinalOutputAmount() {
        return intermediateFinalOutputAmount;
    }

    public long getRecursiveIngredientReserveAmount() {
        return this.recursiveIngredientReserveAmount;
    }

    public void addIntermediateFinalOutput(long amount) {
        if (amount > 0) this.memoSideEffects++;
        this.intermediateFinalOutputAmount = KeyAmounts.add(this.output, this.intermediateFinalOutputAmount, amount);
    }

    void addRecursiveIntermediateFinalOutput(long amount) {
        if (amount > 0) this.memoSideEffects++;
        this.intermediateFinalOutputAmount = KeyAmounts.add(this.output, this.intermediateFinalOutputAmount, amount);
    }

    void addRecursiveFinalOutputInput(AEKey what) {
        this.recursiveFinalOutputInputs.add(what);
    }

    void addRecursiveDisplayRequest(CraftingTreeNode node, long amount) {
        long oldValue = this.recursiveDisplayRequests.addTo(node, amount);
        long newValue = oldValue + amount;
        if (newValue < oldValue) {
            this.recursiveDisplayRequests.put(node, Long.MAX_VALUE);
        }
    }

    long getRecursiveDisplayRequest(CraftingTreeNode node) {
        return this.recursiveDisplayRequests.getOrDefault(node, 0L);
    }

    Reference2LongMap<CraftingTreeNode> getRecursiveDisplayRequestsMarker() {
        return new Reference2LongOpenHashMap<>(this.recursiveDisplayRequests);
    }

    void restoreRecursiveDisplayRequestsMarker(Reference2LongMap<CraftingTreeNode> marker) {
        this.recursiveDisplayRequests.clear();
        this.recursiveDisplayRequests.putAll(marker);
    }

    Reference2LongMap<CraftingTreeNode> getRecursiveDisplayRequestsDelta(
        Reference2LongMap<CraftingTreeNode> marker) {
        var delta = new Reference2LongOpenHashMap<CraftingTreeNode>();
        for (var entry : Reference2LongMaps.fastIterable(this.recursiveDisplayRequests)) {
            long valueDelta = entry.getLongValue() - marker.getOrDefault(entry.getKey(), 0L);
            if (valueDelta > 0) {
                delta.put(entry.getKey(), valueDelta);
            }
        }
        return delta;
    }

    void addRecursiveDisplayRequests(Reference2LongMap<CraftingTreeNode> delta) {
        for (var entry : Reference2LongMaps.fastIterable(delta)) {
            addRecursiveDisplayRequest(entry.getKey(), entry.getLongValue());
        }
    }

    boolean isRecursiveFinalOutputInput(AEKey what) {
        return this.recursiveFinalOutputInputs.contains(what);
    }

    void addIntermediateFinalOutputInput(AEKey what, long amount) {
        if (what.equals(this.output)) {
            addIntermediateFinalOutput(amount);
        }
    }

    long getIntermediateFinalOutputMarker() {
        return this.intermediateFinalOutputAmount;
    }

    void restoreIntermediateFinalOutputMarker(long marker) {
        this.intermediateFinalOutputAmount = marker;
    }

    KeyCounter getRecursiveMissingSeedsMarker() {
        var marker = new KeyCounter();
        KeyCounterOps.addAll(marker, this.recursiveMissingSeeds);
        return marker;
    }

    void restoreRecursiveMissingSeedsMarker(KeyCounter marker) {
        this.recursiveMissingSeeds.clear();
        KeyCounterOps.addAll(this.recursiveMissingSeeds, marker);
    }

    Set<AEKey> getRealSeededRecursiveRequestsMarker() {
        return new ObjectOpenHashSet<>(this.realSeededRecursiveRequests);
    }

    void restoreRealSeededRecursiveRequestsMarker(Set<AEKey> marker) {
        this.realSeededRecursiveRequests.clear();
        this.realSeededRecursiveRequests.addAll(marker);
    }

    void addRealSeededRecursiveRequests(Collection<AEKey> requests) {
        this.realSeededRecursiveRequests.addAll(requests);
    }

    Set<AEKey> getRealRecursiveSeedsMarker() {
        return new ObjectOpenHashSet<>(this.realRecursiveSeeds);
    }

    void restoreRealRecursiveSeedsMarker(Set<AEKey> marker) {
        this.realRecursiveSeeds.clear();
        this.realRecursiveSeeds.addAll(marker);
    }

    void addRealRecursiveSeeds(Collection<AEKey> seeds) {
        for (AEKey seed : seeds) {
            if (!isReserveProtectedMissingSeed(seed)) {
                this.realRecursiveSeeds.add(seed);
            }
        }
    }

    Set<AEKey> getRealSeededRecursiveKeysMarker() {
        return new ObjectOpenHashSet<>(this.realSeededRecursiveKeys);
    }

    void restoreRealSeededRecursiveKeysMarker(Set<AEKey> marker) {
        this.realSeededRecursiveKeys.clear();
        this.realSeededRecursiveKeys.addAll(marker);
    }

    void addRealSeededRecursiveKeys(Collection<AEKey> keys) {
        for (AEKey key : keys) {
            if (!isReserveProtectedMissingSeed(key)) {
                this.realSeededRecursiveKeys.add(key);
            }
        }
    }

    void applyRecursiveMissingSeedPreview(KeyCounter clearedSeeds, KeyCounter addedSeeds) {
        for (var entryIterator20 = KeyCounterOps.fastIterator(clearedSeeds); entryIterator20.hasNext(); ) {
            var entry = entryIterator20.next();
            if (!isReserveProtectedMissingSeed(entry.getKey())) {
                clearRecursiveMissingSeed(entry.getKey());
            }
        }
        KeyCounterOps.addAll(this.recursiveMissingSeeds, addedSeeds);
    }

    KeyCounter getMissingItemsMarker() {
        var marker = new KeyCounter();
        KeyCounterOps.addAll(marker, this.missing);
        return marker;
    }

    void restoreMissingItemsMarker(KeyCounter marker) {
        this.missing.clear();
        KeyCounterOps.addAll(this.missing, marker);
    }

    Level getLevel() {
        return this.level;
    }

    /**
     * returns true if this needs more simulation.
     *
     * @param micros microseconds of simulation
     * @return true if this needs more simulation
     */
    public boolean simulateFor(int micros) {
        this.time = micros;

        synchronized (this.monitor) {
            if (this.done) {
                return false;
            }

            this.watch.reset();
            this.watch.start();
            this.running = true;
            invalidateMachineLocationCaches();

            AELog.craftingDebug("main thread is now going to sleep");

            this.monitor.notify();

            while (this.running) {
                try {
                    this.monitor.wait();
                } catch (InterruptedException ignored) {
                }
            }

            AELog.craftingDebug("main thread is now active");
        }

        return true;
    }

    private void logCraftingJob(ICraftingPlan plan) {
        if (AELog.isCraftingLogEnabled()) {
            StringBuilder message = new StringBuilder();
            message.append("ImprovedCraftingCalculation issued by %s requesting [%dx%s] breakdown:\n".formatted(
                getActionSourceName(), this.requestedAmount, this.output));
            var attemptsList = ListTraversal.randomAccess(this.attempts);
            Object[] attemptsElements = ListTraversal.elements(attemptsList);
            int attemptsSize = attemptsList.size();
            for (int i = 0; i < attemptsSize; i++) {
                var attempt = ListTraversal.get(attemptsList, attemptsElements, i);
                message.append(" - %s in %d ms\n".formatted(
                    attempt.description(), attempt.stopwatch().elapsed(TimeUnit.MILLISECONDS)));
            }
            message.append(" - final plan: %d (%d bytes)".formatted(plan.finalOutput().amount(), plan.bytes()));

            if (unavailableReasons != null) {
                for (var key : plan.missingItems().keySet()) {
                    var reason = unavailableReason(key);
                    if (reason != null) message.append("\n - unavailable: ").append(reason.getMessage());
                }
            }
            AELog.crafting(message.toString());
        }
    }

    private String getActionSourceName() {
        if (this.simRequester == null) {
            return "[metadata replay]";
        }
        var actionSource = this.simRequester.getActionSource();
        if (actionSource != null && actionSource.player().isPresent()) {
            var player = actionSource.player().get();
            return player.toString();
        }
        if (actionSource != null && actionSource.machine().isPresent()) {
            var machineSource = actionSource.machine().get();
            var actionableNode = machineSource.getActionableNode();
            return actionableNode != null ? actionableNode.toString() : machineSource.toString();
        }
        return "[unknown source]";
    }

    public boolean hasMultiplePaths() {
        var tree = this.tree;
        if (tree != null) {
            return tree.hasMultiplePaths();
        }
        return graph != null && graph.hasMultiplePaths();
    }

    int getTreeDepth() {
        var tree = this.tree;
        return tree == null ? getMaxRequestDepth() : tree.getDepth();
    }

    long getTreeNodeCount() {
        var tree = this.tree;
        if (tree != null) {
            return tree.getNodeCount();
        }
        var graph = this.graph;
        return graph == null ? 0 : graph.getNodeCount();
    }

    long getPatternNodeCount() {
        var tree = this.tree;
        if (tree != null) {
            return tree.getPatternNodeCount();
        }
        long result = 0;
        var graph = this.graph;
        if (graph != null) {
            var nodeList8 = ListTraversal.randomAccess(graph.getAllNodes());
            Object[] nodeElements8 = ListTraversal.elements(nodeList8);
            for (int nodeIndex9 = 0, nodeCount8 = nodeList8.size(); nodeIndex9 < nodeCount8; nodeIndex9++) {
                var node = ListTraversal.get(nodeList8, nodeElements8, nodeIndex9);
                if (node.getPattern() != null) {
                    result++;
                }
            }
        }
        return result;
    }

    int getMaxRequestDepth() {
        return this.maxRequestDepth;
    }

    public boolean isPerformanceTrackingEnabled() {
        return this.performanceListener.isEnabled();
    }

    public void recordPerformanceStage(String name, long nanos) {
        if (this.performanceListener.isEnabled()) {
            this.performanceListener.stage(name, nanos);
        }
    }

    void recordPerformanceSelfStage(String name, long nanos) {
        if (this.performanceListener.isEnabled()) {
            this.performanceListener.selfStage(name, nanos);
        }
    }

    public void recordPerformanceCount(String name, long amount) {
        if (this.performanceListener.isEnabled()) {
            this.performanceListener.count(name, amount);
        }
    }

    private void finishPerformanceListener(long nanos) {
        if (this.performanceListener.isEnabled()) {
            this.performanceListener.finish(nanos, this);
        }
    }

    <T> T timed(String name, InterruptibleSupplier<T> supplier) throws InterruptedException {
        if (!this.performanceListener.isEnabled()) {
            return supplier.get();
        }
        long start = System.nanoTime();
        this.timingStack.add(new TimingFrame());
        try {
            return supplier.get();
        } finally {
            long total = System.nanoTime() - start;
            var frame = this.timingStack.removeLast();
            if (!this.timingStack.isEmpty()) {
                this.timingStack.getLast().childNanos += total;
            }
            recordPerformanceStage(name, total);
            recordPerformanceSelfStage(name, Math.max(0, total - frame.childNanos));
        }
    }

    void runTimedCrafting(String name, CraftingRunnable runnable)
        throws InterruptedException, CraftBranchFailure {
        if (!this.performanceListener.isEnabled()) {
            runnable.run();
            return;
        }
        long start = System.nanoTime();
        this.timingStack.add(new TimingFrame());
        try {
            runnable.run();
        } finally {
            long total = System.nanoTime() - start;
            var frame = this.timingStack.removeLast();
            if (!this.timingStack.isEmpty()) {
                this.timingStack.getLast().childNanos += total;
            }
            recordPerformanceStage(name, total);
            recordPerformanceSelfStage(name, Math.max(0, total - frame.childNanos));
        }
    }

    @Nullable CraftingExecutionCache executionCache() {
        if (this.memoCache == null) return null;
        return (CraftingExecutionCache) this.memoCache.asMap().computeIfAbsent(
            CraftingExecutionCache.CACHE_KEY, ignored -> new CraftingExecutionCache());
    }

    Object executionSession() {
        return this.graphCacheGeneration; }

    boolean isMemoRecording() {
        return this.memoCache != null && this.memoReplayEnabled;
    }

    long memoSideEffects() {
        return this.memoSideEffects;
    }

    @Nullable
    MemoResult getMemoResult(MemoKey key) {
        return (MemoResult) this.memoCache.getIfPresent(key);
    }

    void putMemoResult(MemoKey key, MemoResult result) {
        this.memoCache.put(key, result);
    }

    @FunctionalInterface
    public interface InterruptiblePauseCallback {
        void pause() throws InterruptedException;
    }

    @FunctionalInterface
    interface InterruptibleSupplier<T> {
        T get() throws InterruptedException;
    }

    @FunctionalInterface
    interface CraftingRunnable {
        void run() throws InterruptedException, CraftBranchFailure;
    }

    public static final class LocalUnitContext implements AutoCloseable {
        private final ImprovedCraftingCalculation calculation;
        private final CalculationMarker marker;
        private final boolean memoReplayEnabled;
        private boolean closed;

        private LocalUnitContext(ImprovedCraftingCalculation calculation, CalculationMarker marker,
                                 boolean memoReplayEnabled) {
            this.calculation = calculation;
            this.marker = marker;
            this.memoReplayEnabled = memoReplayEnabled;
        }

        public KeyCounter finish() {
            if (this.closed) {
                throw new IllegalStateException("Local crafting unit is already closed");
            }
            this.closed = true;
            var demands = this.calculation.exitLocalUnit();
            this.calculation.restoreLocalUnitDefaults(this.memoReplayEnabled);
            return demands;
        }

        public KeyCounter boundaryDemands() {
            if (this.closed || this.calculation.localBoundaryDemands == null) {
                throw new IllegalStateException("Local crafting unit is already closed");
            }
            var result = new KeyCounter();
            KeyCounterOps.addAll(result, this.calculation.localBoundaryDemands);
            return result;
        }

        public KeyCounter missingDelta() {
            if (this.closed) throw new IllegalStateException("Local crafting unit is already closed");
            var result = new KeyCounter();
            for (var entryIterator21 = KeyCounterOps.fastIterator(this.calculation.missing); entryIterator21.hasNext(); ) {
                var entry = entryIterator21.next();
                long delta = entry.getLongValue() - this.marker.missingItems().get(entry.getKey());
                if (delta > 0) result.add(entry.getKey(), delta);
            }
            return result;
        }

        public CalculationDelta calculationDelta() {
            if (this.closed) throw new IllegalStateException("Local crafting unit is already closed");
            return this.calculation.createCalculationDelta(this.marker);
        }

        public void rollback() {
            if (this.closed) {
                throw new IllegalStateException("Local crafting unit is already closed");
            }
            this.closed = true;
            this.calculation.exitLocalUnit();
            this.calculation.restoreCalculationMarker(this.marker);
            this.calculation.restoreLocalUnitDefaults(this.memoReplayEnabled);
        }

        @Override
        public void close() {
            if (!this.closed) {
                rollback();
            }
        }
    }

    private record CraftAttempt(String description, Stopwatch stopwatch) {
    }

    record RecursiveSeed(AEKey what, long amount) {
    }

    private static final class RecursiveNetKey {
        private AEKey what;
        private int requestIndex;
        private ObjectArrayList<CraftingTreeProcess> liveProcesses;
        private CraftingTreeProcess[] frozenProcesses;
        private int processOffset;
        private int processCount;
        private int hashCode;

        private RecursiveNetKey() {
        }

        private static RecursiveNetKey mutableProbe() {
            return new RecursiveNetKey();
        }

        private static int getProcessIdentityHash(CraftingTreeProcess[] processes) {
            int result = 0;
            for (CraftingTreeProcess process : processes) {
                result = 31 * result + System.identityHashCode(process);
            }
            return result;
        }

        private static int computeHashCode(AEKey what, int requestIndex, int processCount, int processHash) {
            int result = what.hashCode();
            result = 31 * result + requestIndex;
            result = 31 * result + processCount;
            return 31 * result + processHash;
        }

        private void reset(AEKey what, int requestIndex, ObjectArrayList<CraftingTreeProcess> processes,
                           int processOffset, int processCount, int processHash) {
            this.what = what;
            this.requestIndex = requestIndex;
            this.liveProcesses = processes;
            this.processOffset = processOffset;
            this.processCount = processCount;
            this.hashCode = computeHashCode(what, requestIndex, processCount, processHash);
        }

        private RecursiveNetKey freeze(ObjectPool<RecursiveNetKey> pool) {
            var processes = new CraftingTreeProcess[this.processCount];
            for (int i = 0; i < this.processCount; i++) {
                processes[i] = processAt(i);
            }
            var key = pool.acquire();
            key.what = this.what;
            key.requestIndex = this.requestIndex;
            key.frozenProcesses = processes;
            key.liveProcesses = null;
            key.processOffset = 0;
            key.processCount = processes.length;
            key.hashCode = computeHashCode(this.what, this.requestIndex, this.processCount,
                getProcessIdentityHash(processes));
            return key;
        }

        private AEKey what() {
            return this.what;
        }

        private int requestIndex() {
            return this.requestIndex;
        }

        private int processCount() {
            return this.processCount;
        }

        private CraftingTreeProcess processAt(int index) {
            if (this.frozenProcesses != null) {
                return this.frozenProcesses[index];
            }
            return this.liveProcesses.get(this.processOffset + index);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof RecursiveNetKey other)
                || this.hashCode != other.hashCode
                || this.requestIndex != other.requestIndex
                || this.processCount != other.processCount
                || !this.what.equals(other.what)) {
                return false;
            }
            for (int i = 0; i < this.processCount; i++) {
                if (this.processAt(i) != other.processAt(i)) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public int hashCode() {
            return this.hashCode;
        }
    }

    private record RecursiveNet(int requestIndex, KeyCounter netByKey, Collection<AEKey> inputKeys,
                                boolean canResolve) {
    }

    private record RecursiveResolution(RecursiveSeed seed, boolean missingSeeds, RecursiveSeed missingSeed) {
    }

    public record CalculationMarker(@Nullable KeyCounter boundary, KeyCounter missingItems,
                                    KeyCounter recursiveMissingSeeds,
                                    Set<AEKey> realSeededRecursiveRequests,
                                    Set<AEKey> realRecursiveSeeds,
                                    Set<AEKey> realSeededRecursiveKeys,
                                    Set<AEKey> recursiveFinalOutputInputs,
                                    KeyCounter recursiveReserveCandidates,
                                    Reference2LongMap<CraftingTreeNode> recursiveDisplayRequests,
                                    long intermediateFinalOutputAmount,
                                    @Nullable KeyCounter reserveProtectedMissingSeeds,
                                    int missingSuppression,
                                    int recursiveMissingSeedSuppression,
                                    boolean applyingRecursiveIngredientReserve,
                                    boolean recursiveReserveBlockedByMissingSeed) {
    }

    public record CalculationDelta(KeyCounter missingItems,
                                   KeyCounter recursiveMissingSeeds,
                                   Set<AEKey> realSeededRecursiveRequests,
                                   Set<AEKey> removedRealSeededRecursiveRequests,
                                   Set<AEKey> realRecursiveSeeds,
                                   Set<AEKey> removedRealRecursiveSeeds,
                                   Set<AEKey> realSeededRecursiveKeys,
                                   Set<AEKey> removedRealSeededRecursiveKeys,
                                   Set<AEKey> recursiveFinalOutputInputs,
                                   Set<AEKey> removedRecursiveFinalOutputInputs,
                                   KeyCounter recursiveReserveCandidates,
                                   Reference2LongMap<CraftingTreeNode> recursiveDisplayRequests,
                                   long intermediateFinalOutputAmount) {
        public CalculationDelta(KeyCounter missingItems, KeyCounter recursiveMissingSeeds,
                                Set<AEKey> realSeededRecursiveRequests, Set<AEKey> realRecursiveSeeds,
                                Set<AEKey> realSeededRecursiveKeys, Set<AEKey> recursiveFinalOutputInputs,
                                KeyCounter recursiveReserveCandidates,
                                Reference2LongMap<CraftingTreeNode> recursiveDisplayRequests,
                                long intermediateFinalOutputAmount) {
            this(missingItems, recursiveMissingSeeds,
                realSeededRecursiveRequests, Set.of(), realRecursiveSeeds, Set.of(),
                realSeededRecursiveKeys, Set.of(), recursiveFinalOutputInputs, Set.of(),
                recursiveReserveCandidates, recursiveDisplayRequests, intermediateFinalOutputAmount);
        }
    }

    private record RecursiveReserveBranchMarker(CalculationMarker calculationMarker) {
    }

    public record RecursivePatternBatch(long rootTimes, long netOutput) {
    }

    private static final class RecursiveUse {
        private boolean aBoolean;

        private RecursiveUse(boolean aBoolean) {
            this.aBoolean = aBoolean;
        }

        private boolean get() {
            return this.aBoolean;
        }

        private void set() {
            this.aBoolean = true;
        }
    }

    private static final class TimingFrame {
        private long childNanos;
    }

    record MemoKey(AEKey finalOutput, AEKey material, @Nullable IPatternDetails.IInput slot,
                   long templateAmount, boolean pseudoInputs, boolean root) {
    }

    record MemoResult(CraftingSimulationDiff diff,
                      CraftingSimulationState.InventorySnapshot reads, KeyCounter containers, long amount) {
        boolean isApplicable(CraftingSimulationState inventory, long requested) {
            return requested == amount && reads.matches(inventory);
        }
    }

    private static final class ObjectPool<T> {
        private final ObjectArrayList<T> pool = new ObjectArrayList<>();
        private final Supplier<T> factory;
        private final int maxRetained;

        ObjectPool(Supplier<T> factory, int maxRetained) {
            this.factory = factory;
            this.maxRetained = maxRetained;
        }

        T acquire() {
            if (!pool.isEmpty()) {
                return pool.removeLast();
            }
            return factory.get();
        }

        void release(T obj) {
            if (pool.size() < maxRetained) pool.add(obj);
        }
    }

}
