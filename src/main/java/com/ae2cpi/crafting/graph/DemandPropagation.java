package com.ae2cpi.crafting.graph;

import appeng.api.config.Actionable;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.KeyAmounts;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.crafting.inv.CraftingSimulationState;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;

public class DemandPropagation {
    /**
     * Rounds of going around a ring before giving it to the legacy tree, see {@link #fillRingRuns}. Each round takes
     * the remaining shortfall times the inverse of the ring's gain, so only a ring gaining very little needs many.
     */
    private static final int MAX_RING_ROUNDS = 100_000;
    private static final int RING_ROUNDS_PER_PAUSE = 1024;

    private final ImprovedCraftingCalculation calculation;

    public DemandPropagation(ImprovedCraftingCalculation calculation) {
        this.calculation = calculation;
    }

    public void propagate(CraftingGraph graph) throws InterruptedException {
        propagate(graph, null);
    }

    public void propagate(CraftingGraph graph, @Nullable CraftingSimulationState inventory)
        throws InterruptedException {
        var order = graph.getTopologicalOrder();
        var topology = graph.getTopology();
        var solvedComponents = topology.isCondensed() ? new IntOpenHashSet() : null;

        for (var node : order) {
            calculation.handlePausing();
            long times;
            boolean cyclic = topology.isCondensed() && topology.isCyclic(node);
            if (cyclic) {
                int componentId = topology.getComponentId(node);
                if (solvedComponents.add(componentId)) {
                    var component = topology.getComponents().get(componentId);
                    solveCyclicComponent(graph, topology, component, inventory);
                    propagateLocalComponentBoundary(graph, topology, component);
                }
                times = node.getCraftTimes();
            } else {
                long demand = node.getDemandAmount();
                if (inventory != null && node != graph.getRootNode() && !node.isEmitter() && !node.isExternalLeaf()) {
                    long available = inventory.extract(node.getWhat(), demand, Actionable.MODULATE);
                    demand = Math.max(0, demand - available);
                }
                times = divideCeil(demand, node.getOutputPerCraft());
                node.setCraftTimes(times);
            }

            for (var edge : node.getInputs()) {
                if (node.getLocalComponentId() >= 0) continue;
                if (node.isLocalUnit() && node.getPlannedBoundaryDemands() != null) continue;
                // A solved component already planned what its nodes take from each other
                if (!edge.cycleCut() && edge.producer() != null
                    && !(cyclic && topology.getComponentId(edge.producer()) == topology.getComponentId(node))) {
                    edge.producer().addDemandAmount(KeyAmounts.multiply(edge.inputKey(), times, edge.amountPerCraft()));
                }
            }
            propagateLocalUnitBoundary(node);
        }
    }

