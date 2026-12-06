package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import com.ae2cpi.crafting.graph.CraftingGraph;
import com.ae2cpi.crafting.graph.CraftingGraphEdge;
import com.ae2cpi.crafting.graph.CraftingGraphNode;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Produces a compressed, independently checked execution certificate for exact processing recipes.
 */
final class StaticCraftingSchedule {
    static @Nullable Result build(ICraftingPlan plan, ImprovedCraftingCalculation calculation, boolean supplyShortages)
        throws InterruptedException {
        var tasks = new ObjectArrayList<Task>();
        var remaining = new Object2LongOpenHashMap<IPatternDetails>();
        for (var entry : KeyCounterOps.longEntries(plan.patternTimes())) {
            var pattern = entry.getKey();
            if (pattern instanceof IMolecularAssemblerSupportedPattern || calculation.isPseudo(pattern))
                return rejected("callback: " + pattern);
            var inputs = new KeyCounter();
            var outputs = new KeyCounter();
            for (var input : pattern.getInputs()) {
                var options = input.getPossibleInputs();
                if (options.length == 0 || input.getRemainingKey(options[0].what()) != null
                    || !input.isValid(options[0].what(), calculation.getLevel())) return rejected("input: " + pattern);
                KeyAmounts.addTo(inputs, options[0].what(), KeyAmounts.multiply(options[0].what(),
                    options[0].amount(), input.getMultiplier()));
            }
            var outputList = ListTraversal.randomAccess(pattern.getOutputs());
            Object[] outputElements = ListTraversal.elements(outputList);
            for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                var output = ListTraversal.get(outputList, outputElements, outputIndex);
                KeyAmounts.addTo(outputs, output.what(), output.amount());
            }
            var delta = copy(outputs);
            for (var inputIterator = KeyCounterOps.fastIterator(inputs); inputIterator.hasNext(); ) {
                var input = inputIterator.next();
                KeyAmounts.addTo(delta, input.getKey(), -input.getLongValue());
            }
            tasks.add(new Task(pattern, inputs, outputs, delta));
            remaining.put(pattern, entry.getLongValue());
        }
        if (tasks.isEmpty()) return null;
        tasks.sort(Comparator.comparingInt(task -> calculation.graphPatternOrder(task.pattern)));
        var held = new KeyCounter();
        var counterList = ListTraversal.randomAccess(List.of(plan.usedItems(), plan.emittedItems(), plan.missingItems()));
        Object[] counterElements = ListTraversal.elements(counterList);
        for (int counterIndex = 0, counterCount = counterList.size(); counterIndex < counterCount; counterIndex++) {
            var counter = ListTraversal.get(counterList, counterElements, counterIndex);
            KeyCounterOps.addAll(held, counter);
        }
        var extra = new KeyCounter();
        if (supplyShortages) {
            // These are aggregate deficits, not reusable startup seeds. Injecting only one craft's
            // shortage per stalled pass makes a finite conversion take billions of replay passes.
            var balance = copy(held);
            var taskList = tasks;
            Object[] taskElements = taskList.elements();
            for (int taskIndex = 0, taskCount = taskList.size(); taskIndex < taskCount; taskIndex++) {
                var task = (((Task) taskElements[taskIndex]));
                long times = remaining.getLong(task.pattern);
                for (var inputIterator2 = KeyCounterOps.fastIterator(task.inputs); inputIterator2.hasNext(); ) {
                    var input = inputIterator2.next();
                    KeyAmounts.addTo(balance, input.getKey(),
                        -KeyAmounts.multiply(input.getKey(), input.getLongValue(), times));
                }
                for (var outputIterator = KeyCounterOps.fastIterator(task.outputs); outputIterator.hasNext(); ) {
                    var output = outputIterator.next();
                    KeyAmounts.addTo(balance, output.getKey(),
                        KeyAmounts.multiply(output.getKey(), output.getLongValue(), times));
                }
            }
            for (var entryIterator = KeyCounterOps.fastIterator(balance); entryIterator.hasNext(); ) {
                var entry = entryIterator.next();
                if (entry.getLongValue() < 0) extra.set(entry.getKey(), -entry.getLongValue());
            }
            var output = plan.finalOutput();
            long missingOutput = Math.max(0, output.amount() - balance.get(output.what()));
            extra.set(output.what(), Math.max(extra.get(output.what()), missingOutput));
            KeyCounterOps.addAll(held, extra);
        }
        var order = new ObjectArrayList<CraftingDispatchOrder.Batch>();
        var groups = producerGroups(tasks);
        var growingOwners = ownersForGroups(groups);
        int groupIndex = 0;
        int nextGroup = -1;
        boolean revisitEarlierGroups = false;
        Task preferred = null;
        int supplied = 0;
        try {
            int tasksSize = tasks.size();
            schedulePasses:
            for (int pass = 0; pass < Math.max(4096, tasksSize * 4); pass++) {
                calculation.handlePausing();
                if (finished(remaining)) {
                    long shortfall = Math.max(0, plan.finalOutput().amount() - held.get(plan.finalOutput().what()));
                    if (shortfall > 0) {
                        if (!supplyShortages) return null;
                        KeyAmounts.addTo(extra, plan.finalOutput().what(), shortfall);
                    }
                    var result = new Result(List.copyOf(order), extra);
                    return validates(plan, result, calculation) ? result : rejected("certificate mismatch after repeats, tasks=" + tasks.size());
                }
                if (nextGroup >= 0) {
                    groupIndex = nextGroup;
                    nextGroup = -1;
                } else if (revisitEarlierGroups) {
                    groupIndex = 0;
                    revisitEarlierGroups = false;
                }
                int groupCount = groups.size();
                while (groupIndex < groupCount && finished(groups.get(groupIndex), remaining)) groupIndex++;
                var activeTasks = groups.get(groupIndex);
                var owners = growingOwners.get(groupIndex);
                var visit = new ObjectArrayList<>(activeTasks);
                if (preferred != null && visit.remove(preferred)) visit.addFirst(preferred);
                preferred = null;
                var start = copy(held);
                var peak = new KeyCounter();
                var taken = new Object2LongOpenHashMap<IPatternDetails>();
                var steps = new ObjectArrayList<CraftingDispatchOrder.Step>();
                var taskList2 = visit;
                Object[] taskElements2 = taskList2.elements();
                for (int taskIndex2 = 0, taskCount2 = taskList2.size(); taskIndex2 < taskCount2; taskIndex2++) {
                    var task = (((Task) taskElements2[taskIndex2]));
                    if (taken.containsKey(task.pattern)) continue;
                    long batch = remaining.getLong(task.pattern);
                    if (batch == 0) continue;

                    for (var inputIterator3 = KeyCounterOps.fastIterator(task.inputs); inputIterator3.hasNext(); ) {
                        var input = inputIterator3.next();
                        var key = input.getKey();
                        // The exact order is the seed protection. Heuristic reservations can deadlock
                        // a safe ordered conversion by reserving an input for its undispatched tail.
                        long available = Math.max(0, held.get(key) - growingSeed(task, key, owners, remaining));
                        long consumed = input.getLongValue();
                        if (available < consumed) {
                            batch = 0;
                            break;
                        }
                        long loss = consumed - task.outputs.get(key);
                        if (loss > 0) batch = Math.min(batch, 1 + (available - consumed) / loss);
                    }
                    if (batch == 0) continue;
                    for (var inputIterator4 = KeyCounterOps.fastIterator(task.inputs); inputIterator4.hasNext(); ) {
                        var input = inputIterator4.next();
                        var key = input.getKey();
                        long loss = Math.max(0, input.getLongValue() - task.outputs.get(key));
                        long need = Math.addExact(input.getLongValue(), Math.multiplyExact(loss, batch - 1));
                        need = Math.addExact(need, growingSeed(task, key, owners, remaining));
                        long before = held.get(key) - start.get(key);
                        long required = Math.max(0, Math.subtractExact(need, before));
                        peak.set(key, Math.max(peak.get(key), required));
                    }
                    apply(held, task.delta, batch);
                    remaining.addTo(task.pattern, -batch);
                    taken.addTo(task.pattern, batch);
                    steps.add(new CraftingDispatchOrder.Step(task.pattern, batch));
                }
                boolean complete = finished(remaining);
                if (!steps.isEmpty()) {
                    order.add(new CraftingDispatchOrder.Batch(steps, 1, true));
                    if (complete) {
                        long shortfall = Math.max(0, plan.finalOutput().amount() - held.get(plan.finalOutput().what()));
                        if (shortfall > 0) {
                            if (!supplyShortages) return null;
                            KeyAmounts.addTo(extra, plan.finalOutput().what(), shortfall);
                        }
                        var result = new Result(List.copyOf(order), extra);
                        return validates(plan, result, calculation) ? result : rejected("certificate mismatch, tasks=" + tasks.size() + ", batches=" + order.size());
                    }
                    // Repeating this *same* pass is valid even if a later pass could choose a larger batch.
                    // Its peak withdrawal and net loss bound all repetitions without expanding them.
                    long repeats = Long.MAX_VALUE;
                    for (var entry : Object2LongMaps.fastIterable(taken))
                        repeats = Math.min(repeats,
                            remaining.getLong(entry.getKey()) / entry.getLongValue());
                    var passDelta = copy(held);
                    for (var entryIterator2 = KeyCounterOps.fastIterator(start); entryIterator2.hasNext(); ) {
                        var entry = entryIterator2.next();
                        KeyAmounts.addTo(passDelta, entry.getKey(), -entry.getLongValue());
                    }
                    for (var entryIterator3 = KeyCounterOps.fastIterator(peak); entryIterator3.hasNext(); ) {
                        var entry = entryIterator3.next();
                        long available = held.get(entry.getKey());
                        if (available < entry.getLongValue()) {
                            repeats = 0;
                            break;
                        }
                        long loss = -Math.min(0, passDelta.get(entry.getKey()));
                        if (loss > 0) repeats = Math.min(repeats, 1 + (available - entry.getLongValue()) / loss);
                    }
                    var idleList = ListTraversal.randomAccess(activeTasks);
                    Object[] idleElements = ListTraversal.elements(idleList);
                    for (int idleIndex = 0, idleCount = idleList.size(); idleIndex < idleCount; idleIndex++) {
                        var idle = ListTraversal.get(idleList, idleElements, idleIndex);
                        if (remaining.getLong(idle.pattern) == 0 || taken.containsKey(idle.pattern)) continue;
                        long wakeAfter = 0;
                        boolean canWake = true;
                        for (var inputIterator5 = KeyCounterOps.fastIterator(idle.inputs); inputIterator5.hasNext(); ) {
                            var input = inputIterator5.next();
                            long need = Math.addExact(input.getLongValue(), growingSeed(idle, input.getKey(), owners, remaining));
                            long shortfall = need - held.get(input.getKey());
                            if (shortfall <= 0) continue;
                            long gain = passDelta.get(input.getKey());
                            if (gain <= 0) {
                                canWake = false;
                                break;
                            }
                            wakeAfter = Math.max(wakeAfter, 1 + (shortfall - 1) / gain);
                        }
                        if (canWake) repeats = Math.min(repeats, wakeAfter);
                    }
                    if (repeats > 0 && repeats != Long.MAX_VALUE) {
                        apply(held, passDelta, repeats);
                        for (var entry : Object2LongMaps.fastIterable(taken))
                            remaining.addTo(entry.getKey(), -Math.multiplyExact(entry.getLongValue(), repeats));
                        order.add(new CraftingDispatchOrder.Batch(steps, repeats, true));
                    }
                    continue;
                }
                if (supplied++ >= 1024) return rejected("seed limit or unavailable stock, supply="
                    + supplyShortages + ", seeds=" + supplied + ", tasks=" + tasks.size());
                // Completed recipes can split a broad SCC into a producer DAG. Rebuild its pending
                // condensation before injecting a seed, rather than feeding one downstream craft at a time.
                groups = producerGroups(pendingTasks(tasks, remaining));
                growingOwners = ownersForGroups(groups);
                groupIndex = 0;
                // Returned containers can be produced by a later independent group. Dispatch its
                // already runnable work before calling a missing container a new external seed.
                var groupsList = ListTraversal.randomAccess(groups);
                Object[] groupsElements = ListTraversal.elements(groupsList);
                int groupsSize = groupsList.size();
                var growingOwnersList = ListTraversal.randomAccess(growingOwners);
                Object[] growingOwnersElements = ListTraversal.elements(growingOwnersList);
                for (int candidateGroup = 0; candidateGroup < groupsSize; candidateGroup++) {
                    var candidateOwners = ListTraversal.get(growingOwnersList, growingOwnersElements, candidateGroup);
                    var taskList3 = ListTraversal.randomAccess(ListTraversal.get(groupsList, groupsElements, candidateGroup));
                    Object[] taskElements3 = ListTraversal.elements(taskList3);
                    for (int taskIndex3 = 0, taskCount3 = taskList3.size(); taskIndex3 < taskCount3; taskIndex3++) {
                        var task = ListTraversal.get(taskList3, taskElements3, taskIndex3);
                        boolean runnable = true;
                        for (var inputIterator6 = KeyCounterOps.fastIterator(task.inputs); inputIterator6.hasNext(); ) {
                            var input = inputIterator6.next();
                            if (held.get(input.getKey()) < Math.addExact(input.getLongValue(),
                                growingSeed(task, input.getKey(), candidateOwners, remaining))) {
                                runnable = false;
                                break;
                            }
                        }
                        if (!runnable) continue;
                        nextGroup = candidateGroup;
                        revisitEarlierGroups = true;
                        supplied--;
                        continue schedulePasses;
                    }
                }
                activeTasks = groups.getFirst();
                owners = growingOwners.getFirst();
                KeyCounter best = null;
                BigInteger bestCost = null;
                Task bestTask = null;
                boolean bestGrowing = false;
                var taskList4 = ListTraversal.randomAccess(activeTasks);
                Object[] taskElements4 = ListTraversal.elements(taskList4);
                for (int taskIndex4 = 0, taskCount4 = taskList4.size(); taskIndex4 < taskCount4; taskIndex4++) {
                    var task = ListTraversal.get(taskList4, taskElements4, taskIndex4);
                    if (remaining.getLong(task.pattern) == 0) continue;
                    var shortages = new KeyCounter();
                    var cost = BigInteger.ZERO;
                    for (var inputIterator7 = KeyCounterOps.fastIterator(task.inputs); inputIterator7.hasNext(); ) {
                        var input = inputIterator7.next();
                        long need = Math.max(0, Math.addExact(input.getLongValue(),
                            growingSeed(task, input.getKey(), owners, remaining)) - held.get(input.getKey()));
                        if (need > 0) shortages.set(input.getKey(), need);
                        cost = cost.add(BigInteger.valueOf(need));
                    }
                    boolean growing = false;
                    for (var inputIterator8 = KeyCounterOps.fastIterator(task.inputs); inputIterator8.hasNext(); ) {
                        var input = inputIterator8.next();
                        if (task.outputs.get(input.getKey()) > input.getLongValue()) {
                            growing = true;
                            break;
                        }
                    }
                    if (bestCost == null || growing && !bestGrowing || growing == bestGrowing && cost.compareTo(bestCost) < 0) {
                        bestCost = cost;
                        best = shortages;
                        bestTask = task;
                        bestGrowing = growing;
                    }
                }
                if (best == null) return rejected("empty pending group: " + groupIndex);
                if (best.isEmpty()) {
                    // Splitting the pending SCC can remove a heuristic seed reservation. The newly
                    // exposed producer is already runnable; retry it instead of falling back to a replay.
                    preferred = bestTask;
                    supplied--;
                    continue;
                }
                if (!supplyShortages)
                    return rejected("insufficient stock for pending producers, tasks=" + tasks.size());
                preferred = bestTask;
                KeyCounterOps.addAll(held, best);
                KeyCounterOps.addAll(extra, best);
            }
        } catch (ArithmeticException excessiveCertificate) {
            return rejected(excessiveCertificate.toString());
        }
        return rejected("pass limit, tasks=" + tasks.size() + ", batches=" + order.size()
            + ", pending=" + pendingDescription(tasks, remaining));
    }

    private static boolean finished(Object2LongMap<IPatternDetails> remaining) {
        for (var entry : Object2LongMaps.fastIterable(remaining)) if (entry.getLongValue() != 0) return false;
        return true;
    }

    private static boolean finished(List<Task> tasks, Object2LongOpenHashMap<IPatternDetails> remaining) {
        var taskList5 = ListTraversal.randomAccess(tasks);
        Object[] taskElements5 = ListTraversal.elements(taskList5);
        for (int taskIndex5 = 0, taskCount5 = taskList5.size(); taskIndex5 < taskCount5; taskIndex5++) {
            var task = ListTraversal.get(taskList5, taskElements5, taskIndex5);
            if (remaining.getLong(task.pattern) != 0) return false;
        }
        return true;
    }

    private static List<Task> pendingTasks(List<Task> tasks, Object2LongOpenHashMap<IPatternDetails> remaining) {
        var pending = new ObjectArrayList<Task>();
        var taskList6 = ListTraversal.randomAccess(tasks);
        Object[] taskElements6 = ListTraversal.elements(taskList6);
        for (int taskIndex6 = 0, taskCount6 = taskList6.size(); taskIndex6 < taskCount6; taskIndex6++) {
            var task = ListTraversal.get(taskList6, taskElements6, taskIndex6);
            if (remaining.getLong(task.pattern) > 0) pending.add(task);
        }
        return pending;
    }

    private static List<String> pendingDescription(List<Task> tasks, Object2LongOpenHashMap<IPatternDetails> remaining) {
        var description = new ObjectArrayList<String>();
        var taskList7 = ListTraversal.randomAccess(tasks);
        Object[] taskElements7 = ListTraversal.elements(taskList7);
        for (int taskIndex7 = 0, taskCount7 = taskList7.size(); taskIndex7 < taskCount7; taskIndex7++) {
            var task = ListTraversal.get(taskList7, taskElements7, taskIndex7);
            if (remaining.getLong(task.pattern) > 0) {
                description.add(task.pattern + "=" + remaining.getLong(task.pattern));
                if (description.size() == 12) break;
            }
        }
        return description;
    }

    private static List<Map<AEKey, List<Task>>> ownersForGroups(List<List<Task>> groups) {
        var owners = new ObjectArrayList<Map<AEKey, List<Task>>>(groups.size());
        var groupList = ListTraversal.randomAccess(groups);
        Object[] groupElements = ListTraversal.elements(groupList);
        for (int groupIndex2 = 0, groupCount = groupList.size(); groupIndex2 < groupCount; groupIndex2++) {
            var group = ListTraversal.get(groupList, groupElements, groupIndex2);
            owners.add(growingOwners(group));
        }
        return owners;
    }

    private static Map<AEKey, List<Task>> growingOwners(List<Task> tasks) {
        var owners = new Object2ObjectOpenHashMap<AEKey, List<Task>>();
        var taskList8 = ListTraversal.randomAccess(tasks);
        Object[] taskElements8 = ListTraversal.elements(taskList8);
        for (int taskIndex8 = 0, taskCount8 = taskList8.size(); taskIndex8 < taskCount8; taskIndex8++) {
            var task = ListTraversal.get(taskList8, taskElements8, taskIndex8);
            for (var inputIterator9 = KeyCounterOps.fastIterator(task.inputs); inputIterator9.hasNext(); ) {
                var input = inputIterator9.next();
                if (task.outputs.get(input.getKey()) > input.getLongValue())
                    owners.computeIfAbsent(input.getKey(), key -> new ObjectArrayList<>()).add(task);
            }
        }
        return owners;
    }

    private static long growingSeed(Task consumer, AEKey key, Map<AEKey, List<Task>> owners,
                                    Object2LongOpenHashMap<IPatternDetails> remaining) {
        if (consumer.outputs.get(key) > consumer.inputs.get(key)) return 0;
        long reserve = 0;
        var taskList9 = ListTraversal.randomAccess(owners.getOrDefault(key, List.of()));
        Object[] taskElements9 = ListTraversal.elements(taskList9);
        for (int taskIndex9 = 0, taskCount9 = taskList9.size(); taskIndex9 < taskCount9; taskIndex9++) {
            var task = ListTraversal.get(taskList9, taskElements9, taskIndex9);
            if (remaining.getLong(task.pattern) == 0) continue;
            long input = task.inputs.get(key);
            if (input > 0 && task.outputs.get(key) > input) reserve = Math.max(reserve, input);
        }
        return reserve;
    }

    private static Result rejected(String reason) {
        if (Boolean.getBoolean("ae2cpi.scheduleDebug")) System.err.println("Static schedule: " + reason);
        return null;
    }

    private static List<List<Task>> producerGroups(List<Task> tasks) {
        var graph = new CraftingGraph();
        var producers = new Object2ObjectOpenHashMap<AEKey, List<CraftingGraphNode>>();
        var byNode = new Reference2ObjectOpenHashMap<CraftingGraphNode, Task>();
        var taskList10 = ListTraversal.randomAccess(tasks);
        Object[] taskElements10 = ListTraversal.elements(taskList10);
        for (int taskIndex10 = 0, taskCount10 = taskList10.size(); taskIndex10 < taskCount10; taskIndex10++) {
            var task = ListTraversal.get(taskList10, taskElements10, taskIndex10);
            var node = new CraftingGraphNode(task.pattern.getPrimaryOutput().what(),
                task.pattern, task.pattern.getOutputs(), 1);
            graph.putNode(new CraftingGraph.NodeKey(node.getWhat(), task.pattern), node);
            byNode.put(node, task);
            // Local component boundaries already have symbolic supply. Primary producer order avoids
            // merging independent components through their shared returned containers.
            producers.computeIfAbsent(node.getWhat(), key -> new ObjectArrayList<>()).add(node);

        }
        var nodeList = ListTraversal.randomAccess(graph.getAllNodes());
        Object[] nodeElements = ListTraversal.elements(nodeList);
        for (int nodeIndex = 0, nodeCount = nodeList.size(); nodeIndex < nodeCount; nodeIndex++) {
            var node = ListTraversal.get(nodeList, nodeElements, nodeIndex);
            for (var inputIterator10 = KeyCounterOps.fastIterator(byNode.get(node).inputs); inputIterator10.hasNext(); ) {
                var input = inputIterator10.next();
                var producerList = ListTraversal.randomAccess(producers.getOrDefault(input.getKey(), List.of()));
                Object[] producerElements = ListTraversal.elements(producerList);
                for (int producerIndex = 0, producerCount = producerList.size(); producerIndex < producerCount; producerIndex++) {
                    var producer = ListTraversal.get(producerList, producerElements, producerIndex);
                    node.addInput(new CraftingGraphEdge(input.getKey(), input.getLongValue(), producer, false));
                    producer.addParent(node);
                }
            }
        }
        var topology = graph.getTopology();
        var order = topology.getTopologicalOrder();
        var seen = new IntOpenHashSet();
        var groups = new ObjectArrayList<List<Task>>();
        var orderList = ListTraversal.randomAccess(order);
        Object[] orderElements = ListTraversal.elements(orderList);
        int orderSize = orderList.size();
        for (int i = orderSize - 1; i >= 0; i--) {
            var node = ListTraversal.get(orderList, orderElements, i);
            if (!topology.isCondensed()) groups.add(List.of(byNode.get(node)));
            else {
                int id = topology.getComponentId(node);
                if (seen.add(id)) {
                    var members = new ObjectArrayList<Task>();
                    var memberList = ListTraversal.randomAccess(topology.getComponents().get(id).nodes());
                    Object[] memberElements = ListTraversal.elements(memberList);
                    for (int memberIndex = 0, memberCount = memberList.size(); memberIndex < memberCount; memberIndex++) {
                        var member = ListTraversal.get(memberList, memberElements, memberIndex);
                        members.add(byNode.get(member));
                    }
                    groups.add(members);
                }
            }
        }
        return groups;
    }

    private static boolean validates(ICraftingPlan plan, Result result, ImprovedCraftingCalculation calculation)
        throws InterruptedException {
        var missing = copy(plan.missingItems());
        KeyCounterOps.addAll(missing, result.extra);
        var supplied = new CraftingPlan(plan.finalOutput(), 0, false, false, plan.usedItems(), plan.emittedItems(), missing,
            0, new Object2LongOpenHashMap<>(plan.patternTimes()), null, List.of(), null, new CraftingAttemptMetrics());
        return CraftingOrderReplay.requiredStock(supplied, result.order, calculation) != null;
    }

    private static void apply(KeyCounter held, KeyCounter delta, long times) {
        for (var entryIterator4 = KeyCounterOps.fastIterator(delta); entryIterator4.hasNext(); ) {
            var entry = entryIterator4.next();
            long next = Math.addExact(held.get(entry.getKey()), Math.multiplyExact(entry.getLongValue(), times));
            if (next < 0) throw new ArithmeticException("Invalid processing certificate");
            held.set(entry.getKey(), next);
        }
    }

    private static KeyCounter copy(KeyCounter source) {
        var copy = new KeyCounter();
        KeyCounterOps.addAll(copy, source);
        return copy;
    }

    record Result(List<CraftingDispatchOrder.Batch> order, KeyCounter extra) {
    }

    private record Task(IPatternDetails pattern, KeyCounter inputs, KeyCounter outputs, KeyCounter delta) {
    }
}
