package com.ae2cpi.crafting.graph;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.crafting.inv.CraftingSimulationDiff;
import com.ae2cpi.crafting.inv.CraftingSimulationState;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import org.jetbrains.annotations.Nullable;

/**
 * Frozen result of planning one compatibility unit. It contains no live legacy crafting tree.
 */
public final class LocalPatternPlan {
    private final IPatternDetails pattern;
    private final long craftTimes;
    private final KeyCounter boundaryDemands;
    private final CraftingSimulationDiff diff;
    private final ImprovedCraftingCalculation.CalculationDelta calculationDelta;
    private final @Nullable LocalDisplayFragment displayFragment;
    private boolean committed;

    public LocalPatternPlan(IPatternDetails pattern, long craftTimes, KeyCounter boundaryDemands,
                            CraftingSimulationDiff diff,
                            ImprovedCraftingCalculation.CalculationDelta calculationDelta,
                            @Nullable LocalDisplayFragment displayFragment) {
        this.pattern = pattern;
        this.craftTimes = craftTimes;
        this.boundaryDemands = copy(boundaryDemands);
        this.diff = diff;
        this.calculationDelta = copy(calculationDelta);
        // LocalDisplayFragment is an immutable record already frozen by its compact constructor.
        this.displayFragment = displayFragment;
    }

    private static KeyCounter copy(KeyCounter source) {
        var result = new KeyCounter();
        KeyCounterOps.addAll(result, source);
        return result;
    }

    private static ImprovedCraftingCalculation.CalculationDelta copy(
        ImprovedCraftingCalculation.CalculationDelta source) {
        var recursiveDisplayRequests = new Reference2LongOpenHashMap<>(source.recursiveDisplayRequests());
        return new ImprovedCraftingCalculation.CalculationDelta(
            copy(source.missingItems()),
            copy(source.recursiveMissingSeeds()),
            new ObjectOpenHashSet<>(source.realSeededRecursiveRequests()),
            new ObjectOpenHashSet<>(source.removedRealSeededRecursiveRequests()),
            new ObjectOpenHashSet<>(source.realRecursiveSeeds()),
            new ObjectOpenHashSet<>(source.removedRealRecursiveSeeds()),
            new ObjectOpenHashSet<>(source.realSeededRecursiveKeys()),
            new ObjectOpenHashSet<>(source.removedRealSeededRecursiveKeys()),
            new ObjectOpenHashSet<>(source.recursiveFinalOutputInputs()),
            new ObjectOpenHashSet<>(source.removedRecursiveFinalOutputInputs()),
            copy(source.recursiveReserveCandidates()),
            recursiveDisplayRequests,
            source.intermediateFinalOutputAmount());
    }

    public IPatternDetails pattern() {
        return this.pattern;
    }

    public long craftTimes() {
        return this.craftTimes;
    }

    public KeyCounter boundaryDemands() {
        return copy(this.boundaryDemands);
    }

    public @Nullable LocalDisplayFragment displayFragment() {
        return displayFragment;
    }

    /**
     * Whether the frozen inventory diff of this plan can still be applied to the given parent state. Reusing a
     * previously discovered plan is only safe when the execution inventory still satisfies its extracted inputs.
     */
    public boolean canApplyTo(CraftingSimulationState parent) {
        return this.diff.canApplyTo(parent);
    }

    public void commit(ImprovedCraftingCalculation calculation, CraftingSimulationState inventory) {
        if (this.committed) {
            throw new IllegalStateException("Local pattern plan was already committed");
        }
        var previousMarker = calculation.createCalculationMarker();
        try {
            calculation.mergeCalculationDelta(this.calculationDelta);
            this.diff.applyTo(inventory);
            this.committed = true;
        } catch (RuntimeException | Error failure) {
            calculation.restoreCalculationMarker(previousMarker);
            throw failure;
        }
    }
}
