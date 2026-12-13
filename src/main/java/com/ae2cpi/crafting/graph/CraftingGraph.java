package com.ae2cpi.crafting.graph;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectList;
import it.unimi.dsi.fastutil.objects.ObjectLists;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import it.unimi.dsi.fastutil.objects.ObjectSets;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

public class CraftingGraph {
    private final Object2ObjectMap<NodeKey, CraftingGraphNode> nodes = new Object2ObjectOpenHashMap<>();
    private final ObjectList<CraftingGraphNode> nodesInCreationOrder = new ObjectArrayList<>();
    private final List<CraftingGraphNode> allNodes = ObjectLists.unmodifiable(nodesInCreationOrder);
    private final ObjectOpenHashSet<AEKey> cyclicKeys = new ObjectOpenHashSet<>();
    private final Int2ObjectMap<LocalComponentPlan> localComponentPlans = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectMap<SccPlan> sccPlans = new Int2ObjectOpenHashMap<>();
    private final Reference2ObjectMap<CraftingGraphNode, LocalPatternPlan> localUnitPlans =
        new Reference2ObjectOpenHashMap<>();
    private CraftingGraphNode rootNode;
    private CraftingGraphTopology topology;
    private Object2ObjectMap<AEKey, CraftingGraphNode> nodeByWhat;
    private boolean alternatives;
    private boolean multiplePaths;
    private boolean compilationChecked;
    private @Nullable CompiledCraftingGraph compiled;
    private @Nullable ObjectArrayList<IMolecularAssemblerSupportedPattern> fixedAssemblers;
    private ObjectSet<AEKey> snapshotKeys;

    @Nullable
    public CraftingGraphNode getNode(NodeKey key) {
        return nodes.get(key);
    }

    public void putNode(NodeKey key, CraftingGraphNode node) {
        if (nodes.containsKey(key)) {
            return;
        }
        node.assignOrdinal(nodesInCreationOrder.size());
        nodes.put(key, node);
        nodesInCreationOrder.add(node);
        if (!node.isLocalUnit() && node.getPattern() instanceof IMolecularAssemblerSupportedPattern assembler) {
            if (fixedAssemblers == null) fixedAssemblers = new ObjectArrayList<>();
            fixedAssemblers.add(assembler);
        }
        if (node.getPatternCandidates().size() > 1) multiplePaths = true;
        invalidateTopology();
    }

    void invalidateTopology() {
        compilationChecked = false;
        compiled = null;
        topology = null;
        cyclicKeys.clear();
        nodeByWhat = null;
        snapshotKeys = null;
    }

    /** A recipe callback can change without a provider revision, invalidating a native node's fixed flow. */
    public boolean fixedAssemblersStillValid(ImprovedCraftingCalculation calculation) throws InterruptedException {
        if (fixedAssemblers == null) return true;
        Object[] patterns = fixedAssemblers.elements();
        for (int i = 0, size = fixedAssemblers.size(); i < size; i++) {
            calculation.handlePausing();
            if (!calculation.hasFixedAssemblerResult((IMolecularAssemblerSupportedPattern) patterns[i])) return false;
        }
        return true;
    }

    public boolean hasMultiplePaths() {
        return multiplePaths;
    }

    public @Nullable CompiledCraftingGraph compiled() {
        if (!compilationChecked) {
            compiled = CompiledCraftingGraph.compile(this);
            compilationChecked = true;
        }
        return compiled;
    }

    public List<CraftingGraphNode> getAllNodes() {
        return allNodes;
    }

    public int getNodeCount() {
        return nodes.size();
    }

    public int getEdgeCount() {
        return getTopology().edgeCount();
    }

    @Nullable
    public CraftingGraphNode getRootNode() {
        return rootNode;
    }

    public void setRootNode(CraftingGraphNode rootNode) {
        this.rootNode = rootNode;
        compilationChecked = false;
    }

    public synchronized ObjectSet<AEKey> getSnapshotKeys() {
        if (snapshotKeys == null) {
            var keys = new ObjectOpenHashSet<AEKey>();
            var nodeList = ListTraversal.randomAccess(nodesInCreationOrder);
            Object[] nodeElements = ListTraversal.elements(nodeList);
            for (int nodeIndex = 0, nodeCount = nodeList.size(); nodeIndex < nodeCount; nodeIndex++) {
                var node = ListTraversal.get(nodeList, nodeElements, nodeIndex);
                keys.add(node.getWhat());
                var edgeList = ListTraversal.randomAccess(node.getInputs());
                Object[] edgeElements = ListTraversal.elements(edgeList);
                for (int edgeIndex = 0, edgeCount2 = edgeList.size(); edgeIndex < edgeCount2; edgeIndex++) {
                    var edge = ListTraversal.get(edgeList, edgeElements, edgeIndex);
                    keys.add(edge.inputKey());
                }
            }
            snapshotKeys = ObjectSets.unmodifiable(keys);
        }
        return snapshotKeys;
    }

