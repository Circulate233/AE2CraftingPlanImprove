package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.inv.ICraftingInventory;
import appeng.crafting.inv.ListCraftingInventory;

import java.util.Map;

public interface ExecutingCraftingJobExtension {
    ListCraftingInventory ae2cpi$pseudoInventory();

    Map<AEItemKey, TemporaryPseudoCraftingProvider> ae2cpi$temporaryProviders();

    default boolean ae2cpi$hasPlaceholderFinalOutput() {
        return !ae2cpi$temporaryProviders().isEmpty();
    }

    Map<IPatternDetails, ?> ae2cpi$tasks();

    Map<IPatternDetails, MergedCraftingTask> ae2cpi$mergedTasks();

    void ae2cpi$importPlan(ICraftingPlan plan);

    ICraftingInventory ae2cpi$protectSeeds(IPatternDetails pattern, ICraftingInventory inventory);

    int ae2cpi$dispatchLimit(IPatternDetails pattern, int maximum);

    void ae2cpi$dispatchAccepted(IPatternDetails pattern, int count);

    void ae2cpi$mergePlan(ICraftingPlan plan, KeyCounter remainingMissing);

    long ae2cpi$estimateRemainingPlanBytes();

    boolean ae2cpi$isSuspended();

    Iterable<ICraftingProvider> ae2cpi$getProviders(IPatternDetails pattern);

    boolean ae2cpi$isTemporaryPattern(IPatternDetails pattern);

    long ae2cpi$getRemainingIntermediateFinalOutput();

    void ae2cpi$setRemainingIntermediateFinalOutput(long amount);

    long ae2cpi$getPlanBytes();

    long ae2cpi$getTotalFinalOutputAmount();

    long ae2cpi$getRemainingAmount();

    void ae2cpi$setRemainingAmount(long amount);

    void ae2cpi$clearExtendedState();
}
