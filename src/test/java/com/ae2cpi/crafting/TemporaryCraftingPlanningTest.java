package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.crafting.pattern.AEProcessingPattern;
import com.ae2cpi.temporary.TemporaryPseudoCraftingRequester;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static com.ae2cpi.crafting.RecursiveCycleTest.calculation;
import static com.ae2cpi.crafting.RecursiveCycleTest.key;
import static com.ae2cpi.crafting.RecursiveCycleTest.pattern;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class TemporaryCraftingPlanningTest {
    private final CraftingServiceExtensionRegistry.State state = new CraftingServiceExtensionRegistry.State(0, 32);
    private final Object memo = state.prepareForPlanning(0, CraftingCompatibilityRegistry.revision(), 32);
    private final AEKey display = key();

    private static GenericStack one(AEKey key) {
        return new GenericStack(key, 1);
    }

    private TemporaryPseudoCraftingRequester request(List<GenericStack> targets, GenericStack... extraOutputs) {
        var encoded = mock(AEProcessingPattern.class);
        var inputs = pattern(targets, List.of(one(display))).getInputs();
        var outputs = new ObjectArrayList<GenericStack>();
        outputs.add(one(display));
        outputs.addAll(List.of(extraOutputs));
        when(encoded.getInputs()).thenReturn(inputs);
        when(encoded.getOutputs()).thenReturn(outputs);
        when(encoded.getPrimaryOutput()).thenReturn(outputs.getFirst());
        return new TemporaryPseudoCraftingRequester(() -> null, new TemporaryPseudoCraftingProvider(encoded));
    }

    private ImprovedCraftingCalculation planner(ICraftingSimulationRequester requester,
            Map<AEKey, List<IPatternDetails>> patterns, Map<AEKey, Long> stock, AEKey... emitters) {
        var snapshot = new CraftingPlanningSnapshot(patterns, Set.of(emitters), Map.of(), Map.of());
        return calculation(display, 1, snapshot, stock, state, memo, requester);
    }

    @Test
    void sharedInventoryIsSpentOnceAndTheShortageSurvivesDisplayReplay() throws Exception {
        var ore = key();
        var left = key();
        var right = key();
        var a = pattern(List.of(one(ore)), List.of(one(left)));
        var b = pattern(List.of(one(ore)), List.of(one(right)));
        var request = request(List.of(one(left), one(right)));
        var calc = planner(request, Map.of(left, List.of(a), right, List.of(b)), Map.of(ore, 1L));
        var plan = calc.finishPlan(calc.runGraphBasedAttempt(1));
        assertTrue(plan.simulation());
        assertEquals(1, plan.usedItems().get(ore));
        assertEquals(1, plan.missingItems().get(ore));
        assertEquals(1, plan.patternTimes().getLong(a));
        assertEquals(1, plan.patternTimes().getLong(b));
        assertEquals(1, plan.patternTimes().getLong(request.provider().pattern()));
        assertEquals(one(display), plan.finalOutput());
        var graph = plan.requestMetadata().get(5, TimeUnit.SECONDS).graph().orElseThrow();
        assertSame(display, graph.rootWhat());
        assertSame(display, graph.nodes().getFirst().what());
        for (var node : graph.nodes()) {
            assertNotSame(calc.getOutput(), node.what());
            assertFalse(node.pattern() instanceof TemporaryCraftingRoot);
        }
        assertEquals(1, plan.missingItems().get(ore));
    }

    @Test
    void sharedIntermediateAndByproductArePlannedOnceEvenWithMissingOre() throws Exception {
        var ore = key();
        var part = key();
        var spare = key();
        var target = key();
        var smelt = pattern(List.of(one(ore)), List.of(new GenericStack(part, 2), one(spare)));
        var make = pattern(List.of(one(part)), List.of(one(target)));
        var recipes = Map.of(part, List.of(smelt), target, List.of(make));
        var request = request(List.of(one(target), one(part), one(spare)));
        for (long stock = 0; stock <= 1; stock++) {
            var calc = planner(request, recipes, Map.of(ore, stock));
            var plan = calc.finishPlan(calc.runGraphBasedAttempt(1));
            assertEquals(1, plan.patternTimes().getLong(smelt));
            assertEquals(1, plan.patternTimes().getLong(make));
            assertEquals(stock, plan.usedItems().get(ore));
            assertEquals(1 - stock, plan.missingItems().get(ore));
            assertEquals(1 - stock, plan.missingItems().size());
        }
    }

    @Test
    void manualOutputsCannotReplaceTargetsOrSatisfyMissingContainers() throws Exception {
        var bucket = key();
        var ready = key();
        var request = request(List.of(one(ready), one(bucket)), one(bucket));
        var machine = PseudoPatternDetails.unwrap(request.provider().pattern());
        assertFalse(request.provider().pushPattern(machine, null));
        assertEquals(2, machine.getOutputs().size());
        assertEquals(List.of(one(display)), request.provider().pattern().getOutputs());
        for (boolean graph : List.of(true, false)) {
            var calc = planner(request, Map.of(display, List.of(machine)), Map.of(display, 8L, ready, 1L), display);
            var plan = calc.finishPlan(graph ? calc.runGraphBasedAttempt(1) : calc.runCraftAttempt(1, 1));
            assertEquals(1, plan.usedItems().get(ready));
            assertEquals(1, plan.missingItems().get(bucket));
            assertEquals(1, plan.missingItems().size());
            assertEquals(0, plan.usedItems().get(display));
            assertTrue(plan.emittedItems().isEmpty());
            assertEquals(0, plan.patternTimes().getLong(machine));
            assertSame(request.provider(), TemporaryProviderPlan.placeholder(plan));
            assertSame(display, plan.requestMetadata().get(5, TimeUnit.SECONDS).graph().orElseThrow().rootWhat());
        }
    }

    @Test
    void displayedItemMayBeACraftedOrEmittedIngredient() throws Exception {
        var ore = key();
        var machine = pattern(List.of(one(ore)), List.of(one(display)));
        var request = request(List.of(one(display)));
        var calc = planner(request, Map.of(display, List.of(machine)), Map.of(ore, 1L));
        var plan = calc.finishPlan(calc.runGraphBasedAttempt(1));
        assertEquals(1, plan.patternTimes().getLong(machine));
        assertEquals(1, plan.intermediateFinalOutputAmount());
        assertTrue(plan.missingItems().isEmpty());
        calc = planner(request, Map.of(), Map.of(), display);
        plan = calc.finishPlan(calc.runGraphBasedAttempt(1));
        assertEquals(1, plan.emittedItems().get(display));
        assertEquals(1, plan.patternTimes().getLong(request.provider().pattern()));
    }

    @Test
    void deferredReplayUsesOnlyTheFrozenRequestAndCompatibilityFlags() throws Exception {
        var target = key();
        var request = request(List.of(one(target)));
        var calc = planner(request, Map.of(), Map.of(target, 1L));
        var plan = calc.finishPlan(calc.runGraphBasedAttempt(1));
        var liveQueries = new java.util.concurrent.atomic.AtomicInteger();
        try (var ignored = CraftingCompatibilityRegistry.register(new CraftingCompatibilityRegistry.Extension() {
            @Override public boolean isPseudo(IPatternDetails pattern) {
                liveQueries.incrementAndGet();
                return true;
            }
        })) {
            var graph = plan.requestMetadata().get(5, TimeUnit.SECONDS).graph().orElseThrow();
            assertSame(request.provider().pattern(), graph.nodes().getFirst().pattern());
            assertEquals(0, liveQueries.get());
        }
    }

    @Test
    void unavailableTargetKeepsItsSiblingsAndReportsOnlyRealShortages() throws Exception {
        var loop = key();
        var unknown = key();
        var raw = key();
        var good = key();
        var cycle = pattern(List.of(new GenericStack(loop, 2)), List.of(one(loop)));
        var make = pattern(List.of(one(raw)), List.of(one(good)));
        var calc = planner(request(List.of(one(loop), one(good), one(unknown))),
            Map.of(loop, List.of(cycle), good, List.of(make)), Map.of(raw, 1L));
        var plan = calc.finishPlan(calc.runGraphBasedAttempt(1));
        assertEquals(1, plan.patternTimes().getLong(make));
        assertEquals(1, plan.usedItems().get(raw));
        assertEquals(2, plan.missingItems().size());
        assertEquals(1, plan.missingItems().get(loop));
        assertEquals(1, plan.missingItems().get(unknown));
    }

    @Test
    void alternateRecipeLeavesTheSharedIngredientForItsSibling() throws Exception {
        var raw = key();
        var spare = key();
        var left = key();
        var right = key();
        var preferred = pattern(List.of(one(raw)), List.of(one(left)));
        var alternative = pattern(List.of(one(spare)), List.of(one(left)));
        var fixed = pattern(List.of(one(raw)), List.of(one(right)));
        var calc = planner(request(List.of(one(left), one(right))),
            Map.of(left, List.of(preferred, alternative), right, List.of(fixed)), Map.of(raw, 1L, spare, 1L));
        var plan = calc.finishPlan(calc.runGraphBasedAttempt(1));
        assertTrue(plan.missingItems().isEmpty());
        assertEquals(1, plan.patternTimes().getLong(alternative));
        assertEquals(0, plan.patternTimes().getLong(preferred));
        assertEquals(1, plan.patternTimes().getLong(fixed));
        assertSame(display, plan.requestMetadata().get(5, TimeUnit.SECONDS).graph().orElseThrow().rootWhat());
    }

    @Test
    void requestLocalPatternsAndEmptyProvidersLeaveWarmGraphsAndMemoUntouched() throws Exception {
        ICraftingSimulationRequester localRequest = () -> null;
        var privateRequest = mock(ICraftingSimulationRequester.class);
        var emptyProvider = mock(ICraftingProvider.class);
        var localInput = key();
        var localRecipe = pattern(List.of(one(localInput)), List.of(one(display)));
        var base = pattern(List.of(one(key())), List.of(one(display)));
        var recipes = Map.of(display, List.of(base));
        var stock = Map.of(localInput, 1L);
        var ordinary = planner(() -> null, recipes, stock);
        ordinary.runGraphBasedAttempt(1);
        var cached = state.peekCachedGraph(display);
        assertNotNull(cached);
        try (var ignored = CraftingCompatibilityRegistry.register(new CraftingCompatibilityRegistry.Extension() {
            @Override public List<ICraftingProvider> additionalProviders(ICraftingSimulationRequester requester) {
                return requester == privateRequest ? List.of(emptyProvider) : List.of();
            }

            @Override public List<IPatternDetails> additionalPatterns(ICraftingSimulationRequester requester) {
                return requester == localRequest ? List.of(localRecipe) : List.of();
            }
        })) {
            var calc = planner(privateRequest, recipes, stock);
            assertNull(calc.executionSession());
            assertFalse(calc.isMemoRecording());
            assertNull(calc.executionCache());
            calc.runGraphBasedAttempt(1);
            assertSame(cached, state.peekCachedGraph(display));
            calc = planner(localRequest, recipes, stock);
            assertFalse(calc.isMemoRecording());
            var plan = calc.finishPlan(calc.runGraphBasedAttempt(1));
            assertEquals(1, plan.patternTimes().getLong(localRecipe));
            assertSame(cached, state.peekCachedGraph(display));
        }
        var again = planner(() -> null, recipes, stock);
        assertTrue(again.isMemoRecording());
        assertEquals(1, again.runGraphBasedAttempt(1).patternTimes().getLong(base));
        assertSame(cached, state.peekCachedGraph(display));
    }
}
