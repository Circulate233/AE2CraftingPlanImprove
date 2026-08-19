package com.ae2cpi.mixins.ae2ct;

import appeng.api.networking.crafting.ICraftingPlan;
import appeng.menu.me.crafting.CraftingPlanSummary;
import com.ae2cpi.compat.ae2ct.NativeCraftingPlanProjection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(value = CraftingPlanSummary.class, priority = 1500)
public abstract class CraftingPlanSummaryAE2CTMixin {
    @ModifyVariable(method = "fromJob", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 1)
    private static ICraftingPlan ae2cpi$projectPlanForAE2CT(ICraftingPlan plan) {
        return NativeCraftingPlanProjection.project(plan);
    }
}
