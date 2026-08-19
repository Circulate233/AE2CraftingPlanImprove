package com.ae2cpi.mixins.crafting;

import appeng.api.networking.storage.IStorageService;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.inv.NetworkCraftingSimulationState;
import com.ae2cpi.crafting.CraftingCalculationSnapshotContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(NetworkCraftingSimulationState.class)
public abstract class NetworkCraftingSimulationStateMixin {
    @Redirect(method = "<init>", at = @At(value = "INVOKE",
        target = "Lappeng/api/networking/storage/IStorageService;getCachedInventory()Lappeng/api/stacks/KeyCounter;"),
        require = 1)
    private KeyCounter ae2cpi$selectCachedInventory(IStorageService storage) {
        return CraftingCalculationSnapshotContext.selectCachedInventory(storage.getCachedInventory());
    }
}
