package com.ae2cpi.mixins.crafting;

import appeng.api.networking.crafting.ICraftingProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "appeng.me.service.helpers.NetworkCraftingProviders$ProviderState")
public interface CraftingProviderStateAccessor {
    @Accessor(value = "provider", remap = false)
    ICraftingProvider ae2cpi$getProvider();

    @Accessor(value = "priority", remap = false)
    int ae2cpi$getPriority();
}
