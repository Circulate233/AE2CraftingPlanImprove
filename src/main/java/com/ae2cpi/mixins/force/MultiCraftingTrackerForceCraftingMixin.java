package com.ae2cpi.mixins.force;

import appeng.api.networking.crafting.CalculationStrategy;
import appeng.helpers.MultiCraftingTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(MultiCraftingTracker.class)
public abstract class MultiCraftingTrackerForceCraftingMixin {
    @ModifyArg(method = "handleCrafting", at = @At(value = "INVOKE",
        target = "Lappeng/api/networking/crafting/ICraftingService;beginCraftingCalculation(Lnet/minecraft/world/level/Level;Lappeng/api/networking/crafting/ICraftingSimulationRequester;Lappeng/api/stacks/AEKey;JLappeng/api/networking/crafting/CalculationStrategy;)Ljava/util/concurrent/Future;"),
        index = 4, require = 1)
    private CalculationStrategy ae2cpi$reportMissingItemsForForceCard(CalculationStrategy strategy) {
        return CalculationStrategy.REPORT_MISSING_ITEMS;
    }
}
