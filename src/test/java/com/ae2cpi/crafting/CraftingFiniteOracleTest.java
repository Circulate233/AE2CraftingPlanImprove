package com.ae2cpi.crafting;

import appeng.api.stacks.GenericStack;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static com.ae2cpi.crafting.RecursiveCycleTest.calculation;
import static com.ae2cpi.crafting.RecursiveCycleTest.key;
import static com.ae2cpi.crafting.RecursiveCycleTest.pattern;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CraftingFiniteOracleTest {
    private static int maximumReachable(int[] initial) {
        var queue = new ArrayDeque<List<Integer>>();
        var seen = new ObjectOpenHashSet<List<Integer>>();
        var initialValues = new ObjectArrayList<Integer>(initial.length);
        for (int value : initial) initialValues.add(value);
        var start = List.copyOf(initialValues);
        seen.add(start);
        queue.add(start);
        int maximum = 0;
        while (!queue.isEmpty()) {
            var held = queue.removeFirst();
            maximum = Math.max(maximum, held.get(3));
            var heldList = ListTraversal.randomAccess(held);
            Object[] heldElements = ListTraversal.elements(heldList);
            for (int operation = 0; operation < 4; operation++) {
                var next = new ObjectArrayList<>(held);
                if (operation < 3) {
                    if (ListTraversal.get(heldList, heldElements, operation) < 2) continue;
                    next.set(operation, ListTraversal.get(heldList, heldElements, operation) - 2);
                    var heldList2 = ListTraversal.randomAccess(held);
                    Object[] heldElements2 = ListTraversal.elements(heldList2);
                    for (int i = 0; i < 3; i++)
                        if (i != operation) next.set(i, ListTraversal.get(heldList2, heldElements2, i) + 1);
                } else {
                    if (held.get(0) == 0 || held.get(1) == 0 || held.get(2) == 0) continue;
                    var heldList3 = ListTraversal.randomAccess(held);
                    Object[] heldElements3 = ListTraversal.elements(heldList3);
                    for (int i = 0; i < 3; i++) next.set(i, ListTraversal.get(heldList3, heldElements3, i) - 1);
                    next.set(3, held.get(3) + 1);
                }
                if (seen.add(next)) queue.add(next);
            }
        }
        return maximum;
    }

    @Test
    void finiteSplitAndJoinNetworksAgreeWithExhaustiveInventoryReachability() throws Exception {
        for (int seed = 0; seed < 16; seed++) {
            var keys = List.of(key(), key(), key(), key());
            var a = keys.get(0);
            var b = keys.get(1);
            var c = keys.get(2);
            var result = keys.get(3);
            var makeA = pattern(List.of(new GenericStack(b, 2)), List.of(new GenericStack(a, 1), new GenericStack(c, 1)));
            var makeB = pattern(List.of(new GenericStack(c, 2)), List.of(new GenericStack(b, 1), new GenericStack(a, 1)));
            var makeC = pattern(List.of(new GenericStack(a, 2)), List.of(new GenericStack(c, 1), new GenericStack(b, 1)));
            var finish = pattern(List.of(new GenericStack(a, 1), new GenericStack(b, 1), new GenericStack(c, 1)),
                List.of(new GenericStack(result, 1)));
            var recipes = Map.of(a, List.of(makeA), b, List.of(makeB), c, List.of(makeC), result, List.of(finish));
            int[] stock = new int[4];
            var random = new Random(seed);
            for (int i = 0; i < 4 + seed % 4; i++) stock[random.nextInt(3)]++;
            int maximum = maximumReachable(stock);
            var inventory = Map.of(a, (long) stock[0], b, (long) stock[1], c, (long) stock[2]);
            var requestList = ListTraversal.randomAccess(List.of(Math.max(1, maximum), maximum + 1));
            Object[] requestElements = ListTraversal.elements(requestList);
            for (int requestIndex = 0, requestCount = requestList.size(); requestIndex < requestCount; requestIndex++) {
                int request = ListTraversal.get(requestList, requestElements, requestIndex);
                var calc = calculation(result, request, recipes, inventory, 0);
                var plan = calc.repairPlan(calc.runGraphBasedAttempt(request));
                assertEquals(request <= maximum, plan.missingItems().isEmpty(), "seed=" + seed + ", request=" + request);
                for (var entryIterator = KeyCounterOps.fastIterator(plan.usedItems()); entryIterator.hasNext(); ) {
                    var entry = entryIterator.next();
                    assertTrue(entry.getLongValue() <= inventory.getOrDefault(entry.getKey(), 0L));
                }
                assertTrue(CraftingCpuReplay.runs(plan, calc), "reported seeds must let the plan complete");
            }
            if (maximum > 0) {
                var calc = calculation(result, maximum + 1, recipes, inventory, 0);
                calc.runGraphBasedAttempt(1);
                var less = calc.computeCraftLess();
                assertEquals(maximum, less.finalOutput().amount(), "maximum output, seed=" + seed);
                assertTrue(less.missingItems().isEmpty());
            }
        }
    }
}
