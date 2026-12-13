package com.ae2cpi.crafting.graph;

import appeng.api.config.Actionable;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.CraftBranchFailure;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.crafting.KeyAmounts;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.crafting.inv.ChildCraftingSimulationState;
import com.ae2cpi.crafting.inv.CraftingSimulationState;
import com.ae2cpi.util.ListTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;

public class GraphExecutor {
    private final ImprovedCraftingCalculation calc;
    private final CraftingGraph graph;

    public GraphExecutor(ImprovedCraftingCalculation calc, CraftingGraph graph) {
        this.calc = calc;
        this.graph = graph;
    }

    private static void ensurePlannedBoundaryCovers(CraftingGraphNode node,
                                                    KeyCounter actual) {
        var planned = node.getPlannedBoundaryDemands();
        if (planned == null) {
            throw new IllegalStateException("Local crafting unit has no boundary plan for " + node.getWhat());
        }
        ensureBoundaryCovers(node, planned, actual);
    }

    private static void ensureBoundaryCovers(CraftingGraphNode node, KeyCounter planned, KeyCounter actual) {
        for (var entryIterator = KeyCounterOps.fastIterator(actual); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            if (entry.getLongValue() > planned.get(entry.getKey())) {
                throw new LocalBoundaryChanged(node, actual);
            }
        }
    }

    private static CraftingGraphEdge findBoundaryEdge(CraftingGraphNode node, AEKey key) {
        var edgeList = ListTraversal.randomAccess(node.getInputs());
        Object[] edgeElements = ListTraversal.elements(edgeList);
        for (int edgeIndex = 0, edgeCount = edgeList.size(); edgeIndex < edgeCount; edgeIndex++) {
            var edge = ListTraversal.get(edgeList, edgeElements, edgeIndex);
            if (edge.inputKey().equals(key)) return edge;
        }
        return null;
    }

    private static CraftingGraphEdge findBoundaryEdge(CraftingGraphTopology topology, int componentId,
                                                      List<CraftingGraphNode> nodes, AEKey key) {
        var nodeList = ListTraversal.randomAccess(nodes);
        Object[] nodeElements = ListTraversal.elements(nodeList);
        for (int nodeIndex2 = 0, nodeCount = nodeList.size(); nodeIndex2 < nodeCount; nodeIndex2++) {
            var node = ListTraversal.get(nodeList, nodeElements, nodeIndex2);
            var edgeList2 = ListTraversal.randomAccess(node.getInputs());
            Object[] edgeElements2 = ListTraversal.elements(edgeList2);
            for (int edgeIndex2 = 0, edgeCount2 = edgeList2.size(); edgeIndex2 < edgeCount2; edgeIndex2++) {
                var edge = ListTraversal.get(edgeList2, edgeElements2, edgeIndex2);
                if (edge.inputKey().equals(key)
                    && (edge.producer() == null || topology.getComponentId(edge.producer()) != componentId)) {
                    return edge;
                }
            }
        }
        return null;
    }

    private static boolean hasCycleSeed(CraftingGraphNode node) {
        var edgeList3 = ListTraversal.randomAccess(node.getInputs());
        Object[] edgeElements3 = ListTraversal.elements(edgeList3);
        for (int edgeIndex3 = 0, edgeCount3 = edgeList3.size(); edgeIndex3 < edgeCount3; edgeIndex3++) {
            var edge = ListTraversal.get(edgeList3, edgeElements3, edgeIndex3);
            if (edge.cycleCut() && edge.seedDemand() > 0) return true;
        }
        return false;
    }

    public void applyGraph(CraftingSimulationState inv) throws InterruptedException {
        applyGraph(inv, false);
    }

