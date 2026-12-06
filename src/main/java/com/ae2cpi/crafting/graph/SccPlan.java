package com.ae2cpi.crafting.graph;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.crafting.KeyAmounts;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import it.unimi.dsi.fastutil.objects.Reference2LongMaps;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;

/**
 * Immutable SCC planning result. A local plan is intentionally component scoped.
 */
public final class SccPlan {
    public record SeedLedger(long required, long allocated, long missing, long reserve) {
        public SeedLedger {
            if (required < 0 || allocated < 0 || missing < 0 || reserve < 0) {
                throw new IllegalArgumentException("SCC seed ledger values must be non-negative");
            }
        }
    }

    private final int componentId;
    private final boolean local;
    private final boolean ring;
    private final List<CraftingGraphNode> nodes;
    private final Reference2LongMap<CraftingGraphNode> craftTimes;
    private final Reference2LongMap<CraftingGraphNode> plannedOutput;
    private final Reference2ObjectMap<CraftingGraphEdge, SeedLedger> seeds;
    private final KeyCounter boundaryDemands;
    private final @Nullable Reference2LongMap<CraftingGraphNode> takenByCycle;

    private SccPlan(int componentId, boolean local, List<CraftingGraphNode> nodes,
                    Reference2LongMap<CraftingGraphNode> craftTimes,
                    Reference2LongMap<CraftingGraphNode> plannedOutput,
                    Reference2ObjectMap<CraftingGraphEdge, SeedLedger> seeds, KeyCounter boundaryDemands) {
        this(componentId, local, false, nodes, craftTimes, plannedOutput, seeds, boundaryDemands);
    }

    private SccPlan(int componentId, boolean local, boolean ring, List<CraftingGraphNode> nodes,
                    Reference2LongMap<CraftingGraphNode> craftTimes,
                    Reference2LongMap<CraftingGraphNode> plannedOutput,
                    Reference2ObjectMap<CraftingGraphEdge, SeedLedger> seeds, KeyCounter boundaryDemands) {
        this(componentId, local, ring, nodes, craftTimes, plannedOutput, seeds, boundaryDemands, null);
    }

    private SccPlan(int componentId, boolean local, boolean ring, List<CraftingGraphNode> nodes,
                    Reference2LongMap<CraftingGraphNode> craftTimes,
                    Reference2LongMap<CraftingGraphNode> plannedOutput,
                    Reference2ObjectMap<CraftingGraphEdge, SeedLedger> seeds, KeyCounter boundaryDemands,
                    @Nullable Reference2LongMap<CraftingGraphNode> takenByCycle) {
        this.takenByCycle = takenByCycle == null ? null : Reference2LongMaps.unmodifiable(takenByCycle);
        this.componentId = componentId;
        this.local = local;
        this.ring = ring;
        // The node list is always the frozen component list from the topology; wrapping avoids a redundant copy.
        this.nodes = Collections.unmodifiableList(nodes);
        this.craftTimes = Reference2LongMaps.unmodifiable(craftTimes);
        this.plannedOutput = Reference2LongMaps.unmodifiable(plannedOutput);
        this.seeds = Reference2ObjectMaps.unmodifiable(seeds);
        var boundary = new KeyCounter();
        KeyCounterOps.addAll(boundary, boundaryDemands);
        this.boundaryDemands = boundary;
    }

    public static SccPlan nativePlan(int componentId, List<CraftingGraphNode> nodes,
                                     Reference2LongMap<CraftingGraphNode> craftTimes,
                                     Reference2LongMap<CraftingGraphNode> plannedOutput,
                                     Reference2ObjectMap<CraftingGraphEdge, SeedLedger> seeds) {
        return new SccPlan(componentId, false, nodes, craftTimes, plannedOutput, seeds, new KeyCounter());
    }

    /**
     * A ring planned natively, see DemandPropagation#solveRing.
     *
     */
    public static SccPlan ringPlan(int componentId, List<CraftingGraphNode> nodes,
                                   Reference2LongMap<CraftingGraphNode> craftTimes,
                                   Reference2LongMap<CraftingGraphNode> plannedOutput,
                                   Reference2ObjectMap<CraftingGraphEdge, SeedLedger> seeds) {
        return new SccPlan(componentId, false, true, nodes, craftTimes, plannedOutput, seeds, new KeyCounter());
    }

    /**
     * A fixed component accounts separately for output consumed across a backward dependency.
     */
    public static SccPlan ringPlan(int componentId, List<CraftingGraphNode> nodes,
                                   Reference2LongMap<CraftingGraphNode> craftTimes,
                                   Reference2LongMap<CraftingGraphNode> plannedOutput,
                                   Reference2ObjectMap<CraftingGraphEdge, SeedLedger> seeds,
                                   Reference2LongMap<CraftingGraphNode> takenByCycle) {
        return new SccPlan(componentId, false, true, nodes, craftTimes, plannedOutput, seeds,
            new KeyCounter(), takenByCycle);
    }