    private void solveCyclicComponent(CraftingGraph graph, CraftingGraphTopology topology,
                                      CraftingGraphTopology.Component component,
                                      @Nullable CraftingSimulationState inventory) throws InterruptedException {
        // Multi-pattern components cannot be solved from graph edge weights alone: expanded legacy closure can select
        // patterns and account for remainders that are intentionally absent from the graph. Keep that transaction local,
        // unless the component is a simple ring of native patterns.
        if (component.nodes().size() != 1) {
            var ring = ringEdges(topology, component);
            if (ring == null || !solveRing(graph, component, ring, inventory)) {
                markLocalComponent(graph, component);
            }
            return;
        }

        var node = component.nodes().getFirst();
        var pattern = node.getPattern();
        if (pattern == null || node.isLocalUnit()) {
            markLocalComponent(graph, component);
            return;
        }

        CraftingGraphEdge feedback = null;
        for (var edge : node.getInputs()) {
            if (edge.producer() != null && topology.getComponentId(edge.producer()) == component.id()) {
                if (feedback != null || !edge.inputKey().equals(node.getWhat())) {
                    markLocalComponent(graph, component);
                    return;
                }
                feedback = edge;
            }
        }
        if (feedback == null) {
            markLocalComponent(graph, component);
            return;
        }

        long totalDemand = Math.max(0, node.getDemandAmount());
        long demand = totalDemand;
        long stock = inventory == null ? 0 : inventory.extract(node.getWhat(), Long.MAX_VALUE, Actionable.SIMULATE);
        if (inventory != null && node != graph.getRootNode()) {
            long available = inventory.extract(node.getWhat(), demand, Actionable.MODULATE);
            demand = Math.max(0, demand - available);
        }
        long directNet = LongMath.saturatedSubtract(node.getOutputPerCraft(), feedback.amountPerCraft());
        long expandedNet = calculation.getExpandedPatternNetOutput(pattern, node.getWhat());
        var batch = calculation.getRecursivePatternBatch(pattern, node.getWhat());

        if (demand == 0) {
            node.setCraftTimes(0);
            feedback.markCycleCut(0);
            feedback.setReserveDemand(Math.max(0, directNet));
            graph.setSccPlan(component.id(), nativePlan(component, node, feedback, 0, 0, 0, Math.max(0, directNet)));
            return;
        }

        // A closure without any positive net output can never grow the inventory by crafting: only the real seed
        // inventory can satisfy the demand. Serve it natively as a seed-only plan instead of falling back to a legacy
        // transaction; execution records the actually allocated/missing seed amounts.
        if (expandedNet <= 0 && !calculation.hasPositiveRecursiveNet(pattern)) {
            node.setCraftTimes(0);
            // Intermediate demand can use stock directly. A root request must be newly produced; a zero-gain
            // loop cannot fulfill it from stock.
            long seedDemand = node == graph.getRootNode() ? 0 : totalDemand;
            feedback.markCycleCut(seedDemand);
            if (node == graph.getRootNode()) calculation.addMissing(node.getWhat(), demand);
            graph.setSccPlan(component.id(), nativePlan(component, node, feedback, seedDemand, 0, seedDemand, 0));
            return;
        }

        if (expandedNet != directNet || batch.rootTimes() != 1 || batch.netOutput() != directNet) {
            // Zero/negative-net recursion and expanded closures that differ from the single-pattern self-loop cannot
            // be expressed by the native closed form. The component-local legacy transaction records any seed
            // shortfall explicitly instead of silently treating it as fulfilled.
            markLocalComponent(graph, component);
            return;
        }

        // From here on the direct net is positive: non-positive nets never pass the expanded/batch guard above,
        // because getRecursivePatternBatch falls back to a positive direct output for them.
        long seedCapacity = feedback.amountPerCraft();
        boolean root = node == graph.getRootNode();
        long seedRequired = root ? seedCapacity : Math.min(totalDemand, seedCapacity);
        // Stock already includes the seed. Only a seed we must supply externally reduces the deficit again.
        // The requested output is new production: even when it is also the seed, stock cannot satisfy the request.
        long missingSeed = Math.max(0, seedRequired - stock);
        long batches = divideCeil(root ? demand : Math.max(0, demand - missingSeed), directNet);
        long plannedOutput = KeyAmounts.add(node.getWhat(), seedRequired,
            KeyAmounts.multiply(node.getWhat(), batches, directNet));
        node.setCraftTimes(batches);
        feedback.markCycleCut(seedRequired);
        feedback.setReserveDemand(directNet);
        graph.setSccPlan(component.id(), nativePlan(component, node, feedback, seedRequired, batches, plannedOutput,
            directNet));
    }

