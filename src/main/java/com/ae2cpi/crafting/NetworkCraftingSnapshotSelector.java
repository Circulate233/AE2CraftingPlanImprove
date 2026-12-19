package com.ae2cpi.crafting;

import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.graph.CraftingGraph;
import com.ae2cpi.crafting.inv.NetworkCraftingSimulationState;
import com.ae2cpi.temporary.TemporaryPseudoCraftingRequester;
import com.ae2cpi.util.ListTraversal;
import org.jetbrains.annotations.Nullable;

public final class NetworkCraftingSnapshotSelector {
    private NetworkCraftingSnapshotSelector() {
    }

    public static Selection select(KeyCounter cachedInventory, IGrid grid, AEKey output) {
        return select(cachedInventory, grid, output, null);
    }

    static Selection select(KeyCounter cachedInventory, IGrid grid, AEKey output,
                            @Nullable ICraftingSimulationRequester requester) {
        // AE2 freezes stock before the planner collects any request-specific extension patterns.
        if (cachedInventory.size() <= NetworkCraftingSimulationState.SNAPSHOT_SUBSET_THRESHOLD
            || requester instanceof TemporaryPseudoCraftingRequester || CraftingCompatibilityRegistry.hasExtensions()) {
            return new Selection(cachedInventory, false);
        }

        CraftingGraph graph = CraftingServiceExtensionRegistry.state(grid).snapshotGraph(output,
            CraftingServiceRevision.current(grid.getCraftingService()), CraftingCompatibilityRegistry.revision());
        if (graph == null || graph.hasAlternatives()) return new Selection(cachedInventory, false);
        var nodeList = ListTraversal.randomAccess(graph.getAllNodes());
        Object[] nodeElements = ListTraversal.elements(nodeList);
        for (int nodeIndex = 0, nodeCount = nodeList.size(); nodeIndex < nodeCount; nodeIndex++) {
            var node = ListTraversal.get(nodeList, nodeElements, nodeIndex);
            if (node.isLocalUnit()) return new Selection(cachedInventory, false);
        }

        // Native graph edges name exact keys. A legacy tree can visit substitutes and
        // alternative recipes outside this graph, so it uses the full frozen inventory.
        var keys = graph.getSnapshotKeys();
        if (keys.size() >= cachedInventory.size()) return new Selection(cachedInventory, false);
        var subset = new KeyCounter();
        for (var key : keys) {
            long amount = cachedInventory.get(key);
            if (amount > 0) subset.set(key, amount);
        }
        return new Selection(subset, true);
    }

    public record Selection(KeyCounter inventory, boolean subset) {
    }
}
