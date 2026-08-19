package com.ae2cpi.mixins.force;

import appeng.api.stacks.GenericStack;
import appeng.crafting.CraftingLink;
import appeng.crafting.execution.ElapsedTimeTracker;
import appeng.crafting.execution.ExecutingCraftingJob;
import appeng.crafting.inv.ListCraftingInventory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ExecutingCraftingJob.class)
public interface ExecutingCraftingJobAccessor {
    @Accessor("waitingFor")
    ListCraftingInventory ae2cpi$getWaitingFor();

    @Accessor("finalOutput")
    GenericStack ae2cpi$getFinalOutput();

    @Accessor("timeTracker")
    ElapsedTimeTracker ae2cpi$getTimeTracker();

    @Accessor("link")
    CraftingLink ae2cpi$getLink();
}