    public @Nullable CraftingGraphDisplaySnapshot.Builder applyGraph(
        CraftingSimulationState inv, boolean captureDisplay) throws InterruptedException {
        var order = graph.getTopologicalOrder();
        var snapshot = captureDisplay ? CraftingGraphDisplaySnapshot.builder(graph) : null;
        var topology = graph.getTopology();
        var appliedComponents = topology.isCondensed() ? new IntOpenHashSet() : null;

        var orderList = ListTraversal.randomAccess(order);
        Object[] orderElements = ListTraversal.elements(orderList);
        int orderSize = orderList.size();
        for (int nodeIndex = orderSize - 1; nodeIndex >= 0; nodeIndex--) {
            var node = ListTraversal.get(orderList, orderElements, nodeIndex);
            calc.handlePausing();
            if (node.getLocalComponentId() >= 0) {
                if (appliedComponents.add(node.getLocalComponentId())) {
                    applyLocalComponent(node.getLocalComponentId(), inv, snapshot);
                }
                continue;
            }
            int componentId = topology.isCondensed() ? topology.getComponentId(node) : -1;
            var component = componentId < 0 ? null : graph.getSccPlan(componentId);
            if (component != null && component.ring() && !component.fixedComponent() && appliedComponents.add(componentId)) {
                claimRingSeeds(component, inv, snapshot);
            }
            if (node.isExternalLeaf()) {
                boolean root = node == graph.getRootNode();
                inv.addStackBytes(node.getWhat(), 1, node.getDemandAmount());
                long extracted = root ? 0 : inv.extract(node.getWhat(), node.getDemandAmount(), Actionable.MODULATE);
                long missing = node.getDemandAmount() - extracted;
                if (snapshot != null) {
                    snapshot.recordNode(node);
                    snapshot.recordExternal(node, extracted);
                    snapshot.recordMissing(node, missing);
                }
                if (missing > 0) calc.addMissing(node.getWhat(), missing);
                continue;
            }
            if (snapshot != null) snapshot.recordNode(node);
            if (node.getCraftTimes() == 0 && graph.getLocalUnitPlan(node) == null && !hasCycleSeed(node) && (component == null || !component.ring())) continue;
            if (node.isLocalUnit() && (component == null || component.local())) {
                applyLocalUnit(node, inv, snapshot);
            } else {
                applyNode(node, inv, snapshot, component);
            }
        }
        var root = graph.getRootNode();
        if (root == null) {
            throw new IllegalStateException("Graph has no root node");
        }
        var rootComponent = topology.isCondensed() ? graph.getSccPlan(topology.getComponentId(root)) : null;
        if (root.getLocalComponentId() < 0 && (!root.isLocalUnit() || rootComponent != null && !rootComponent.local())
            && !root.isExternalLeaf() && root.getCraftTimes() >= 0) {
            // No parent edge owns the root native/emitter output stack.
            inv.addStackBytes(root.getWhat(), root.getDemandAmount(), 1);
        }
        if (snapshot != null) snapshot.setRequestedAmount(root.getDemandAmount());
        return snapshot;
    }

    private void claimRingSeeds(SccPlan component, CraftingSimulationState inv,
                                @Nullable CraftingGraphDisplaySnapshot.Builder snapshot) {
        // Claim all starting stock before any node can publish the ring's net outputs.
        var memberList = ListTraversal.randomAccess(component.nodes());
        Object[] memberElements = ListTraversal.elements(memberList);
        for (int memberIndex = 0, memberCount = memberList.size(); memberIndex < memberCount; memberIndex++) {
            var member = ListTraversal.get(memberList, memberElements, memberIndex);
            var edgeList4 = ListTraversal.randomAccess(member.getInputs());
            Object[] edgeElements4 = ListTraversal.elements(edgeList4);
            for (int edgeIndex4 = 0, edgeCount4 = edgeList4.size(); edgeIndex4 < edgeCount4; edgeIndex4++) {
                var edge = ListTraversal.get(edgeList4, edgeElements4, edgeIndex4);
                if (!edge.cycleCut()) continue;
                long required = edge.seedDemand();
                long got = inv.extract(edge.inputKey(), required, Actionable.MODULATE);
                long missing = required - got;
                edge.recordSeedResult(got, missing);
                if (missing > 0) {
                    calc.recordGraphRecursiveSeed(member.getWhat(), edge.inputKey(), required, got, missing, 0);
                    if (edge.inputKey().equals(calc.getOutput())) calc.addIntermediateFinalOutput(missing);
                }
                if (snapshot != null) {
                    long consumed = KeyAmounts.multiply(edge.inputKey(), member.getCraftTimes(), edge.amountPerCraft());
                    snapshot.recordRingInput(edge, consumed, required, got);
                }
            }
        }
    }