    /**
     * In a ring each node takes exactly one input made inside its component, so the component is a single cycle the
     * crafts go around, like 4 stone -> 5 bricks and 1 brick -> 2 stone. Native patterns make nothing but their own
     * output, so what goes around is fixed by the edges alone.
     *
     * @return the input of each node made inside the component, in component order, or null if the component is not a
     * ring of native patterns
     */
    public static CraftingGraphEdge @Nullable [] ringEdges(CraftingGraphTopology topology,
                                                          CraftingGraphTopology.Component component) {
        var nodes = component.nodes();
        if (nodes.size() < 2) return null;
        var ring = new CraftingGraphEdge[nodes.size()];
        for (int i = 0; i < nodes.size(); i++) {
            var node = nodes.get(i);
            if (node.getKind() != CraftingGraphNode.Kind.NATIVE_PATTERN || node.getLocalComponentId() >= 0
                || node.getOutputPerCraft() <= 0) {
                return null;
            }
            for (var edge : node.getInputs()) {
                var producer = edge.producer();
                if (producer == null || topology.getComponentId(producer) != component.id()) continue;
                if (ring[i] != null || edge.pseudoLane() || edge.amountPerCraft() <= 0
                    || !edge.inputKey().equals(producer.getWhat())) {
                    return null;
                }
                ring[i] = edge;
            }
            if (ring[i] == null) return null;
        }
        return ring;
    }

