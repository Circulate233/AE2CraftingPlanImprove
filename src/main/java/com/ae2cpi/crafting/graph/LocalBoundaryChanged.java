package com.ae2cpi.crafting.graph;

import appeng.api.stacks.KeyCounter;

/** Request another propagation pass before committing a changed local allocation. */
public final class LocalBoundaryChanged extends RuntimeException {
    private final CraftingGraphNode consumer;
    private final KeyCounter demands;

    LocalBoundaryChanged(CraftingGraphNode consumer, KeyCounter demands) {
        super("Local crafting boundaries changed", null, false, false);
        this.consumer = consumer;
        this.demands = demands;
    }

    public CraftingGraphNode consumer() {
        return consumer;
    }

    public KeyCounter demands() {
        return demands;
    }
}
