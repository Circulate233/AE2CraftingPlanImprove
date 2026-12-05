package com.ae2cpi.crafting;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static com.ae2cpi.crafting.RecursiveCycleTest.*;
import static org.junit.jupiter.api.Assertions.*;

final class CraftingFiniteOracleTest {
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
            for (int request : List.of(Math.max(1, maximum), maximum + 1)) {
                var calc = calculation(result, request, recipes, inventory, 0);
                var plan = calc.repairPlan(calc.runGraphBasedAttempt(request));
                assertEquals(request <= maximum, plan.missingItems().isEmpty(), "seed=" + seed + ", request=" + request);
                for (var entry : plan.usedItems()) assertTrue(entry.getLongValue() <= inventory.getOrDefault(entry.getKey(), 0L));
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

    private static int maximumReachable(int[] initial) {
        var queue = new ArrayDeque<List<Integer>>();
        var seen = new HashSet<List<Integer>>();
        var start = java.util.Arrays.stream(initial).boxed().toList();
        seen.add(start);
        queue.add(start);
        int maximum = 0;
        while (!queue.isEmpty()) {
            var held = queue.removeFirst();
            maximum = Math.max(maximum, held.get(3));
            for (int operation = 0; operation < 4; operation++) {
                var next = new ArrayList<>(held);
                if (operation < 3) {
                    if (held.get(operation) < 2) continue;
                    next.set(operation, held.get(operation) - 2);
                    for (int i = 0; i < 3; i++) if (i != operation) next.set(i, held.get(i) + 1);
                } else {
                    if (held.get(0) == 0 || held.get(1) == 0 || held.get(2) == 0) continue;
                    for (int i = 0; i < 3; i++) next.set(i, held.get(i) - 1);
                    next.set(3, held.get(3) + 1);
                }
                if (seen.add(next)) queue.add(next);
            }
        }
        return maximum;
    }
}
