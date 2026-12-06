package com.ae2cpi.crafting.graph;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import appeng.crafting.pattern.AECraftingPattern;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.crafting.KeyAmounts;
import com.ae2cpi.util.ListTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    /**
     * For each key reachable from the output, the pattern needing the least of the scarce keys per item it makes. On a
     * tie, the one of highest priority. Dynamic inputs are resolved in their local compatibility transaction.
     */
    public Object2ObjectMap<AEKey, IPatternDetails> choosePatterns(AEKey output, Object2DoubleOpenHashMap<AEKey> scarcity)
        throws InterruptedException {
        var chosen = new Object2ObjectOpenHashMap<AEKey, IPatternDetails>();
        price(output, scarcity, new Object2DoubleOpenHashMap<>(), chosen);
        return chosen;
    }

    private double price(AEKey what, Object2DoubleOpenHashMap<AEKey> scarcity, Object2DoubleOpenHashMap<AEKey> prices,
                         Map<AEKey, IPatternDetails> chosen) throws InterruptedException {
        if (prices.containsKey(what)) {
            return prices.getDouble(what);
        }
        double own = scarcity.getDouble(what);
        if (calc.canEmitFor(what)) {
            prices.put(what, 0);
            return 0;
        }
        var patterns = calc.getCraftingFor(what);
        // A cycle back to the key is priced as free, so cycles alone never change the choice
        prices.put(what, 0);
        calc.handlePausing();
        var primary = patterns.isEmpty() ? null : patterns.getFirst();
        IPatternDetails bestPattern = primary;
        double best = Double.POSITIVE_INFINITY;
        var patternsList = ListTraversal.randomAccess(patterns);
        Object[] patternsElements = ListTraversal.elements(patternsList);
        int patternsSize = patternsList.size();
        for (int patternIndex = 0, patternCount = patternsSize; patternIndex < patternCount; patternIndex++) {
            var pattern = ListTraversal.get(patternsList, patternsElements, patternIndex);
            long made = getRequestedOutputAmount(what, pattern);
            if (made <= 0) continue;
            double cost = 0;
            for (var input : pattern.getInputs()) {
                var possible = input.getPossibleInputs();
                if (possible.length == 0 || input.getMultiplier() <= 0) continue;
                double amount = (double) possible[0].amount() * input.getMultiplier();
                cost += amount * price(possible[0].what(), scarcity, prices, chosen);
            }
            cost /= made;
            if (cost < best) {
                best = cost;
                bestPattern = pattern;
            }
        }
        if (bestPattern != primary) {
            chosen.put(what, bestPattern);
        }
        double result = best == Double.POSITIVE_INFINITY ? own : own + best;
        prices.put(what, result);
        return result;
    }

    private boolean isNativePattern(IPatternDetails pattern, boolean pseudo) {
        if (pseudo) return true;
        if (pattern instanceof AECraftingPattern assembler
            && (assembler.canSubstitute() || assembler.canSubstituteFluids())) return false;
        if (!calc.hasFixedAssemblerResult(pattern)) return false;
        for (var input : pattern.getInputs()) {
            var possible = input.getPossibleInputs();
            if (possible.length != 1 || possible[0].amount() <= 0 || input.getMultiplier() <= 0
                || (!(pattern instanceof IMolecularAssemblerSupportedPattern)
                    && input.getRemainingKey(possible[0].what()) != null)) {
                return false;
            }
            if (calc.findFuzzyInputProducer(input) != null) return false;
        }
        return true;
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
        var requestStack = new ObjectOpenHashSet<AEKey>();

        var rootNode = buildNodeRecursive(output, graph, requestStack, true);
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

    private CraftingGraphNode buildNodeRecursive(
        AEKey what,
        CraftingGraph graph,
        Set<AEKey> requestStack,
        boolean root
    ) throws InterruptedException {
        long emitStart = this.trackPerformance ? System.nanoTime() : 0;
        boolean canEmit = calc.canEmitFor(what);
        if (this.trackPerformance) {
            this.emitLookupNanos += System.nanoTime() - emitStart;
        }
        if (canEmit) {
            var nodeKey = new CraftingGraph.NodeKey(what, null);
            var existing = graph.getNode(nodeKey);
            if (existing != null) {
                return existing;
            }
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

        var existing = graph.getNode(nodeKey);
        if (existing != null) {
            return existing;
        }

        if (requestStack.contains(what)) {
            return graph.getNode(nodeKey);
        }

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

        requestStack.add(what);
        calc.handlePausing();

        var graphInputs = new Object2LongLinkedOpenHashMap<AEKey>();
        var candidateList = ListTraversal.randomAccess(localUnit ? patterns : List.of(primaryPattern));
        Object[] candidateElements = ListTraversal.elements(candidateList);
        for (int candidateIndex = 0, candidateCount = candidateList.size(); candidateIndex < candidateCount; candidateIndex++) {
            var candidate = ListTraversal.get(candidateList, candidateElements, candidateIndex);
            for (var input : candidate.getInputs()) {
                for (var stack : input.getPossibleInputs()) {
                    var key = stack.what();
                    long amount = KeyAmounts.multiply(key, stack.amount(), input.getMultiplier());
                    if (localUnit) graphInputs.put(key, Math.max(graphInputs.getLong(key), amount));
                    else KeyAmounts.addTo(graphInputs, key, amount);
                }
                if (localUnit) {
                    var fuzzy = calc.findFuzzyInputProducer(input);
                    if (fuzzy != null) graphInputs.put(fuzzy, Math.max(graphInputs.getLong(fuzzy),
                        KeyAmounts.multiply(fuzzy, input.getPossibleInputs()[0].amount(), input.getMultiplier())));
                }
            }
        }
        for (var graphInput : Object2LongMaps.fastIterable(graphInputs)) {
            var inputKey = graphInput.getKey();
            long inputAmount = graphInput.getLongValue();

            var childNode = buildNodeRecursive(inputKey, graph, requestStack, false);

            var edge = new CraftingGraphEdge(inputKey, inputAmount, childNode,
                pseudo);
            boolean fixedFlow = calc.hasFixedFlow(primaryPattern);
            if (fixedFlow) {
                long nativeAmount = 0;
                for (var input : primaryPattern.getInputs()) {
                    var first = input.getPossibleInputs()[0];
                    if (inputKey.equals(first.what())) nativeAmount = KeyAmounts.add(inputKey, nativeAmount,
                        KeyAmounts.multiply(inputKey, first.amount(), input.getMultiplier()));
                }
                edge.setNativeAmountPerCraft(nativeAmount);
            }
            if (fixedFlow && !inputKey.equals(what)) {
                long returned = 0;
                var outputList2 = ListTraversal.randomAccess(primaryPattern.getOutputs());
                Object[] outputElements2 = ListTraversal.elements(outputList2);
                for (int outputIndex2 = 0, outputCount2 = outputList2.size(); outputIndex2 < outputCount2; outputIndex2++) {
                    var output = ListTraversal.get(outputList2, outputElements2, outputIndex2);
                    if (inputKey.equals(output.what()))
                        returned = KeyAmounts.add(inputKey, returned, output.amount());
                }
                long unit = 0;
                for (var input : primaryPattern.getInputs()) {
                    var first = input.getPossibleInputs()[0];
                    if (first.what().equals(inputKey)) unit = unit == 0 ? first.amount()
                        : LongMath.gcd(unit, first.amount());
                }
                edge.setReturnedPerCraft(returned, Math.max(1, unit));
            }
            node.addInput(edge);

            if (childNode != null) {
                childNode.addParent(node);
            }
        }

        requestStack.remove(what);
        return node;
    }
}
