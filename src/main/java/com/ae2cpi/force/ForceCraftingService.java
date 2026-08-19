package com.ae2cpi.force;

import appeng.api.networking.crafting.ICraftingCPU;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingSubmitResult;
import appeng.api.networking.security.IActionSource;
import org.jetbrains.annotations.Nullable;

public interface ForceCraftingService {
    default ICraftingSubmitResult ae2cpi$submitJob(
            ICraftingPlan job, @Nullable ICraftingRequester requestingMachine,
            @Nullable ICraftingCPU target, boolean prioritizePower, IActionSource source,
            boolean forceStart) {
        return ae2cpi$submitJob(
            job, requestingMachine, target, prioritizePower, source, forceStart, false);
    }

    ICraftingSubmitResult ae2cpi$submitJob(
        ICraftingPlan job, @Nullable ICraftingRequester requestingMachine,
        @Nullable ICraftingCPU target, boolean prioritizePower, IActionSource source,
        boolean forceStart, boolean skipMerge);

    boolean ae2cpi$canMergeJob(ICraftingPlan job, IActionSource source);

    long ae2cpi$getCraftingCpuStateChangeTick();
}
