package com.ae2cpi.crafting;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import com.ae2cpi.crafting.graph.CraftingGraphNode;
import com.ae2cpi.crafting.graph.LocalComponentPlan;
import com.ae2cpi.crafting.inv.ChildCraftingSimulationState;
import com.ae2cpi.crafting.inv.CraftingSimulationState;
import com.ae2cpi.util.ListTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.List;

/**
 * Bulk balance for fixed SCC recipes, accepted only with an executable CPU replay certificate.
 */
final class StaticComponentPlanner {
    private static final int MAX_ROUNDS = 256;

    static @Nullable Result tryPlan(ImprovedCraftingCalculation calculation, List<CraftingGraphNode> nodes,
                                    @Nullable CraftingGraphNode requested, long requestedAmount,
                                    CraftingSimulationState parent) throws InterruptedException {
        var indexes = new Object2IntOpenHashMap<AEKey>();
        indexes.defaultReturnValue(-1);
        var patterns = new IPatternDetails[nodes.size()];
        var balances = new BigInteger[nodes.size()];
        var demands = new long[nodes.size()];
        var stock = new long[nodes.size()];
        var reservePerBatch = new long[nodes.size()];
        var pinnedInputs = new ObjectOpenHashSet<AEKey>();
        var nodesList = ListTraversal.randomAccess(nodes);
        Object[] nodesElements = ListTraversal.elements(nodesList);
        int nodesSize = nodesList.size();
        for (int i = 0; i < nodesSize; i++) indexes.put(ListTraversal.get(nodesList, nodesElements, i).getWhat(), i);
        var nodesList2 = ListTraversal.randomAccess(nodes);
        Object[] nodesElements2 = ListTraversal.elements(nodesList2);
        int nodesSize2 = nodesList2.size();
        for (int i = 0; i < nodesSize2; i++) {
            var node = ListTraversal.get(nodesList2, nodesElements2, i);
            // Recipe callbacks and fuzzy substitutions remain local compatibility transactions.
            var candidateList = ListTraversal.randomAccess(node.getPatternCandidates());
            Object[] candidateElements = ListTraversal.elements(candidateList);
            for (int candidateIndex = 0, candidateCount = candidateList.size(); candidateIndex < candidateCount; candidateIndex++) {
                var candidate = ListTraversal.get(candidateList, candidateElements, candidateIndex);
                if (candidate instanceof IMolecularAssemblerSupportedPattern || calculation.isPseudo(candidate))
                    return unavailable(nodes, "recipe callback");
                for (var input : candidate.getInputs()) {
                    var possible = input.getPossibleInputs();
                    if (possible.length == 0 || possible[0].amount() <= 0 || input.getMultiplier() <= 0
                        || input.getRemainingKey(possible[0].what()) != null)
                        return unavailable(nodes, "container input");
                    if (possible.length > 1) pinnedInputs.add(possible[0].what());
                }
                if (patterns[i] == null && net(candidate, node.getWhat()) > 0) patterns[i] = candidate;
            }
            stock[i] = parent.getAvailableAmount(node.getWhat());
            balances[i] = node.getWhat().equals(calculation.getOutput()) ? BigInteger.ZERO : BigInteger.valueOf(stock[i]);
            demands[i] = requested == null ? node.getDemandAmount() : node == requested ? requestedAmount : 0;
        }
        for (var pattern : patterns) {
            if (pattern == null) continue;
            for (var input : pattern.getInputs()) {
                var stack = input.getPossibleInputs()[0];
                var index = indexes.getInt(stack.what());
                if (index >= 0) reservePerBatch[index] = Math.max(reservePerBatch[index],
                    KeyAmounts.multiply(stack.what(), stack.amount(), input.getMultiplier()));
            }
        }
        var targets = demands.clone();
        // SCC membership does not make every intermediate a reusable seed. Reserve actual
        // circulating seeds after the executable schedule establishes their lifetimes.
        var crafts = new Object2LongOpenHashMap<IPatternDetails>();
        boolean balanced = false;
        try {
            for (int round = 0; round < MAX_ROUNDS; round++) {
                calculation.handlePausing();
                var nodesList3 = ListTraversal.randomAccess(nodes);
                Object[] nodesElements3 = ListTraversal.elements(nodesList3);
                int nodesSize3 = nodesList3.size();
                for (int i = 0; i < nodesSize3; i++) {
                    var deficit = BigInteger.valueOf(targets[i]).subtract(balances[i]);
                    if (patterns[i] == null) continue;
                    var pattern = patterns[i];
                    long gain = net(pattern, ListTraversal.get(nodesList3, nodesElements3, i).getWhat());
                    long times = Math.max(0, deficit.add(BigInteger.valueOf(gain - 1))
                                                    .divide(BigInteger.valueOf(gain)).longValueExact());
                    times = Math.max(times, calculation.minimumCrafts(pattern) - crafts.getLong(pattern));
                    if (times <= 0) continue;
                    KeyCounterOps.addExact(crafts, pattern, times);
                    for (var input : pattern.getInputs()) {
                        var stack = input.getPossibleInputs()[0];
                        var index = indexes.getInt(stack.what());
                        if (index >= 0) balances[index] = balances[index].subtract(BigInteger.valueOf(stack.amount())
                                                                                             .multiply(BigInteger.valueOf(input.getMultiplier())).multiply(BigInteger.valueOf(times)));
                    }
                    var outputList = ListTraversal.randomAccess(pattern.getOutputs());
                    Object[] outputElements = ListTraversal.elements(outputList);
                    for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                        var output = ListTraversal.get(outputList, outputElements, outputIndex);
                        var index = indexes.getInt(output.what());
                        if (index >= 0) balances[index] = balances[index].add(BigInteger.valueOf(output.amount())
                                                                                        .multiply(BigInteger.valueOf(times)));
                    }
                }
                balanced = true;
                int nodesSize4 = nodes.size();
                for (int i = 0; i < nodesSize4; i++) {
                    if (balances[i].compareTo(BigInteger.valueOf(targets[i])) < 0) {
                        balanced = false;
                        break;
                    }
                }
                if (balanced) break;
            }
        } catch (ArithmeticException excessiveProbe) {
            return null;
        }
        if (!balanced) return unavailable(nodes, "balance did not converge");

