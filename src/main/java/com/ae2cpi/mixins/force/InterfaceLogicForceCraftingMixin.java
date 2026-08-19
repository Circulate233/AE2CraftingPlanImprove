package com.ae2cpi.mixins.force;

import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.upgrades.IUpgradeInventory;
import appeng.helpers.InterfaceLogic;
import com.ae2cpi.force.ForceCraftingCards;
import com.ae2cpi.force.ForceCraftingRequester;
import net.minecraft.world.level.ItemLike;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(InterfaceLogic.class)
public abstract class InterfaceLogicForceCraftingMixin implements ForceCraftingRequester {
    @Shadow
    public abstract IUpgradeInventory getUpgrades();

    @Override
    public boolean ae2cpi$canForceStartCrafting(ICraftingPlan plan) {
        return ForceCraftingCards.isForceCraftingEnabled(getUpgrades());
    }

    @Redirect(method = "handleCrafting", at = @At(value = "INVOKE",
        target = "Lappeng/api/upgrades/IUpgradeInventory;isInstalled(Lnet/minecraft/world/level/ItemLike;)Z"),
        require = 1)
    private boolean ae2cpi$acceptForceCraftingCard(IUpgradeInventory upgrades, ItemLike upgradeCard) {
        return ForceCraftingCards.isCraftingEnabled(upgrades);
    }

    @Redirect(method = "onUpgradesChanged", at = @At(value = "INVOKE",
        target = "Lappeng/api/upgrades/IUpgradeInventory;isInstalled(Lnet/minecraft/world/level/ItemLike;)Z"),
        require = 1)
    private boolean ae2cpi$keepCraftingWhileForceCardInstalled(IUpgradeInventory upgrades, ItemLike upgradeCard) {
        return ForceCraftingCards.isCraftingEnabled(upgrades);
    }
}
