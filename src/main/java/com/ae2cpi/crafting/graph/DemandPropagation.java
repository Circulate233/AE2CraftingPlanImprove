package com.ae2cpi.crafting.graph;

import appeng.api.config.Actionable;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.AmountOverflowException;
import com.ae2cpi.crafting.CraftBranchFailure;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.crafting.KeyAmounts;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.crafting.inv.CraftingSimulationState;
import com.ae2cpi.util.ListTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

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
        var nodesList = ListTraversal.randomAccess(nodes);
        Object[] nodesElements = ListTraversal.elements(nodesList);
        int nodesSize = nodesList.size();
        for (int i = 0; i < nodesSize; i++) {
            var node = ListTraversal.get(nodesList, nodesElements, i);
            if (node.getKind() != CraftingGraphNode.Kind.NATIVE_PATTERN || node.getLocalComponentId() >= 0
                || node.getOutputPerCraft() <= 0 || node.getOutputs().size() != 1) {
                return null;
            }
            var edgeList4 = ListTraversal.randomAccess(node.getInputs());
            Object[] edgeElements4 = ListTraversal.elements(edgeList4);
            for (int edgeIndex4 = 0, edgeCount4 = edgeList4.size(); edgeIndex4 < edgeCount4; edgeIndex4++) {
                var edge = ListTraversal.get(edgeList4, edgeElements4, edgeIndex4);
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

    private static void markLocalComponent(CraftingGraph graph, CraftingGraphTopology.Component component) {
        var nodeList2 = ListTraversal.randomAccess(component.nodes());
        Object[] nodeElements2 = ListTraversal.elements(nodeList2);
        for (int nodeIndex2 = 0, nodeCount2 = nodeList2.size(); nodeIndex2 < nodeCount2; nodeIndex2++) {
            var node = ListTraversal.get(nodeList2, nodeElements2, nodeIndex2);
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
        for (var boundaryIterator = KeyCounterOps.fastIterator(boundaryDemands); boundaryIterator.hasNext(); ) {
            var boundary = boundaryIterator.next();
            long remaining = boundary.getLongValue();
            var nodeList3 = ListTraversal.randomAccess(component.nodes());
            Object[] nodeElements3 = ListTraversal.elements(nodeList3);
            for (int nodeIndex3 = 0, nodeCount3 = nodeList3.size(); nodeIndex3 < nodeCount3; nodeIndex3++) {
                var node = ListTraversal.get(nodeList3, nodeElements3, nodeIndex3);
                var edgeList5 = ListTraversal.randomAccess(node.getInputs());
                Object[] edgeElements5 = ListTraversal.elements(edgeList5);
                for (int edgeIndex5 = 0, edgeCount5 = edgeList5.size(); edgeIndex5 < edgeCount5; edgeIndex5++) {
                    var edge = ListTraversal.get(edgeList5, edgeElements5, edgeIndex5);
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

    private static void propagateLocalUnitBoundary(CraftingGraphNode node, KeyCounter planned) {
        if (node.getProductionDemand() <= 0) return;
        var inputs = node.getInputs();
        KeyCounterOps.forEach(planned, (entryKey, entryAmount) -> {
            for (int i = 0, size = inputs.size(); i < size; i++) {
                var edge = inputs.get(i);
                if (edge.inputKey().equals(entryKey) && edge.producer() != null) {
                    edge.producer().addDemandAmount(entryAmount);
                    break;
                }
            }
        });
    }

    public void propagate(CraftingGraph graph, @Nullable CraftingSimulationState inventory)
        throws InterruptedException {
        var order = graph.getTopologicalOrder();
        var topology = graph.getTopology();
        var solvedComponents = topology.isCondensed() ? new IntOpenHashSet() : null;

        for (int n = 0, size = order.size(); n < size; n++) {
            var node = order.get(n);
            calculation.handlePausing();
            long times;
            int componentId = topology.getComponentId(node);
            boolean cyclic = componentId >= 0 && topology.getComponents().get(componentId).cyclic();
            if (cyclic) {
                if (solvedComponents.add(componentId)) {
                    var component = topology.getComponents().get(componentId);
                    solveCyclicComponent(graph, topology, component, inventory);
                    if (node.getLocalComponentId() >= 0 && inventory != null) {
                        try {
                            graph.setLocalComponentPlan(componentId,
                                calculation.previewLocalComponent(component.nodes(), inventory));
                        } catch (CraftBranchFailure failure) {
                            throw new IllegalStateException("Cannot plan local crafting component " + componentId, failure);
                        }
                    }
                    propagateLocalComponentBoundary(graph, topology, component);
                }
                times = node.getCraftTimes();
            } else {
                long demand = node.getDemandAmount();
                if (inventory != null && node != graph.getRootNode() && !node.isEmitter() && !node.isExternalLeaf()) {
                    long available = inventory.extract(node.getWhat(), demand, Actionable.MODULATE);
                    demand = Math.max(0, demand - available);
                }
                times = Math.max(calculation.minimumCrafts(node.getPattern()), divideCeil(demand, node.getOutputPerCraft()));
                node.setProductionDemand(demand);
                if (node.isLocalUnit() && demand > 0 && inventory != null) {
                    try {
                        var local = calculation.previewLocalUnit(node.getWhat(), node.getPatternCandidates(), demand,
                            Set.of(node.getWhat()), inventory);
                        graph.setLocalUnitPlan(node, local);
                        var boundaries = local.boundaryDemands();
                        node.includePlannedBoundary(boundaries);
                        node.setPlannedBoundaryDemands(boundaries);
                        times = local.craftTimes();
                    } catch (CraftBranchFailure failure) {
                        throw new IllegalStateException("Cannot plan local crafting node " + node.getWhat(), failure);
                    }
                }
                node.setCraftTimes(times);
            }

            var inputs = node.getInputs();
            int inputCount = inputs.size();
            if (inventory != null && !node.isLocalUnit() && node.getLocalComponentId() < 0
                && node.getPattern() != null && times > 0) {
                var outputs = node.getOutputs();
                // AE2 patterns may split a returned ingredient across several output slots. Account
                // for its reuse once per key, just as the executor does.
                if (outputs.size() > 2) {
                    var products = new KeyCounter();
                    for (var output : outputs)
                        if (!output.what().equals(node.getWhat())) KeyAmounts.addTo(products, output.what(), output.amount());
                    for (var it = KeyCounterOps.fastIterator(products); it.hasNext(); ) {
                        var entry = it.next();
                        supplyByproduct(inventory, inputs, times, entry.getKey(), entry.getLongValue());
                    }
                } else if (outputs.size() == 2) {
                    for (int i = 0; i < 2; i++) {
                        var output = outputs.get(i);
                        if (!output.what().equals(node.getWhat()))
                            supplyByproduct(inventory, inputs, times, output.what(), output.amount());
                    }
                }
            }

            var planned = node.isLocalUnit() ? node.getPlannedBoundaryDemands() : null;
            if (planned != null) {
                propagateLocalUnitBoundary(node, planned);
                continue;
            }
            if (node.getLocalComponentId() >= 0) continue;
            for (int i = 0; i < inputCount; i++) {
                var edge = inputs.get(i);
                // A solved component already planned what its nodes take from each other.
                if (!edge.cycleCut() && edge.producer() != null
                    && !(cyclic && topology.getComponentId(edge.producer()) == componentId)) {
                    edge.producer().addDemandAmount(edge.requiredForCrafts(times));
                }
            }
        }
    }

    private static void supplyByproduct(CraftingSimulationState inventory, List<CraftingGraphEdge> inputs,
                                        long times, AEKey key, long amount) {
        long made = KeyAmounts.multiply(key, amount, times);
        for (int i = 0, size = inputs.size(); i < size; i++) {
            var edge = inputs.get(i);
            if (edge.inputKey().equals(key)) made = KeyAmounts.subtract(key, made, edge.reusedForCrafts(times));
        }
        inventory.insert(key, made, Actionable.MODULATE);
    }

    private void solveCyclicComponent(CraftingGraph graph, CraftingGraphTopology topology,
                                      CraftingGraphTopology.Component component,
                                      @Nullable CraftingSimulationState inventory) throws InterruptedException {
        // Fixed flows can be solved directly from graph quantities. Callback-dependent and recursive
        // alternative allocations retain a component-local compatibility transaction.
        if (component.nodes().size() != 1) {
            var ring = ringEdges(topology, component);
            if ((ring == null || !solveRing(graph, component, ring, inventory))
                && !solveFixedComponent(graph, topology, component, inventory)) {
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
        var edgeList3 = ListTraversal.randomAccess(node.getInputs());
        Object[] edgeElements3 = ListTraversal.elements(edgeList3);
        for (int edgeIndex3 = 0, edgeCount3 = edgeList3.size(); edgeIndex3 < edgeCount3; edgeIndex3++) {
            var edge = ListTraversal.get(edgeList3, edgeElements3, edgeIndex3);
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
        var nodesList2 = ListTraversal.randomAccess(nodes);
        Object[] nodesElements2 = ListTraversal.elements(nodesList2);
        for (int i = 0; i < count; i++) indexes.put(ListTraversal.get(nodesList2, nodesElements2, i), i);
        // consumer[i] takes what node i makes
        int[] consumer = new int[count];
        for (int i = 0; i < count; i++) consumer[indexes.getInt(ring[i].producer())] = i;

        var made = BigInteger.ONE;
        var taken = BigInteger.ONE;
        var nodesList3 = ListTraversal.randomAccess(nodes);
        Object[] nodesElements3 = ListTraversal.elements(nodesList3);
        for (int i = 0; i < count; i++) {
            made = made.multiply(BigInteger.valueOf(ListTraversal.get(nodesList3, nodesElements3, i).getOutputPerCraft()));
            taken = taken.multiply(BigInteger.valueOf(ring[i].amountPerCraft()));
        }
        boolean growing = made.compareTo(taken) > 0;
        var root = graph.getRootNode();
        long reserveCrafts = growing ? this.calculation.getRecursiveIngredientReserveAmount() : 0;
        long[] demand = new long[count];
        long[] stock = new long[count];
        long[] reserve = new long[count];
        var nodesList4 = ListTraversal.randomAccess(nodes);
        Object[] nodesElements4 = ListTraversal.elements(nodesList4);
        for (int i = 0; i < count; i++) {
            var node = ListTraversal.get(nodesList4, nodesElements4, i);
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
            var nodesList5 = ListTraversal.randomAccess(nodes);
            Object[] nodesElements5 = ListTraversal.elements(nodesList5);
            for (int i = 0; i < count; i++)
                available[i] = KeyAmounts.add(ListTraversal.get(nodesList5, nodesElements5, i).getWhat(), stock[i], seed[i]);
            Arrays.fill(required, 0);
            long[] pending = runs.clone();
            boolean complete = false;
            for (int round = 0; round < MAX_RING_ROUNDS; round++) {
                if (round % RING_ROUNDS_PER_PAUSE == RING_ROUNDS_PER_PAUSE - 1) calculation.handlePausing();
                boolean progressed = false;
                int blocked = -1;
                long shortfall = Long.MAX_VALUE;
                var nodesList6 = ListTraversal.randomAccess(nodes);
                Object[] nodesElements6 = ListTraversal.elements(nodesList6);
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
                    var key = ListTraversal.get(nodesList6, nodesElements6, i).getWhat();
                    available[i] = KeyAmounts.add(key, available[i],
                        KeyAmounts.multiply(key, batch, ListTraversal.get(nodesList6, nodesElements6, i).getOutputPerCraft()));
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
            var nodesList7 = ListTraversal.randomAccess(nodes);
            Object[] nodesElements7 = ListTraversal.elements(nodesList7);
            for (int i = 0; i < count; i++) {
                var node = ListTraversal.get(nodesList7, nodesElements7, i);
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
            var nodesList8 = ListTraversal.randomAccess(nodes);
            Object[] nodesElements8 = ListTraversal.elements(nodesList8);
            for (int i = 0; i < runs.length; i++) {
                long taken = KeyAmounts.multiply(ListTraversal.get(nodesList8, nodesElements8, i).getWhat(), ring[consumer[i]].amountPerCraft(), runs[consumer[i]]);
                long internal = KeyAmounts.add(ListTraversal.get(nodesList8, nodesElements8, i).getWhat(), taken, reserve[i]);
                long supply = LongMath.saturatedAdd(stock[i], seed[i]);
                long needed = ListTraversal.get(nodesList8, nodesElements8, i) == root
                    ? KeyAmounts.add(ListTraversal.get(nodesList8, nodesElements8, i).getWhat(), demand[i], Math.max(0, internal - supply))
                    : Math.max(0, KeyAmounts.add(ListTraversal.get(nodesList8, nodesElements8, i).getWhat(), demand[i], internal) - supply);
                long times = divideCeil(needed, ListTraversal.get(nodesList8, nodesElements8, i).getOutputPerCraft());
                if (times != runs[i]) {
                    runs[i] = times;
                    changed = true;
                }
            }
            if (!changed) return true;
        }
        return false;
    }

    /**
     * Follow one circuit of required inputs. If x units must be produced here, the next producer
     * must make at least x * input / output + demand - stock. Compose those lower bounds exactly.
     * A bound x >= a*x + b with a >= 1 and b > 0 cannot have a nonnegative solution. Rounding,
     * additional inputs and startup seeds can only increase the requirement.
     */
    private static boolean diverges(List<CraftingGraphNode> nodes, Reference2IntOpenHashMap<CraftingGraphNode> indexes,
                                    long[] stock) {
        var path = new CraftingGraphEdge[nodes.size()];
        int index = 0;
        while (path[index] == null) {
            var edges = nodes.get(index).getInputs();
            for (int j = 0, size = edges.size(); j < size; j++) {
                var edge = edges.get(j);
                if (edge.producer() != null && edge.netInputPerCraft() > 0 && indexes.containsKey(edge.producer())) {
                    path[index] = edge;
                    break;
                }
            }
            if (path[index] == null) return false;
            index = indexes.getInt(path[index].producer());
        }
        // Alternative edges can make the selected circuit a proper subset of the SCC.
        // Ignore the incoming path and compose the bound exactly once around the circuit.
        int start = index;
        var inputs = BigInteger.ONE;
        var outputs = BigInteger.ONE;
        var deficit = BigInteger.ZERO;
        do {
            var edge = path[index];
            var input = BigInteger.valueOf(edge.netInputPerCraft());
            inputs = inputs.multiply(input);
            outputs = outputs.multiply(BigInteger.valueOf(nodes.get(index).getOutputPerCraft()));
            index = indexes.getInt(edge.producer());
            var shortfall = BigInteger.valueOf(nodes.get(index).getDemandAmount() - stock[index]);
            deficit = deficit.multiply(input).add(shortfall.multiply(outputs));
        } while (index != start);
        return inputs.compareTo(outputs) >= 0 && deficit.signum() > 0;
    }

    /**
     * Fixed-input components need quantities, not an expanded tree of repeated availability probes.
     */
    private boolean solveFixedComponent(CraftingGraph graph, CraftingGraphTopology topology,
                                        CraftingGraphTopology.Component component,
                                        @Nullable CraftingSimulationState inventory) throws InterruptedException {
        var nodes = component.nodes();
        var indexed = nodes.toArray(CraftingGraphNode[]::new);
        int count = indexed.length;
        var indexes = new Reference2IntOpenHashMap<CraftingGraphNode>(count);
        var stock = new long[count];
        var runs = new long[count];
        for (int i = 0; i < count; i++) {
            var node = indexed[i];
            if (node.getPattern() == null || node.getOutputPerCraft() <= 0
                || "recursive-alternatives".equals(node.getLocalReason())
                || "unsupported-pattern-semantics".equals(node.getLocalReason())
                || !calculation.hasFixedFlow(node.getPattern())) return false;
            indexes.put(node, i);
            stock[i] = inventory == null ? 0 : inventory.getAvailableAmount(node.getWhat());
        }
        boolean settled = false;
        var consumed = new long[count];
        try {
            for (int round = 0; round < MAX_RING_ROUNDS; round++) {
                if ((round & 255) == 0) calculation.handlePausing();
                if (round == 8 && diverges(nodes, indexes, stock)) return false;
                Arrays.fill(consumed, 0);
                for (int i = 0; i < count; i++) {
                    var edgeList7 = ListTraversal.randomAccess(indexed[i].getInputs());
                    Object[] edgeElements7 = ListTraversal.elements(edgeList7);
                    for (int edgeIndex7 = 0, edgeCount7 = edgeList7.size(); edgeIndex7 < edgeCount7; edgeIndex7++) {
                        var edge = ListTraversal.get(edgeList7, edgeElements7, edgeIndex7);
                        if (edge.producer() == null || topology.getComponentId(edge.producer()) != component.id())
                            continue;
                        int producer = indexes.getInt(edge.producer());
                        consumed[producer] = KeyAmounts.add(edge.inputKey(), consumed[producer],
                            edge.requiredForCrafts(runs[i]));
                    }
                }
                boolean changed = false;
                for (int i = 0; i < count; i++) {
                    var node = indexed[i];
                    long needed = node == graph.getRootNode()
                        ? KeyAmounts.add(node.getWhat(), node.getDemandAmount(), Math.max(0, consumed[i] - stock[i]))
                        : Math.max(0, KeyAmounts.add(node.getWhat(), node.getDemandAmount(), consumed[i]) - stock[i]);
                    long times = Math.max(calculation.minimumCrafts(node.getPattern()), divideCeil(needed, node.getOutputPerCraft()));
                    if (times > Long.MAX_VALUE / node.getOutputPerCraft()) return false;
                    if (times != runs[i]) {
                        runs[i] = times;
                        changed = true;
                    }
                }
                if (!changed) {
                    settled = true;
                    break;
                }
            }
        } catch (AmountOverflowException overflow) {
            // These are speculative fixed-point iterates, not an accepted material requirement.
            // A lossy component is resolved by its bounded local transaction.
            return false;
        }
        if (!settled) return false;
        var root = graph.getRootNode();
        if (indexes.containsKey(root)) {
            int index = indexes.getInt(root);
            // Stored output can start a cycle, but it cannot make a zero-gain or losing batch productive.
            if (consumed[index] > 0 && consumed[index] >= runs[index] * root.getOutputPerCraft()) return false;
        }
        var craftTimes = new Reference2LongOpenHashMap<CraftingGraphNode>(count);
        var output = new Reference2LongOpenHashMap<CraftingGraphNode>(count);
        var taken = new Reference2LongOpenHashMap<CraftingGraphNode>(count);
        var seeds = new Reference2ObjectOpenHashMap<CraftingGraphEdge, SccPlan.SeedLedger>();
        for (int i = 0; i < count; i++) {
            var node = indexed[i];
            node.setCraftTimes(runs[i]);
            craftTimes.put(node, runs[i]);
            output.put(node, KeyAmounts.multiply(node.getWhat(), runs[i], node.getOutputPerCraft()));
            var edgeList8 = ListTraversal.randomAccess(node.getInputs());
            Object[] edgeElements8 = ListTraversal.elements(edgeList8);
            for (int edgeIndex8 = 0, edgeCount8 = edgeList8.size(); edgeIndex8 < edgeCount8; edgeIndex8++) {
                var edge = ListTraversal.get(edgeList8, edgeElements8, edgeIndex8);
                if (edge.producer() == null || topology.getComponentId(edge.producer()) != component.id()) continue;
                int producer = indexes.getInt(edge.producer());
                if (i <= producer) continue;
                long needed = edge.requiredForCrafts(runs[i]);
                long available = Math.min(stock[producer], needed);
                stock[producer] -= available;
                edge.markCycleCut(available);
                KeyAmounts.add(edge.inputKey(), taken.addTo(edge.producer(), needed - available), needed - available);
                seeds.put(edge, new SccPlan.SeedLedger(available, 0, 0, 0));
            }
        }
        graph.setSccPlan(component.id(), SccPlan.ringPlan(component.id(), nodes, craftTimes, output, seeds, taken));
        return true;
    }

    private static long divideCeil(long dividend, long divisor) {
        if (dividend <= 0 || divisor <= 0) return 0;
        return 1 + (dividend - 1) / divisor;
    }
}
