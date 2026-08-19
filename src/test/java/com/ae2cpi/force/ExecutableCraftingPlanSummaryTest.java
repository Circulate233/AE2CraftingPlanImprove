package com.ae2cpi.force;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

final class ExecutableCraftingPlanSummaryTest {
    @Test
    void missingItemsAreNotReportedAsStored() {
        var output = mock(AEKey.class);
        var missingKey = mock(AEKey.class);
        var missing = new KeyCounter();
        missing.add(missingKey, 1);
        var plan = plan(output, new KeyCounter(), new KeyCounter(), missing);

        var summary = ExecutableCraftingPlanSummary.create(plan);
        var entry = summary.getEntries().stream()
            .filter(value -> value.getWhat() == missingKey)
            .findFirst()
            .orElseThrow();

        assertEquals(1, entry.getMissingAmount());
        assertEquals(0, entry.getStoredAmount());
        assertTrue(summary.getEntries().stream().anyMatch(value -> value.getMissingAmount() > 0));
    }

    private static ICraftingPlan plan(AEKey output, KeyCounter used, KeyCounter emitted, KeyCounter missing) {
        return new ICraftingPlan() {
            @Override public GenericStack finalOutput() { return new GenericStack(output, 1); }
            @Override public long bytes() { return 9; }
            @Override public boolean simulation() { return false; }
            @Override public boolean multiplePaths() { return false; }
            @Override public KeyCounter usedItems() { return used; }
            @Override public KeyCounter emittedItems() { return emitted; }
            @Override public KeyCounter missingItems() { return missing; }
            @Override public Map<IPatternDetails, Long> patternTimes() { return Map.of(); }
        };
    }
}
