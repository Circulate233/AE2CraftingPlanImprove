package com.ae2cpi.mixins.force;

import appeng.client.gui.me.crafting.CraftConfirmScreen;
import appeng.core.localization.GuiText;
import appeng.menu.me.crafting.CraftConfirmMenu;
import com.ae2cpi.force.ForceCraftConfirmMenu;
import com.ae2cpi.force.ForceCraftingPlanSummary;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CraftConfirmScreen.class)
public abstract class CraftConfirmScreenMixin {
    @Unique
    private static final Component AE2CPI_FORCE_START_HINT =
        Component.translatable("ae2cpi.force_start_hold_shift");
    @Unique
    private static final Component AE2CPI_SKIP_MERGE_HINT =
        Component.translatable("ae2cpi.start_without_merging_hold_ctrl");
    @Unique
    private static final Tooltip AE2CPI_FORCE_START_TOOLTIP =
        Tooltip.create(AE2CPI_FORCE_START_HINT);
    @Unique
    private static final Tooltip AE2CPI_SKIP_MERGE_TOOLTIP =
        Tooltip.create(AE2CPI_SKIP_MERGE_HINT);
    @Unique
    private static final Tooltip AE2CPI_FORCE_MERGE_TOOLTIP = Tooltip.create(
        Component.empty().append(AE2CPI_FORCE_START_HINT).append("\n").append(AE2CPI_SKIP_MERGE_HINT));

    @Shadow
    @Final
    private Button start;

    @Inject(method = "updateBeforeRender", at = @At("TAIL"), require = 1)
    private void ae2cpi$updateForceStartButton(CallbackInfo callback) {
        var menu = ((CraftConfirmScreen) (Object) this).getMenu();
        var plan = menu.getPlan();
        if (plan == null) {
            return;
        }

        var forceMenu = (ForceCraftConfirmMenu) menu;
        var hasMissing = ((ForceCraftingPlanSummary) plan).ae2cpi$hasMissingEntries();
        if (plan.isSimulation() && !hasMissing) return;
        var shiftDown = Screen.hasShiftDown();
        var skipMerge = Screen.hasControlDown();
        var mergeAvailable = forceMenu.ae2cpi$canMerge();
        start.active = (!menu.hasNoCPU() || (mergeAvailable && !skipMerge))
            && (!hasMissing || shiftDown);
        if (hasMissing && mergeAvailable && !skipMerge) {
            start.setMessage(Component.translatable("ae2cpi.force_merge"));
        } else if (hasMissing) {
            start.setMessage(Component.translatable("ae2cpi.force_start"));
        } else if (mergeAvailable && !skipMerge) {
            start.setMessage(Component.translatable("ae2cpi.merge_start"));
        } else {
            start.setMessage(GuiText.Start.text());
        }
        start.setTooltip(hasMissing
            ? mergeAvailable ? AE2CPI_FORCE_MERGE_TOOLTIP : AE2CPI_FORCE_START_TOOLTIP
            : mergeAvailable ? AE2CPI_SKIP_MERGE_TOOLTIP : null);
    }

    @Redirect(method = "start", at = @At(value = "INVOKE",
        target = "Lappeng/menu/me/crafting/CraftConfirmMenu;startJob()V"), require = 1)
    private void ae2cpi$startWithExplicitForce(CraftConfirmMenu menu) {
        ((ForceCraftConfirmMenu) menu).ae2cpi$startJob(
            Screen.hasShiftDown(), Screen.hasControlDown());
    }
}
