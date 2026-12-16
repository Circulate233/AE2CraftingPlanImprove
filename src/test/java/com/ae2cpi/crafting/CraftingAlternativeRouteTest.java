package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.graph.GraphBuilder;
import it.unimi.dsi.fastutil.objects.Object2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CraftingAlternativeRouteTest {
    private final Map<String, AEKey> keys = new HashMap<>();
    private final Map<AEKey, List<IPatternDetails>> recipes = new HashMap<>();
    private final Map<AEKey, Long> stock = new HashMap<>();
    private final Map<IPatternDetails, Integer> priorities = new IdentityHashMap<>();
    private final CraftingServiceExtensionRegistry.State state = new CraftingServiceExtensionRegistry.State(0, 0);
    private int cacheSize;

    private AEKey key(String name) {
        return keys.computeIfAbsent(name, ignored -> RecursiveCycleTest.key());
    }

    private static Object[] of(Object... entries) {
        return entries;
    }

    private List<GenericStack> stacks(Object[] entries) {
        var result = new ArrayList<GenericStack>();
        for (int i = 0; i < entries.length; i += 2)
            result.add(new GenericStack(key((String) entries[i]), ((Number) entries[i + 1]).longValue()));
        return result;
    }

    private IPatternDetails pattern(Object[] inputs, Object[] outputs) {
        var recipe = RecursiveCycleTest.pattern(stacks(inputs), stacks(outputs));
        recipes.computeIfAbsent(recipe.getPrimaryOutput().what(), ignored -> new ArrayList<>()).add(recipe);
        return recipe;
    }

    private void materials(KeyCounter counter, Object... entries) {
        assertEquals(entries.length / 2, counter.size());
        for (var stack : stacks(entries)) assertEquals(stack.amount(), counter.get(stack.what()));
    }

    private ImprovedCraftingCalculation calculation(AEKey target, long amount) {
        var snapshot = new CraftingPlanningSnapshot(recipes, Set.of(), Map.of(), Map.of(),
            pattern -> priorities.getOrDefault(pattern, 0));
        var memo = state.prepareForPlanning(priorities.size(), 0, cacheSize);
        return RecursiveCycleTest.calculation(target, amount, snapshot, stock, state, memo);
    }

    private CraftingPlan plan() throws Exception {
        var calc = calculation(key("result"), 1);
        var plan = calc.repairPlan(calc.runGraphBasedAttempt(1));
        assertTrue(CraftingCpuReplay.runs(plan, calc));
        return plan;
    }

    @Test
    void conversionCostIsIndependentOfTheEntryIntoTheCycle() throws Exception {
        pattern(of("empty", 1, "fluid", 1000), of("cell", 1));
        var source = pattern(of("powder", 16, "empty", 16), of("cell", 4));
        pattern(of("cell", 1), of("fluid", 1000));
        pattern(of("fluid", 1000, "cell", 2), of("result", 1));
        var scarcity = new Object2DoubleOpenHashMap<AEKey>();
        scarcity.put(key("fluid"), 1);
        scarcity.put(key("cell"), 1);
        for (var start : new String[]{"cell", "fluid", "result"}) {
            var builder = new GraphBuilder(calculation(key(start), 1));
            var graph = builder.buildGraph(key(start), 1);
            assertTrue(graph.hasRecursion());
            assertSame(source, builder.choosePatterns(graph, scarcity, null).get(key("cell")), start);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 10000})
    void equivalentProducersCanReleaseSharedStockDespiteAnIndependentShortage(int cache) throws Exception {
        cacheSize = cache;
        var first = pattern(of("shared", 1), of("part", 1));
        var alternative = pattern(of("spare", 1), of("part", 1));
        pattern(of("shared", 1), of("fixed", 1));
        pattern(of("part", 1, "fixed", 1, "unrelated", 1), of("result", 1));
        stock.put(key("shared"), 1L);
        stock.put(key("spare"), 1L);

        var plan = plan();
        materials(plan.missingItems(), "unrelated", 1);
        materials(plan.usedItems(), "shared", 1, "spare", 1);
        assertEquals(1, plan.patternTimes().getLong(alternative));

        stock.put(key("shared"), 2L);
        var stocked = plan();
        materials(stocked.missingItems(), "unrelated", 1);
        materials(stocked.usedItems(), "shared", 2);
        assertEquals(1, stocked.patternTimes().getLong(first));

        stock.put(key("shared"), 1L);
        priorities.put(first, 10);
        var prioritized = plan();
        materials(prioritized.missingItems(), "shared", 1, "unrelated", 1);
        assertEquals(1, prioritized.patternTimes().getLong(first));
    }

    @Test
    void aLargeGraphCanBypassADeadEndWithoutLosingOtherRequirements() throws Exception {
        var cycle = pattern(of("fluid", 1000, "empty", 1), of("cell", 1));
        var maker = pattern(of("powder", 16, "empty", 16), of("cell", 4));
        var drain = pattern(of("cell", 1), of("fluid", 1000));
        int width = 700;
        var inputs = new Object[width * 2 + 6];
        for (int i = 0; i < width; i++) {
            String part = "part-" + i;
            pattern(of("bulk", 1), of(part, 1));
            inputs[2 * i] = part;
            inputs[2 * i + 1] = 1;
        }
        System.arraycopy(of("fluid", 2000, "cell", 6, "unrelated", 1), 0, inputs, width * 2, 6);
        pattern(inputs, of("result", 1));
        stock.put(key("bulk"), (long) width);
        stock.put(key("powder"), 32L);
        stock.put(key("empty"), 32L);

        var plan = plan();
        materials(plan.missingItems(), "unrelated", 1);
        materials(plan.usedItems(), "powder", 32, "empty", 32, "bulk", width);
        assertEquals(0, plan.patternTimes().getLong(cycle));
        assertEquals(2, plan.patternTimes().getLong(maker));
        assertEquals(2, plan.patternTimes().getLong(drain));
    }

    @Test
    void twoCompetingBranchesMustNotBothSpendTheLastSubstitute() throws Exception {
        for (var part : new String[]{"left", "right"}) {
            pattern(of("raw-" + part, 1), of(part, 1));
            pattern(of("spare", 1), of(part, 1));
            stock.put(key("raw-" + part), 1L);
        }
        pattern(of("raw-third", 1), of("third", 1));
        pattern(of("alternate", 1), of("third", 1));
        pattern(of("raw-left", 1, "raw-right", 1, "raw-third", 1), of("fixed", 1));
        pattern(of("left", 1, "right", 1, "third", 1, "fixed", 1, "unrelated", 1), of("result", 1));
        stock.put(key("spare"), 1L);
        stock.put(key("raw-third"), 1L);
        stock.put(key("alternate"), 1L);
        var plan = plan();
        materials(plan.usedItems(), "raw-left", 1, "raw-right", 1, "spare", 1, "raw-third", 1, "alternate", 1);
        assertEquals(0, plan.missingItems().get(key("raw-third")));
        assertEquals(0, plan.missingItems().get(key("spare")));
        assertEquals(1, plan.missingItems().get(key("unrelated")));
        assertEquals(1, plan.missingItems().get(key("raw-left")) + plan.missingItems().get(key("raw-right")));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 10000})
    void linkedSwitchesCanReleaseStockEvenWhenNeitherSwitchHelpsAlone(int cache) throws Exception {
        cacheSize = cache;
        pattern(of("shared", 2), of("left", 1));
        var release = pattern(of("spare", 3), of("left", 1));
        pattern(of("spare", 2), of("middle", 1));
        pattern(of("shared", 2), of("middle", 1));
        pattern(of("scarce", 3), of("reserved", 1));
        pattern(of("shared", 3), of("reserved", 1));
        pattern(of("shared", 2), of("fixed", 1));
        pattern(of("scarce", 2), of("right", 1));
        pattern(of("shared", 3), of("right", 1));
        pattern(of("left", 1, "middle", 1, "reserved", 1, "fixed", 1, "right", 1, "unrelated", 1),
            of("result", 1));
        stock.put(key("scarce"), 3L);
        stock.put(key("spare"), 5L);
        stock.put(key("shared"), 5L);

        var plan = plan();
        materials(plan.missingItems(), "unrelated", 1);
        assertEquals(1, plan.patternTimes().getLong(release));
        assertEquals(5, plan.usedItems().get(key("shared")));
        assertEquals(5, plan.usedItems().get(key("spare")));
    }

    @Test
    void aClosedConversionWithoutASeedCannotCreateStock() throws Exception {
        pattern(of("fluid", 1000), of("cell", 1));
        pattern(of("cell", 1), of("fluid", 1000));
        pattern(of("cell", 1, "fluid", 1000), of("result", 1));
        var plan = plan();
        assertTrue(plan.simulation());
        assertTrue(plan.missingItems().get(key("cell")) > 0 || plan.missingItems().get(key("fluid")) > 0);
        materials(plan.usedItems());
    }

    @Test
    void aSmallerTotalCannotMoveTheShortageToAnotherMaterial() throws Exception {
        pattern(of("first", 1000), of("result", 1));
        pattern(of("second", 1), of("result", 1));
        var plan = plan();
        materials(plan.missingItems(), "first", 1000);
    }

    @Test
    void stockConversionRequiresASeedAndReachesEveryBitOfTheDependencyMask() throws Exception {
        for (int i = 0; i < 63; i++) pattern(of("key-" + (i + 1), 1), of("key-" + i, 1));
        pattern(of("key-62", 1), of("key-63", 1));
        for (long seed = 0; seed <= 1; seed++) {
            stock.put(key("key-63"), seed);
            var calc = calculation(key("key-0"), 1);
            var missing = new KeyCounter();
            missing.add(key("key-0"), 1);
            var original = new CraftingPlan(new GenericStack(key("key-0"), 1), 0, true, true,
                new KeyCounter(), new KeyCounter(), missing, 0, new Object2LongOpenHashMap<>(),
                null, List.of(), null, new CraftingAttemptMetrics());
            var plan = CraftingStockConversion.tryPlan(original, calc);
            if (seed == 0) {
                assertNull(plan);
            } else {
                assertNotNull(plan);
                assertEquals(63, plan.patternTimes().size());
                assertTrue(plan.missingItems().isEmpty());
                assertTrue(CraftingCpuReplay.runs(plan, calc));
            }
        }
    }

    @Test
    void repeatedSlotsKeepUnitExtractionRegardlessOfOrder() throws Exception {
        pattern(of("first", 1, "second", 6, "first", 6, "second", 1), of("result", 1, "first", 2, "second", 2));
        var graph = new GraphBuilder(calculation(key("result"), 3)).buildGraph(key("result"), 3);
        var edges = graph.getRootNode().getInputs();
        assertEquals(2, edges.size());
        for (var edge : edges) {
            assertEquals(17, edge.requiredForCrafts(3));
            assertEquals(4, edge.reusedForCrafts(3));
        }
    }
}