    /**
     * Plans how often each node of a ring crafts: enough that its crafts and stock cover the demand from outside the
     * ring, what the next node of the ring takes and the reserve kept of what was stocked. The requested item is never
     * taken from storage, only what the ring takes back of it.
     *
     * @return false if the ring needs too many rounds or crafts to plan natively
     */
    private boolean solveRing(CraftingGraph graph, CraftingGraphTopology.Component component, CraftingGraphEdge[] ring,
                              @Nullable CraftingSimulationState inventory) throws InterruptedException {
        var nodes = component.nodes();
        int count = nodes.size();
        var indexes = new Reference2IntOpenHashMap<CraftingGraphNode>(count);
        for (int i = 0; i < count; i++) indexes.put(nodes.get(i), i);
        // consumer[i] takes what node i makes
        int[] consumer = new int[count];
        for (int i = 0; i < count; i++) consumer[indexes.getInt(ring[i].producer())] = i;

        var made = BigInteger.ONE;
        var taken = BigInteger.ONE;
        for (int i = 0; i < count; i++) {
            made = made.multiply(BigInteger.valueOf(nodes.get(i).getOutputPerCraft()));
            taken = taken.multiply(BigInteger.valueOf(ring[i].amountPerCraft()));
        }
        boolean growing = made.compareTo(taken) > 0;
        var root = graph.getRootNode();
        long reserveCrafts = growing ? this.calculation.getRecursiveIngredientReserveAmount() : 0;
        long[] demand = new long[count];
        long[] stock = new long[count];
        long[] reserve = new long[count];
        for (int i = 0; i < count; i++) {
            var node = nodes.get(i);
            demand[i] = Math.max(0, node.getDemandAmount());
            if (inventory != null && (growing || node != root)) {
                // Nodes planned later are below the ring and cannot take its items, so the stock is not claimed
                stock[i] = inventory.extract(node.getWhat(), Long.MAX_VALUE, Actionable.SIMULATE);
                reserve[i] = Math.min(stock[i],
                    LongMath.saturatedMultiply(reserveCrafts, ring[consumer[i]].amountPerCraft()));
            }
        }

        long[] seed = new long[count];
        long[] runs = new long[count];
        long[] required = new long[count];
        for (int attempt = 0; attempt <= count; attempt++) {
            // A non-growing ring can convert real stock but cannot multiply an injected seed.
            int rounds = growing ? MAX_RING_ROUNDS : Math.min(MAX_RING_ROUNDS, count + 2);
            if (!fillRingRuns(nodes, ring, consumer, root, demand, stock, seed, reserve, runs, rounds)) return false;
            // Balance alone does not prove that any machine can start. Replay only the internal ring inputs,
            // in batches, and retain their peak withdrawals for the CPU.
            long[] available = new long[count];
            for (int i = 0; i < count; i++) available[i] = KeyAmounts.add(nodes.get(i).getWhat(), stock[i], seed[i]);
            Arrays.fill(required, 0);
            long[] pending = runs.clone();
            boolean complete = false;
            for (int round = 0; round < MAX_RING_ROUNDS; round++) {
                if (round % RING_ROUNDS_PER_PAUSE == RING_ROUNDS_PER_PAUSE - 1) calculation.handlePausing();
                boolean progressed = false;
                int blocked = -1;
                long shortfall = Long.MAX_VALUE;
                for (int i = 0; i < count; i++) {
                    if (pending[i] == 0) continue;
                    int producer = indexes.getInt(ring[i].producer());
                    long perCraft = ring[i].amountPerCraft();
                    long batch = Math.min(pending[i], available[producer] / perCraft);
                    if (batch == 0) {
                        long missing = perCraft - available[producer];
                        if (blocked < 0 || missing < shortfall) {
                            blocked = producer;
                            shortfall = missing;
                        }
                        continue;
                    }
                    available[producer] -= batch * perCraft;
                    required[producer] = Math.max(required[producer],
                        stock[producer] + seed[producer] - available[producer]);
                    var key = nodes.get(i).getWhat();
                    available[i] = KeyAmounts.add(key, available[i],
                        KeyAmounts.multiply(key, batch, nodes.get(i).getOutputPerCraft()));
                    pending[i] -= batch;
                    progressed = true;
                }
                if (!progressed) {
                    complete = blocked < 0;
                    if (!complete && !growing) return false;
                    if (!complete) seed[blocked] = KeyAmounts.add(nodes.get(blocked).getWhat(), seed[blocked], shortfall);
                    break;
                }
                if (round == MAX_RING_ROUNDS - 1) return false;
            }
            if (!complete) continue;

            var craftTimes = new Reference2LongOpenHashMap<CraftingGraphNode>(count);
            var plannedOutput = new Reference2LongOpenHashMap<CraftingGraphNode>(count);
            var seeds = new Reference2ObjectOpenHashMap<CraftingGraphEdge, SccPlan.SeedLedger>();
            for (int i = 0; i < count; i++) {
                var node = nodes.get(i);
                node.setCraftTimes(runs[i]);
                craftTimes.put(node, runs[i]);
                // The CPU delivers the root as it arrives. Its circulating share must also cover
                // withdrawals that the aggregate replay could otherwise make from the final delivery.
                if (node == root) {
                    long surplus = available[i] - demand[i];
                    required[i] = Math.max(required[i], stock[i] + seed[i] - surplus);
                }
                // Leave in storage the original stock the CPU will not need.
                plannedOutput.put(node, available[i] - (stock[i] + seed[i] - required[i]));
                var edge = ring[consumer[i]];
                edge.markCycleCut(required[i]);
                seeds.put(edge, new SccPlan.SeedLedger(required[i], 0, 0, 0));
            }
            graph.setSccPlan(component.id(), SccPlan.ringPlan(component.id(), nodes, craftTimes, plannedOutput, seeds));
            return true;
        }
        return false;
    }

    /**
     * Raises the crafts of each node of the ring until they cover what it has to make. Starting from none, they only
     * grow, and settle on the fewest that do since the ring makes more than it takes going around.
     */
    private boolean fillRingRuns(List<CraftingGraphNode> nodes, CraftingGraphEdge[] ring, int[] consumer,
                                 @Nullable CraftingGraphNode root, long[] demand, long[] stock, long[] seed,
                                 long[] reserve, long[] runs, int maxRounds) throws InterruptedException {
        Arrays.fill(runs, 0);
        for (int round = 0; round < maxRounds; round++) {
            if (round % RING_ROUNDS_PER_PAUSE == RING_ROUNDS_PER_PAUSE - 1) {
                calculation.handlePausing();
            }
            boolean changed = false;
            for (int i = 0; i < runs.length; i++) {
                long taken = KeyAmounts.multiply(nodes.get(i).getWhat(), ring[consumer[i]].amountPerCraft(), runs[consumer[i]]);
                long internal = KeyAmounts.add(nodes.get(i).getWhat(), taken, reserve[i]);
                long supply = LongMath.saturatedAdd(stock[i], seed[i]);
                long needed = nodes.get(i) == root
                    ? KeyAmounts.add(nodes.get(i).getWhat(), demand[i], Math.max(0, internal - supply))
                    : Math.max(0, KeyAmounts.add(nodes.get(i).getWhat(), demand[i], internal) - supply);
                long times = divideCeil(needed, nodes.get(i).getOutputPerCraft());
                if (times != runs[i]) {
                    runs[i] = times;
                    changed = true;
                }
            }
            if (!changed) return true;
        }
        return false;
    }

