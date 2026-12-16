package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;

import static com.ae2cpi.crafting.RecursiveCycleTest.calculation;
import static com.ae2cpi.crafting.RecursiveCycleTest.key;
import static com.ae2cpi.crafting.RecursiveCycleTest.pattern;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

final class CraftingComponentReplayTest {
    private static IPatternDetails fixed(List<GenericStack> inputs, List<GenericStack> outputs) {
        var shape = pattern(inputs, outputs);
        var result = mock(IPatternDetails.class, withSettings().extraInterfaces(StaticProcessingPattern.class));
        var slots = shape.getInputs();
        when(result.getInputs()).thenReturn(slots);
        when(result.getOutputs()).thenReturn(outputs);
        when(result.getPrimaryOutput()).thenReturn(outputs.getFirst());
        return result;
    }

    private static CraftingPlan plan(AEKey output, long amount, KeyCounter used, Object2LongOpenHashMap<IPatternDetails> counts) {
        return new CraftingPlan(new GenericStack(output, amount), 0, false, false, used,
            new KeyCounter(), new KeyCounter(), 0, counts, null, List.of(), null, new CraftingAttemptMetrics());
    }

    @Test
    void materialLedgerWidensOnlyWhenNeededAndPreservesCancellation() {
        var raw = key();
        var result = key();
        var counts = new Object2LongOpenHashMap<IPatternDetails>();
        var inputs = List.of(new GenericStack(raw, Long.MAX_VALUE));
        var product = new GenericStack(result, 1);
        counts.put(pattern(inputs, List.of(new GenericStack(raw, Long.MAX_VALUE - 1), product)), 2);
        var plan = plan(result, 2, new KeyCounter(), counts);
        assertEquals(2, CraftingCpuReplay.materialDeficits(plan).get(raw));
        var allowance = new KeyCounter();
        allowance.add(raw, 2);
        assertTrue(CraftingCpuReplay.materialDeficits(plan, allowance).isEmpty());

        counts.clear();
        counts.put(pattern(inputs, List.of(product)), 2);
        assertThrows(AmountOverflowException.class, () -> CraftingCpuReplay.materialDeficits(plan));
        plan.usedItems().add(raw, Long.MAX_VALUE);
        assertEquals(Long.MAX_VALUE, CraftingCpuReplay.materialDeficits(plan).get(raw));
        assertEquals(Long.MAX_VALUE - 2, CraftingCpuReplay.materialDeficits(plan, allowance).get(raw));
    }

    @Test
    void sharedStructureIsRecheckedAfterAnInputChange() {
        var raw = key();
        var output = key();
        var inputs = List.of(new GenericStack(raw, 2));
        var outputs = List.of(new GenericStack(output, 1));
        var recipe = fixed(inputs, outputs);
        var cache = new CraftingPatternStructure.Cache();
        assertNull(cache.get(pattern(inputs, outputs)));
        var initial = cache.get(recipe);
        assertNotNull(initial);
        assertSame(initial, cache.get(recipe));
        when(recipe.getInputs()[0].getMultiplier()).thenReturn(3L);
        var updated = cache.get(recipe);
        assertEquals(6, updated.inputs.get(raw));
        assertEquals(-6, updated.delta.getLong(raw));
        assertEquals(2, initial.inputs.get(raw));
    }

