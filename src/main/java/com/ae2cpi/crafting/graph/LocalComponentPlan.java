package com.ae2cpi.crafting.graph;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.crafting.inv.CraftingSimulationDiff;
import com.ae2cpi.crafting.inv.CraftingSimulationState;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectLists;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Frozen transaction for one recursive component that cannot use the native closed-form solver.
 */
public final class LocalComponentPlan {
    private final List<Entry> entries;
    private final KeyCounter boundaryDemands;
    private final CraftingSimulationDiff diff;
    private final ImprovedCraftingCalculation.CalculationDelta delta;
    private boolean committed;

    public LocalComponentPlan(List<Entry> entries, KeyCounter boundaryDemands,
                              CraftingSimulationDiff diff, ImprovedCraftingCalculation.CalculationDelta delta) {
        // Entries are built by the caller and never shared afterwards; a single shallow freeze is enough.
        // Each LocalDisplayFragment is an immutable record already frozen by its compact constructor.
        this.entries = ObjectLists.unmodifiable(new ObjectArrayList<>(entries));
        this.boundaryDemands = copy(boundaryDemands);
        this.diff = diff;
        this.delta = copy(delta);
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

    public List<Entry> entries() {
        return entries;
    }

    public KeyCounter boundaryDemands() {
        return copy(boundaryDemands);
    }

    public boolean canApplyTo(CraftingSimulationState inventory) {
        return diff.canApplyTo(inventory);
    }

    public void commit(ImprovedCraftingCalculation calculation, CraftingSimulationState inventory) {
        if (committed) throw new IllegalStateException("Local component plan was already committed");
        var previousMarker = calculation.createCalculationMarker();
        try {
            calculation.mergeCalculationDelta(delta);
            diff.applyTo(inventory);
            committed = true;
        } catch (RuntimeException | Error failure) {
            calculation.restoreCalculationMarker(previousMarker);
            throw failure;
        }
    }

    public record Entry(int nodeIndex, @Nullable IPatternDetails pattern, long craftTimes,
                        @Nullable LocalDisplayFragment display) {
    }
}
