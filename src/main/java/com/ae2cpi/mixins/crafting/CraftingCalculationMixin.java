package com.ae2cpi.mixins.crafting;

import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.stacks.GenericStack;
import appeng.crafting.CraftingCalculation;
import com.ae2cpi.Config;
import com.ae2cpi.crafting.CraftingCompatibilityRegistry;
import com.ae2cpi.crafting.CraftingCalculationSnapshotContext;
import com.ae2cpi.crafting.CraftingServiceExtensionRegistry;
import com.ae2cpi.crafting.CraftingServiceRevision;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.crafting.CraftingRecipeCallbacks;
import org.spongepowered.asm.mixin.injection.Redirect;
import com.ae2cpi.crafting.inv.NetworkCraftingSimulationState;
import com.ae2cpi.temporary.TemporaryPseudoCraftingRequester;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CraftingCalculation.class)
public abstract class CraftingCalculationMixin {
    @Unique
    private ImprovedCraftingCalculation ae2cpi$calculation;

    @Shadow
    @Final
    private appeng.crafting.inv.NetworkCraftingSimulationState networkInv;

    @Shadow
    @Final
    private Object monitor;

    @Unique
    private CraftingRecipeCallbacks ae2cpi$recipeCallbacks;

    @Shadow
    abstract void handlePausing();

    @Inject(method = "<init>", at = @At("HEAD"), require = 1)
    private static void ae2cpi$beginSnapshotContext(Level level, IGrid grid,
                                                    ICraftingSimulationRequester simRequester, GenericStack output,
                                                    CalculationStrategy strategy, CallbackInfo callback) {
        if (!(simRequester instanceof TemporaryPseudoCraftingRequester)
            && !CraftingCompatibilityRegistry.hasExtensions() && Config.GRAPH_OPTIMIZATION_ENABLED.get()
            && strategy != CalculationStrategy.CRAFT_LESS) {
            CraftingCalculationSnapshotContext.begin(grid, output.what());
        } else {
            CraftingCalculationSnapshotContext.clear();
        }
    }

    @Inject(method = "<init>", at = @At("TAIL"), require = 1)
    private void ae2cpi$captureContext(Level level, IGrid grid, ICraftingSimulationRequester simRequester,
                                       GenericStack output, CalculationStrategy strategy, CallbackInfo callback) {
        var frozen = ((NetworkCraftingSimulationStateAccessor) this.networkInv).ae2cpi$getList();
        CraftingCalculationSnapshotContext.clear();
        var service = grid.getCraftingService();
        var cache = CraftingServiceExtensionRegistry.state(grid).prepareForPlanning(
            CraftingServiceRevision.current(service), CraftingCompatibilityRegistry.revision());
        this.ae2cpi$calculation = ImprovedCraftingCalculation.delegated(level, grid, simRequester, output,
            strategy, cache, this::handlePausing, NetworkCraftingSimulationState.borrowFrozenInventory(frozen));
        ae2cpi$recipeCallbacks = new CraftingRecipeCallbacks(monitor);
        ae2cpi$calculation.setRecipeCallbacks(ae2cpi$recipeCallbacks);
    }

    @Inject(method = "computePlan", at = @At("HEAD"), cancellable = true, require = 1)
    private void ae2cpi$computeImprovedPlan(CallbackInfoReturnable<ICraftingPlan> callback)
        throws InterruptedException {
        callback.setReturnValue(this.ae2cpi$calculation.computeOnly());
    }

    @Redirect(method = "simulateFor", at = @At(value = "INVOKE", target = "Ljava/lang/Object;wait()V"), require = 1)
    private void ae2cpi$runRecipeCallbacks(Object ignored) throws InterruptedException {
        ae2cpi$recipeCallbacks.awaitCallback();
    }

    @ModifyConstant(method = "handlePausing", constant = @Constant(intValue = 100), require = 1)
    private int ae2cpi$configurePauseInterval(int originalInterval) {
        return Config.CRAFTING_CALCULATION_PAUSING_INTERVAL.get();
    }
}
