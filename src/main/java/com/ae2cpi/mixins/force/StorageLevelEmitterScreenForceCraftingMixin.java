package com.ae2cpi.mixins.force;

import appeng.client.gui.implementations.StorageLevelEmitterScreen;
import appeng.menu.implementations.StorageLevelEmitterMenu;
import com.ae2cpi.force.ForceCraftingCards;
import net.minecraft.world.level.ItemLike;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(StorageLevelEmitterScreen.class)
public abstract class StorageLevelEmitterScreenForceCraftingMixin {
    @Redirect(method = "updateBeforeRender", at = @At(value = "INVOKE",
        target = "Lappeng/menu/implementations/StorageLevelEmitterMenu;hasUpgrade(Lnet/minecraft/world/level/ItemLike;)Z"),
        require = 1)
    private boolean ae2cpi$showCraftingControlsForForceCard(StorageLevelEmitterMenu menu, ItemLike card) {
        return ForceCraftingCards.isCraftingEnabled(menu.getUpgrades());
    }
}
