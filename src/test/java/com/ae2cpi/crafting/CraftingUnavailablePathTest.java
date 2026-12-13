package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.ae2cpi.crafting.RecursiveCycleTest.calculation;
import static com.ae2cpi.crafting.RecursiveCycleTest.key;
import static com.ae2cpi.crafting.RecursiveCycleTest.pattern;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

class CraftingUnavailablePathTest {
    @Test
    void unavailableProducerPreservesStockAndOnlyReportsTheRemainder() throws Exception {
        var raw = key();
        var part = key();
        var output = key();
        var broken = pattern(List.of(new GenericStack(raw, 1)), List.of(new GenericStack(part, 1)));
        when(broken.getInputs()[0].getPossibleInputs()).thenReturn(new GenericStack[0]);
        var root = pattern(List.of(new GenericStack(part, 1)), List.of(new GenericStack(output, 1)));
        var calc = calculation(output, 3, Map.of(part, List.of(broken), output, List.of(root)), Map.of(part, 1L));
        var plan = calc.repairPlan(calc.runGraphBasedAttempt(3));
        assertEquals(1, plan.usedItems().get(part));
        assertEquals(2, plan.missingItems().get(part));
        assertEquals(3, plan.patternTimes().getLong(root));
        assertEquals(0, plan.patternTimes().getLong(broken));
        assertEquals("no input candidate", calc.unavailableReason(part).getDiagnosticReason());
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void losingPreferredCycleDoesNotHideAUsableProducer() throws Exception {
        var raw = key();
        var part = key();
        var output = key();
        var losing = pattern(List.of(new GenericStack(part, 2)), List.of(new GenericStack(output, 1)));
        var back = pattern(List.of(new GenericStack(output, 2)), List.of(new GenericStack(part, 1)));
        var usable = pattern(List.of(new GenericStack(raw, 1)), List.of(new GenericStack(output, 1)));
        var calc = calculation(output, 3, Map.of(part, List.of(back), output, List.of(losing, usable)),
            Map.of(raw, 2L, output, 5L));
        var plan = calc.repairPlan(calc.runGraphBasedAttempt(3));
        assertEquals(3, plan.patternTimes().getLong(usable));
        assertEquals(0, plan.patternTimes().getLong(losing));
        assertEquals(0, plan.patternTimes().getLong(back));
        assertEquals(1, plan.missingItems().get(raw));
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void unproductiveIntermediatePreservesIndependentBranchesAndStock() throws Exception {
        var a = key();
        var b = key();
        var part = key();
        var ore = key();
        var target = key();
        var root = pattern(List.of(new GenericStack(a, 2), new GenericStack(part, 1)), List.of(new GenericStack(target, 1)));
        var make = pattern(List.of(new GenericStack(ore, 2)), List.of(new GenericStack(part, 1)));
        var forward = pattern(List.of(new GenericStack(b, 1)), List.of(new GenericStack(a, 1)));
        var loss = pattern(List.of(new GenericStack(a, 2)), List.of(new GenericStack(b, 1)));
        var calc = calculation(target, 3, Map.of(target, List.of(root), part, List.of(make), a, List.of(forward),
            b, List.of(loss)), Map.of(a, 1L, b, 2L, ore, 5L));
        var plan = calc.repairPlan(calc.runGraphBasedAttempt(3));
        assertEquals(3, plan.patternTimes().getLong(root));
        assertEquals(3, plan.patternTimes().getLong(make));
        assertEquals(2, plan.patternTimes().getLong(forward));
        assertEquals(0, plan.patternTimes().getLong(loss));
        assertEquals(1, plan.usedItems().get(a));
        assertEquals(2, plan.usedItems().get(b));
        assertEquals(5, plan.usedItems().get(ore));
        assertEquals(3, plan.missingItems().get(a));
        assertEquals(1, plan.missingItems().get(ore));
        assertTrue(CraftingCpuReplay.runs(plan, calc));
    }

    @Test
    void stockedTargetCannotMakeALosingCycleProductive() throws Exception {
        var a = key();
        var b = key();
        var ore = key();
        var forward = pattern(List.of(new GenericStack(b, 1)), List.of(new GenericStack(a, 1)));
        var loss = pattern(List.of(new GenericStack(a, 2)), List.of(new GenericStack(b, 1)));
        var alternative = pattern(List.of(new GenericStack(ore, 1)), List.of(new GenericStack(b, 1)));
        var self = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(a, 1)));
        for (int mode = 0; mode < 3; mode++) {
            var calc = calculation(a, 3, Map.of(a, mode == 1 ? List.of(forward, self) : List.of(forward),
                b, mode == 2 ? List.of(loss, alternative) : List.of(loss)), Map.of(a, 10L));
            var plan = calc.repairPlan(calc.runGraphBasedAttempt(3));
            assertEquals(0, plan.usedItems().get(a), "mode=" + mode);
            assertEquals(0, plan.patternTimes().getLong(loss));
            assertEquals(mode == 2 ? 3 : 0, plan.patternTimes().getLong(forward));
            assertEquals(3, plan.missingItems().get(mode == 2 ? ore : a));
            assertTrue(CraftingCpuReplay.runs(plan, calc));
        }
    }

    @Test
    void partiallySuppliedReversibleCycleReportsOnlyOutstandingOutput() throws Exception {
        var a = key();
        var b = key();
        var forward = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(b, 1)));
        var reverse = pattern(List.of(new GenericStack(b, 1)), List.of(new GenericStack(a, 1)));
        Map<AEKey, List<IPatternDetails>> patterns = Map.of(b, List.of(forward), a, List.of(reverse));
        var calc = calculation(b, 5, patterns, Map.of(a, 2L));
        var plan = calc.repairPlan(calc.runGraphBasedAttempt(5));
        assertEquals(2, plan.patternTimes().getLong(forward));
        assertEquals(0, plan.patternTimes().getLong(reverse));
        assertEquals(3, plan.missingItems().get(b));
        assertEquals(2, plan.usedItems().get(a));
        assertTrue(CraftingCpuReplay.runs(plan, calc));
        var less = calculation(b, 5, patterns, Map.of(a, 2L)).computeCraftLess();
        assertEquals(2, less.finalOutput().amount());
        assertTrue(less.missingItems().isEmpty());
    }
}
