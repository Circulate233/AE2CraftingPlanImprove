package com.ae2cpi.mixins.force;

import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.security.IActionSource;
import appeng.menu.me.crafting.CraftingPlanSummary;
import appeng.menu.me.crafting.CraftingPlanSummaryEntry;
import com.ae2cpi.force.ExecutableCraftingPlanSummary;
import com.ae2cpi.force.ForceCraftingPlanSummary;
import com.ae2cpi.util.ListTraversal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(value = CraftingPlanSummary.class, priority = 1200)
public abstract class CraftingPlanSummaryMixin implements ForceCraftingPlanSummary {
    @Inject(method = "fromJob", at = @At("RETURN"), cancellable = true, require = 1)
    private static void ae2cpi$showMissingForExecutablePlans(IGrid grid, IActionSource actionSource, ICraftingPlan job,
                                                             CallbackInfoReturnable<CraftingPlanSummary> callback) {
        if (job.missingItems().isEmpty()) {
            return;
        }
        callback.setReturnValue(ExecutableCraftingPlanSummary.create(job));
    }

    @Shadow
    public abstract List<CraftingPlanSummaryEntry> getEntries();

    @Override
    public boolean ae2cpi$hasMissingEntries() {
        var entryList = ListTraversal.randomAccess(getEntries());
        Object[] entryElements = ListTraversal.elements(entryList);
        for (int entryIndex = 0, entryCount = entryList.size(); entryIndex < entryCount; entryIndex++) {
            var entry = ListTraversal.get(entryList, entryElements, entryIndex);
            if (entry.getMissingAmount() > 0) {
                return true;
            }
        }
        return false;
    }
}
