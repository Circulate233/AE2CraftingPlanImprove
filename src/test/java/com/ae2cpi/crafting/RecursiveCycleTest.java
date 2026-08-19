package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingService;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.networking.storage.IStorageService;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyType;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;
import static org.mockito.Mockito.when;

final class RecursiveCycleTest {
    @Test
    void positiveNetTwoNodeCycleReportsItsMissingSeed() throws Exception {
        var a = key();
        var b = key();

        var aToB = pattern(
            List.of(new GenericStack(a, 1)),
            List.of(new GenericStack(b, 1)));
        var bToTwoA = pattern(
            List.of(new GenericStack(b, 1)),
            List.of(new GenericStack(a, 2)));

        var level = mock(Level.class);
        var grid = mock(IGrid.class);
        var gridNode = mock(IGridNode.class);
        var storage = mock(IStorageService.class);
        var craftingService = mock(
            ICraftingService.class,
            withSettings().extraInterfaces(CraftingServiceIntrospection.class));
        var requester = mock(ICraftingSimulationRequester.class);
        var introspection = (CraftingServiceIntrospection) craftingService;
        var planningSnapshot = new CraftingPlanningSnapshot(
            Map.of(a, List.of(bToTwoA), b, List.of(aToB)), Set.of(), Map.of(), Map.of());
        when(introspection.ae2cpi$getPlannerState()).thenReturn(new CraftingServiceExtensionRegistry.State(1, 0));
        when(introspection.ae2cpi$getPlanningSnapshot()).thenReturn(planningSnapshot);
        when(requester.getGridNode()).thenReturn(gridNode);
        when(gridNode.getGrid()).thenReturn(grid);
        when(grid.getStorageService()).thenReturn(storage);
        when(grid.getCraftingService()).thenReturn(craftingService);
        var cachedInventory = new KeyCounter();
        when(storage.getCachedInventory()).thenReturn(cachedInventory);
        when(craftingService.getCraftingFor(a)).thenReturn(List.of(bToTwoA));
        when(craftingService.getCraftingFor(b)).thenReturn(List.of(aToB));
        when(craftingService.canEmitFor(a)).thenReturn(false);
        when(craftingService.canEmitFor(b)).thenReturn(false);

        var calculation = new ImprovedCraftingCalculation(
            level,
            grid,
            requester,
            new GenericStack(b, 1000),
            CalculationStrategy.REPORT_MISSING_ITEMS,
            CraftingPerformanceListener.NOOP,
            null,
            () -> {},
            null);
        var plan = calculation.runGraphBasedAttempt(1000);

        assertEquals(1, plan.missingItems().get(a), "A missing");
        assertEquals(0, calculation.getAttemptMetrics().snapshot().displayMaterializationNanos());
        var first = plan.requestMetadata();
        var second = plan.requestMetadata();
        assertSame(first, second);
        var metadata = first.get(5, TimeUnit.SECONDS);
        assertTrue(metadata.graph().isPresent());
        assertTrue(calculation.getAttemptMetrics().snapshot().displayMaterializationNanos() > 0);
        assertEquals(1, plan.missingItems().get(a), "metadata replay must not mutate the plan");
    }

    private static AEKey key() {
        var key = mock(AEKey.class);
        var type = mock(AEKeyType.class);
        when(type.getAmountPerByte()).thenReturn(1);
        when(key.getPrimaryKey()).thenReturn(key);
        when(key.getType()).thenReturn(type);
        when(key.matches(any(GenericStack.class))).thenAnswer(invocation -> {
            var stack = invocation.getArgument(0, GenericStack.class);
            return stack.what() == key;
        });
        return key;
    }

    private static IPatternDetails pattern(List<GenericStack> inputs, List<GenericStack> outputs) {
        var pattern = mock(IPatternDetails.class);
        var patternInputs = inputs.stream().map(RecursiveCycleTest::input).toArray(IPatternDetails.IInput[]::new);
        when(pattern.getInputs()).thenReturn(patternInputs);
        when(pattern.getOutputs()).thenReturn(outputs);
        when(pattern.getPrimaryOutput()).thenReturn(outputs.getFirst());
        return pattern;
    }

    private static IPatternDetails.IInput input(GenericStack stack) {
        var input = mock(IPatternDetails.IInput.class);
        when(input.getPossibleInputs()).thenReturn(new GenericStack[]{stack});
        when(input.getMultiplier()).thenReturn(1L);
        return input;
    }
}
