package com.ae2cpi.crafting;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutingCraftingJobStateTest {
    @Test
    void nbtKeysMatchThePersistentContract() {
        assertEquals("pseudoInventory", ExecutingCraftingJobState.PSEUDO_INVENTORY);
        assertEquals("temporaryPatterns", ExecutingCraftingJobState.TEMPORARY_PATTERNS);
        assertEquals("pseudo", ExecutingCraftingJobState.PSEUDO);
        assertEquals("remainingIntermediateFinalOutput",
            ExecutingCraftingJobState.REMAINING_INTERMEDIATE_FINAL_OUTPUT);
        assertEquals("planBytes", ExecutingCraftingJobState.PLAN_BYTES);
        assertEquals("totalFinalOutputAmount", ExecutingCraftingJobState.TOTAL_FINAL_OUTPUT_AMOUNT);
    }

    @Test
    void longLookupUsesFallbackForOldJobs() {
        assertEquals(41, ExecutingCraftingJobState.longOrDefault(false, 0, 41));
        assertEquals(73, ExecutingCraftingJobState.longOrDefault(true, 73, 41));
    }

    @Test
    void temporaryProviderWinsWithoutLookingAtNetwork() {
        var networkLookedUp = new AtomicBoolean();
        Object temporary = new Object();
        var providers = ExecutingCraftingJobState.preferTemporary(temporary, () -> {
            networkLookedUp.set(true);
            return List.of(new Object());
        });
        assertSame(temporary, providers.iterator().next());
        assertFalse(networkLookedUp.get());
    }

    @Test
    void lookupFallsBackToNetwork() {
        var networkLookedUp = new AtomicBoolean();
        Object network = new Object();
        var providers = ExecutingCraftingJobState.preferTemporary(null, () -> {
            networkLookedUp.set(true);
            return List.of(network);
        });
        assertSame(network, providers.iterator().next());
        assertTrue(networkLookedUp.get());
    }

    @Test
    void pseudoCompletionClampsProducedAmountAndFinishesAtZero() {
        assertEquals(4, ExecutingCraftingJobState.completedAmount(9, 4));
        assertEquals(0, ExecutingCraftingJobState.remainingAfterCompletion(9, 4));
        assertEquals(3, ExecutingCraftingJobState.completedAmount(3, 8));
        assertEquals(5, ExecutingCraftingJobState.remainingAfterCompletion(3, 8));
        assertEquals(0, ExecutingCraftingJobState.completedAmount(-1, 8));
    }

}
