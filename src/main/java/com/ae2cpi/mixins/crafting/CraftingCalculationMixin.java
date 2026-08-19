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
import com.ae2cpi.crafting.inv.NetworkCraftingSimulationState;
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
    private Level ae2cpi$level;
    @Unique
    private IGrid ae2cpi$grid;
    @Unique
    private ICraftingSimulationRequester ae2cpi$requester;
    @Unique
    private GenericStack ae2cpi$output;
    @Unique
    private CalculationStrategy ae2cpi$strategy;

    /**
     * Network inventory frozen on the server thread while the calculation is constructed; the worker thread only reads
     * it. Fetching the cached inventory may trigger an expensive rebuild that touches the network monitors, so it must
     * never happen on the calculation worker thread.
     */
    @Unique
    private NetworkCraftingSimulationState ae2cpi$networkInv;

    @Shadow
    @Final
    private appeng.crafting.inv.NetworkCraftingSimulationState networkInv;

    @Shadow
    abstract void handlePausing();

    @Inject(method = "<init>", at = @At("HEAD"), require = 1)
    private static void ae2cpi$beginSnapshotContext(Level level, IGrid grid,
                                                    ICraftingSimulationRequester simRequester, GenericStack output,
                                                    CalculationStrategy strategy, CallbackInfo callback) {
        CraftingCalculationSnapshotContext.begin(grid, output.what());
    }

    @Inject(method = "<init>", at = @At("TAIL"), require = 1)
    private void ae2cpi$captureContext(Level level, IGrid grid, ICraftingSimulationRequester simRequester,
                                       GenericStack output, CalculationStrategy strategy, CallbackInfo callback) {
        this.ae2cpi$level = level;
        this.ae2cpi$grid = grid;
        this.ae2cpi$requester = simRequester;
        this.ae2cpi$output = output;
        this.ae2cpi$strategy = strategy;
        var frozenInventory = ((NetworkCraftingSimulationStateAccessor) this.networkInv).ae2cpi$getList();
        this.ae2cpi$networkInv = CraftingCalculationSnapshotContext.usedSubset()
            ? NetworkCraftingSimulationState.borrowFrozenInventory(frozenInventory)
            : ImprovedCraftingCalculation.adaptNetworkSnapshot(frozenInventory, grid, output.what());
        CraftingCalculationSnapshotContext.clear();
    }

    @Inject(method = "computePlan", at = @At("HEAD"), cancellable = true, require = 1)
    private void ae2cpi$computeImprovedPlan(CallbackInfoReturnable<ICraftingPlan> callback)
        throws InterruptedException {
        var craftingService = ae2cpi$grid.getCraftingService();
        var state = CraftingServiceExtensionRegistry.state(ae2cpi$grid);
        Object sharedMemoCache = state.prepareForPlanning(
            CraftingServiceRevision.current(craftingService),
            CraftingCompatibilityRegistry.revision());
        var calculation = ImprovedCraftingCalculation.delegated(
            ae2cpi$level,
            ae2cpi$grid,
            ae2cpi$requester,
            ae2cpi$output,
            ae2cpi$strategy,
            sharedMemoCache,
            this::handlePausing,
            ae2cpi$networkInv);
        callback.setReturnValue(calculation.computeOnly());
    }

    @ModifyConstant(method = "handlePausing", constant = @Constant(intValue = 100), require = 1)
    private int ae2cpi$configurePauseInterval(int originalInterval) {
        return Config.CRAFTING_CALCULATION_PAUSING_INTERVAL.get();
    }
}
