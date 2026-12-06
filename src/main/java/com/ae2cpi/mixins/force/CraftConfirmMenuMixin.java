package com.ae2cpi.mixins.force;

import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingCPU;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.networking.security.IActionSource;
import appeng.api.storage.ISubMenuHost;
import appeng.core.AELog;
import appeng.crafting.execution.CraftingSubmitResult;
import appeng.helpers.ICraftingGridMenu;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import appeng.menu.AEBaseMenu;
import appeng.menu.guisync.GuiSync;
import appeng.menu.me.crafting.CraftConfirmMenu;
import com.ae2cpi.crafting.CraftingCalculationFailure;
import com.ae2cpi.crafting.TemporaryPseudoCraftingProvider;
import com.ae2cpi.force.ForceCraftConfirmMenu;
import com.ae2cpi.force.ForceCraftingCpuCluster;
import com.ae2cpi.force.ForceCraftingPlanView;
import com.ae2cpi.force.ForceCraftingService;
import com.ae2cpi.temporary.TemporaryPseudoCraftConfirmMenu;
import com.ae2cpi.temporary.TemporaryPseudoCraftingRequester;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MenuType;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

@Mixin(CraftConfirmMenu.class)
public abstract class CraftConfirmMenuMixin extends AEBaseMenu implements ForceCraftConfirmMenu, TemporaryPseudoCraftConfirmMenu {
    @Unique
    private static final String AE2CPI_ACTION_FORCE_START_JOB = "ae2cpi.forceStartJob";
    @Unique
    private static final int AE2CPI_FORCE_START = 1;
    @Unique
    private static final int AE2CPI_SKIP_MERGE = 2;
    @Shadow
    public CraftConfirmMenu.SyncableSubmitResult submitError;
    @Unique
    private TemporaryPseudoCraftingProvider ae2cpi$temporaryPseudoCraftingProvider;
    @Unique
    private Component ae2cpi$lastCraftingError;
    @Unique
    @GuiSync(20)
    public boolean ae2cpi$mergeAvailable;
    @Unique
    private final Map<ICraftingCPU, Boolean> ae2cpi$cachedMergeableCpus = new Reference2ObjectOpenHashMap<>();
    @Unique
    private ICraftingPlan ae2cpi$cachedMergeResult;
    @Unique
    private ICraftingCPU ae2cpi$cachedMergeCpu;
    @Unique
    private long ae2cpi$cachedMergeCpuStateChangeTick = Long.MIN_VALUE;
    @Unique
    private ICraftingPlan ae2cpi$cachedMergeableCpuResult;
    @Unique
    private long ae2cpi$cachedMergeableCpuStateChangeTick = Long.MIN_VALUE;
    @Shadow
    private ICraftingPlan result;
    @Shadow
    private ICraftingCPU selectedCpu;
    @Shadow
    @Final
    private ISubMenuHost host;
    @Shadow
    private List<ICraftingGridMenu.AutoCraftEntry> autoCraftingQueue;

    public CraftConfirmMenuMixin(MenuType<?> menuType, int id, Inventory playerInventory, Object host) {
        super(menuType, id, playerInventory, host);
    }

    @Shadow
    public abstract void clearError();

    @Shadow
    public abstract void setAutoStart(boolean autoStart);

    @Shadow
    private IGrid getGrid() {
        throw new AssertionError();
    }

    @Shadow
    private IActionSource getActionSrc() {
        throw new AssertionError();
    }

    @Redirect(method = "broadcastChanges", at = @At(value = "INVOKE",
        target = "Ljava/util/concurrent/Future;get()Ljava/lang/Object;"), require = 1)
    private Object ae2cpi$getCraftingPlan(Future<ICraftingPlan> future)
        throws InterruptedException, ExecutionException {
        try {
            return future.get();
        } catch (ExecutionException failure) {
            ae2cpi$lastCraftingError = CraftingCalculationFailure.getCraftingErrorText(failure);
            throw failure;
        }
    }

