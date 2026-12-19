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
import com.ae2cpi.crafting.graph.CraftingGraphDisplaySnapshot;
import com.ae2cpi.util.ListTraversal;
import com.ae2cpi.util.MapTraversal;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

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

        var calculation = calculation(b, 1000, Map.of(a, List.of(bToTwoA), b, List.of(aToB)), Map.of());
        var plan = calculation.runGraphBasedAttempt(1000);
        assertEquals(1, calculation.getAttemptMetrics().snapshot().nativeSccs());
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

    static ImprovedCraftingCalculation calculation(AEKey output, long amount,
            Map<AEKey, List<IPatternDetails>> patterns, Map<AEKey, Long> stock, long reserve) {
        return calculation(output, amount, new CraftingPlanningSnapshot(patterns, Set.of(), Map.of(), Map.of()),
            stock, new CraftingServiceExtensionRegistry.State(reserve, 0), null);
    }

    static ImprovedCraftingCalculation calculation(AEKey output, long amount,
            CraftingPlanningSnapshot planningSnapshot, Map<AEKey, Long> stock,
            CraftingServiceExtensionRegistry.State state, Object memo) {
        return calculation(output, amount, planningSnapshot, stock, state, memo, null);
    }

    static ImprovedCraftingCalculation calculation(AEKey output, long amount,
            CraftingPlanningSnapshot planningSnapshot, Map<AEKey, Long> stock,
            CraftingServiceExtensionRegistry.State state, Object memo, ICraftingSimulationRequester request) {
        var level = mock(Level.class);
        var grid = mock(IGrid.class);
        var gridNode = mock(IGridNode.class);
        var storage = mock(IStorageService.class);
        var craftingService = mock(
            ICraftingService.class,
            withSettings().extraInterfaces(CraftingServiceIntrospection.class));
        var introspection = (CraftingServiceIntrospection) craftingService;
        when(introspection.ae2cpi$getPlannerState()).thenReturn(state);
        when(introspection.ae2cpi$getPlanningSnapshot()).thenReturn(planningSnapshot);
        var requester = mock(ICraftingSimulationRequester.class);
        when(requester.getGridNode()).thenReturn(gridNode);
        when(gridNode.getGrid()).thenReturn(grid);
        when(grid.getStorageService()).thenReturn(storage);
        when(grid.getCraftingService()).thenReturn(craftingService);
        var cachedInventory = new KeyCounter();
        for (var iterator = MapTraversal.fastIterator(stock); iterator.hasNext(); ) {
            var entry = iterator.next();
            cachedInventory.set(entry.getKey(), entry.getValue());
        }
        when(storage.getCachedInventory()).thenReturn(cachedInventory);
        return new ImprovedCraftingCalculation(
            level,
            grid,
            request == null ? requester : request,
            new GenericStack(output, amount),
            CalculationStrategy.REPORT_MISSING_ITEMS,
            CraftingPerformanceListener.NOOP,
            memo,
            () -> {},
            null);
    }

    static IPatternDetails pattern(List<GenericStack> inputs, List<GenericStack> outputs) {
        var pattern = mock(IPatternDetails.class);
        inputs = ListTraversal.randomAccess(inputs);
        var patternInputs = new IPatternDetails.IInput[inputs.size()];
        var inputsList = ListTraversal.randomAccess(inputs);
        Object[] inputsElements = ListTraversal.elements(inputsList);
        for (int i = 0; i < patternInputs.length; i++)
            patternInputs[i] = input(ListTraversal.get(inputsList, inputsElements, i));
        when(pattern.getInputs()).thenReturn(patternInputs);
        when(pattern.getOutputs()).thenReturn(outputs);
        when(pattern.getPrimaryOutput()).thenReturn(outputs.getFirst());
        return pattern;
    }

    @Test
    void splitsProductionInPriorityOrderBeforeReportingMissingItems() throws Exception {
        var a = key();
        var b = key();
        var output = key();
        var first = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(output, 1)));
        var second = pattern(List.of(new GenericStack(b, 1)), List.of(new GenericStack(output, 1)));
        var recipes = Map.of(output, List.of(first, second));
        var stock = Map.of(a, 3L, b, 2L);
        var complete = calculation(output, 4, recipes, stock).runGraphBasedAttempt(4);
        assertTrue(complete.missingItems().isEmpty());
        assertEquals(3, complete.patternTimes().getLong(first));
        assertEquals(1, complete.patternTimes().getLong(second));
        var display = complete.requestMetadata().get(5, TimeUnit.SECONDS).graph().orElseThrow();
        assertEquals(2, display.nodes().getFirst().localDisplay().processes().size());
        var shortPlan = calculation(output, 7, recipes, stock).runGraphBasedAttempt(7);
        assertEquals(2, shortPlan.missingItems().get(a));
        assertEquals(0, shortPlan.missingItems().get(b));
    }

    @Test
    void stockedIntermediateCoversSharedDemandBeforeItsRecipeIsExpanded() throws Exception {
        var raw = key();
        var part = key();
        var left = key();
        var right = key();
        var output = key();
        var parts = pattern(List.of(new GenericStack(raw, 3)), List.of(new GenericStack(part, 2)));
        var makeLeft = pattern(List.of(new GenericStack(part, 2)), List.of(new GenericStack(left, 1)));
        var makeRight = pattern(List.of(new GenericStack(part, 3)), List.of(new GenericStack(right, 1)));
        var finish = pattern(List.of(new GenericStack(left, 1), new GenericStack(right, 1)),
            List.of(new GenericStack(output, 1)));
        var recipes = Map.of(output, List.of(finish), left, List.of(makeLeft), right, List.of(makeRight),
            part, List.of(parts));
        var storedList = ListTraversal.randomAccess(List.of(0L, 3L, 5L, 20L));
        Object[] storedElements = ListTraversal.elements(storedList);
        for (int storedIndex = 0, storedCount = storedList.size(); storedIndex < storedCount; storedIndex++) {
            long stored = ListTraversal.get(storedList, storedElements, storedIndex);
            var plan = calculation(output, 1, recipes, Map.of(part, stored, output, 10L)).runGraphBasedAttempt(1);
            long runs = Math.ceilDiv(Math.max(0, 5 - stored), 2);
            assertEquals(runs, plan.patternTimes().getLong(parts));
            assertEquals(3 * runs, plan.missingItems().get(raw));
            assertEquals(1, plan.patternTimes().getLong(finish));
            assertEquals(0, plan.usedItems().get(output));
            assertEquals(Math.max(0, 5 - 2 * runs), plan.usedItems().get(part));
        }
    }

    @Test
    void craftLessReevaluatesCompetingRecipesAndReplaysTheWinningAmount() throws Exception {
        var a = key();
        var b = key();
        var flex = key();
        var output = key();
        var first = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(flex, 1)));
        var second = pattern(List.of(new GenericStack(b, 1)), List.of(new GenericStack(flex, 1)));
        var finish = pattern(List.of(new GenericStack(flex, 1), new GenericStack(a, 1)),
            List.of(new GenericStack(output, 1)));
        var calc = calculation(output, 10, Map.of(output, List.of(finish), flex, List.of(first, second)),
            Map.of(a, 4L, b, 4L));
        calc.runGraphBasedAttempt(1);
        var plan = calc.computeCraftLess();
        assertEquals(4, plan.finalOutput().amount());
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(4, plan.patternTimes().getLong(second));
        var metadata = plan.requestMetadata().get(5, TimeUnit.SECONDS).graph().orElseThrow();
        assertEquals(4, metadata.requestedAmount());
    }

    @Test
    void craftLessReturnsTheLargestCompleteBatchWithMatchingInputs() throws Exception {
        var ore = key();
        var part = key();
        var recipe = pattern(List.of(new GenericStack(ore, 2)), List.of(new GenericStack(part, 3)));
        var plan = calculation(part, 100, Map.of(part, List.of(recipe)), Map.of(ore, 9L)).computeCraftLess();
        assertEquals(12, plan.finalOutput().amount());
        assertEquals(8, plan.usedItems().get(ore));
        assertEquals(4, plan.patternTimes().getLong(recipe));
        assertTrue(plan.missingItems().isEmpty());
    }

    @Test
    void forceStartCountsOnlyFinalKeySeedsStillMissingAtSubmission() throws Exception {
        var key = key();
        var loop = pattern(List.of(new GenericStack(key, 2)), List.of(new GenericStack(key, 3)));
        for (long stock = 0; stock <= 2; stock++) {
            var plan = calculation(key, 7, Map.of(key, List.of(loop)), Map.of(key, stock)).runGraphBasedAttempt(7);
            assertEquals(2 - stock, plan.missingItems().get(key));
            for (long waiting = 0; waiting <= 2; waiting++) {
                assertEquals(21 - 7 + waiting, plan.intermediateForSubmission(waiting));
            }
        }
    }

    @Test
    void ringPlansCanActuallyRunFromTheirDeclaredStockAndMissingSeed() throws Exception {
        var stone = key();
        var brick = key();
        var bricks = pattern(List.of(new GenericStack(stone, 4)), List.of(new GenericStack(brick, 5)));
        var stones = pattern(List.of(new GenericStack(brick, 1)), List.of(new GenericStack(stone, 2)));
        var recipes = Map.of(stone, List.of(stones), brick, List.of(bricks));
        var supplyStoneList = ListTraversal.randomAccess(List.of(0L, 3L, 4L, 15L));
        Object[] supplyStoneElements = ListTraversal.elements(supplyStoneList);
        for (int supplyStoneIndex = 0, supplyStoneCount = supplyStoneList.size(); supplyStoneIndex < supplyStoneCount; supplyStoneIndex++) {
            long supplyStone = ListTraversal.get(supplyStoneList, supplyStoneElements, supplyStoneIndex);
            var supplyBrickList = ListTraversal.randomAccess(List.of(0L, 1L, 10L));
            Object[] supplyBrickElements = ListTraversal.elements(supplyBrickList);
            for (int supplyBrickIndex = 0, supplyBrickCount = supplyBrickList.size(); supplyBrickIndex < supplyBrickCount; supplyBrickIndex++) {
                long supplyBrick = ListTraversal.get(supplyBrickList, supplyBrickElements, supplyBrickIndex);
                var demandList = ListTraversal.randomAccess(List.of(1L, 37L, 1000L));
                Object[] demandElements = ListTraversal.elements(demandList);
                for (int demandIndex = 0, demandCount = demandList.size(); demandIndex < demandCount; demandIndex++) {
                    long demand = ListTraversal.get(demandList, demandElements, demandIndex);
                    var plan = calculation(stone, demand, recipes, Map.of(stone, supplyStone, brick, supplyBrick))
                        .runGraphBasedAttempt(demand);
                    long a = plan.usedItems().get(stone) + plan.missingItems().get(stone);
                    long b = plan.usedItems().get(brick) + plan.missingItems().get(brick);
                    assertTrue(plan.usedItems().get(stone) <= supplyStone);
                    assertTrue(plan.usedItems().get(brick) <= supplyBrick);
                    long toBricks = plan.patternTimes().getLong(bricks);
                    long toStone = plan.patternTimes().getLong(stones);
                    assertEquals(2 * toStone + plan.missingItems().get(stone) - demand,
                        plan.intermediateFinalOutputAmount());
                    while (toBricks + toStone > 0) {
                        if (a >= 4 && toBricks > 0) {
                            a -= 4;
                            b += 5;
                            toBricks--;
                        } else if (b > 0 && toStone > 0) {
                            b--;
                            a += 2;
                            toStone--;
                        } else {
                            Assertions.fail("Ring stalled with " + a + " stone and " + b + " brick");
                        }
                    }
                    assertTrue(a >= demand);
                }
            }
        }
    }

    @Test
    void substitutesForTheBranchThatCompetesWithAnInflexibleSibling() throws Exception {
        var a = key();
        var b = key();
        var flex = key();
        var output = key();
        var first = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(flex, 1)));
        var second = pattern(List.of(new GenericStack(b, 1)), List.of(new GenericStack(flex, 1)));
        var finalRecipe = pattern(List.of(new GenericStack(flex, 1), new GenericStack(a, 1)),
            List.of(new GenericStack(output, 1)));
        var calc = calculation(output, 4, Map.of(output, List.of(finalRecipe), flex, List.of(first, second)),
            Map.of(a, 4L, b, 4L));
        var plan = calc.runGraphBasedAttempt(4);
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(4, plan.patternTimes().getLong(second));
        assertEquals(0, plan.patternTimes().getLong(first));
        var display = plan.requestMetadata().get(5, TimeUnit.SECONDS).graph().orElseThrow();
        assertEquals(4, display.requestedAmount());
        CraftingGraphDisplaySnapshot.Node selected = null;
        var nodeList = ListTraversal.randomAccess(display.nodes());
        Object[] nodeElements = ListTraversal.elements(nodeList);
        for (int nodeIndex = 0, nodeCount = nodeList.size(); nodeIndex < nodeCount; nodeIndex++) {
            var node = ListTraversal.get(nodeList, nodeElements, nodeIndex);
            if (node.what().equals(flex)) {
                selected = node;
                break;
            }
        }
        if (selected == null) throw new NoSuchElementException();
        assertSame(second, selected.pattern());
        assertEquals(4, selected.craftTimes());
    }

    @Test
    void shrinkingSelfLoopReservesTheLossOfItsPendingCrafts() {
        var a = key();
        var loop = pattern(List.of(new GenericStack(a, 4)), List.of(new GenericStack(a, 3)));
        var outside = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(key(), 1)));
        var reservations = new CraftingSeedReservations(List.of(loop, outside), p -> p == loop ? 5 : 1);
        assertEquals(8, reservations.reserved(outside, a));
        assertEquals(0, reservations.reserved(loop, a));
    }

    @Test
    void reversibleCompressionUsesStoredBlocksWithoutRecyclingTheRequestedIngots() throws Exception {
        var block = key();
        var ingot = key();
        var pack = pattern(List.of(new GenericStack(ingot, 9)), List.of(new GenericStack(block, 1)));
        var unpack = pattern(List.of(new GenericStack(block, 1)), List.of(new GenericStack(ingot, 9)));
        var plan = calculation(ingot, 17, Map.of(block, List.of(pack), ingot, List.of(unpack)),
            Map.of(block, 2L, ingot, 64L)).runGraphBasedAttempt(17);
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(2, plan.usedItems().get(block));
        assertEquals(0, plan.usedItems().get(ingot));
        assertEquals(2, plan.patternTimes().getLong(unpack));
        assertEquals(0, plan.patternTimes().getLong(pack));
    }

    @Test
    void zeroGainRootCannotFulfillRequestFromStock() throws Exception {
        var item = key();
        var loop = pattern(List.of(new GenericStack(item, 2)), List.of(new GenericStack(item, 2)));
        var plan = calculation(item, 8, Map.of(item, List.of(loop)), Map.of(item, 64L)).runGraphBasedAttempt(8);
        assertEquals(8, plan.missingItems().get(item));
        assertEquals(0, plan.patternTimes().getLong(loop));
        assertEquals(0, plan.usedItems().get(item));
    }

    @Test
    void reportsTheMaterialAndExactAmountWhenARecipeInputOverflows() {
        var output = key();
        var input = key();
        var recipe = pattern(List.of(new GenericStack(input, 2)), List.of(new GenericStack(output, 1)));
        var calculation = calculation(output, Long.MAX_VALUE, Map.of(output, List.of(recipe)), Map.of());
        var error = Assertions.assertThrows(AmountOverflowException.class,
            () -> calculation.runGraphBasedAttempt(Long.MAX_VALUE));
        assertSame(input, error.getKey());
        assertEquals(java.math.BigInteger.valueOf(Long.MAX_VALUE).shiftLeft(1), error.getAmount());
    }

    static ImprovedCraftingCalculation calculation(AEKey output, long amount,
            Map<AEKey, List<IPatternDetails>> patterns, Map<AEKey, Long> stock) {
        return calculation(output, amount, patterns, stock, 1);
    }

    @Test
    void outsideTaskCanUseOnlySurplusUntilTheLastCycleTaskIsDispatched() {
        var a = key();
        var b = key();
        var output = key();
        var forward = pattern(List.of(new GenericStack(a, 2)), List.of(new GenericStack(b, 1)));
        var backward = pattern(List.of(new GenericStack(b, 1)), List.of(new GenericStack(a, 3)));
        var outside = pattern(List.of(new GenericStack(a, 1)), List.of(new GenericStack(output, 1)));
        var pending = new Object2ObjectOpenHashMap<>(Map.of(forward, 10L, backward, 10L, outside, 3L));
        var reservations = new CraftingSeedReservations(pending.keySet(), pending::get);
        assertEquals(2, reservations.reserved(outside, a));
        assertEquals(0, reservations.reserved(forward, a));
        assertEquals(0, reservations.reserved(backward, a));
        pending.put(forward, 0L);
        assertEquals(0, reservations.reserved(outside, a));
        assertEquals(1, reservations.reserved(outside, b));
    }

    static AEKey key() {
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

    @Test
    void oneReturnedCatalystSuppliesAWholeBatchIncludingAReportedMissingSeed() throws Exception {
        var tool = key();
        var output = key();
        var recipe = pattern(List.of(new GenericStack(tool, 4)),
            List.of(new GenericStack(output, 1), new GenericStack(tool, 4)));
        var stockList = ListTraversal.randomAccess(List.of(0L, 4L));
        Object[] stockElements = ListTraversal.elements(stockList);
        for (int stockIndex = 0, stockCount = stockList.size(); stockIndex < stockCount; stockIndex++) {
            long stock = ListTraversal.get(stockList, stockElements, stockIndex);
            var plan = calculation(output, 1_000_000, Map.of(output, List.of(recipe)), Map.of(tool, stock))
                .runGraphBasedAttempt(1_000_000);
            assertEquals(stock, plan.usedItems().get(tool));
            assertEquals(4 - stock, plan.missingItems().get(tool));
            assertEquals(1_000_000, plan.patternTimes().getLong(recipe));
        }
    }

    private static IPatternDetails.IInput input(GenericStack stack) {
        var input = mock(IPatternDetails.IInput.class);
        when(input.getPossibleInputs()).thenReturn(new GenericStack[]{stack});
        when(input.getMultiplier()).thenReturn(1L);
        when(input.isValid(any(AEKey.class), any(Level.class)))
            .thenAnswer(call -> stack.what().equals(call.getArgument(0)));
        return input;
    }
}
