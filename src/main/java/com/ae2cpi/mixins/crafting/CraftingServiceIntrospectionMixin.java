package com.ae2cpi.mixins.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.me.service.CraftingService;
import appeng.me.service.helpers.NetworkCraftingProviders;
import com.ae2cpi.crafting.CraftingPlanningSnapshot;
import com.ae2cpi.crafting.CraftingProviderRevision;
import com.ae2cpi.crafting.CraftingProviderSnapshot;
import com.ae2cpi.crafting.CraftingServiceExtensionRegistry;
import com.ae2cpi.crafting.CraftingServiceIntrospection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.List;

@Mixin(CraftingService.class)
public abstract class CraftingServiceIntrospectionMixin implements CraftingServiceIntrospection {
    @Unique
    private final CraftingServiceExtensionRegistry.State ae2cpi$plannerState =
        CraftingServiceExtensionRegistry.createState();
    @Shadow
    @Final
    private NetworkCraftingProviders craftingProviders;
    @Shadow
    @Final
    private IGrid grid;

    @Override
    public long ae2cpi$getProviderRevision() {
        return ((CraftingProviderRevision) craftingProviders).ae2cpi$getRevision();
    }

    @Override
    public IGrid ae2cpi$getIntrospectionGrid() {
        return grid;
    }

    @Override
    public CraftingServiceExtensionRegistry.State ae2cpi$getPlannerState() {
        return ae2cpi$plannerState;
    }

    @Override
    public List<ICraftingProvider> ae2cpi$getProvidersSnapshot(IPatternDetails pattern) {
        return ((CraftingProviderSnapshot) craftingProviders).ae2cpi$getProvidersSnapshot(pattern);
    }

    @Override
    public CraftingPlanningSnapshot ae2cpi$getPlanningSnapshot() {
        return ((CraftingProviderSnapshot) craftingProviders).ae2cpi$getPlanningSnapshot();
    }
}
