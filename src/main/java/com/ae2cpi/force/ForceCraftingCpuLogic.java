package com.ae2cpi.force;

import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingSubmitResult;
import appeng.api.networking.security.IActionSource;
import org.jetbrains.annotations.Nullable;

public interface ForceCraftingCpuLogic {
    boolean ae2cpi$canMergeJob(ICraftingPlan plan);

    ICraftingSubmitResult ae2cpi$tryMergeJob(IGrid grid, ICraftingPlan plan, IActionSource source);

    ICraftingSubmitResult ae2cpi$trySubmitJob(IGrid grid, ICraftingPlan plan, IActionSource source,
                                              @Nullable ICraftingRequester requester, boolean forceStart);
}