    @Redirect(method = "broadcastChanges", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/network/chat/Component;literal(Ljava/lang/String;)Lnet/minecraft/network/chat/MutableComponent;"),
        require = 1)
    private MutableComponent ae2cpi$craftingError(String text) {
        var error = ae2cpi$lastCraftingError;
        ae2cpi$lastCraftingError = null;
        return error == null
            ? (MutableComponent) CraftingCalculationFailure.getCraftingErrorText(null)
            : (MutableComponent) error;
    }

    @Inject(method = "<init>", at = @At("TAIL"), require = 1)
    private void ae2cpi$registerForceStartAction(int id, Inventory ip, ISubMenuHost te,
                                                 CallbackInfo callback) {
        registerClientAction(
            AE2CPI_ACTION_FORCE_START_JOB, Integer.class,
            flags -> ae2cpi$startJob(
                (flags & AE2CPI_FORCE_START) != 0,
                (flags & AE2CPI_SKIP_MERGE) != 0));
    }

    @Override
    public void ae2cpi$setTemporaryPseudoCraftingProvider(
        @Nullable TemporaryPseudoCraftingProvider provider) {
        this.ae2cpi$temporaryPseudoCraftingProvider = provider;
    }

    @ModifyArg(method = "planJob", at = @At(value = "INVOKE",
        target = "Lappeng/api/networking/crafting/ICraftingService;beginCraftingCalculation(Lnet/minecraft/world/level/Level;Lappeng/api/networking/crafting/ICraftingSimulationRequester;Lappeng/api/stacks/AEKey;JLappeng/api/networking/crafting/CalculationStrategy;)Ljava/util/concurrent/Future;"),
        index = 1, require = 1)
    private ICraftingSimulationRequester ae2cpi$attachTemporaryPseudoProvider(
        ICraftingSimulationRequester requester) {
        return ae2cpi$temporaryPseudoCraftingProvider == null
            ? requester
            : new TemporaryPseudoCraftingRequester(requester, ae2cpi$temporaryPseudoCraftingProvider);
    }

    @ModifyArg(method = "replan", at = @At(value = "INVOKE",
        target = "Lappeng/menu/me/crafting/CraftConfirmMenu;planJob(Lappeng/api/stacks/AEKey;ILappeng/api/networking/crafting/CalculationStrategy;)Z"),
        index = 2, require = 1)
    private CalculationStrategy ae2cpi$keepTemporaryPseudoReplanStrategy(CalculationStrategy strategy) {
        return ae2cpi$temporaryPseudoCraftingProvider == null
            ? strategy
            : CalculationStrategy.REPORT_MISSING_ITEMS;
    }

    @Inject(method = "broadcastChanges", at = @At(value = "INVOKE",
        target = "Lappeng/menu/me/crafting/CraftConfirmMenu;isAutoStart()Z"), require = 1)
    private void ae2cpi$preventMissingAutoStart(CallbackInfo callback) {
        if (result != null && !result.missingItems().isEmpty()) {
            setAutoStart(false);
        }
    }

    @Inject(method = "broadcastChanges", at = @At("TAIL"), require = 1)
    private void ae2cpi$updateMergeAvailability(CallbackInfo callback) {
        if (isClientSide()) {
            return;
        }
        var grid = getGrid();
        if (grid == null) {
            ae2cpi$mergeAvailable = false;
            return;
        }
        ae2cpi$ensureMergeableCpuCache(grid);
        ae2cpi$mergeAvailable = ae2cpi$canMergeCurrentResult(grid);
    }

    @Inject(method = "cpuMatches", at = @At("RETURN"), cancellable = true, require = 1)
    private void ae2cpi$includeMergeableCpu(
            ICraftingCPU cpu, CallbackInfoReturnable<Boolean> callback) {
        if (!callback.getReturnValue() && ae2cpi$isCachedMergeableCpu(cpu)) {
            callback.setReturnValue(true);
        }
    }

    @Unique
    private void ae2cpi$ensureMergeableCpuCache(IGrid grid) {
        var craftingService = grid.getCraftingService();
        long stateChangeTick = craftingService instanceof ForceCraftingService forceService
            ? forceService.ae2cpi$getCraftingCpuStateChangeTick()
            : Long.MIN_VALUE;
        if (ae2cpi$cachedMergeableCpuResult == result
            && ae2cpi$cachedMergeableCpuStateChangeTick == stateChangeTick) {
            return;
        }
        ae2cpi$cachedMergeableCpuResult = result;
        ae2cpi$cachedMergeableCpuStateChangeTick = stateChangeTick;
        ae2cpi$cachedMergeableCpus.clear();
    }

