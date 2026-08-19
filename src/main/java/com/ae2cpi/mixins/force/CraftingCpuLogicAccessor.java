package com.ae2cpi.mixins.force;

import appeng.crafting.execution.CraftingCpuLogic;
import appeng.crafting.execution.ExecutingCraftingJob;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(CraftingCpuLogic.class)
public interface CraftingCpuLogicAccessor {
    @Accessor("job")
    ExecutingCraftingJob ae2cpi$getJob();

    @Accessor("cluster")
    CraftingCPUCluster ae2cpi$getCluster();
}