    @Test
    void independentComponentsAndSharedCatalystsMatchEveryExpandedPrefix() throws Exception {
        var random = new Random(631);
        for (int trial = 0; trial < 40; trial++) {
            var counts = new Object2LongOpenHashMap<IPatternDetails>();
            var used = new KeyCounter();
            var recipes = new Object2ObjectOpenHashMap<AEKey, List<IPatternDetails>>();
            var finishInputs = new ObjectArrayList<GenericStack>();
            var tool = key();
            used.set(tool, 1);
            int crafts = 1 + random.nextInt(20);
            for (int component = 0; component < 2; component++) {
                var a = key();
                var b = key();
                var dust = key();
                var fuel = key();
                var raw = key();
                var part = key();
                int seed = 1 + random.nextInt(4);
                var source = fixed(List.of(new GenericStack(raw, 1)), List.of(new GenericStack(fuel, 1)));
                var exchange = fixed(List.of(new GenericStack(a, seed), new GenericStack(tool, 1)),
                    List.of(new GenericStack(dust, 1), new GenericStack(b, 2), new GenericStack(tool, 1)));
                var recover = fixed(List.of(new GenericStack(b, 2), new GenericStack(fuel, 1)), List.of(new GenericStack(a, seed + 1)));
                var consume = fixed(List.of(new GenericStack(a, 1)), List.of(new GenericStack(part, 1)));
                counts.put(source, crafts);
                counts.put(exchange, crafts);
                counts.put(recover, crafts);
                counts.put(consume, crafts);
                recipes.put(fuel, List.of(source));
                recipes.put(dust, List.of(exchange));
                recipes.put(a, List.of(recover));
                recipes.put(part, List.of(consume));
                used.set(a, seed);
                used.set(raw, crafts);
                finishInputs.add(new GenericStack(dust, 1));
                finishInputs.add(new GenericStack(part, 1));
            }
            var output = key();
            var finish = fixed(finishInputs, List.of(new GenericStack(output, 1)));
            counts.put(finish, crafts);
            recipes.put(output, List.of(finish));
            var calc = calculation(output, crafts, recipes, Map.of(), 0);
            var plan = plan(output, crafts, used, counts);
            assertTrue(CraftingCpuReplay.runs(plan, calc), "trial=" + trial);
            assertFalse(plan.dispatchOrder().isEmpty());
            var held = new KeyCounter();
            KeyCounterOps.addAll(held, used);
            var actual = new Object2LongOpenHashMap<IPatternDetails>();
            var batchList = ListTraversal.randomAccess(plan.dispatchOrder());
            Object[] batchElements = ListTraversal.elements(batchList);
            for (int batchIndex = 0, batchCount = batchList.size(); batchIndex < batchCount; batchIndex++) {
                var batch = ListTraversal.get(batchList, batchElements, batchIndex);
                for (long repeat = 0; repeat < batch.repetitions(); repeat++) {
                    var stepList = ListTraversal.randomAccess(batch.steps());
                    Object[] stepElements = ListTraversal.elements(stepList);
                    for (int stepIndex = 0, stepCount = stepList.size(); stepIndex < stepCount; stepIndex++) {
                        var step = ListTraversal.get(stepList, stepElements, stepIndex);
                        for (long craft = 0; craft < step.crafts(); craft++) {
                            for (var input : step.pattern().getInputs()) {
                                var stack = input.getPossibleInputs()[0];
                                long amount = stack.amount() * input.getMultiplier();
                                assertTrue(held.get(stack.what()) >= amount, "unrunnable prefix, trial=" + trial);
                                KeyAmounts.addTo(held, stack.what(), -amount);
                            }
                            var stackList = ListTraversal.randomAccess(step.pattern().getOutputs());
                            Object[] stackElements = ListTraversal.elements(stackList);
                            for (int stackIndex = 0, stackCount = stackList.size(); stackIndex < stackCount; stackIndex++) {
                                var stack = ListTraversal.get(stackList, stackElements, stackIndex);
                                KeyAmounts.addTo(held, stack.what(), stack.amount());
                            }
                            actual.addTo(step.pattern(), 1);
                        }
                    }
                }
            }
            assertEquals(counts, actual);
            assertEquals(crafts, held.get(output));
            assertEquals(1, held.get(tool));
            var cache = new CraftingExecutionCache();
            cache.remember(plan, calc);
            var same = plan(output, crafts, used, counts);
            assertTrue(cache.apply(same, calc));
            assertNotNull(same.requiredItems());
            assertEquals(plan.dispatchOrder(), same.dispatchOrder());
            assertThrows(UnsupportedOperationException.class, () -> same.dispatchOrder().clear());
            assertThrows(UnsupportedOperationException.class, () -> same.dispatchOrder().getFirst().steps().clear());
            var insufficient = plan(output, crafts, new KeyCounter(), counts);
            assertFalse(cache.apply(insufficient, calc));
            var repaired = cache.repair(insufficient, calc);
            assertNotNull(repaired);
            assertFalse(repaired.missingItems().isEmpty());
            assertTrue(repaired.usedItems().isEmpty());
            assertNotNull(CraftingOrderReplay.requiredStock(repaired, repaired.dispatchOrder(), calc));
            var changed = new Object2LongOpenHashMap<>(counts);
            changed.addTo(finish, 1);
            assertFalse(cache.apply(plan(output, crafts, used, changed), calc));
            assertFalse(cache.apply(plan(output, crafts, used, counts), calculation(output, crafts, recipes, Map.of(), 0)));
            var firstInput = finish.getInputs()[0];
            when(firstInput.getMultiplier()).thenReturn(2L);
            assertFalse(cache.apply(plan(output, crafts, used, counts), calc));
            assertNull(cache.repair(plan(output, crafts, used, counts), calc));
        }
    }
}
