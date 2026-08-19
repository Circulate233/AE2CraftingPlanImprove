package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingProvider;

import java.util.List;

public interface CraftingServiceIntrospection {
    long ae2cpi$getProviderRevision();

    IGrid ae2cpi$getIntrospectionGrid();

    CraftingServiceExtensionRegistry.State ae2cpi$getPlannerState();

    List<ICraftingProvider> ae2cpi$getProvidersSnapshot(IPatternDetails pattern);

    default CraftingPlanningSnapshot ae2cpi$getPlanningSnapshot() {
        return CraftingPlanningSnapshot.EMPTY;
    }
}