    private void applyLocalComponent(int componentId, CraftingSimulationState inv,
                                     @Nullable CraftingGraphDisplaySnapshot.Builder snapshot) throws InterruptedException {
        var discovery = graph.getLocalComponentPlan(componentId);
        if (discovery == null) {
            throw new IllegalStateException("Recursive component has no local plan: " + componentId);
        }
        var component = graph.getTopology().getComponents().get(componentId);
        if (!discovery.canApplyTo(inv)) {
            calc.recordLocalReplan();
            try {
                var planned = graph.getSccPlan(componentId).boundaryDemands();
                discovery = calc.previewLocalComponent(component.nodes(), inv);
                ensureBoundaryCovers(component.nodes().getFirst(), planned, discovery.boundaryDemands());
            } catch (CraftBranchFailure failure) {
                throw new IllegalStateException("Local component could not be refreshed", failure);
            }
        }
        var topology = graph.getTopology();
        var marker = calc.createCalculationMarker();
        var transaction = new ChildCraftingSimulationState(inv);
        var boundaryResults = new ObjectArrayList<BoundaryResult>();
        try {
            for (var boundaryIterator = KeyCounterOps.fastIterator(discovery.boundaryDemands()); boundaryIterator.hasNext(); ) {
                var boundary = boundaryIterator.next();
                calc.handlePausing();
                var edge = findBoundaryEdge(topology, componentId, component.nodes(), boundary.getKey());
                long extracted = transaction.extract(boundary.getKey(), boundary.getLongValue(), Actionable.MODULATE);
                transaction.addStackBytes(boundary.getKey(), extracted, 1);
                boundaryResults.add(new BoundaryResult(boundary.getKey(), boundary.getLongValue(), extracted, edge));
            }
            discovery.commit(calc, transaction);
            transaction.applyDiff(inv);
        } catch (RuntimeException | Error failure) {
            calc.restoreCalculationMarker(marker);
            throw failure;
        }

        var resultList = boundaryResults;
        Object[] resultElements = resultList.elements();
        for (int resultIndex = 0, resultCount = resultList.size(); resultIndex < resultCount; resultIndex++) {
            var result = ((BoundaryResult) resultElements[resultIndex]);
            if (snapshot != null && result.edge != null) {
                snapshot.recordEdge(result.edge, result.needed, result.extracted);
            }
            if (result.extracted < result.needed) {
                calc.addMissing(result.key, result.needed - result.extracted);
            }
        }
        var entryList = ListTraversal.randomAccess(discovery.entries());
        Object[] entryElements = ListTraversal.elements(entryList);
        for (int entryIndex = 0, entryCount = entryList.size(); entryIndex < entryCount; entryIndex++) {
            var entry = ListTraversal.get(entryList, entryElements, entryIndex);
            if (entry.nodeIndex() < 0 || entry.nodeIndex() >= component.nodes().size()) {
                throw new IllegalStateException("Local component entry node index out of range: " + entry.nodeIndex());
            }
            var node = component.nodes().get(entry.nodeIndex());
            node.setCraftTimes(entry.craftTimes());
            if (snapshot != null) {
                snapshot.recordNode(node);
                if (entry.display() != null) {
                    snapshot.recordLocalDisplay(node, entry.display());
                }
            }
            if (entry.pattern() == null) continue;
            var outputList = ListTraversal.randomAccess(entry.pattern().getOutputs());
            Object[] outputElements = ListTraversal.elements(outputList);
            for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                var output = ListTraversal.get(outputList, outputElements, outputIndex);
                if (snapshot != null) {
                    snapshot.recordOutput(node, output.what(),
                        LongMath.saturatedMultiply(output.amount(), entry.craftTimes()));
                }
            }
        }
        var entryList2 = ListTraversal.randomAccess(discovery.entries());
        Object[] entryElements2 = ListTraversal.elements(entryList2);
        for (int entryIndex2 = 0, entryCount2 = entryList2.size(); entryIndex2 < entryCount2; entryIndex2++) {
            var entry = ListTraversal.get(entryList2, entryElements2, entryIndex2);
            var node = component.nodes().get(entry.nodeIndex());
            var edgeList5 = ListTraversal.randomAccess(node.getInputs());
            Object[] edgeElements5 = ListTraversal.elements(edgeList5);
            for (int edgeIndex5 = 0, edgeCount5 = edgeList5.size(); edgeIndex5 < edgeCount5; edgeIndex5++) {
                var edge = ListTraversal.get(edgeList5, edgeElements5, edgeIndex5);
                if (edge.producer() != null && topology.getComponentId(edge.producer()) == componentId
                    && snapshot != null) {
                    snapshot.recordInternalEdge(edge,
                        LongMath.saturatedMultiply(edge.amountPerCraft(), entry.craftTimes()));
                }
            }
        }
    }

    private void applyLocalUnit(CraftingGraphNode node, CraftingSimulationState inv,
                                @Nullable CraftingGraphDisplaySnapshot.Builder snapshot) throws InterruptedException {
        try {
            var plan = graph.getLocalUnitPlan(node);
            if (plan == null || !plan.canApplyTo(inv) || plan.craftTimes() != node.getCraftTimes()) {
                calc.recordLocalReplan();
                // The discovery plan is stale (different demand or the execution inventory no longer satisfies it);
                // resolve lazily instead of failing on a stale reuse.
                plan = calc.previewLocalUnit(node.getWhat(), node.getPatternCandidates(), node.getProductionDemand(),
                    Set.of(node.getWhat()), inv);
            }
            var boundaryDemands = plan.boundaryDemands();
            ensurePlannedBoundaryCovers(node, boundaryDemands);
            var transaction = new ChildCraftingSimulationState(inv);
            var marker = calc.createCalculationMarker();
            var boundaryResults = new ObjectArrayList<BoundaryResult>();
            try {
                for (var boundaryIterator2 = KeyCounterOps.fastIterator(boundaryDemands); boundaryIterator2.hasNext(); ) {
                    var boundary = boundaryIterator2.next();
                    var edge = findBoundaryEdge(node, boundary.getKey());
                    long extracted = transaction.extract(boundary.getKey(), boundary.getLongValue(), Actionable.MODULATE);
                    transaction.addStackBytes(boundary.getKey(), extracted, 1);
                    boundaryResults.add(new BoundaryResult(boundary.getKey(), boundary.getLongValue(), extracted, edge));
                }
                calc.commitLocalPattern(plan, transaction);
                transaction.applyDiff(inv);
            } catch (RuntimeException | Error failure) {
                calc.restoreCalculationMarker(marker);
                throw failure;
            }
            node.setCraftTimes(plan.craftTimes());
            var resultList2 = boundaryResults;
            Object[] resultElements2 = resultList2.elements();
            for (int resultIndex2 = 0, resultCount2 = resultList2.size(); resultIndex2 < resultCount2; resultIndex2++) {
                var result = ((BoundaryResult) resultElements2[resultIndex2]);
                if (snapshot != null && result.edge != null) {
                    snapshot.recordEdge(result.edge, result.needed, result.extracted);
                }
                if (result.extracted < result.needed) {
                    calc.addMissing(result.key, result.needed - result.extracted);
                }
            }
            if (snapshot != null) snapshot.recordLocalDisplay(node, plan.displayFragment());
            var outputList2 = ListTraversal.randomAccess(plan.pattern().getOutputs());
            Object[] outputElements2 = ListTraversal.elements(outputList2);
            for (int outputIndex2 = 0, outputCount2 = outputList2.size(); outputIndex2 < outputCount2; outputIndex2++) {
                var output = ListTraversal.get(outputList2, outputElements2, outputIndex2);
                if (snapshot != null) {
                    snapshot.recordOutput(node, output.what(),
                        LongMath.saturatedMultiply(output.amount(), plan.craftTimes()));
                }
            }
        } catch (CraftBranchFailure e) {
            throw new IllegalStateException("Local crafting unit failed for " + node.getWhat(), e);
        }
    }

    private void applyNode(CraftingGraphNode node, CraftingSimulationState inv,
                           @Nullable CraftingGraphDisplaySnapshot.Builder snapshot, @Nullable SccPlan sccPlan) throws InterruptedException {
        long times = node.getCraftTimes();
        var pattern = node.getPattern();

        if (node.isEmitter()) {
            applyEmitter(node, inv, snapshot, times, node == graph.getRootNode());
            return;
        }

        boolean ring = sccPlan != null && sccPlan.ring();
        CraftingGraphEdge cycleCut = null;
        var inputs = node.getInputs();
        var inputsList = ListTraversal.randomAccess(inputs);
        Object[] inputsElements = ListTraversal.elements(inputsList);
        int inputsSize = inputsList.size();
        for (int inputIndex = 0; inputIndex < inputsSize; inputIndex++) {
            var edge = ListTraversal.get(inputsList, inputsElements, inputIndex);
            if (ring && !sccPlan.fixedComponent() && edge.cycleCut()) {
                inv.addStackBytes(edge.inputKey(), edge.seedAllocated(), 1);
                continue;
            }
            if (cycleCut == null && edge.cycleCut()) cycleCut = edge;
            long needed = edge.cycleCut() ? edge.seedDemand()
                : edge.requiredForCrafts(times);
            boolean ownsInputBytes = edge.producer() == null
                || (edge.producer().getLocalComponentId() < 0 && !edge.producer().isLocalUnit());
            if (ownsInputBytes && !edge.cycleCut()) {
                inv.addStackBytes(edge.inputKey(), edge.nativeAmountPerCraft(), times);
            }
            if (edge.cycleCut() && needed == 0) {
                if (snapshot != null) snapshot.recordEdge(edge, 0, 0);
                continue;
            }
            long got = inv.extract(edge.inputKey(), needed, Actionable.MODULATE);
            if (edge.pseudoLane() && got < needed) {
                got = LongMath.saturatedAdd(got,
                    inv.extractPseudo(edge.inputKey(), needed - got, Actionable.MODULATE));
            }

            long shortfall = needed - got;
            if (edge.cycleCut()) {
                if (ownsInputBytes) inv.addStackBytes(edge.inputKey(), got, 1);
                edge.recordSeedResult(got, shortfall);
                if (!ring || shortfall > 0)
                    calc.recordGraphRecursiveSeed(node.getWhat(), edge.inputKey(), needed, got, shortfall,
                        ring ? 0 : edge.reserveDemand());
                if (shortfall > 0 && edge.inputKey().equals(calc.getOutput())) calc.addIntermediateFinalOutput(shortfall);
            }
            if (snapshot != null) snapshot.recordEdge(edge, needed, got);
            if (shortfall > 0) {
                if (!edge.cycleCut()) {
                    calc.addMissing(edge.inputKey(), shortfall);
                }
            }
        }

        var outputs = new KeyCounter();
        var outputList3 = ListTraversal.randomAccess(node.getOutputs());
        Object[] outputElements3 = ListTraversal.elements(outputList3);
        for (int outputIndex3 = 0, outputCount3 = outputList3.size(); outputIndex3 < outputCount3; outputIndex3++) {
            var output = ListTraversal.get(outputList3, outputElements3, outputIndex3);
            KeyAmounts.addTo(outputs, output.what(), output.amount());
        }
        for (var entryIterator2 = KeyCounterOps.fastIterator(outputs); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            var output = new GenericStack(entry.getKey(), entry.getLongValue());
            long outputAmount = KeyAmounts.multiply(output.what(), output.amount(), times);
            var edgeList6 = ListTraversal.randomAccess(inputs);
            Object[] edgeElements6 = ListTraversal.elements(edgeList6);
            for (int edgeIndex6 = 0, edgeCount6 = edgeList6.size(); edgeIndex6 < edgeCount6; edgeIndex6++) {
                var edge = ListTraversal.get(edgeList6, edgeElements6, edgeIndex6);
                if (edge.inputKey().equals(output.what()))
                    outputAmount = KeyAmounts.subtract(output.what(), outputAmount, edge.reusedForCrafts(times));
            }
            if (ring && sccPlan.fixedComponent() && output.what().equals(node.getWhat())) {
                outputAmount = Math.max(0, KeyAmounts.subtract(output.what(), outputAmount, sccPlan.takenByCycle(node)));
            } else if ((ring || cycleCut != null) && output.what().equals(node.getWhat())) {
                outputAmount = sccPlan.plannedOutput(node);
            }
            if (calc.isPseudo(pattern) && output.what().equals(calc.getOutput())) {
                inv.insertPseudo(output.what(), outputAmount, Actionable.MODULATE);
            } else {
                inv.insert(output.what(), outputAmount, Actionable.MODULATE);
            }
            if (snapshot != null) snapshot.recordOutput(node, output.what(), outputAmount);
        }

        if (times > 0) {
            inv.addCrafting(pattern, times);
            calc.recordNativePatternPlan();
        }

        inv.addBytes(times);

        if ((ring || cycleCut != null) && node == graph.getRootNode()) {
            // The ring takes back what was crafted of the requested item beyond the request; the CPU keeps it
            long crafted = KeyAmounts.multiply(node.getWhat(), node.getOutputPerCraft(), times);
            calc.addIntermediateFinalOutput(Math.max(0, crafted - node.getDemandAmount()));
        }
    }

    private void applyEmitter(CraftingGraphNode node, CraftingSimulationState inv,
                              @Nullable CraftingGraphDisplaySnapshot.Builder snapshot, long amount, boolean root) {
        long extracted = root ? 0 : inv.extract(node.getWhat(), amount, Actionable.MODULATE);
        long emitted = amount - extracted;
        if (emitted > 0) {
            inv.emitItems(node.getWhat(), emitted);
        }
        // Downstream graph consumers still extract their input from the simulation inventory. Reinsert the fulfilled
        // amount for them; at the root, the extraction/emission itself is the final fulfillment.
        if (!node.getParents().isEmpty()) {
            inv.insert(node.getWhat(), amount, Actionable.MODULATE);
        }
        if (snapshot != null) snapshot.recordOutput(node, node.getWhat(), amount);
    }

    private record BoundaryResult(AEKey key, long needed, long extracted,
                                  CraftingGraphEdge edge) {
    }
}