    void markAlternatives() {
        alternatives = true;
    }

    public boolean hasAlternatives() {
        return alternatives;
    }

    /**
     * Lazily computes and caches the graph order. Tarjan decomposition is only performed if the graph is not a DAG.
     * The graph must be fully built before this method is first called.
     */
    public CraftingGraphTopology getTopology() {
        if (topology == null) {
            topology = CraftingGraphTopology.analyze(this);
        }
        return topology;
    }

    /**
     * Returns the cached parent-before-dependency order used by demand propagation and, in reverse, execution.
     */
    public List<CraftingGraphNode> getTopologicalOrder() {
        return getTopology().getTopologicalOrder();
    }

    public boolean isCyclicNode(NodeKey key) {
        if (topology == null || !topology.isCondensed()) {
            return false;
        }
        if (key.pattern() != null) {
            var node = nodes.get(key);
            return node != null && topology.isCyclic(node);
        }
        if (cyclicKeys.isEmpty()) {
            var nodeList2 = ListTraversal.randomAccess(nodesInCreationOrder);
            Object[] nodeElements2 = ListTraversal.elements(nodeList2);
            for (int nodeIndex2 = 0, nodeCount2 = nodeList2.size(); nodeIndex2 < nodeCount2; nodeIndex2++) {
                var node = ListTraversal.get(nodeList2, nodeElements2, nodeIndex2);
                if (topology.isCyclic(node)) {
                    cyclicKeys.add(node.getWhat());
                }
            }
        }
        return cyclicKeys.contains(key.what());
    }

    public void setLocalComponentPlan(int componentId, LocalComponentPlan plan) {
        localComponentPlans.put(componentId, plan);
    }

    @Nullable
    public LocalComponentPlan getLocalComponentPlan(int componentId) {
        return localComponentPlans.get(componentId);
    }

    public void setSccPlan(int componentId, SccPlan plan) {
        if (plan.componentId() != componentId) {
            throw new IllegalArgumentException("SCC plan component id mismatch");
        }
        sccPlans.put(componentId, plan);
    }

    @Nullable
    public SccPlan getSccPlan(int componentId) {
        return sccPlans.get(componentId);
    }

    public void setLocalUnitPlan(CraftingGraphNode node, LocalPatternPlan plan) {
        localUnitPlans.put(node, plan);
    }

    @Nullable
    public LocalPatternPlan getLocalUnitPlan(CraftingGraphNode node) {
        return localUnitPlans.get(node);
    }

    @Nullable
    public CraftingGraphNode getNodeFor(AEKey what) {
        if (nodeByWhat == null) {
            nodeByWhat = new Object2ObjectOpenHashMap<>();
            var nodeList3 = ListTraversal.randomAccess(nodesInCreationOrder);
            Object[] nodeElements3 = ListTraversal.elements(nodeList3);
            for (int nodeIndex3 = 0, nodeCount3 = nodeList3.size(); nodeIndex3 < nodeCount3; nodeIndex3++) {
                var node = ListTraversal.get(nodeList3, nodeElements3, nodeIndex3);
                nodeByWhat.putIfAbsent(node.getWhat(), node);
            }
        }
        return nodeByWhat.get(what);
    }

    /**
     * Resets all per-attempt planning state so the graph structure can be reused by the next calculation. The topology
     * and creation order are structural and kept; every mutable demand/seed/component marker is cleared.
     */
    public void resetForReuse() {
        var nodeList4 = ListTraversal.randomAccess(nodesInCreationOrder);
        Object[] nodeElements4 = ListTraversal.elements(nodeList4);
        for (int nodeIndex4 = 0, nodeCount4 = nodeList4.size(); nodeIndex4 < nodeCount4; nodeIndex4++) {
            var node = ListTraversal.get(nodeList4, nodeElements4, nodeIndex4);
            node.resetPlanningAmounts();
            node.setLocalComponentId(-1);
            node.clearPlannedBoundaryDemands();
        }
        localComponentPlans.clear();
        sccPlans.clear();
        localUnitPlans.clear();
    }

    public record NodeKey(AEKey what, @Nullable IPatternDetails pattern) {
        @Override
        public int hashCode() {
            return what.hashCode() * 31 + Objects.hashCode(pattern);
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof NodeKey(AEKey what1, IPatternDetails pattern1))) return false;
            return what.equals(what1) && Objects.equals(pattern, pattern1);
        }
    }
}