    public static SccPlan localPlan(int componentId, List<CraftingGraphNode> nodes,
                                    KeyCounter boundaryDemands,
                                    ImprovedCraftingCalculation.CalculationDelta delta) {
        var seeds = new Reference2ObjectLinkedOpenHashMap<CraftingGraphEdge, SeedLedger>();
        var assignedKeys = new ObjectOpenHashSet<AEKey>();
        var nodeList = ListTraversal.randomAccess(nodes);
        Object[] nodeElements = ListTraversal.elements(nodeList);
        for (int nodeIndex = 0, nodeCount = nodeList.size(); nodeIndex < nodeCount; nodeIndex++) {
            var node = ListTraversal.get(nodeList, nodeElements, nodeIndex);
            var edgeList = ListTraversal.randomAccess(node.getInputs());
            Object[] edgeElements = ListTraversal.elements(edgeList);
            for (int edgeIndex = 0, edgeCount = edgeList.size(); edgeIndex < edgeCount; edgeIndex++) {
                var edge = ListTraversal.get(edgeList, edgeElements, edgeIndex);
                if (edge.producer() == null || !nodes.contains(edge.producer())) continue;
                var key = edge.inputKey();
                if (assignedKeys.contains(key)) continue;
                long missing = delta.recursiveMissingSeeds().get(key);
                long reserve = delta.recursiveReserveCandidates().get(key);
                boolean allocatedSeed = delta.realRecursiveSeeds().contains(key);
                if (missing <= 0 && reserve <= 0 && !allocatedSeed) continue;
                long allocated = allocatedSeed ? edge.amountPerCraft() : 0;
                long required = KeyAmounts.add(key, allocated, missing);
                seeds.put(edge, new SeedLedger(required, allocated, missing, reserve));
                assignedKeys.add(key);
            }
        }
        var result = new SccPlan(componentId, true, nodes, emptyLongMap(), emptyLongMap(), seeds, boundaryDemands);
        result.restorePlanning();
        return result;
    }

    public boolean fixedComponent() {
        return takenByCycle != null;
    }

    public static SccPlan localPlan(int componentId, List<CraftingGraphNode> nodes,
                                    KeyCounter boundaryDemands) {
        return new SccPlan(componentId, true, nodes, emptyLongMap(), emptyLongMap(),
            Reference2ObjectMaps.emptyMap(), boundaryDemands);
    }

    public long takenByCycle(CraftingGraphNode node) {
        return takenByCycle == null ? 0 : takenByCycle.getLong(node);
    }

    private static Reference2LongMap<CraftingGraphNode> emptyLongMap() {
        var result = new Reference2LongOpenHashMap<CraftingGraphNode>();
        result.defaultReturnValue(0);
        return Reference2LongMaps.unmodifiable(result);
    }

    public int componentId() {
        return componentId;
    }

    public boolean local() {
        return local;
    }

    public boolean ring() {
        return ring;
    }

    public List<CraftingGraphNode> nodes() {
        return nodes;
    }

    public long craftTimes(CraftingGraphNode node) {
        return craftTimes.getLong(node);
    }

    public long plannedOutput(CraftingGraphNode node) {
        return plannedOutput.getLong(node);
    }

    public KeyCounter boundaryDemands() {
        var copy = new KeyCounter();
        KeyCounterOps.addAll(copy, boundaryDemands);
        return copy;
    }

    public void restorePlanning() {
        var nodeList2 = ListTraversal.randomAccess(nodes);
        Object[] nodeElements2 = ListTraversal.elements(nodeList2);
        for (int nodeIndex2 = 0, nodeCount2 = nodeList2.size(); nodeIndex2 < nodeCount2; nodeIndex2++) {
            var node = ListTraversal.get(nodeList2, nodeElements2, nodeIndex2);
            var edgeList2 = ListTraversal.randomAccess(node.getInputs());
            Object[] edgeElements2 = ListTraversal.elements(edgeList2);
            for (int edgeIndex2 = 0, edgeCount2 = edgeList2.size(); edgeIndex2 < edgeCount2; edgeIndex2++) {
                var edge = ListTraversal.get(edgeList2, edgeElements2, edgeIndex2);
                var seed = seeds.get(edge);
                if (seed == null) continue;
                edge.markCycleCut(seed.required());
                edge.recordSeedResult(seed.allocated(), seed.missing());
                edge.setReserveDemand(seed.reserve());
            }
        }
    }
}
