package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class CraftingDispatchOrderTest {
    @Test
    void mergingOrdinaryAndOrderedPlansPreservesBarriersAcrossReload() {
        var ordinary = mock(IPatternDetails.class);
        var first = mock(IPatternDetails.class);
        var second = mock(IPatternDetails.class);
        var patterns = List.of(ordinary, first, second);
        var order = new CraftingDispatchOrder(CraftingDispatchOrder.unordered(List.of(ordinary), ignored -> 2));
        var incoming = mock(CraftingPlan.class);
        when(incoming.dispatchOrder()).thenReturn(List.of(new CraftingDispatchOrder.Batch(List.of(
            new CraftingDispatchOrder.Step(first, 1), new CraftingDispatchOrder.Step(second, 1)), 2, true)));
        order.append(incoming);
        assertEquals(0, order.limit(first, 100));
        order.accepted(ordinary, 2);
        assertEquals(1, order.limit(first, 100));
        order.accepted(first, 1);
        var restored = CraftingDispatchOrder.readFromNBT(order.writeToNBT(patterns::indexOf), patterns,
            p -> p == ordinary ? 0 : p == first ? 1 : 2);
        assertEquals(0, restored.limit(first, 100));
        restored.accepted(second, 1);
        restored.accepted(first, 1);
        restored.accepted(second, 1);
        assertEquals(0, restored.limit(first, 100));
        assertEquals(0, restored.limit(second, 100));
    }

    @Test
    void rejectedPushDoesNotAdvanceAndPartialRepeatedBatchSurvivesReload() {
        var first = mock(IPatternDetails.class);
        var second = mock(IPatternDetails.class);
        var patterns = List.of(first, second);
        var order = new CraftingDispatchOrder(List.of(new CraftingDispatchOrder.Batch(List.of(
            new CraftingDispatchOrder.Step(first, 2), new CraftingDispatchOrder.Step(second, 1)), 3, true)));
        assertEquals(2, order.limit(first, 100));
        assertEquals(0, order.limit(second, 100));
        assertEquals(2, order.limit(first, 100), "a rejected push changes no counts");
        order.accepted(first, 1);
        var saved = order.writeToNBT(patterns::indexOf);
        var restored = CraftingDispatchOrder.readFromNBT(saved, patterns, p -> p == first ? 5 : 3);
        assertEquals(1, restored.limit(first, 100));
        restored.accepted(first, 1);
        assertEquals(0, restored.limit(first, 1));
        assertEquals(1, restored.limit(second, 1));
        restored.accepted(second, 1);
        assertEquals(2, restored.limit(first, 100), "the next repetition starts with the complete first step");
    }

    @Test
    void millionRepetitionsRemainCompressedInStorage() {
        var first = mock(IPatternDetails.class);
        var second = mock(IPatternDetails.class);
        var patterns = List.of(first, second);
        var order = new CraftingDispatchOrder(List.of(new CraftingDispatchOrder.Batch(List.of(
            new CraftingDispatchOrder.Step(first, 1), new CraftingDispatchOrder.Step(second, 1)), 1_000_000, true)));
        var saved = order.writeToNBT(patterns::indexOf);
        assertEquals(2, saved.size());
        assertTrue(saved.toString().length() < 512);
        var restored = CraftingDispatchOrder.readFromNBT(saved, patterns, ignored -> 1_000_000);
        assertEquals(1, restored.limit(first, 64));
        assertEquals(0, restored.limit(second, 64));
    }

    @Test
    void reloadRejectsACertificateWhoseCountsDifferFromThePendingTasks() {
        var pattern = mock(IPatternDetails.class);
        var order = new CraftingDispatchOrder(List.of(new CraftingDispatchOrder.Batch(List.of(
            new CraftingDispatchOrder.Step(pattern, 2)), 1, true)));
        var saved = order.writeToNBT(ignored -> 0);
        assertThrows(IllegalArgumentException.class,
            () -> CraftingDispatchOrder.readFromNBT(saved, List.of(pattern), ignored -> 1));
    }
}
