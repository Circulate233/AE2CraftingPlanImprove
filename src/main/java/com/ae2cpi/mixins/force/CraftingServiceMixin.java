package com.ae2cpi.mixins.force;

import appeng.api.networking.IGrid;
import com.ae2cpi.force.ForceCraftingPlanView;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.ICraftingCPU;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingSubmitResult;
import appeng.api.networking.crafting.UnsuitableCpus;
import appeng.api.networking.security.IActionSource;
import appeng.crafting.execution.CraftingSubmitResult;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import appeng.me.service.CraftingService;
import com.ae2cpi.crafting.CraftingServiceExtensionRegistry;
import com.ae2cpi.force.CraftingCpuMergeSelector;
import com.ae2cpi.force.ForceCraftingCpuCluster;
import com.ae2cpi.force.ForceCraftingRequester;
import com.ae2cpi.force.ForceCraftingService;
import net.minecraft.nbt.CompoundTag;
import org.apache.commons.lang3.mutable.MutableObject;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CraftingService.class)
public abstract class CraftingServiceMixin implements ForceCraftingService {
    @Unique
    private static final ThreadLocal<Boolean> AE2CPI_SKIP_MERGE =
        ThreadLocal.withInitial(() -> false);

    @Final
    @Shadow
    private IGrid grid;

    @Shadow
    private long lastProcessedCraftingLogicChangeTick;

    @Shadow
    private CraftingCPUCluster findSuitableCraftingCPU(ICraftingPlan job, boolean prioritizePower,
                                                       IActionSource src, MutableObject<UnsuitableCpus> unsuitableCpus) {
        throw new AssertionError();
    }

    @Inject(method = "addNode", at = @At("HEAD"), require = 1)
    private void ae2cpi$restorePlannerState(IGridNode gridNode, CompoundTag savedData, CallbackInfo callback) {
        if (savedData != null && savedData.contains(CraftingServiceExtensionRegistry.RESERVE_TAG)) {
            CraftingServiceExtensionRegistry.state(grid)
                                            .restoreOnce(savedData.getLong(CraftingServiceExtensionRegistry.RESERVE_TAG));
        }
    }

    @Inject(method = "submitJob", at = @At("HEAD"), cancellable = true, require = 1)
    private void ae2cpi$forceStartRequesterJob(ICraftingPlan job, ICraftingRequester requestingMachine,
                                               ICraftingCPU target, boolean prioritizePower, IActionSource src,
                                               CallbackInfoReturnable<ICraftingSubmitResult> callback) {
        if (requestingMachine instanceof ForceCraftingRequester forceRequester
            && forceRequester.ae2cpi$canForceStartCrafting(job)) {
            callback.setReturnValue(ae2cpi$submitJob(job, requestingMachine, target, prioritizePower, src, true));
        } else if (!job.missingItems().isEmpty()) {
            callback.setReturnValue(CraftingSubmitResult.INCOMPLETE_PLAN);
        } else if (requestingMachine == null && !AE2CPI_SKIP_MERGE.get()) {
            var mergeCpu = ae2cpi$findMergeCpu(job, target, src);
            if (mergeCpu != null) {
                callback.setReturnValue(((ForceCraftingCpuCluster) (Object) mergeCpu)
                    .ae2cpi$mergeJob(grid, job, src));
            }
        }
    }

    @Override
    public ICraftingSubmitResult ae2cpi$submitJob(
            ICraftingPlan job, ICraftingRequester requestingMachine,
            ICraftingCPU target, boolean prioritizePower, IActionSource source,
            boolean forceStart, boolean skipMerge) {
        if (forceStart && requestingMachine != null
            && (!(requestingMachine instanceof ForceCraftingRequester forceRequester)
            || !forceRequester.ae2cpi$canForceStartCrafting(job))) {
            forceStart = false;
        }
        if (!ForceCraftingPlanView.canSubmit(job, forceStart)) {
            return CraftingSubmitResult.INCOMPLETE_PLAN;
        }
        if (!job.missingItems().isEmpty()
            && job.patternTimes().isEmpty()
            && job.emittedItems().isEmpty()) {
            return CraftingSubmitResult.INCOMPLETE_PLAN;
        }
        if (!forceStart) {
            if (requestingMachine == null && !skipMerge) {
                var mergeCpu = ae2cpi$findMergeCpu(job, target, source);
                if (mergeCpu != null) {
                    return ((ForceCraftingCpuCluster) (Object) mergeCpu)
                        .ae2cpi$mergeJob(grid, job, source);
                }
            }
            return ae2cpi$submitWithoutMerge(
                job, requestingMachine, target, prioritizePower, source);
        }
        CraftingCPUCluster cpuCluster = null;
        if (target instanceof CraftingCPUCluster selected) {
            if (requestingMachine == null && !skipMerge
                && ((ForceCraftingCpuCluster) (Object) selected).ae2cpi$canMergeJob(job)) {
                return ((ForceCraftingCpuCluster) (Object) selected)
                    .ae2cpi$mergeJob(grid, job, source);
            }
            cpuCluster = selected;
        } else {
            if (requestingMachine == null && !skipMerge) {
                cpuCluster = ae2cpi$findMergeCpu(job, null, source);
                if (cpuCluster != null) {
                    return ((ForceCraftingCpuCluster) (Object) cpuCluster)
                        .ae2cpi$mergeJob(grid, job, source);
                }
            }
            var unsuitableCpusResult = new MutableObject<UnsuitableCpus>();
            cpuCluster = findSuitableCraftingCPU(job, prioritizePower, source, unsuitableCpusResult);
            if (cpuCluster == null) {
                var unsuitableCpus = unsuitableCpusResult.getValue();
                return unsuitableCpus == null
                    ? CraftingSubmitResult.NO_CPU_FOUND
                    : CraftingSubmitResult.noSuitableCpu(unsuitableCpus);
            }
        }

        return ((ForceCraftingCpuCluster) (Object) cpuCluster)
            .ae2cpi$submitJob(grid, job, source,
                requestingMachine, true);
    }

    @Override
    public boolean ae2cpi$canMergeJob(ICraftingPlan job, IActionSource source) {
        return ae2cpi$findMergeCpu(job, null, source) != null;
    }

    @Override
    public long ae2cpi$getCraftingCpuStateChangeTick() {
        return lastProcessedCraftingLogicChangeTick;
    }

    @Unique
    private CraftingCPUCluster ae2cpi$findMergeCpu(
            ICraftingPlan job, ICraftingCPU target,
            IActionSource source) {
        if (!ForceCraftingPlanView.canSubmit(job, true)) {
            return null;
        }
        if (target instanceof CraftingCPUCluster selected) {
            return ((ForceCraftingCpuCluster) (Object) selected).ae2cpi$canMergeJob(job)
                ? selected
                : null;
        }
        return CraftingCpuMergeSelector.findBest(
            ((CraftingServiceAccessor) this).ae2cpi$getCraftingCpuClusters(),
            job, source);
    }

    @Unique
    private ICraftingSubmitResult ae2cpi$submitWithoutMerge(
            ICraftingPlan job, ICraftingRequester requestingMachine,
            ICraftingCPU target, boolean prioritizePower, IActionSource source) {
        AE2CPI_SKIP_MERGE.set(true);
        try {
            return ((CraftingService) (Object) this)
                .submitJob(job, requestingMachine, target, prioritizePower, source);
        } finally {
            AE2CPI_SKIP_MERGE.remove();
        }
    }
}
