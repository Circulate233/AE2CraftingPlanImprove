package com.ae2cpi.crafting;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.inv.ChildCraftingSimulationState;
import com.ae2cpi.crafting.inv.CraftingSimulationState;
import com.ae2cpi.crafting.inv.ICraftingInventory;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class CraftingMemoAndTemplateTest {

    private static ImprovedCraftingCalculation.CalculationDelta emptyCalculationDelta() {
        return new ImprovedCraftingCalculation.CalculationDelta(
            new KeyCounter(), new KeyCounter(), Set.of(), Set.of(), Set.of(),
            Set.of(), Set.of(), Set.of(), Set.of(), Set.of(),
            new KeyCounter(), new Reference2LongOpenHashMap<>(), 0);
    }

    private static ImprovedCraftingCalculation.CalculationMarker emptyCalculationMarker() {
        return new ImprovedCraftingCalculation.CalculationMarker(
            new KeyCounter(), new KeyCounter(), Set.of(), Set.of(), Set.of(),
            Set.of(), new KeyCounter(), new Reference2LongOpenHashMap<>(),
            0, null, 0, 0, false, false);
    }

    private static AEKey testKey() {
        var key = mock(AEKey.class);
        when(key.getPrimaryKey()).thenReturn(key);
        return key;
    }

    private static TestState stateWith(AEKey key, long amount) {
        var items = new KeyCounter();
        items.add(key, amount);
        return new TestState(items);
    }

    @Test
    void memoKeyReusesDependencyFingerprintAcrossRequestSizes() {
        var first = new ImprovedCraftingCalculation.MemoKey(null, 4, 17);
        var differentAmount = new ImprovedCraftingCalculation.MemoKey(null, 5, 17);
        var differentContext = new ImprovedCraftingCalculation.MemoKey(null, 4, 18);

        assertEquals(first, differentAmount);
        assertEquals(first.hashCode(), differentAmount.hashCode());
        assertNotEquals(first, differentContext);
    }

    @Test
    void bundleKeyUsesOutputAndPrimaryPattern() {
        var key = testKey();
        var firstPattern = mock(IPatternDetails.class);
        var secondPattern = mock(IPatternDetails.class);
        var first = new ImprovedCraftingCalculation.BundleKey(key, firstPattern);
        var same = new ImprovedCraftingCalculation.BundleKey(key, firstPattern);
        var differentPattern = new ImprovedCraftingCalculation.BundleKey(key, secondPattern);

        assertEquals(first, same);
        assertEquals(first.hashCode(), same.hashCode());
        assertNotEquals(first, differentPattern);
    }

    @Test
    void strictLinearDiffNormalizesAndScalesWithoutRounding() {
        var key = testKey();
        var child = new ChildCraftingSimulationState(stateWith(key, 20));
        assertEquals(6, child.extract(key, 6, Actionable.MODULATE));

        var unit = child.freezeDiff().normalizeStrict(3);
        assertNotNull(unit);
        var scaled = unit.scaleStrict(5);
        assertNotNull(scaled);
        var target = stateWith(key, 10);
        scaled.applyTo(target);
        assertEquals(0, target.getAvailableAmount(key));
        assertEquals(10, target.getRequiredExtractAmount(key));
    }

    @Test
    void strictLinearDiffRejectsRoundingPeakDependenciesAndOverflow() {
        var key = testKey();
        var notDivisible = new ChildCraftingSimulationState(stateWith(key, 5));
        notDivisible.extract(key, 5, Actionable.MODULATE);
        assertNull(notDivisible.freezeDiff().normalizeStrict(2));

        var peak = new ChildCraftingSimulationState(stateWith(key, 5));
        peak.extract(key, 5, Actionable.MODULATE);
        peak.insert(key, 5, Actionable.MODULATE);
        assertNull(peak.freezeDiff().normalizeStrict(1));

        var unit = new ChildCraftingSimulationState(stateWith(key, Long.MAX_VALUE));
        unit.extract(key, Long.MAX_VALUE, Actionable.MODULATE);
        assertNull(unit.freezeDiff().scaleStrict(2));

        var byteOverflow = new ChildCraftingSimulationState(stateWith(key, 0));
        byteOverflow.addBytes(Double.MAX_VALUE);
        assertNull(byteOverflow.freezeDiff().scaleStrict(2));
    }

    @Test
    void bundleScalesFullMemoResultWithCeilSemantics() {
        var key = testKey();
        var result = new ImprovedCraftingCalculation.MemoResult();
        result.recordExtraction(key, 4);
        result.recordContainerItem(key, 1);
        result.recordMissing(key, 1);

        var scaled = new ImprovedCraftingCalculation.Bundle(result, 2).scale(3);

        assertNotNull(scaled);
        assertTrue(scaled.isSatisfiable(stateWith(key, 6)));
        assertFalse(scaled.isSatisfiable(stateWith(key, 5)));
        assertEquals(2, scaled.containerItems.get(key));
        assertEquals(2, scaled.missingItems.get(key));
    }

    @Test
    void templateAmountDoesNotIncludeSlotMultiplier() {
        var key = testKey();
        var input = mock(IPatternDetails.IInput.class);
        when(input.getPossibleInputs()).thenReturn(new GenericStack[]{new GenericStack(key, 4)});
        when(input.getMultiplier()).thenReturn(3L);
        when(input.isValid(key, null)).thenReturn(true);
        var inventory = mock(ICraftingInventory.class);
        when(inventory.findFuzzyTemplates(key)).thenReturn(List.of(key));

        var template = CraftingCpuTemplates.getValidItemTemplates(inventory, input, null)
                                           .iterator().next();

        assertEquals(4, template.amount());
    }

    @Test
    void computesOnlyWholeTemplateCount() {
        assertEquals(2, CraftingCpuTemplates.wholeTemplateCount(11, 4));
        assertEquals(0, CraftingCpuTemplates.wholeTemplateCount(3, 4));
        assertEquals(0, CraftingCpuTemplates.wholeTemplateCount(11, 0));
    }

    @Test
    void simulationDiffReplaysRepeatedlyIncludingZeroAndPseudo() {
        var key = testKey();
        var source = stateWith(key, 5);
        source.insertPseudo(key, 3, Actionable.MODULATE);
        var child = new ChildCraftingSimulationState(source);

        assertEquals(5, child.extract(key, 5, Actionable.MODULATE));
        assertEquals(3, child.extractPseudo(key, 3, Actionable.MODULATE));
        child.emitItems(key, 2);
        child.addBytes(4.5);
        var diff = child.freezeDiff();

        var first = stateWith(key, 5);
        first.insertPseudo(key, 3, Actionable.MODULATE);
        var second = stateWith(key, 5);
        second.insertPseudo(key, 3, Actionable.MODULATE);
        diff.applyTo(first);
        diff.applyTo(second);

        assertEquals(0, first.getAvailableAmount(key));
        assertEquals(0, second.getAvailableAmount(key));
        assertEquals(5, first.getRequiredExtractAmount(key));
        assertEquals(0, first.extractPseudo(key, 1, Actionable.SIMULATE));
        assertEquals(2, first.getEmittedItems().get(key));
        assertEquals(4.5, first.getBytes());
    }

    @Test
    void simulationDiffFailureIsAtomic() {
        var key = testKey();
        var child = new ChildCraftingSimulationState(stateWith(key, 5));
        child.extract(key, 5, Actionable.MODULATE);
        child.emitItems(key, 2);
        var diff = child.freezeDiff();
        var insufficient = stateWith(key, 4);

        assertFalse(diff.canApplyTo(insufficient));
        assertThrows(IllegalStateException.class, () -> diff.applyTo(insufficient));
        assertEquals(4, insufficient.getAvailableAmount(key));
        assertEquals(0, insufficient.getRequiredExtractAmount(key));
        assertEquals(0, insufficient.getEmittedItems().get(key));
    }

    @Test
    void simulationDiffChecksPseudoAvailabilityBeforeReplay() {
        var key = testKey();
        var source = stateWith(key, 0);
        source.insertPseudo(key, 3, Actionable.MODULATE);
        var child = new ChildCraftingSimulationState(source);
        child.extractPseudo(key, 3, Actionable.MODULATE);
        var diff = child.freezeDiff();

        assertFalse(diff.canApplyTo(stateWith(key, 0)));
        var available = stateWith(key, 0);
        available.insertPseudo(key, 3, Actionable.MODULATE);
        assertTrue(diff.canApplyTo(available));
    }

    @Test
    void memoResultWithRealAndPseudoSideEffectsRemainsEligible() {
        var key = testKey();
        var memo = new ImprovedCraftingCalculation.MemoResult();
        memo.recordExtraction(key, 2);
        memo.recordPseudo(key, 1);

        assertTrue(memo.isApplicable(stateWith(key, 2)));
        assertFalse(memo.isApplicable(stateWith(key, 1)));
    }

    @Test
    void canApplyToChecksPeakExtractionRequirementEvenForPositiveNetDelta() {
        // Recipe "4 A -> 6 A": the net inventory delta is +2 (positive), but the simulation still needs 4 A available
        // up front. The applicability check must use the peak extraction requirement, not the net delta.
        var key = testKey();
        var child = new ChildCraftingSimulationState(stateWith(key, 4));
        child.extract(key, 4, Actionable.MODULATE);
        child.insert(key, 6, Actionable.MODULATE);
        assertEquals(4, child.getRequiredExtractAmount(key));
        var diff = child.freezeDiff();

        assertFalse(diff.canApplyTo(stateWith(key, 0)),
            "a positive net delta must not hide an unsatisfiable peak extraction requirement");
        assertFalse(diff.canApplyTo(stateWith(key, 3)));
        assertTrue(diff.canApplyTo(stateWith(key, 4)));
    }

    @Test
    void recursiveSeedAvailabilityUsesNetworkSnapshotWhenLocalRequiredExtractHidesSeed() {
        var key = testKey();
        var network = stateWith(key, 5);
        var local = new ChildCraftingSimulationState(stateWith(key, 5));
        local.extract(key, 5, Actionable.MODULATE);

        assertTrue(ImprovedCraftingCalculation.hasRecursiveSeedAvailability(
            network, local, key, 5, 0, false));
        assertFalse(ImprovedCraftingCalculation.hasRecursiveSeedAvailability(
            stateWith(key, 0), local, key, 5, 0, false));
    }

    private static final class TestState extends CraftingSimulationState {
        private final KeyCounter items;

        private TestState(KeyCounter items) {
            this.items = items;
        }

        @Override
        protected long simulateExtractParent(AEKey what) {
            return this.items.get(what);
        }

        @Override
        protected Iterable<AEKey> findFuzzyParent(AEKey input) {
            return List.of(input);
        }
    }
}