    private static SccPlan nativePlan(CraftingGraphTopology.Component component, CraftingGraphNode node,
                                      CraftingGraphEdge feedback, long seedRequired, long craftTimes,
                                      long plannedOutput, long reserve) {
        var craftTimesByNode = new Reference2LongOpenHashMap<CraftingGraphNode>();
        craftTimesByNode.put(node, craftTimes);
        var plannedOutputByNode = new Reference2LongOpenHashMap<CraftingGraphNode>();
        plannedOutputByNode.put(node, plannedOutput);
        var seeds = new Reference2ObjectOpenHashMap<CraftingGraphEdge, SccPlan.SeedLedger>();
        seeds.put(feedback, new SccPlan.SeedLedger(seedRequired, 0, 0, reserve));
        return SccPlan.nativePlan(component.id(), component.nodes(), craftTimesByNode, plannedOutputByNode, seeds);
    }

    private static void markLocalComponent(CraftingGraph graph, CraftingGraphTopology.Component component) {
        graph.requireLegacyFallbackForAttempt();
        for (var node : component.nodes()) {
            node.setLocalComponentId(component.id());
            node.setCraftTimes(0);
        }
        var sccPlan = graph.getSccPlan(component.id());
        if (sccPlan == null) {
            var localPlan = graph.getLocalComponentPlan(component.id());
            sccPlan = SccPlan.localPlan(component.id(), component.nodes(),
                localPlan == null ? new KeyCounter() : localPlan.boundaryDemands());
            graph.setSccPlan(component.id(), sccPlan);
        }
        sccPlan.restorePlanning();
    }

    private static void propagateLocalComponentBoundary(CraftingGraph graph, CraftingGraphTopology topology,
                                                        CraftingGraphTopology.Component component) {
        var plan = graph.getLocalComponentPlan(component.id());
        if (plan == null) return;
        var sccPlan = graph.getSccPlan(component.id());
        var boundaryDemands = sccPlan == null ? plan.boundaryDemands() : sccPlan.boundaryDemands();
        for (var boundary : boundaryDemands) {
            long remaining = boundary.getLongValue();
            for (var node : component.nodes()) {
                for (var edge : node.getInputs()) {
                    if (edge.inputKey().equals(boundary.getKey()) && edge.producer() != null
                        && topology.getComponentId(edge.producer()) != component.id()) {
                        edge.producer().addDemandAmount(remaining);
                        remaining = 0;
                        break;
                    }
                }
                if (remaining == 0) break;
            }
        }
    }

    private static void propagateLocalUnitBoundary(CraftingGraphNode node) {
        if (!node.isLocalUnit()) return;
        var planned = node.getPlannedBoundaryDemands();
        if (planned == null) return;
        for (var boundary : planned) {
            for (var edge : node.getInputs()) {
                if (edge.inputKey().equals(boundary.getKey()) && edge.producer() != null) {
                    edge.producer().addDemandAmount(boundary.getLongValue());
                    break;
                }
            }
        }
    }

    private static long divideCeil(long dividend, long divisor) {
        if (dividend <= 0 || divisor <= 0) return 0;
        return 1 + (dividend - 1) / divisor;
    }
}
