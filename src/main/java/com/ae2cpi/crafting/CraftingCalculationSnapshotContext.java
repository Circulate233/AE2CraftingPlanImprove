package com.ae2cpi.crafting;

import appeng.api.networking.IGrid;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;

public final class CraftingCalculationSnapshotContext {
    private static final ThreadLocal<State> CURRENT = new ThreadLocal<>();

    private CraftingCalculationSnapshotContext() {
    }

    public static void begin(IGrid grid, AEKey output) {
        CURRENT.set(new State(grid, output));
    }

    public static KeyCounter selectCachedInventory(KeyCounter cachedInventory) {
        var state = CURRENT.get();
        if (state == null) {
            return cachedInventory;
        }
        var selection = NetworkCraftingSnapshotSelector.select(cachedInventory, state.grid, state.output);
        state.subset = selection.subset();
        state.grid = null;
        state.output = null;
        return selection.inventory();
    }

    public static boolean usedSubset() {
        var state = CURRENT.get();
        return state != null && state.subset;
    }

    public static void clear() {
        CURRENT.remove();
    }

    private static final class State {
        private IGrid grid;
        private AEKey output;
        private boolean subset;

        private State(IGrid grid, AEKey output) {
            this.grid = grid;
            this.output = output;
        }
    }
}
