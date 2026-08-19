package com.ae2cpi.mixins.force;

import appeng.client.gui.implementations.IOBusScreen;
import appeng.menu.implementations.IOBusMenu;
import com.ae2cpi.force.ForceCraftingCards;
import net.minecraft.world.level.ItemLike;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(IOBusScreen.class)
public abstract class IOBusScreenForceCraftingMixin {
    @Redirect(method = "updateBeforeRender", at = @At(value = "INVOKE",
        target = "Lappeng/menu/implementations/IOBusMenu;hasUpgrade(Lnet/minecraft/world/level/ItemLike;)Z",
        ordinal = 2), require = 1)
    private boolean ae2cpi$showCraftingControlsForForceCard(IOBusMenu menu, ItemLike card) {
        return ForceCraftingCards.isCraftingEnabled(menu.getUpgrades());
    }
}
