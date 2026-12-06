package com.ae2cpi.crafting;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.inv.ChildCraftingSimulationState;
import com.ae2cpi.crafting.inv.NetworkCraftingSimulationState;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.ae2cpi.crafting.RecursiveCycleTest.calculation;
import static com.ae2cpi.crafting.RecursiveCycleTest.key;
import static com.ae2cpi.crafting.RecursiveCycleTest.pattern;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LocalizedGraphPlanningTest {
    @Test
    void fixedMultiInputComponentIgnoresUnselectedAlternativeFuel() throws Exception {
        var a = key();
        var b = key();
        var c = key();
        var unusedFuel = key();
        var preferred = pattern(List.of(new GenericStack(b, 1), new GenericStack(c, 1)), List.of(new GenericStack(a, 3)));
        var alternative = pattern(List.of(new GenericStack(unusedFuel, 10)), List.of(new GenericStack(a, 1)));
        var makeB = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(b, 1)));
        var makeC = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(c, 1)));
        var calc = calculation(a, 1, Map.of(a, List.of(preferred, alternative), b, List.of(makeB), c, List.of(makeC)),
            Map.of(b, 10L, c, 10L), 0);
        var plan = calc.runGraphBasedAttempt(1);
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(1, plan.patternTimes().getLong(preferred));
        assertEquals(0, plan.patternTimes().getLong(alternative));
        assertEquals(0, plan.usedItems().get(unusedFuel));
        assertEquals(1, plan.usedItems().get(b));
        assertEquals(1, plan.usedItems().get(c));
        assertEquals(0, calc.getAttemptMetrics().snapshot().localComponentPlans());
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void fixedMultiInputComponentStillReportsItsMissingBootstrap() throws Exception {
        var a = key();
        var b = key();
        var c = key();
        var makeA = pattern(List.of(new GenericStack(b, 1), new GenericStack(c, 1)), List.of(new GenericStack(a, 3)));
        var makeB = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(b, 1)));
        var makeC = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(c, 1)));
        var calc = calculation(a, 1, Map.of(a, List.of(makeA), b, List.of(makeB), c, List.of(makeC)), Map.of(), 0);
        var plan = calc.repairPlan(calc.runGraphBasedAttempt(1));
        assertTrue(plan.usedItems().isEmpty());
        assertFalse(plan.missingItems().isEmpty());
        assertEquals(0, calc.getAttemptMetrics().snapshot().localComponentPlans());
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void fuzzyProducerIsPlannedAtItsLocalBoundaryWithoutLosingTheNativeDependency() throws Exception {
        var ore = key();
        var encoded = key();
        var substitute = key();
        var result = key();
        var primary = encoded.getPrimaryKey();
        Mockito.when(substitute.getPrimaryKey()).thenReturn(primary);
        var make = pattern(List.of(new GenericStack(ore, 2)), List.of(new GenericStack(substitute, 1)));
        var finish = pattern(List.of(new GenericStack(encoded, 3)), List.of(new GenericStack(result, 1)));
        Mockito.when(finish.getInputs()[0].isValid(ArgumentMatchers.eq(substitute),
            ArgumentMatchers.any())).thenReturn(true);
        var calc = calculation(result, 1, Map.of(result, List.of(finish), substitute, List.of(make)), Map.of(ore, 6L), 0);
        var plan = calc.runGraphBasedAttempt(1);
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(3, plan.patternTimes().getLong(make));
        assertEquals(6, plan.usedItems().get(ore));
        assertTrue(calc.getAttemptMetrics().snapshot().localPatternPlans() > 0);
        assertTrue(calc.getAttemptMetrics().snapshot().nativePatternPlans() > 0);
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void returnedCatalystKeepsItsNativeDependenciesAndConsumersOnTheGraph() throws Exception {
        var ore = key();
        var part = key();
        var plate = key();
        var tool = key();
        var special = key();
        var result = key();
        var parts = pattern(List.of(new GenericStack(ore, 1)), List.of(new GenericStack(part, 1)));
        var plates = pattern(List.of(new GenericStack(ore, 3)), List.of(new GenericStack(plate, 1)));
        var reuse = pattern(List.of(new GenericStack(part, 2), new GenericStack(tool, 1)),
            List.of(new GenericStack(special, 1), new GenericStack(tool, 1)));
        var finish = pattern(List.of(new GenericStack(special, 100), new GenericStack(plate, 50)),
            List.of(new GenericStack(result, 1)));
        var calc = calculation(result, 1, Map.of(result, List.of(finish), special, List.of(reuse),
            part, List.of(parts), plate, List.of(plates)), Map.of(ore, 350L, tool, 1L), 0);
        var plan = calc.runGraphBasedAttempt(1);
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(350, plan.usedItems().get(ore));
        assertEquals(1, plan.usedItems().get(tool));
        assertEquals(200, plan.patternTimes().getLong(parts));
        assertEquals(100, plan.patternTimes().getLong(reuse));
        assertEquals(50, plan.patternTimes().getLong(plates));
        assertEquals(0, calc.getAttemptMetrics().snapshot().localPatternPlans());
        assertTrue(calc.getAttemptMetrics().snapshot().graphCalculationNanos() > 0);
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void independentByproductSuppliesItsSiblingWithoutALocalCompatibilityPlan() throws Exception {
        var ore = key();
        var main = key();
        var byproduct = key();
        var result = key();
        var split = pattern(List.of(new GenericStack(ore, 1)),
            List.of(new GenericStack(main, 1), new GenericStack(byproduct, 1)));
        var finish = pattern(List.of(new GenericStack(main, 10), new GenericStack(byproduct, 10)),
            List.of(new GenericStack(result, 1)));
        var calc = calculation(result, 1, Map.of(result, List.of(finish), main, List.of(split)), Map.of(ore, 10L), 0);
        var plan = calc.runGraphBasedAttempt(1);
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(10, plan.patternTimes().getLong(split));
        assertEquals(10, plan.usedItems().get(ore));
        assertEquals(0, calc.getAttemptMetrics().snapshot().localPatternPlans());
        assertEquals(0, calc.getAttemptMetrics().snapshot().localComponentPlans());
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void partialReturnsRespectTemplateUnitsAndDuplicateOutputEntries() throws Exception {
        var tool = key();
        var result = key();
        var reuse = pattern(List.of(new GenericStack(tool, 4)),
            List.of(new GenericStack(result, 1), new GenericStack(tool, 1), new GenericStack(tool, 1)));
        var calc = calculation(result, 10, Map.of(result, List.of(reuse)), Map.of(tool, 24L), 0);
        var plan = calc.runGraphBasedAttempt(10);
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(24, plan.usedItems().get(tool));
        assertEquals(10, plan.patternTimes().getLong(reuse));
        assertEquals(0, calc.getAttemptMetrics().snapshot().localPatternPlans());
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void componentMembershipDoesNotReserveEveryIntermediateAsAReusableSeed() throws Exception {
        var a = key();
        var b = key();
        var c = key();
        var makeA = pattern(List.of(new GenericStack(b, 1), new GenericStack(c, 1)), List.of(new GenericStack(a, 3)));
        var makeB = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(b, 1)));
        var makeC = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(c, 1)));
        var calc = calculation(a, 1, Map.of(a, List.of(makeA), b, List.of(makeB), c, List.of(makeC)),
            Map.of(a, 1L, b, 10L, c, 10L), 1);
        var plan = calc.runGraphBasedAttempt(1);
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(1, plan.patternTimes().getLong(makeA));
        assertEquals(0, plan.patternTimes().getLong(makeB));
        assertEquals(0, plan.patternTimes().getLong(makeC));
        assertEquals(0, plan.usedItems().get(a));
        assertEquals(1, plan.usedItems().get(b));
        assertEquals(1, plan.usedItems().get(c));
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void equivalentAlternativeBatchesUseThePreferredBulkRecipeBeforeTheSmallRemainder() throws Exception {
        var raw = key();
        var output = key();
        var bulk = pattern(List.of(new GenericStack(raw, 16)), List.of(new GenericStack(output, 16)));
        var single = pattern(List.of(new GenericStack(raw, 1)), List.of(new GenericStack(output, 1)));
        var calc = calculation(output, 1_000_006, Map.of(output, List.of(bulk, single)), Map.of(raw, 1_000_006L), 0);
        var plan = calc.runGraphBasedAttempt(1_000_006);
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(62_500, plan.patternTimes().getLong(bulk));
        assertEquals(6, plan.patternTimes().getLong(single));
        assertEquals(1_000_006, plan.usedItems().get(raw));
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void byproductConsumerDoesNotCraftItsOwnProducerWhenTheSiblingAlreadySuppliesIt() throws Exception {
        var raw = key();
        var main = key();
        var byproduct = key();
        var result = key();
        var split = pattern(List.of(new GenericStack(raw, 1)),
            List.of(new GenericStack(main, 1), new GenericStack(byproduct, 1)));
        var wasteful = pattern(List.of(new GenericStack(raw, 100)), List.of(new GenericStack(byproduct, 1)));
        var finish = pattern(List.of(new GenericStack(main, 10), new GenericStack(byproduct, 10)),
            List.of(new GenericStack(result, 1)));
        var calc = calculation(result, 1, Map.of(result, List.of(finish), main, List.of(split),
            byproduct, List.of(wasteful)), Map.of(raw, 10L), 0);
        var plan = calc.runGraphBasedAttempt(1);
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(10, plan.patternTimes().getLong(split));
        assertEquals(0, plan.patternTimes().getLong(wasteful));
        assertEquals(10, plan.usedItems().get(raw));
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void byproductShortfallRaisesItsProducerAndReportsTheRealInputShortage() throws Exception {
        var raw = key();
        var main = key();
        var byproduct = key();
        var result = key();
        var split = pattern(List.of(new GenericStack(raw, 1)),
            List.of(new GenericStack(main, 1), new GenericStack(byproduct, 1)));
        var finish = pattern(List.of(new GenericStack(main, 1), new GenericStack(byproduct, 2)),
            List.of(new GenericStack(result, 1)));
        var calc = calculation(result, 1, Map.of(result, List.of(finish), main, List.of(split)), Map.of(raw, 1L), 0);
        var plan = calc.runGraphBasedAttempt(1);
        assertEquals(0, plan.missingItems().get(byproduct));
        assertEquals(1, plan.missingItems().get(raw));
        assertEquals(2, plan.patternTimes().getLong(split));
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void recursiveAlternativeKeepsFuelProductionOutsideItsCompatibilityComponent() throws Exception {
        var ore = key();
        var fuel = key();
        var intermediate = key();
        var result = key();
        var makeFuel = pattern(List.of(new GenericStack(ore, 1)), List.of(new GenericStack(fuel, 1)));
        var start = pattern(List.of(new GenericStack(fuel, 1)), List.of(new GenericStack(intermediate, 2)));
        var grow = pattern(List.of(new GenericStack(intermediate, 1), new GenericStack(fuel, 1)),
            List.of(new GenericStack(intermediate, 3)));
        var finish = pattern(List.of(new GenericStack(intermediate, 10)), List.of(new GenericStack(result, 1)));
        var calc = calculation(result, 1, Map.of(result, List.of(finish), intermediate, List.of(start, grow),
            fuel, List.of(makeFuel)), Map.of(ore, 5L), 0);
        var plan = calc.runGraphBasedAttempt(1);
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(5, plan.usedItems().get(ore));
        assertEquals(5, plan.patternTimes().getLong(makeFuel));
        assertEquals(5, plan.patternTimes().getLong(start));
        assertTrue(calc.getAttemptMetrics().snapshot().localComponentPlans() > 0);
        assertTrue(calc.getAttemptMetrics().snapshot().staticComponentPlans() > 0);
        assertTrue(calc.getAttemptMetrics().snapshot().graphCalculationNanos() > 0);
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void trillionCraftGrowingCycleKeepsItsSeedAndBuildsACompressedCertificate() throws Exception {
        var seed = key();
        var fuel = key();
        var output = key();
        var grow = pattern(List.of(new GenericStack(seed, 1), new GenericStack(fuel, 1)), List.of(new GenericStack(seed, 2)));
        var finish = pattern(List.of(new GenericStack(seed, 1)), List.of(new GenericStack(output, 1)));
        var refuel = pattern(List.of(new GenericStack(output, 1)), List.of(new GenericStack(fuel, 2)));
        long amount = 1_000_000_000_000L;
        var crafts = new Object2LongOpenHashMap<IPatternDetails>();
        crafts.put(grow, 2 * amount);
        crafts.put(finish, 2 * amount);
        crafts.put(refuel, amount);
        var used = new KeyCounter();
        used.set(seed, 1);
        used.set(fuel, 2);
        var calc = calculation(output, amount, Map.of(output, List.of(finish), seed, List.of(grow), fuel, List.of(refuel)),
            Map.of(seed, 1L, fuel, 2L), 0);
        var plan = new CraftingPlan(new GenericStack(output, amount), 0, false, false, used,
            new KeyCounter(), new KeyCounter(), 0, crafts, null, List.of(), null, new CraftingAttemptMetrics());
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            assertTrue(CraftingCpuReplay.runs(plan, calc));
            boolean compressed = false;
            var batchList = ListTraversal.randomAccess(plan.dispatchOrder());
            Object[] batchElements = ListTraversal.elements(batchList);
            for (int batchIndex = 0, batchCount = batchList.size(); batchIndex < batchCount; batchIndex++) {
                var batch = ListTraversal.get(batchList, batchElements, batchIndex);
                if (batch.repetitions() > 1) {
                    compressed = true;
                    break;
                }
                var stepList = ListTraversal.randomAccess(batch.steps());
                Object[] stepElements = ListTraversal.elements(stepList);
                for (int stepIndex = 0, stepCount = stepList.size(); stepIndex < stepCount; stepIndex++) {
                    var step = ListTraversal.get(stepList, stepElements, stepIndex);
                    if (step.crafts() > 1_000_000) {
                        compressed = true;
                        break;
                    }
                }
                if (compressed) break;
            }
            assertTrue(compressed);
            assertTrue(plan.dispatchOrder().size() < 256);
            var required = CraftingCpuReplay.requiredStock(plan, calc);
            assertNotNull(required);
            assertEquals(1, required.get(seed));
            assertTrue(required.get(fuel) >= 1 && required.get(fuel) <= 2,
                "initial fuel depends on the valid CPU task order and must fit supplied stock");
        });
    }

    @Test
    void boundaryStockAndReturnedToolsAreWithdrawnExactlyOnce() {
        var ore = key();
        var tool = key();
        var internal = key();
        var stock = new KeyCounter();
        stock.set(ore, 10);
        stock.set(tool, 1);
        var parent = new ChildCraftingSimulationState(new NetworkCraftingSimulationState(stock));
        var local = new ChildCraftingSimulationState(parent);
        local.extract(ore, 5, Actionable.MODULATE);
        local.extract(tool, 1, Actionable.MODULATE);
        local.insert(tool, 1, Actionable.MODULATE);
        var boundaries = new KeyCounter();
        boundaries.set(ore, 2);
        var diff = local.freezeDiff().separateBoundaryInputs(Set.of(internal), boundaries);
        assertEquals(7, boundaries.get(ore));
        assertEquals(1, boundaries.get(tool));
        for (var eIterator = KeyCounterOps.fastIterator(boundaries); eIterator.hasNext(); ) {
            var e = eIterator.next();
            parent.extract(e.getKey(), e.getLongValue(), Actionable.MODULATE);
        }
        diff.applyTo(parent);
        assertEquals(3, parent.getAvailableAmount(ore));
        assertEquals(1, parent.getAvailableAmount(tool));
    }

    @Test
    void completedFeedbackRecipeCannotMakeTheReplayFeedABillionDownstreamCraftsOneByOne() {
        var a = key();
        var b = key();
        var output = key();
        var consume = pattern(List.of(new GenericStack(b, 1)), List.of(new GenericStack(output, 1)));
        var feedback = pattern(List.of(new GenericStack(output, 1)), List.of(new GenericStack(a, 1)));
        var makeB = pattern(List.of(new GenericStack(a, 2)), List.of(new GenericStack(b, 3)));
        var makeA = pattern(List.of(new GenericStack(b, 2)), List.of(new GenericStack(a, 3)));
        long amount = 1_000_000_000L;
        var crafts = new Object2LongLinkedOpenHashMap<IPatternDetails>();
        crafts.put(consume, 2 * amount);
        crafts.put(feedback, 1);
        crafts.put(makeB, 2 * amount);
        crafts.put(makeA, 2 * amount);
        var used = new KeyCounter();
        used.set(output, 1);
        var plan = new CraftingPlan(new GenericStack(output, 2 * amount), 0, false, false, used,
            new KeyCounter(), new KeyCounter(), 0, crafts, null, List.of(), null, new CraftingAttemptMetrics());
        var calc = calculation(output, 2 * amount,
            Map.of(output, List.of(consume), a, List.of(makeA, feedback), b, List.of(makeB)), Map.of(output, 1L), 0);
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            var lacking = CraftingCpuReplay.lacking(plan, calc);
            assertEquals(1, lacking.get(a));
            assertEquals(0, lacking.get(b));
            assertTrue(plan.dispatchOrder().size() < 32);
            var supplied = new CraftingPlan(plan.finalOutput(), 0, false, false, used, new KeyCounter(), lacking,
                0, crafts, null, List.of(), null, new CraftingAttemptMetrics());
            assertTrue(CraftingCpuReplay.runs(supplied, calc));
        });
    }

    @Test
    void aggregateLossIsReportedInOneStepInsteadOfBeingMistakenForAReusableSeed() {
        var a = key();
        var b = key();
        var output = key();
        var forward = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(b, 1)));
        var backward = pattern(List.of(new GenericStack(b, 1)), List.of(new GenericStack(a, 1)));
        var finish = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(output, 1)));
        long amount = 1_000_000_000_000L;
        var crafts = new Object2LongOpenHashMap<IPatternDetails>();
        crafts.put(forward, amount);
        crafts.put(backward, amount);
        crafts.put(finish, amount);
        var plan = new CraftingPlan(new GenericStack(output, amount), 0, false, false, new KeyCounter(),
            new KeyCounter(), new KeyCounter(), 0, crafts, null, List.of(), null, new CraftingAttemptMetrics());
        var calc = calculation(output, amount, Map.of(a, List.of(backward), b, List.of(forward), output, List.of(finish)), Map.of(), 0);
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            var lacking = CraftingCpuReplay.lacking(plan, calc);
            assertEquals(amount, lacking.get(a));
            assertEquals(0, lacking.get(b));
            assertEquals(0, lacking.get(output));
            var repaired = plan.withContents(plan.usedItems(), plan.emittedItems(), lacking, crafts, calc);
            assertFalse(repaired.dispatchOrder().isEmpty(), "Keep the certificate when its shortages are supplied");
            assertTrue(CraftingCpuReplay.runs(repaired, calc));
            var unsupplied = plan.withContents(plan.usedItems(), plan.emittedItems(), new KeyCounter(), crafts, calc);
            assertTrue(unsupplied.dispatchOrder().isEmpty(), "A certificate needing extra supply cannot certify less stock");
            var changed = new Object2LongOpenHashMap<IPatternDetails>(crafts);
            changed.put(finish, amount - 1);
            assertTrue(plan.withContents(plan.usedItems(), plan.emittedItems(), lacking, changed, calc).dispatchOrder().isEmpty());
        });
    }
}
