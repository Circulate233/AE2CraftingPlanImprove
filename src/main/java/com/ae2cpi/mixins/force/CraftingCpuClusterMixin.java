package com.ae2cpi.mixins.force;

import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingSubmitResult;
import appeng.api.networking.security.IActionSource;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import com.ae2cpi.force.ForceCraftingCpuCluster;
import com.ae2cpi.force.ForceCraftingCpuLogic;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(CraftingCPUCluster.class)
public abstract class CraftingCpuClusterMixin implements ForceCraftingCpuCluster {
    @Override
    public boolean ae2cpi$canMergeJob(ICraftingPlan plan) {
        var self = (CraftingCPUCluster) (Object) this;
        return ((ForceCraftingCpuLogic) self.craftingLogic).ae2cpi$canMergeJob(plan);
    }

    @Override
    public ICraftingSubmitResult ae2cpi$mergeJob(IGrid grid, ICraftingPlan plan, IActionSource source) {
        var self = (CraftingCPUCluster) (Object) this;
        return ((ForceCraftingCpuLogic) self.craftingLogic).ae2cpi$tryMergeJob(grid, plan, source);
    }

    @Override
    public ICraftingSubmitResult ae2cpi$submitJob(IGrid grid, ICraftingPlan plan, IActionSource source,
                                                  ICraftingRequester requester, boolean forceStart) {
        var self = (CraftingCPUCluster) (Object) this;
        return ((ForceCraftingCpuLogic) self.craftingLogic)
            .ae2cpi$trySubmitJob(grid, plan, source, requester, forceStart);
    }
}
