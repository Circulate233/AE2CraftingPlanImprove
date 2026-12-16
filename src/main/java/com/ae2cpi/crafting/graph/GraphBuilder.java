package com.ae2cpi.crafting.graph;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import appeng.crafting.pattern.AECraftingPattern;
import com.ae2cpi.crafting.CraftingPlan;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.crafting.KeyAmounts;
import com.ae2cpi.util.ListTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2DoubleMap;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

public class GraphBuilder {
    private final ImprovedCraftingCalculation calc;
    private final boolean trackPerformance;
    private long patternLookupNanos;
    private long emitLookupNanos;
    private long nodeCount;

    public GraphBuilder(ImprovedCraftingCalculation calc) {
        this.calc = calc;
        this.trackPerformance = calc.isPerformanceTrackingEnabled();
    }

    private static long getRequestedOutputAmount(AEKey what, IPatternDetails pattern) {
        var outputs = pattern.getOutputs();
        long requestedOutputAmount = 0;
        var outputList = ListTraversal.randomAccess(outputs);
        Object[] outputElements = ListTraversal.elements(outputList);
        for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
            var output = ListTraversal.get(outputList, outputElements, outputIndex);
            if (output.amount() <= 0) {
                throw invalidPattern("empty pattern output");
            }
            if (output.what().equals(what)) {
                requestedOutputAmount = KeyAmounts.add(what, requestedOutputAmount, output.amount());
            }
        }
        if (requestedOutputAmount <= 0) {
            throw invalidPattern("mismatched pattern outputs");
        }
        return requestedOutputAmount;
    }

    private static long candidateOutputAmount(AEKey what, IPatternDetails pattern) {
        long amount = 0;
        for (var output : pattern.getOutputs()) {
            if (output.amount() > 0 && output.what().equals(what)) {
                amount = KeyAmounts.add(what, amount, output.amount());
            }
        }
        return amount;
    }

    public Map<AEKey, IPatternDetails> choosePatterns(AEKey output, Object2DoubleMap<AEKey> scarcity)
        throws InterruptedException {
        return choosePatterns(buildGraph(output, 1), scarcity, null);
    }

    /**
     * Price dependencies before consumers on the existing graph. Within a cycle only a route from outside
     * the component supplies an initial price. A back edge to an unresolved material is never free.
     */
    public Object2ObjectMap<AEKey, IPatternDetails> choosePatterns(CraftingGraph graph,
                                                                   Object2DoubleMap<AEKey> scarcity,
                                                                   @Nullable CraftingPlan plan)
        throws InterruptedException {
        var chosen = new Object2ObjectLinkedOpenHashMap<AEKey, IPatternDetails>();
        var prices = new double[graph.getNodeCount()];
        var topology = graph.getTopology();
        var order = topology.getTopologicalOrder();
        for (int i = order.size() - 1; i >= 0; ) {
            var node = order.get(i);
            if (!topology.isCyclic(node)) {
                prices[node.getOrdinal()] = price(graph, node, scarcity, prices, chosen, plan);
                i--;
                continue;
            }
            var members = topology.getComponents().get(topology.getComponentId(node)).nodes();
            int count = members.size();
            for (int j = 0; j < count; j++) prices[members.get(j).getOrdinal()] = Double.POSITIVE_INFINITY;
            // A simple route needs at most one visit per component member. Productive feedback, stock and
            // startup seeds are still handled by the quantity solver, not inferred from these estimates.
            for (int round = 0; round < count; round++) {
                boolean changed = false;
                for (int j = 0; j < count; j++) {
                    var member = members.get(j);
                    int index = member.getOrdinal();
                    double price = price(graph, member, scarcity, prices, null, null);
                    if (price < prices[index]) {
                        prices[index] = price;
                        changed = true;
                    }
                }
                if (!changed) break;
            }
            for (int j = 0; j < count; j++) {
                var member = members.get(j);
                if (member.getPatternCandidates().size() > 1) price(graph, member, scarcity, prices, chosen, plan);
            }
            // A closed component may be supplied by an existing seed. Propagate its own scarcity without
            // pricing an unavailable conversion as an infinite cost for all of its external consumers.
            for (int j = 0; j < count; j++) {
                var member = members.get(j);
                if (!Double.isFinite(prices[member.getOrdinal()]))
                    prices[member.getOrdinal()] = scarcity.getDouble(member.getWhat());
            }
            i -= count;
        }
        return chosen;
    }

    private double price(CraftingGraph graph, CraftingGraphNode node, Object2DoubleMap<AEKey> scarcity,
                         double[] prices, @Nullable Map<AEKey, IPatternDetails> chosen, @Nullable CraftingPlan plan)
        throws InterruptedException {
        calc.handlePausing();
        if (node.isEmitter()) return 0;
        var what = node.getWhat();
        var patterns = node.getPatternCandidates();
        double best = Double.POSITIVE_INFINITY;
        IPatternDetails selected = null;
        for (int index = 0, size = patterns.size(); index < size; index++) {
            var pattern = patterns.get(index);
            long made = index == 0 ? node.getOutputPerCraft() : candidateOutputAmount(what, pattern);
            double cost = 0;
            for (var input : pattern.getInputs()) {
                var possible = input.getPossibleInputs();
                if (possible.length == 0 || input.getMultiplier() <= 0 || possible[0].amount() <= 0) continue;
                var key = possible[0].what();
                if (key.equals(what)) {
                    if (possible[0].amount() > made / input.getMultiplier()) {
                        made = 0;
                        break;
                    }
                    made -= possible[0].amount() * input.getMultiplier();
                    continue;
                }
                var child = graph.getNodeFor(key);
                double amount = (double) possible[0].amount() * input.getMultiplier();
                cost += amount * (child == null ? scarcity.getDouble(key) : prices[child.getOrdinal()]);
            }
            if (made <= 0) continue;
            cost /= made;
            if (index > 0 && cost > 0 && plan != null && calc.canSupplyFromSurplus(node, pattern, made, plan)) {
                cost = 0;
            }
            if (cost < best) {
                best = cost;
                selected = pattern;
                if (cost == 0) break;
            }
        }
        if (chosen != null && selected != null && selected != node.getPattern()) chosen.put(what, selected);
        return scarcity.getDouble(what) + (patterns.isEmpty() ? 0 : best);
    }

    private boolean isNativePattern(IPatternDetails pattern, boolean pseudo) {
        if (pseudo) return true;
        if (pattern instanceof AECraftingPattern assembler
            && (assembler.canSubstitute() || assembler.canSubstituteFluids())) return false;
        for (var input : pattern.getInputs()) {
            var possible = input.getPossibleInputs();
            if (possible.length != 1 || possible[0].amount() <= 0 || input.getMultiplier() <= 0
                || (!(pattern instanceof IMolecularAssemblerSupportedPattern)
                    && input.getRemainingKey(possible[0].what()) != null)) {
                return false;
            }
            if (calc.findFuzzyInputProducer(input) != null) return false;
        }
        return calc.hasFixedAssemblerResult(pattern);
    }

    private static IllegalArgumentException invalidPattern(String reason) {
        return new IllegalArgumentException("Invalid graph crafting pattern: " + reason);
    }

    public CraftingGraph buildGraph(AEKey output, long requestedAmount) throws InterruptedException {
        long start = this.trackPerformance ? System.nanoTime() : 0;
        this.patternLookupNanos = 0;
        this.emitLookupNanos = 0;
        this.nodeCount = 0;
        var graph = new CraftingGraph();

        var rootNode = buildNodeRecursive(output, graph, true);
        if (rootNode == null) throw new IllegalStateException("Graph root was not created");
        graph.setRootNode(rootNode);
        rootNode.setDemandAmount(requestedAmount);

        if (this.trackPerformance) {
            long total = System.nanoTime() - start;
            calc.recordPerformanceCount("buildGraphNodes", nodeCount);
            calc.recordPerformanceStage("buildGraphPatternLookup", patternLookupNanos);
            calc.recordPerformanceStage("buildGraphEmitLookup", emitLookupNanos);
            calc.recordPerformanceStage("buildGraphStructure",
                Math.max(0, total - patternLookupNanos - emitLookupNanos));
        }
        return graph;
    }

    public void addBoundary(CraftingGraph graph, CraftingGraphNode consumer, AEKey key)
        throws InterruptedException {
        var producer = buildNodeRecursive(key, graph, false);
        consumer.addInput(new CraftingGraphEdge(key, 0, producer, false));
        if (producer != null) producer.addParent(consumer);
        graph.invalidateTopology();
    }

    private CraftingGraphNode buildNodeRecursive(
        AEKey what,
        CraftingGraph graph,
        boolean root
    ) throws InterruptedException {
        var existing = graph.getNodeFor(what);
        if (existing != null) return existing;
        long emitStart = this.trackPerformance ? System.nanoTime() : 0;
        boolean canEmit = calc.canEmitFor(what);
        if (this.trackPerformance) {
            this.emitLookupNanos += System.nanoTime() - emitStart;
        }
        if (canEmit) {
            var nodeKey = new CraftingGraph.NodeKey(what, null);
            var emitter = new CraftingGraphNode(what, null, List.of(new GenericStack(what, 1)), 1);
            graph.putNode(nodeKey, emitter);
            this.nodeCount++;
            return emitter;
        }

        long patternStart = this.trackPerformance ? System.nanoTime() : 0;
        var patterns = calc.getCraftingFor(what);
        if (this.trackPerformance) {
            this.patternLookupNanos += System.nanoTime() - patternStart;
        }
        if (patterns.isEmpty()) {
            if (root) {
                var nodeKey = new CraftingGraph.NodeKey(what, null);
                var leaf = new CraftingGraphNode(what, null, List.of(), 1, false, true);
                graph.putNode(nodeKey, leaf);
                this.nodeCount++;
                return leaf;
            }
            return null;
        }
        boolean localUnit = patterns.size() > 1;
        boolean recursiveAlternatives = false;
        if (patterns.size() > 1) {
            graph.markAlternatives();
            // Recursive producers with different fuels can each cover a share of the request.
            var patternList = ListTraversal.randomAccess(patterns);
            Object[] patternElements = ListTraversal.elements(patternList);
            recursive:
            for (int patternIndex2 = 0, patternCount2 = patternList.size(); patternIndex2 < patternCount2; patternIndex2++) {
                var pattern = ListTraversal.get(patternList, patternElements, patternIndex2);
                for (var input : pattern.getInputs()) {
                    for (var stack : input.getPossibleInputs())
                        if (stack.what().equals(what)) {
                            recursiveAlternatives = true;
                            break recursive;
                        }
                }
            }
        }
        String localReason = recursiveAlternatives ? "recursive-alternatives" : localUnit ? "pattern-alternatives" : null;

        var primaryPattern = patterns.getFirst();
        var nodeKey = new CraftingGraph.NodeKey(what, primaryPattern);

        long outputAmount = getRequestedOutputAmount(what, primaryPattern);
        if (outputAmount <= 0) {
            throw invalidPattern("mismatched pattern outputs");
        }
        boolean pseudo = calc.isPseudo(primaryPattern);
        if (!localUnit && !isNativePattern(primaryPattern, pseudo)) {
            localUnit = true;
            localReason = "unsupported-pattern-semantics";
        }
        var node = new CraftingGraphNode(what, primaryPattern, patterns, primaryPattern.getOutputs(), outputAmount,
            localUnit, false, localReason);
        graph.putNode(nodeKey, node);
        this.nodeCount++;

        calc.handlePausing();

        if (!localUnit && !pseudo) {
            buildExactInputs(node, graph);
            return node;
        }

        var graphInputs = new Object2LongLinkedOpenHashMap<AEKey>();
        var candidateList = ListTraversal.randomAccess(localUnit ? patterns : List.of(primaryPattern));
        Object[] candidateElements = ListTraversal.elements(candidateList);
        for (int candidateIndex = 0, candidateCount = candidateList.size(); candidateIndex < candidateCount; candidateIndex++) {
            var candidate = ListTraversal.get(candidateList, candidateElements, candidateIndex);
            var amounts = new Object2LongLinkedOpenHashMap<AEKey>();
            for (var input : candidate.getInputs()) {
                for (var stack : input.getPossibleInputs()) {
                    var key = stack.what();
                    long amount = KeyAmounts.multiply(key, stack.amount(), input.getMultiplier());
                    KeyAmounts.addTo(amounts, key, amount);
                }
                if (localUnit) {
                    var fuzzy = calc.findFuzzyInputProducer(input);
                    if (fuzzy != null) amounts.put(fuzzy, Math.max(amounts.getLong(fuzzy),
                        KeyAmounts.multiply(fuzzy, input.getPossibleInputs()[0].amount(), input.getMultiplier())));
                }
            }
            // Repeated slots are simultaneous, while only one candidate is selected for each craft.
            for (var entry : Object2LongMaps.fastIterable(amounts)) {
                var key = entry.getKey();
                graphInputs.put(key, Math.max(graphInputs.getLong(key), entry.getLongValue()));
            }
        }
        boolean fixedFlow = calc.hasFixedFlow(primaryPattern);
        var primaryInputs = new Object2LongLinkedOpenHashMap<AEKey>();
        var units = new Object2LongOpenHashMap<AEKey>();
        var returns = new Object2LongLinkedOpenHashMap<AEKey>();
        if (fixedFlow) {
            for (var input : primaryPattern.getInputs()) {
                var stack = input.getPossibleInputs()[0];
                var key = stack.what();
                KeyAmounts.addTo(primaryInputs, key, KeyAmounts.multiply(key, stack.amount(), input.getMultiplier()));
                units.put(key, LongMath.gcd(units.getLong(key), stack.amount()));
            }
            for (var output : primaryPattern.getOutputs()) {
                if (!output.what().equals(what) && graphInputs.containsKey(output.what()))
                    KeyAmounts.addTo(returns, output.what(), output.amount());
            }
        }
        for (var graphInput : Object2LongMaps.fastIterable(graphInputs)) {
            var inputKey = graphInput.getKey();
            long inputAmount = graphInput.getLongValue();

            var childNode = buildNodeRecursive(inputKey, graph, false);

            var edge = new CraftingGraphEdge(inputKey, inputAmount, childNode,
                pseudo);
            if (fixedFlow) {
                edge.setNativeAmountPerCraft(primaryInputs.getLong(inputKey));
                edge.setReturnedPerCraft(returns.getLong(inputKey), Math.max(1, units.getLong(inputKey)));
            }
            node.addInput(edge);

            if (childNode != null) {
                childNode.addParent(node);
            }
        }

        return node;
    }

    private void buildExactInputs(CraftingGraphNode node, CraftingGraph graph)
        throws InterruptedException {
        var pattern = node.getPattern();
        var slots = pattern.getInputs();
        if (slots.length <= 1) {
            // Most ordinary producers have one slot. Avoid allocating any temporary hash tables for them.
            if (slots.length == 0) {
                return;
            }
            var input = slots[0];
            var stack = input.getPossibleInputs()[0];
            long amount = KeyAmounts.multiply(stack.what(), stack.amount(), input.getMultiplier());
            long returned = 0;
            if (!stack.what().equals(node.getWhat())) {
                var outputs = node.getOutputs();
                for (int i = 0, size = outputs.size(); i < size; i++) {
                    var output = outputs.get(i);
                    if (output.what().equals(stack.what())) {
                        returned = KeyAmounts.add(stack.what(), returned, output.amount());
                    }
                }
            }
            addExactEdge(node, graph, stack.what(), amount, stack.amount(), returned);
            return;
        }

        var amounts = new Object2LongLinkedOpenHashMap<AEKey>();
        // A unit-sized first slot fixes the GCD at one regardless of later duplicates.
        Object2LongOpenHashMap<AEKey> extractionUnits = null;
        for (var input : slots) {
            var stack = input.getPossibleInputs()[0];
            var key = stack.what();
            long amount = KeyAmounts.multiply(key, stack.amount(), input.getMultiplier());
            long previous = amounts.addTo(key, amount);
            KeyAmounts.add(key, previous, amount);
            if (previous == 0) {
                if (stack.amount() == 1) continue;
                if (extractionUnits == null) {
                    extractionUnits = new Object2LongOpenHashMap<>();
                    extractionUnits.defaultReturnValue(1);
                }
                extractionUnits.put(key, stack.amount());
            } else if (extractionUnits != null) {
                long unit = extractionUnits.getLong(key);
                if (unit > 1 && unit != stack.amount()) extractionUnits.put(key, LongMath.gcd(unit, stack.amount()));
            }
        }

        // A single output can only be the requested key, which never counts as an input return.
        Object2LongLinkedOpenHashMap<AEKey> returned = null;
        var outputs = node.getOutputs();
        int outputCount = outputs.size();
        if (outputCount > 1) {
            returned = new Object2LongLinkedOpenHashMap<>();
            for (int i = 0; i < outputCount; i++) {
                var output = outputs.get(i);
                if (!output.what().equals(node.getWhat()) && amounts.containsKey(output.what())) {
                    KeyAmounts.addTo(returned, output.what(), output.amount());
                }
            }
        }
        for (var iterator = Object2LongMaps.fastIterator(amounts); iterator.hasNext(); ) {
            var input = iterator.next();
            var key = input.getKey();
            addExactEdge(node, graph, key, input.getLongValue(), extractionUnits == null ? 1 : extractionUnits.getLong(key),
                returned == null ? 0 : returned.getLong(key));
        }
    }

    private void addExactEdge(CraftingGraphNode node, CraftingGraph graph,
                              AEKey key, long amount, long extractionUnit, long returned)
        throws InterruptedException {
        var child = buildNodeRecursive(key, graph, false);
        var edge = new CraftingGraphEdge(key, amount, child, false);
        edge.setReturnedPerCraft(returned, extractionUnit);
        node.addInput(edge);
        if (child != null) child.addParent(node);
    }
}
