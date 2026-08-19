package com.ae2cpi.crafting;

import appeng.api.config.FuzzyMode;
import appeng.api.networking.IGrid;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.graph.CraftingGraph;
import com.ae2cpi.crafting.inv.NetworkCraftingSimulationState;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;

public final class NetworkCraftingSnapshotSelector {
    private NetworkCraftingSnapshotSelector() {
    }

    public static Selection select(KeyCounter cachedInventory, IGrid grid, AEKey output) {
        if (cachedInventory.size() <= NetworkCraftingSimulationState.SNAPSHOT_SUBSET_THRESHOLD) {
            return new Selection(cachedInventory, false);
        }

        CraftingGraph graph = CraftingServiceExtensionRegistry.state(grid).peekCachedGraph(output);
        if (graph == null) {
            return new Selection(cachedInventory, false);
        }

        var keys = new ObjectOpenHashSet<AEKey>();
        for (var node : graph.getAllNodes()) {
            keys.add(node.getWhat());
        }
        var subset = new KeyCounter();
        for (var key : keys) {
            for (var variant : cachedInventory.findFuzzy(key, FuzzyMode.IGNORE_ALL)) {
                if (variant.getLongValue() > 0) {
                    subset.add(variant.getKey(), variant.getLongValue());
                }
            }
        }
        return new Selection(subset, true);
    }

    public record Selection(KeyCounter inventory, boolean subset) {
    }
}
