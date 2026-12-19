package com.ae2cpi.crafting;

import appeng.api.config.Actionable;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingService;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.graph.CraftingGraph;
import com.ae2cpi.crafting.graph.CraftingGraphNode;
import com.ae2cpi.crafting.inv.NetworkCraftingSimulationState;
import com.ae2cpi.temporary.TemporaryPseudoCraftingRequester;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CraftingServiceExtensionRegistryTest {
    private static AEKey key() {
        var key = Mockito.mock(AEKey.class);
        Mockito.when(key.getPrimaryKey()).thenReturn(key);
        return key;
    }

    private static AEKey otherKey() {
        return Mockito.mock(AEKey.class);
    }

    private static IGrid gridWithState(CraftingServiceExtensionRegistry.State state) {
        var grid = Mockito.mock(IGrid.class);
        var service = Mockito.mock(ICraftingService.class,
            Mockito.withSettings().extraInterfaces(CraftingServiceIntrospection.class));
        Mockito.when(grid.getCraftingService()).thenReturn(service);
        Mockito.when(((CraftingServiceIntrospection) service).ae2cpi$getPlannerState()).thenReturn(state);
        return grid;
    }

    @Test
    void clampsReserveAndRestoresPersistedValueOnce() {
        var state = new CraftingServiceExtensionRegistry.State(1, 16);

        state.setRecursiveIngredientReserveAmount(Long.MAX_VALUE);
        assertEquals(Integer.MAX_VALUE, state.recursiveIngredientReserveAmount(),
            "runtime reserve must clamp to the processing pattern maximum");
        assertTrue(state.restoreOnce(7), "first persisted restore must apply");
        assertEquals(7, state.recursiveIngredientReserveAmount(), "persisted value must win");
        assertFalse(state.restoreOnce(3), "persisted restore must only execute once");
        assertEquals(7, state.recursiveIngredientReserveAmount(), "second restore must not replace runtime value");
    }

    @Test
    void rejectsGraphLeaseAfterProviderRevisionChanges() {
        var state = new CraftingServiceExtensionRegistry.State(1, 16);
        state.prepareForPlanning(2, 0, 16);
        var staleLease = new CraftingServiceExtensionRegistry.State.GraphLease(1, 0, null);

        assertFalse(state.putCachedGraph(null, staleLease, null));
    }

    @Test
    void rejectsGraphLeaseAfterCompatibilityRevisionChanges() {
        var state = new CraftingServiceExtensionRegistry.State(1, 16);
        state.prepareForPlanning(1, 4, 16);
        var staleLease = new CraftingServiceExtensionRegistry.State.GraphLease(1, 3, null);

        assertFalse(state.putCachedGraph(null, staleLease, null));
    }

    @Test
    void runningCalculationCannotBorrowOrPopulateTheNewPatternGeneration() {
        var state = new CraftingServiceExtensionRegistry.State(1, 16);
        var oldMemo = state.prepareForPlanning(1, 0, 16);
        var output = key();
        var oldLease = state.takeCachedGraph(output, oldMemo);
        var current = state.prepareForPlanning(2, 0, 16);
        oldMemo.put(output, "old plan");
        assertNull(current.getIfPresent(output));
        assertNull(state.takeCachedGraph(output, oldMemo));
        assertFalse(state.putCachedGraph(output, oldLease, new CraftingGraph()));
    }

    @Test
    void peekCachedGraphSeesOnlyReturnedGraphs() {
        var state = new CraftingServiceExtensionRegistry.State(1, 16);
        state.prepareForPlanning(1, 0, 16);
        var output = key();
        assertNull(state.peekCachedGraph(output), "no graph must be present before any calculation");

        var graph = new CraftingGraph();
        graph.setRootNode(new CraftingGraphNode(output, null, List.of(), 1));
        var lease = state.takeCachedGraph(output);
        assertNull(lease.graph(), "take on an empty cache must return a null graph");

        state.putCachedGraph(output, lease, graph);
        assertSame(graph, state.peekCachedGraph(output), "peek must observe the returned graph");

        state.takeCachedGraph(output);
        assertNull(state.peekCachedGraph(output), "peek must observe the graph removal after take");
    }

    @Test
    void subsetSnapshotIncludesOnlyRequestedFuzzyGroups() {
        var wanted = key();
        var unrelated = otherKey();
        var cached = new KeyCounter();
        cached.add(wanted, 10);
        cached.add(unrelated, 20);

        var subset = new NetworkCraftingSimulationState(cached, List.of(wanted, wanted));
        assertEquals(10, subset.extract(wanted, 10, Actionable.SIMULATE),
            "requested key must be available in the subset snapshot");
        assertEquals(0, subset.extract(unrelated, 20, Actionable.SIMULATE),
            "unrelated key must not leak into the subset snapshot");
        assertEquals(1, subset.getSnapshotEntryCount(), "subset must only copy the requested fuzzy group");
    }

    @Test
    void selectorKeepsSmallInventoryIdentity() {
        var cached = new KeyCounter();
        cached.add(key(), 10);
        var grid = gridWithState(new CraftingServiceExtensionRegistry.State(1, 16));

        var selection = NetworkCraftingSnapshotSelector.select(cached, grid, key());

        assertSame(cached, selection.inventory());
        assertFalse(selection.subset());
    }

    @Test
    void selectorKeepsLargeInventoryWhenGraphIsCold() {
        var cached = new KeyCounter();
        for (var i = 0; i < NetworkCraftingSimulationState.SNAPSHOT_SUBSET_THRESHOLD + 1; i++) {
            cached.add(otherKey(), 1);
        }
        var grid = gridWithState(new CraftingServiceExtensionRegistry.State(1, 16));

        var selection = NetworkCraftingSnapshotSelector.select(cached, grid, key());

        assertSame(cached, selection.inventory());
        assertFalse(selection.subset());
    }

    @Test
    void selectorCopiesOnlyCachedGraphMaterials() {
        var output = key();
        var wanted = key();
        var unrelated = otherKey();
        var state = new CraftingServiceExtensionRegistry.State(1, 16);
        var grid = gridWithState(state);
        state.prepareForPlanning(0, CraftingCompatibilityRegistry.revision(), 16);
        var graph = new CraftingGraph();
        var root = new CraftingGraphNode(output, null, List.of(), 1);
        var wantedNode = new CraftingGraphNode(wanted, null, List.of(), 1);
        graph.putNode(new CraftingGraph.NodeKey(output, null), root);
        graph.putNode(new CraftingGraph.NodeKey(wanted, null), wantedNode);
        graph.setRootNode(root);
        var lease = state.takeCachedGraph(output);
        assertTrue(state.putCachedGraph(output, lease, graph));

        var cached = new KeyCounter();
        cached.add(wanted, 10);
        cached.add(unrelated, 20);
        for (var i = 0; i < NetworkCraftingSimulationState.SNAPSHOT_SUBSET_THRESHOLD; i++) {
            cached.add(otherKey(), 1);
        }

        var selection = NetworkCraftingSnapshotSelector.select(cached, grid, output);

        assertTrue(selection.subset());
        assertEquals(10, selection.inventory().get(wanted));
        assertEquals(0, selection.inventory().get(unrelated));
        assertEquals(1, selection.inventory().size());

        var temporary = new TemporaryPseudoCraftingRequester(() -> null, Mockito.mock(TemporaryPseudoCraftingProvider.class));
        ICraftingSimulationRequester ordinary = () -> null;
        var storage = Mockito.mock(appeng.api.networking.storage.IStorageService.class);
        Mockito.when(grid.getStorageService()).thenReturn(storage);
        Mockito.when(storage.getCachedInventory()).thenReturn(cached);
        assertEquals(20, ImprovedCraftingCalculation.createNetworkSnapshot(grid, output, temporary).getSnapshotAmount(unrelated));
        assertEquals(20, ImprovedCraftingCalculation.adaptNetworkSnapshot(cached, grid, output, temporary).getSnapshotAmount(unrelated));
        try {
            CraftingCalculationSnapshotContext.begin(grid, output, ordinary);
            CraftingCalculationSnapshotContext.begin(grid, output, temporary);
            assertSame(cached, CraftingCalculationSnapshotContext.selectCachedInventory(cached));
            assertFalse(CraftingCalculationSnapshotContext.usedSubset());
            CraftingCalculationSnapshotContext.begin(grid, output, ordinary);
            assertEquals(1, CraftingCalculationSnapshotContext.selectCachedInventory(cached).size());
            assertTrue(CraftingCalculationSnapshotContext.usedSubset());
        } finally {
            CraftingCalculationSnapshotContext.clear();
        }
    }

    @Test
    void snapshotContextTracksAndClearsSubsetState() {
        var grid = Mockito.mock(appeng.api.networking.IGrid.class);
        var output = key();
        var cached = new KeyCounter();
        cached.add(key(), 1);

        CraftingCalculationSnapshotContext.clear();
        assertSame(cached, CraftingCalculationSnapshotContext.selectCachedInventory(cached));
        assertFalse(CraftingCalculationSnapshotContext.usedSubset());

        CraftingCalculationSnapshotContext.begin(grid, output);
        assertSame(cached, CraftingCalculationSnapshotContext.selectCachedInventory(cached));
        CraftingCalculationSnapshotContext.clear();
        assertFalse(CraftingCalculationSnapshotContext.usedSubset());
    }

    @Test
    void borrowedSnapshotReusesTheCallerThreadInventory() {
        var available = key();
        var frozenInventory = new KeyCounter();
        frozenInventory.add(available, 10);

        var snapshot = NetworkCraftingSimulationState.borrowFrozenInventory(frozenInventory);
        frozenInventory.add(available, 5);

        assertEquals(15, snapshot.extract(available, 15, Actionable.SIMULATE),
            "the adapter must borrow AE2's already-frozen inventory rather than copy it again");
        assertEquals(1, snapshot.getSnapshotEntryCount());
    }
}
