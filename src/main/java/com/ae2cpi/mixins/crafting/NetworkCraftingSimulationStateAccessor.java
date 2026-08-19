package com.ae2cpi.mixins.crafting;

import appeng.api.stacks.KeyCounter;
import appeng.crafting.inv.NetworkCraftingSimulationState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(NetworkCraftingSimulationState.class)
public interface NetworkCraftingSimulationStateAccessor {
    @Accessor(value = "list", remap = false)
    KeyCounter ae2cpi$getList();
}
