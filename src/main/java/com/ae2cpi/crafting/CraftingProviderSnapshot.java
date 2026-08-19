package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingProvider;

import java.util.List;

/**
 * Exposes a stable provider view without consuming AE2's round-robin iterator.
 */
public interface CraftingProviderSnapshot {
    List<ICraftingProvider> ae2cpi$getProvidersSnapshot(IPatternDetails pattern);

    CraftingPlanningSnapshot ae2cpi$getPlanningSnapshot();
}