        CraftingGraphNode delivery = requested;
        var nodesList4 = ListTraversal.randomAccess(nodes);
        Object[] nodesElements4 = ListTraversal.elements(nodesList4);
        int nodesSize5 = nodesList4.size();
        for (int i = 0; delivery == null && i < nodesSize5; i++)
            if (demands[i] > 0) delivery = ListTraversal.get(nodesList4, nodesElements4, i);
        if (delivery == null) return null;
        int deliveryIndex = indexes.getInt(delivery.getWhat());
        var output = new GenericStack(delivery.getWhat(), demands[deliveryIndex]);
        var totals = new KeyCounter();
        var consumed = new KeyCounter();
        try {
            for (var task : Object2LongMaps.fastIterable(crafts)) {
                for (var input : task.getKey().getInputs()) {
                    var stack = input.getPossibleInputs()[0];
                    long amount = KeyAmounts.multiply(stack.what(), stack.amount(),
                        KeyAmounts.multiply(stack.what(), input.getMultiplier(), task.getLongValue()));
                    KeyAmounts.addTo(consumed, stack.what(), amount);
                    KeyAmounts.addTo(totals, stack.what(), -amount);
                }
                var productList = ListTraversal.randomAccess(task.getKey().getOutputs());
                Object[] productElements = ListTraversal.elements(productList);
                for (int productIndex = 0, productCount = productList.size(); productIndex < productCount; productIndex++) {
                    var product = ListTraversal.get(productList, productElements, productIndex);
                    KeyAmounts.addTo(totals, product.what(),
                        KeyAmounts.multiply(product.what(), product.amount(), task.getLongValue()));
                }
            }
        } catch (AmountOverflowException excessiveProbe) {
            return null;
        }
        for (var key : pinnedInputs)
            if (parent.getAvailableAmount(key) < consumed.get(key))
                return unavailable(nodes, "substitution needs stock: " + key);
        var supply = new KeyCounter();
        var nodesList5 = ListTraversal.randomAccess(nodes);
        Object[] nodesElements5 = ListTraversal.elements(nodesList5);
        int nodesSize6 = nodesList5.size();
        for (int i = 0; i < nodesSize6; i++) {
            var key = ListTraversal.get(nodesList5, nodesElements5, i).getWhat();
            long bound = LongMath.saturatedAdd(consumed.get(key), targets[i]);
            supply.set(key, Math.min(stock[i], bound));
        }
        // Boundary supply is symbolic here. Starting with the finite aggregate bound lets the replay
        // discover its exact reusable peak in one pass, rather than injecting one craft's fuel at a time.
        for (var entryIterator = KeyCounterOps.fastIterator(consumed); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            if (!indexes.containsKey(entry.getKey())) supply.set(entry.getKey(), entry.getLongValue());
        }
        var probe = provisional(output, supply, new KeyCounter(), crafts);
        final KeyCounter extra;
        final KeyCounter required;
        try {
            if (crafts.isEmpty()) {
                required = new KeyCounter();
            } else {
                var schedule = StaticCraftingSchedule.build(probe, calculation, true);
                if (schedule == null) return unavailable(nodes, "no compressed schedule");
                extra = schedule.extra();
                probe = provisional(output, supply, extra, crafts);
                probe.recordDispatchOrder(schedule.order());
                required = CraftingOrderReplay.requiredStock(probe, schedule.order(), calculation);
            }
        } catch (CraftingCalculationFailure | AmountOverflowException unsuitableSchedule) {
            return null;
        }
        if (required == null) return null;

