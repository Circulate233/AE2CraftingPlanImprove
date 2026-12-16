package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.graph.DemandPropagation;
import com.ae2cpi.crafting.graph.GraphBuilder;
import com.ae2cpi.crafting.graph.GraphExecutor;
import com.ae2cpi.crafting.inv.ChildCraftingSimulationState;
import com.ae2cpi.crafting.inv.NetworkCraftingSimulationState;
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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CraftingCompiledGraphTest {
    @Test
    void indexedDagMatchesInventoryExecutorForSharedInputsShortagesAndDisplay() throws Exception {
        var random = new Random(7735);
        var keys = new AEKey[16];
        for (int i = 0; i < keys.length; i++) keys[i] = key();
        for (int trial = 0; trial < 40; trial++) {
            var patterns = new Object2ObjectOpenHashMap<AEKey, List<IPatternDetails>>();
            var stock = new KeyCounter();
            stock.set(keys[0], random.nextInt(80));
            for (int i = 1; i < keys.length; i++) {
                var inputs = new ObjectArrayList<GenericStack>();
                for (int j = 0, count = 1 + random.nextInt(4); j < count; j++)
                    inputs.add(new GenericStack(keys[random.nextInt(i)], 1 + random.nextInt(3)));
                patterns.put(keys[i], List.of(pattern(inputs, List.of(new GenericStack(keys[i], 1 + random.nextInt(4))))));
                stock.set(keys[i], random.nextInt(12));
            }
            var output = keys[keys.length - 1];
            long amount = 1 + random.nextInt(15);
            var classic = calculation(output, amount, patterns, Map.of());
            var indexed = calculation(output, amount, patterns, Map.of());
            var reference = new GraphBuilder(classic).buildGraph(output, amount);
            var graph = new GraphBuilder(indexed).buildGraph(output, amount);
            var compiled = graph.compiled();
            assertNotNull(compiled);
            var parent = new NetworkCraftingSimulationState(stock);
            new DemandPropagation(classic).propagate(reference, new ChildCraftingSimulationState(parent));
            var attempt = trial % 2 == 0 ? compiled.newAttemptFromSnapshot(indexed, parent)
                : compiled.newAttempt(indexed, new ChildCraftingSimulationState(parent));
            attempt.propagate();
            var expected = new ChildCraftingSimulationState(parent);
            var actual = new ChildCraftingSimulationState(parent);
            var display = new GraphExecutor(classic, reference).applyGraph(expected, true).buildSource().materialize();
            var indexedDisplay = attempt.apply(graph, actual, true);
            indexedDisplay.freezePlanningState();
            assertEquals(expected.getCrafts(), actual.getCrafts(), "trial=" + trial);
            for (var key : keys) {
                assertEquals(expected.getRequiredExtractAmount(key), actual.getRequiredExtractAmount(key));
                assertEquals(expected.getAvailableAmount(key), actual.getAvailableAmount(key));
                assertEquals(classic.getMissingItems().get(key), indexed.getMissingItems().get(key));
            }
            assertEquals(expected.getBytes(), actual.getBytes());
            assertTrue(attempt.verifiesOutputAmounts(actual.getCrafts()));
            assertThrows(IllegalStateException.class, attempt::propagate);
            graph.resetForReuse();
            graph.getRootNode().setDemandAmount(amount + 5);
            assertSame(compiled, graph.compiled());
            compiled.newAttempt(indexed, new ChildCraftingSimulationState(parent)).propagate();
            assertEquals(display, indexedDisplay.buildSource().materialize(), "trial=" + trial);
            actual.addCrafting(graph.getRootNode().getPattern(), 1);
            assertFalse(attempt.verifiesOutputAmounts(actual.getCrafts()));
        }
    }
}
