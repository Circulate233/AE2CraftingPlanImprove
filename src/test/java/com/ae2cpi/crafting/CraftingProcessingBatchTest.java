package com.ae2cpi.crafting;

import appeng.api.stacks.GenericStack;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static com.ae2cpi.crafting.RecursiveCycleTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

final class CraftingProcessingBatchTest {
    @Test
    void losingCycleDoesNotReportOverflowFromAHypotheticalTopologyProbe() throws Exception {
        var first = key();
        var second = key();
        var forward = pattern(List.of(new GenericStack(first, 100)), List.of(new GenericStack(second, 1)));
        var backward = pattern(List.of(new GenericStack(second, 100)), List.of(new GenericStack(first, 1)));
        var calc = calculation(first, 1, Map.of(first, List.of(backward), second, List.of(forward)), Map.of(), 0);
        var plan = calc.repairPlan(calc.runGraphBasedAttempt(1));
        assertFalse(plan.missingItems().isEmpty());
        assertTrue(plan.patternTimes().isEmpty());
    }

    @Test
    void multiplyingCycleUsesDifferentBatchCountsForItsTwoRecipes() throws Exception {
        var stone = key();
        var brick = key();
        var makeBricks = pattern(List.of(new GenericStack(stone, 4)), List.of(new GenericStack(brick, 5)));
        var makeStone = pattern(List.of(new GenericStack(brick, 1)), List.of(new GenericStack(stone, 2)));
        var recipes = Map.of(stone, List.of(makeStone), brick, List.of(makeBricks));
        for (var stock : List.of(Map.of(stone, 4L), Map.of(brick, 2L))) {
            var calc = calculation(stone, 100, recipes, stock, 0);
            var plan = calc.repairPlan(calc.runCraftAttempt(100, 100));
            assertTrue(plan.missingItems().isEmpty(), () -> "missing seed: " + plan.missingItems().size());
            assertTrue(plan.patternTimes().getLong(makeStone) > plan.patternTimes().getLong(makeBricks));
            assertTrue(CraftingCpuReplay.runs(plan, calc));
            for (var used : plan.usedItems()) assertTrue(used.getLongValue() <= stock.getOrDefault(used.getKey(), 0L));
        }
    }

    @Test
    void preciseContainersSupplyLaterCraftsWithoutMultiplyingTheirInitialSeed() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            var empty = key();
            var filled = key();
            var fluid = key();
            var output = key();
            var fill = pattern(List.of(new GenericStack(empty, 1), new GenericStack(fluid, 1)),
                List.of(new GenericStack(filled, 1)));
            var consume = pattern(List.of(new GenericStack(filled, 1)), List.of(new GenericStack(output, 1)));
            when(consume.getInputs()[0].getRemainingKey(filled)).thenReturn(empty);
            long times = 1_000_000;
            var calc = calculation(output, times, Map.of(output, List.of(consume), filled, List.of(fill)),
                Map.of(empty, 1L, fluid, times), 0);
            var plan = calc.repairPlan(calc.runCraftAttempt(times, times));
            assertTrue(plan.missingItems().isEmpty(), () -> "missing " + plan.missingItems());
            assertEquals(1, plan.usedItems().get(empty));
            assertEquals(times, plan.usedItems().get(fluid));
            assertEquals(times, plan.patternTimes().getLong(fill));
            assertEquals(times, plan.patternTimes().getLong(consume));
            assertTrue(CraftingCpuReplay.runs(plan, calc));
        });
    }

    @Test
    void partialAndGrowingCatalystsUseExactItemsAcrossEncodedUnitBoundaries() {
        assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
            for (long returned : List.of(3L, 4L, 5L)) {
                var catalyst = key();
                var output = key();
                var recipe = pattern(List.of(new GenericStack(catalyst, 4)),
                    List.of(new GenericStack(output, 1), new GenericStack(catalyst, returned)));
                long times = 1_000_000;
                long needed = 4 + Math.max(0, 4 - returned) * (times - 1);
                for (long stock : List.of(needed, needed - 1)) {
                    var calc = calculation(output, times, Map.of(output, List.of(recipe)), Map.of(catalyst, stock), 0);
                    var plan = calc.repairPlan(calc.runCraftAttempt(times, times));
                    assertEquals(stock, plan.usedItems().get(catalyst));
                    assertEquals(needed - stock, plan.missingItems().get(catalyst));
                    assertEquals(times, plan.patternTimes().getLong(recipe));
                    assertTrue(CraftingCpuReplay.runs(plan, calc));
                    var display = plan.requestMetadata().get(5, java.util.concurrent.TimeUnit.SECONDS)
                        .graph().orElseThrow().nodes().getFirst().localDisplay();
                    assertEquals(needed, display.processes().getFirst().inputs().getFirst().amount(),
                        "the displayed catalyst demand must include only the seed and subsequent net loss");
                }
            }
        });
    }

    @Test
    void growingRequestedOutputKeepsItsFullIncomingOutputLedger() throws Exception {
        var item = key();
        var fuel = key();
        var byproduct = key();
        var recipe = pattern(List.of(new GenericStack(item, 1), new GenericStack(fuel, 1)),
            List.of(new GenericStack(item, 2), new GenericStack(byproduct, 1)));
        long times = 1_000_000;
        for (long seed : List.of(0L, 1L)) {
            var calc = calculation(item, times, Map.of(item, List.of(recipe)), Map.of(item, seed, fuel, times), 0);
            var plan = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> calc.repairPlan(calc.runCraftAttempt(times, times)));
            assertEquals(times, plan.patternTimes().getLong(recipe));
            assertEquals(seed, plan.usedItems().get(item));
            assertEquals(1 - seed, plan.missingItems().get(item));
            assertEquals(times + 1 - seed, plan.intermediateFinalOutputAmount());
            assertEquals(times, plan.intermediateForSubmission(0));
            assertTrue(CraftingCpuReplay.runs(plan, calc));
        }
    }
}
