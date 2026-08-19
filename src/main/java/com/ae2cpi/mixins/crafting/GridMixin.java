package com.ae2cpi.mixins.crafting;

import appeng.me.Grid;
import appeng.me.GridNode;
import com.ae2cpi.crafting.CraftingServiceExtensionRegistry;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Grid.class)
public abstract class GridMixin {
    @Inject(method = "saveNodeData", at = @At("TAIL"), require = 1)
    private void ae2cpi$savePlannerState(GridNode gridNode, CompoundTag savedData, CallbackInfo callback) {
        savedData.putLong(
            CraftingServiceExtensionRegistry.RESERVE_TAG,
            CraftingServiceExtensionRegistry.state((Grid) (Object) this).recursiveIngredientReserveAmount());
    }
}