    @Unique
    private boolean ae2cpi$isCachedMergeableCpu(ICraftingCPU cpu) {
        var grid = getGrid();
        if (grid == null || result == null || !ForceCraftingPlanView.canSubmit(result, true)
            || !(cpu instanceof CraftingCPUCluster cluster)
            || !cluster.canBeAutoSelectedFor(getActionSrc())) {
            return false;
        }
        ae2cpi$ensureMergeableCpuCache(grid);
        return ae2cpi$cachedMergeableCpus.computeIfAbsent(cpu,
            ignored -> ((ForceCraftingCpuCluster) (Object) cluster)
                .ae2cpi$canMergeJob(result));
    }

    @Unique
    private boolean ae2cpi$canMergeCurrentResult(IGrid grid) {
        if (result == null || !ForceCraftingPlanView.canSubmit(result, true)) {
            return false;
        }
        var craftingService = grid.getCraftingService();
        if (!(craftingService instanceof ForceCraftingService forceService)) {
            return false;
        }
        long stateChangeTick = forceService.ae2cpi$getCraftingCpuStateChangeTick();
        if (ae2cpi$cachedMergeResult == result
            && ae2cpi$cachedMergeCpu == selectedCpu
            && ae2cpi$cachedMergeCpuStateChangeTick == stateChangeTick) {
            return ae2cpi$mergeAvailable;
        }
        ae2cpi$cachedMergeResult = result;
        ae2cpi$cachedMergeCpu = selectedCpu;
        ae2cpi$cachedMergeCpuStateChangeTick = stateChangeTick;
        if (selectedCpu instanceof CraftingCPUCluster cluster) {
            return ((ForceCraftingCpuCluster) (Object) cluster)
                .ae2cpi$canMergeJob(result);
        }
        return forceService.ae2cpi$canMergeJob(result, getActionSrc());
    }

    @Override
    public boolean ae2cpi$canMerge() {
        return ae2cpi$mergeAvailable;
    }

    @Override
    public void ae2cpi$startJob(boolean forceStart, boolean skipMerge) {
        var self = (CraftConfirmMenu) (Object) this;
        clearError();

        if (self.isClientSide()) {
            int flags = (forceStart ? AE2CPI_FORCE_START : 0)
                | (skipMerge ? AE2CPI_SKIP_MERGE : 0);
            sendClientAction(AE2CPI_ACTION_FORCE_START_JOB, flags);
            return;
        }
        if (result == null || !ForceCraftingPlanView.canSubmit(result, forceStart)) {
            return;
        }

        var grid = getGrid();
        if (grid == null) {
            return;
        }

        var craftingService = grid.getCraftingService();
        var submitResult = craftingService instanceof ForceCraftingService forceService
            ? forceService.ae2cpi$submitJob(
            result, null, selectedCpu, true, getActionSrc(), forceStart, skipMerge)
            : forceStart
            ? CraftingSubmitResult.INCOMPLETE_PLAN
            : craftingService.submitJob(
            result, null, selectedCpu, true, getActionSrc());
        setAutoStart(false);
        if (submitResult.successful()) {
            if (autoCraftingQueue != null && !autoCraftingQueue.isEmpty()) {
                CraftConfirmMenu.openWithCraftingList(getActionHost(),
                    (ServerPlayer) self.getPlayer(), self.getLocator(), autoCraftingQueue);
            } else {
                host.returnToMainMenu(self.getPlayerInventory().player, self);
            }
        } else {
            AELog.info("Couldn't submit crafting job for %dx%s: %s [Detail: %s]",
                result.finalOutput().amount(), result.finalOutput().what(),
                submitResult.errorCode(), submitResult.errorDetail());
            submitError = new CraftConfirmMenu.SyncableSubmitResult(submitResult);
        }
    }
}
