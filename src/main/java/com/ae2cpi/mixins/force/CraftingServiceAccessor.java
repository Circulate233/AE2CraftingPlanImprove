package com.ae2cpi.mixins.force;

import appeng.api.networking.IGrid;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import appeng.me.service.CraftingService;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Set;

@Mixin(CraftingService.class)
public interface CraftingServiceAccessor {
    @Accessor("grid")
    IGrid ae2cpi$getGrid();

    @Accessor("craftingCPUClusters")
    Set<CraftingCPUCluster> ae2cpi$getCraftingCpuClusters();
}
