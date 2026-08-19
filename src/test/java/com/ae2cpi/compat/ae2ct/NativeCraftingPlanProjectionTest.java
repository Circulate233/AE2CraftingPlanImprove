package com.ae2cpi.compat.ae2ct;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.mockito.Mockito.mock;

final class NativeCraftingPlanProjectionTest {
    @Test
    void preservesPrimitivePatternTimesAndCopiesCounters() {
        var output = mock(AEKey.class);
        var ingredient = mock(AEKey.class);
        var pattern = mock(IPatternDetails.class);
        var used = counter(ingredient, 3);
        var emitted = counter(output, 2);
        var missing = counter(ingredient, 1);
        var patternTimes = new Object2LongOpenHashMap<IPatternDetails>();
        patternTimes.put(pattern, 5);
        ICraftingPlan source = plan(output, used, emitted, missing, patternTimes);

        var projected = NativeCraftingPlanProjection.project(source);

        assertEquals(source.finalOutput(), projected.finalOutput());
        assertEquals(3, projected.usedItems().get(ingredient));
        assertEquals(2, projected.emittedItems().get(output));
        assertEquals(1, projected.missingItems().get(ingredient));
        assertEquals(5L, projected.patternTimes().get(pattern));
        assertNotSame(used, projected.usedItems());
        assertNotSame(emitted, projected.emittedItems());
        assertNotSame(missing, projected.missingItems());

        used.clear();
        assertEquals(3, projected.usedItems().get(ingredient));
    }

    private static ICraftingPlan plan(AEKey output, KeyCounter used, KeyCounter emitted,
                                      KeyCounter missing, Map<IPatternDetails, Long> patternTimes) {
        return new ICraftingPlan() {
            @Override public GenericStack finalOutput() { return new GenericStack(output, 4); }
            @Override public long bytes() { return 42; }
            @Override public boolean simulation() { return false; }
            @Override public boolean multiplePaths() { return false; }
            @Override public KeyCounter usedItems() { return used; }
            @Override public KeyCounter emittedItems() { return emitted; }
            @Override public KeyCounter missingItems() { return missing; }
            @Override public Map<IPatternDetails, Long> patternTimes() { return patternTimes; }
        };
    }

    private static KeyCounter counter(AEKey key, long amount) {
        var counter = new KeyCounter();
        counter.add(key, amount);
        return counter;
    }
}
