package com.ae2cpi.mixins.force;

import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.upgrades.IUpgradeableObject;
import appeng.parts.automation.ExportBusPart;
import com.ae2cpi.force.ForceCraftingCards;
import com.ae2cpi.force.ForceCraftingRequester;
import net.minecraft.world.level.ItemLike;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ExportBusPart.class)
public abstract class ExportBusPartForceCraftingMixin implements ForceCraftingRequester {
    @Override
    public boolean ae2cpi$canForceStartCrafting(ICraftingPlan plan) {
        return ForceCraftingCards.isForceCraftingEnabled(
            ((IUpgradeableObject) this).getUpgrades());
    }

    @Redirect(method = "isCraftingEnabled", at = @At(value = "INVOKE",
        target = "Lappeng/parts/automation/ExportBusPart;isUpgradedWith(Lnet/minecraft/world/level/ItemLike;)Z"),
        require = 1)
    private boolean ae2cpi$acceptForceCraftingCard(ExportBusPart part, ItemLike card) {
        return ForceCraftingCards.isCraftingEnabled(part.getUpgrades());
    }
}