        var used = new KeyCounter();
        var missing = new KeyCounter();
        var boundary = new KeyCounter();
        for (var entryIterator2 = KeyCounterOps.fastIterator(required); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            if (!indexes.containsKey(entry.getKey())) boundary.set(entry.getKey(), entry.getLongValue());
        }
        var nodesList6 = ListTraversal.randomAccess(nodes);
        Object[] nodesElements6 = ListTraversal.elements(nodesList6);
        int nodesSize7 = nodesList6.size();
        for (int i = 0; i < nodesSize7; i++) {
            var key = ListTraversal.get(nodesList6, nodesElements6, i).getWhat();
            long deliverySupply = Math.max(0, KeyAmounts.subtract(key, targets[i], totals.get(key)));
            long needed = Math.max(required.get(key), deliverySupply);
            long taken = Math.min(stock[i], needed);
            used.set(key, taken);
            missing.set(key, needed - taken);
        }
        var certifiedSupply = new KeyCounter();
        KeyCounterOps.addAll(certifiedSupply, used);
        KeyCounterOps.addAll(certifiedSupply, boundary);
        var certified = provisional(output, certifiedSupply, missing, crafts);
        certified.recordDispatchOrder(probe.dispatchOrder());
        if (!CraftingCpuReplay.runs(certified, calculation)) return null;

