package com.ae2cpi.mixins.force;

import appeng.parts.automation.StorageLevelEmitterPart;
import com.ae2cpi.force.ForceCraftingCards;
import net.minecraft.world.level.ItemLike;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(StorageLevelEmitterPart.class)
public abstract class StorageLevelEmitterPartForceCraftingMixin {
    @Redirect(method = "hasDirectOutput", at = @At(value = "INVOKE",
        target = "Lappeng/parts/automation/StorageLevelEmitterPart;isUpgradedWith(Lnet/minecraft/world/level/ItemLike;)Z"),
        require = 1)
    private boolean ae2cpi$acceptForceCraftingCardForOutput(StorageLevelEmitterPart part, ItemLike card) {
        return ForceCraftingCards.isCraftingEnabled(part.getUpgrades());
    }

    @Redirect(method = "getEmitableItems", at = @At(value = "INVOKE",
        target = "Lappeng/parts/automation/StorageLevelEmitterPart;isUpgradedWith(Lnet/minecraft/world/level/ItemLike;)Z"),
        require = 1)
    private boolean ae2cpi$acceptForceCraftingCardForEmission(StorageLevelEmitterPart part, ItemLike card) {
        return ForceCraftingCards.isCraftingEnabled(part.getUpgrades());
    }

    @Redirect(method = "configureWatchers", at = @At(value = "INVOKE",
        target = "Lappeng/parts/automation/StorageLevelEmitterPart;isUpgradedWith(Lnet/minecraft/world/level/ItemLike;)Z"),
        require = 1)
    private boolean ae2cpi$acceptForceCraftingCardForWatchers(StorageLevelEmitterPart part, ItemLike card) {
        return ForceCraftingCards.isCraftingEnabled(part.getUpgrades());
    }
}
