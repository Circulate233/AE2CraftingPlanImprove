package com.ae2cpi.force;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.menu.me.crafting.CraftingPlanSummaryEntry;
import com.ae2cpi.util.ListTraversal;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.NoSuchElementException;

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
        CraftingPlanSummaryEntry entry = null;
        var valueList = ListTraversal.randomAccess(summary.getEntries());
        Object[] valueElements = ListTraversal.elements(valueList);
        for (int valueIndex = 0, valueCount = valueList.size(); valueIndex < valueCount; valueIndex++) {
            var value = ListTraversal.get(valueList, valueElements, valueIndex);
            if (value.getWhat() == missingKey) {
                entry = value;
                break;
            }
        }
        if (entry == null) throw new NoSuchElementException();

        assertEquals(1, entry.getMissingAmount());
        assertEquals(0, entry.getStoredAmount());
        boolean hasMissing = false;
        var valueList2 = ListTraversal.randomAccess(summary.getEntries());
        Object[] valueElements2 = ListTraversal.elements(valueList2);
        for (int valueIndex2 = 0, valueCount2 = valueList2.size(); valueIndex2 < valueCount2; valueIndex2++) {
            var value = ListTraversal.get(valueList2, valueElements2, valueIndex2);
            if (value.getMissingAmount() > 0) {
                hasMissing = true;
                break;
            }
        }
        assertTrue(hasMissing);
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