        var marker = calculation.createCalculationMarker();
        try {
            var inventory = new ChildCraftingSimulationState(parent);
            for (var entryIterator3 = KeyCounterOps.fastIterator(used); entryIterator3.hasNext(); ) {
                var entry = entryIterator3.next();
                long taken = inventory.extract(entry.getKey(), entry.getLongValue(), Actionable.MODULATE);
                if (taken != entry.getLongValue()) return null;
                inventory.insert(entry.getKey(), taken, Actionable.MODULATE);
            }
            var delta = new KeyCounter();
            KeyCounterOps.addAll(delta, totals);
            KeyCounterOps.addAll(delta, boundary);
            KeyCounterOps.addAll(delta, missing);
            for (var entryIterator4 = KeyCounterOps.fastIterator(delta); entryIterator4.hasNext(); ) {
                var entry = entryIterator4.next();
                if (entry.getLongValue() >= 0)
                    inventory.insert(entry.getKey(), entry.getLongValue(), Actionable.MODULATE);
                else if (inventory.extract(entry.getKey(), -entry.getLongValue(), Actionable.MODULATE) != -entry.getLongValue())
                    return null;
            }
            for (var entryIterator5 = KeyCounterOps.fastIterator(missing); entryIterator5.hasNext(); ) {
                var entry = entryIterator5.next();
                if (entry.getLongValue() > 0) calculation.addMissing(entry.getKey(), entry.getLongValue());
            }
            var nodesList7 = ListTraversal.randomAccess(nodes);
            Object[] nodesElements7 = ListTraversal.elements(nodesList7);
            int nodesSize8 = nodesList7.size();
            for (int i = 0; i < nodesSize8; i++) {
                var key = ListTraversal.get(nodesList7, nodesElements7, i).getWhat();
                boolean directFeedback = false;
                if (patterns[i] != null) for (var input : patterns[i].getInputs()) {
                    if (input.getPossibleInputs()[0].what().equals(key)) {
                        directFeedback = true;
                        break;
                    }
                }
                if (directFeedback && required.get(key) > 0 && consumed.get(key) > 0 && totals.get(key) >= 0)
                    calculation.recordGraphRecursiveSeed(
                        delivery.getWhat(), key, Math.addExact(used.get(key), missing.get(key)), used.get(key),
                        missing.get(key), reservePerBatch[i]);
            }
            for (var task : Object2LongMaps.fastIterable(crafts)) {
                inventory.addCrafting(task.getKey(), task.getLongValue());
                inventory.addBytes(task.getLongValue());
                for (var input : task.getKey().getInputs()) {
                    var stack = input.getPossibleInputs()[0];
                    inventory.addStackBytes(stack.what(), stack.amount(),
                        KeyAmounts.multiply(stack.what(), input.getMultiplier(), task.getLongValue()));
                }
            }
            var entries = new ObjectArrayList<LocalComponentPlan.Entry>();
            int nodesSize9 = nodes.size();
            for (int i = 0; i < nodesSize9; i++) {
                long times = patterns[i] == null ? 0 : crafts.getLong(patterns[i]);
                entries.add(new LocalComponentPlan.Entry(i, times > 0 ? patterns[i] : null, times, null));
            }
            var calculationDelta = calculation.createCalculationDelta(marker);
            return new Result(new LocalComponentPlan(entries, boundary, inventory.freezeDiff(), calculationDelta), calculationDelta);
        } finally {
            calculation.restoreCalculationMarker(marker);
        }
    }

    private static long net(IPatternDetails pattern, AEKey key) {
        long result = 0;
        var outputList2 = ListTraversal.randomAccess(pattern.getOutputs());
        Object[] outputElements2 = ListTraversal.elements(outputList2);
        for (int outputIndex2 = 0, outputCount2 = outputList2.size(); outputIndex2 < outputCount2; outputIndex2++) {
            var output = ListTraversal.get(outputList2, outputElements2, outputIndex2);
            if (output.what().equals(key)) result = KeyAmounts.add(key, result, output.amount());
        }
        for (var input : pattern.getInputs()) {
            var stack = input.getPossibleInputs()[0];
            if (stack.what().equals(key)) result = KeyAmounts.subtract(key, result,
                KeyAmounts.multiply(key, stack.amount(), input.getMultiplier()));
        }
        return result;
    }

    private static Result unavailable(List<CraftingGraphNode> nodes, String reason) {
        if (Boolean.getBoolean("ae2cpi.scheduleDebug")) System.err.println("Static component (" + nodes.size()
            + ", " + nodes.getFirst().getWhat() + "): " + reason);
        return null;
    }

    private static CraftingPlan provisional(GenericStack output, KeyCounter used, KeyCounter missing,
                                            Object2LongOpenHashMap<IPatternDetails> crafts) {
        return new CraftingPlan(output, 0, false, false, used, new KeyCounter(), missing, 0, crafts,
            null, List.of(), null, new CraftingAttemptMetrics());
    }

    record Result(LocalComponentPlan plan, ImprovedCraftingCalculation.CalculationDelta delta) {
    }
}
