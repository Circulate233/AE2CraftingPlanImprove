package com.ae2cpi.crafting.graph;

import appeng.api.config.Actionable;
import appeng.api.stacks.AEKey;
import com.ae2cpi.crafting.KeyAmounts;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.CraftBranchFailure;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.crafting.inv.ChildCraftingSimulationState;
import com.ae2cpi.crafting.inv.CraftingSimulationState;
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
        ensureBoundaryCovers(planned, actual, "Local crafting boundary grew for " + node.getWhat());
    }

    private static void ensureBoundaryCovers(KeyCounter planned, KeyCounter actual, String message) {
        for (var entry : actual) {
            if (entry.getLongValue() > planned.get(entry.getKey())) {
                throw new IllegalStateException(message + ": " + entry.getKey());
            }
        }
    }

    private static CraftingGraphEdge findBoundaryEdge(CraftingGraphNode node, AEKey key) {
        for (var edge : node.getInputs()) {
            if (edge.inputKey().equals(key)) return edge;
        }
        return null;
    }

    private static CraftingGraphEdge findBoundaryEdge(CraftingGraphTopology topology, int componentId,
                                                      List<CraftingGraphNode> nodes, AEKey key) {
        for (var node : nodes) {
            for (var edge : node.getInputs()) {
                if (edge.inputKey().equals(key)
                    && (edge.producer() == null || topology.getComponentId(edge.producer()) != componentId)) {
                    return edge;
                }
            }
        }
        return null;
    }

    private static boolean hasCycleSeed(CraftingGraphNode node) {
        for (var edge : node.getInputs()) {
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

        for (int nodeIndex = order.size() - 1; nodeIndex >= 0; nodeIndex--) {
            var node = order.get(nodeIndex);
            calc.handlePausing();
            if (node.getLocalComponentId() >= 0) {
                if (appliedComponents.add(node.getLocalComponentId())) {
                    applyLocalComponent(node.getLocalComponentId(), inv, snapshot);
                }
                continue;
            }
            int componentId = topology.isCondensed() ? topology.getComponentId(node) : -1;
            var component = componentId < 0 ? null : graph.getSccPlan(componentId);
            if (component != null && component.ring() && appliedComponents.add(componentId)) {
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
            if (node.getCraftTimes() == 0 && !hasCycleSeed(node) && (component == null || !component.ring())) continue;
            if (node.isLocalUnit()) {
                applyLocalUnit(node, inv, snapshot);
            } else {
                applyNode(node, inv, snapshot, component);
            }
        }
        var root = graph.getRootNode();
        if (root == null) {
            throw new IllegalStateException("Graph has no root node");
        }
        if (root.getLocalComponentId() < 0 && !root.isLocalUnit() && !root.isExternalLeaf()
            && root.getCraftTimes() >= 0) {
            // No parent edge owns the root native/emitter output stack.
            inv.addStackBytes(root.getWhat(), root.getDemandAmount(), 1);
        }
        if (snapshot != null) snapshot.setRequestedAmount(root.getDemandAmount());
        return snapshot;
    }

    private void claimRingSeeds(SccPlan component, CraftingSimulationState inv,
                                @Nullable CraftingGraphDisplaySnapshot.Builder snapshot) {
        // Claim all starting stock before any node can publish the ring's net outputs.
        for (var member : component.nodes()) {
            for (var edge : member.getInputs()) {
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
        var topology = graph.getTopology();
        var marker = calc.createCalculationMarker();
        var transaction = new ChildCraftingSimulationState(inv);
        var boundaryResults = new ObjectArrayList<BoundaryResult>();
        try {
            for (var boundary : discovery.boundaryDemands()) {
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

        for (var result : boundaryResults) {
            if (snapshot != null && result.edge != null) {
                snapshot.recordEdge(result.edge, result.needed, result.extracted);
            }
            if (result.extracted < result.needed) {
                calc.addMissing(result.key, result.needed - result.extracted);
            }
        }
        for (var entry : discovery.entries()) {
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
            for (var output : entry.pattern().getOutputs()) {
                if (snapshot != null) {
                    snapshot.recordOutput(node, output.what(),
                        LongMath.saturatedMultiply(output.amount(), entry.craftTimes()));
                }
            }
        }
        for (var entry : discovery.entries()) {
            var node = component.nodes().get(entry.nodeIndex());
            for (var edge : node.getInputs()) {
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
            calc.recordLocalReplan();
            var plan = graph.getLocalUnitPlan(node);
            if (plan == null || !plan.canApplyTo(inv) || plan.craftTimes() != node.getCraftTimes()) {
                // The discovery plan is stale (different demand or the execution inventory no longer satisfies it);
                // resolve lazily instead of failing on a stale reuse.
                plan = calc.previewLocalUnit(node.getWhat(), node.getPatternCandidates(), node.getDemandAmount(),
                    Set.of(node.getWhat()), inv);
            }
            var boundaryDemands = plan.boundaryDemands();
            ensurePlannedBoundaryCovers(node, boundaryDemands);
            var transaction = new ChildCraftingSimulationState(inv);
            var marker = calc.createCalculationMarker();
            var boundaryResults = new ObjectArrayList<BoundaryResult>();
            try {
                for (var boundary : boundaryDemands) {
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
            for (var result : boundaryResults) {
                if (snapshot != null && result.edge != null) {
                    snapshot.recordEdge(result.edge, result.needed, result.extracted);
                }
                if (result.extracted < result.needed) {
                    calc.addMissing(result.key, result.needed - result.extracted);
                }
            }
            if (snapshot != null) snapshot.recordLocalDisplay(node, plan.displayFragment());
            for (var output : plan.pattern().getOutputs()) {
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
        for (int inputIndex = 0; inputIndex < inputs.size(); inputIndex++) {
            var edge = inputs.get(inputIndex);
            if (ring && edge.cycleCut()) {
                inv.addStackBytes(edge.inputKey(), edge.seedAllocated(), 1);
                continue;
            }
            if (cycleCut == null && edge.cycleCut()) cycleCut = edge;
            long needed = edge.cycleCut() ? edge.seedDemand()
                : KeyAmounts.multiply(edge.inputKey(), edge.amountPerCraft(), times);
            boolean ownsInputBytes = edge.producer() == null
                || (edge.producer().getLocalComponentId() < 0 && !edge.producer().isLocalUnit());
            if (ownsInputBytes && !edge.cycleCut()) {
                inv.addStackBytes(edge.inputKey(), edge.amountPerCraft(), times);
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
                calc.recordGraphRecursiveSeed(node.getWhat(), edge.inputKey(), needed, got, shortfall,
                    edge.reserveDemand());
                if (shortfall > 0 && edge.inputKey().equals(calc.getOutput())) calc.addIntermediateFinalOutput(shortfall);
            }
            if (snapshot != null) snapshot.recordEdge(edge, needed, got);
            if (shortfall > 0) {
                if (!edge.cycleCut()) {
                    calc.addMissing(edge.inputKey(), shortfall);
                }
            }
        }

        var outputs = node.getOutputs();
        for (int outputIndex = 0; outputIndex < outputs.size(); outputIndex++) {
            var output = outputs.get(outputIndex);
            long outputAmount = KeyAmounts.multiply(output.what(), output.amount(), times);
            if ((ring || cycleCut != null) && output.what().equals(node.getWhat())) {
                outputAmount = sccPlan.plannedOutput(node);
            }
            if (calc.isPseudo(pattern) && output.what().equals(calc.getOutput())) {
                inv.insertPseudo(output.what(), outputAmount, Actionable.MODULATE);
            } else {
                inv.insert(output.what(), outputAmount, Actionable.MODULATE);
            }
            if (snapshot != null) snapshot.recordOutput(node, output.what(), outputAmount);
        }

        if (times > 0) inv.addCrafting(pattern, times);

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
