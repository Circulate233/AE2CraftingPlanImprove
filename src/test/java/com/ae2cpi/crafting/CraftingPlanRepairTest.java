package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.util.ListTraversal;
import com.ae2cpi.util.MapTraversal;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.ae2cpi.crafting.RecursiveCycleTest.calculation;
import static com.ae2cpi.crafting.RecursiveCycleTest.key;
import static com.ae2cpi.crafting.RecursiveCycleTest.pattern;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CraftingPlanRepairTest {
    @Test
    void repairedRootSeedAndCraftCountsKeepSubmissionAccountingConsistent() throws Exception {
        var item = key();
        var loop = pattern(List.of(new GenericStack(item, 2)), List.of(new GenericStack(item, 3)));
        var calc = calculation(item, 7, Map.of(item, List.of(loop)), Map.of());
        var original = calc.runGraphBasedAttempt(7);
        var supplied = new KeyCounter();
        supplied.set(item, 2);
        var repaired = original.withContents(supplied, new KeyCounter(), new KeyCounter(), original.patternTimes(), calc);
        assertEquals(14, repaired.intermediateForSubmission(0));
        assertEquals(16, repaired.intermediateForSubmission(2));
        assertEquals(16, original.intermediateFinalOutputAmount());
        var increased = new Object2LongOpenHashMap<>(original.patternTimes());
        increased.put(loop, 8);
        var extra = original.withContents(original.usedItems(), original.emittedItems(), original.missingItems(), increased, calc);
        assertEquals(19, extra.intermediateFinalOutputAmount());
        assertEquals(17, extra.intermediateForSubmission(0));
    }

    private static boolean reachable(CraftingPlan plan) {
        var supplied = new Object2LongOpenHashMap<AEKey>();
        var counterList = ListTraversal.randomAccess(List.of(plan.usedItems(), plan.missingItems(), plan.emittedItems()));
        Object[] counterElements = ListTraversal.elements(counterList);
        for (int counterIndex = 0, counterCount = counterList.size(); counterIndex < counterCount; counterIndex++) {
            var counter = ListTraversal.get(counterList, counterElements, counterIndex);
            for (var entryIterator = KeyCounterOps.fastIterator(counter); entryIterator.hasNext(); ) {
                var entry = entryIterator.next();
                KeyCounterOps.addExact(supplied, entry.getKey(), entry.getLongValue());
            }
        }
        var queue = new ArrayDeque<State>();
        var initial = new State(supplied, Map.copyOf(plan.patternTimes()));
        queue.add(initial);
        var visited = new ObjectOpenHashSet<State>();
        visited.add(initial);
        while (!queue.isEmpty()) {
            var state = queue.removeFirst();
            if (state.remaining().isEmpty()) return state.inventory().getOrDefault(plan.finalOutput().what(), 0L)
                >= plan.finalOutput().amount();
            for (var taskIterator = MapTraversal.fastIterator(state.remaining()); taskIterator.hasNext(); ) {
                var task = taskIterator.next();
                var inventory = new Object2LongOpenHashMap<>(state.inventory());
                boolean enough = true;
                for (var input : task.getKey().getInputs()) {
                    var stack = input.getPossibleInputs()[0];
                    long left = inventory.getOrDefault(stack.what(), 0L) - stack.amount() * input.getMultiplier();
                    if (left < 0) { enough = false; break; }
                    inventory.put(stack.what(), left);
                }
                if (!enough) continue;
                var outputList = ListTraversal.randomAccess(task.getKey().getOutputs());
                Object[] outputElements = ListTraversal.elements(outputList);
                for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                    var output = ListTraversal.get(outputList, outputElements, outputIndex);
                    KeyCounterOps.addExact(inventory, output.what(), output.amount());
                }
                var remaining = new Object2LongOpenHashMap<>(state.remaining());
                if (task.getValue() == 1) remaining.remove(task.getKey());
                else remaining.addTo(task.getKey(), -1);
                var next = new State(inventory, remaining);
                if (visited.add(next)) queue.add(next);
            }
        }
        return false;
    }

    @Test
    void returnedByproductCannotEraseTheSeedNeededBeforeTheFirstCraft() throws Exception {
        var seed = key();
        var result = key();
        var recipe = pattern(List.of(new GenericStack(seed, 1)),
            List.of(new GenericStack(result, 1), new GenericStack(seed, 1)));
        var calc = calculation(result, 1000, Map.of(result, List.of(recipe)), Map.of());
        var plan = calc.repairPlan(calc.runGraphBasedAttempt(1000));
        assertEquals(1, plan.missingItems().get(seed));
        assertEquals(1000, plan.patternTimes().getLong(recipe));
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void repairRejectsAnAggregateQuantityThatCannotBeRepresented() {
        var output = key();
        var first = pattern(List.of(), List.of(new GenericStack(output, Long.MAX_VALUE)));
        var second = pattern(List.of(), List.of(new GenericStack(output, 1)));
        var times = new Object2LongOpenHashMap<IPatternDetails>();
        times.put(first, 1);
        times.put(second, 1);
        var plan = new CraftingPlan(new GenericStack(output, 1), 1, false, true,
            new KeyCounter(), new KeyCounter(), new KeyCounter(), 0, times, null, List.of(), null,
            new CraftingAttemptMetrics());
        assertThrows(AmountOverflowException.class, () -> ImprovedCraftingCalculation.validateAmounts(plan));
    }

    private record State(Map<AEKey, Long> inventory, Map<IPatternDetails, Long> remaining) {
    }

    @Test
    void competingFiniteConversionsFindTheOnlyViableFirstStep() throws Exception {
        var a = key();
        var b = key();
        var c = key();
        var result = key();
        var ab = pattern(List.of(new GenericStack(a, 1), new GenericStack(b, 1)), List.of(new GenericStack(c, 2)));
        var ac = pattern(List.of(new GenericStack(a, 1), new GenericStack(c, 1)), List.of(new GenericStack(b, 2)));
        var ba = pattern(List.of(new GenericStack(b, 2)), List.of(new GenericStack(a, 2)));
        var finish = pattern(List.of(new GenericStack(a, 1), new GenericStack(c, 2)), List.of(new GenericStack(result, 1)));
        var recipes = Map.of(a, List.of(ba), b, List.of(ac), c, List.of(ab), result, List.of(finish));
        var stock = Map.of(a, 1L, b, 1L, c, 1L);
        var calc = calculation(result, 1, recipes, stock, 0);
        var plan = calc.repairPlan(calc.runGraphBasedAttempt(1));
        assertTrue(plan.missingItems().isEmpty(), () -> "Missing: " + plan.missingItems());
        assertEquals(1, plan.finalOutput().amount());
        for (var usedIterator = KeyCounterOps.fastIterator(plan.usedItems()); usedIterator.hasNext(); ) {
            var used = usedIterator.next();
            assertTrue(used.getLongValue() <= stock.getOrDefault(used.getKey(), 0L));
        }
        assertTrue(reachable(plan), "an independent finite-state search must execute all declared crafts");
        var display = plan.requestMetadata().get(5, TimeUnit.SECONDS).graph().orElseThrow();
        assertEquals(1, display.requestedAmount());
        var impossibleCalc = calculation(result, 2, recipes, stock, 0);
        var impossible = impossibleCalc.repairPlan(impossibleCalc.runGraphBasedAttempt(2));
        assertFalse(impossible.missingItems().isEmpty());
        assertEquals(2, impossible.requestMetadata().get(5, TimeUnit.SECONDS).graph().orElseThrow().requestedAmount());
    }
}
