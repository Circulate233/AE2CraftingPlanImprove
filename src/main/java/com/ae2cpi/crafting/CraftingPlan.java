/*
 * This file is part of Applied Energistics 2.
 * Copyright (c) 2021, TeamAppliedEnergistics, All rights reserved.
 *
 * Applied Energistics 2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Applied Energistics 2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Applied Energistics 2.  If not, see <http://www.gnu.org/licenses/lgpl>.
 */

package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.AEKey;
import java.util.Map;
import java.util.Collections;
import com.google.common.math.LongMath;
import appeng.api.stacks.KeyCounter;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CompletableFuture;

public final class CraftingPlan implements ICraftingPlan, TemporaryProviderPlan {
    private final GenericStack finalOutput;
    private final long bytes;
    private final boolean simulation;
    private final boolean multiplePaths;
    private final KeyCounter usedItems;
    private final KeyCounter emittedItems;
    private final KeyCounter missingItems;
    private long intermediateFinalOutputAmount;
    private boolean circulatesFinalOutput;
    private final Object2LongMap<IPatternDetails> patternTimes;
    private final @Nullable CraftingTreeNode tree;
    private final List<ICraftingProvider> temporaryProviders;
    private CraftingPlanDisplay display;
    private Map<IPatternDetails, KeyCounter> inputAllocations = Map.of();
    private Map<IPatternDetails, KeyCounter> remainderAllocations = Map.of();
    private KeyCounter requiredItems;
    private KeyCounter recursiveReserveTargets = new KeyCounter();
    private List<CraftingDispatchOrder.Batch> dispatchOrder = List.of();
    private boolean executionValidated;
    private final CraftingAttemptMetrics attemptMetrics;

    public CraftingPlan(GenericStack finalOutput, long bytes, boolean simulation, boolean multiplePaths,
                        KeyCounter usedItems, KeyCounter emittedItems, KeyCounter missingItems,
                        long intermediateFinalOutputAmount, Object2LongMap<IPatternDetails> patternTimes,
                        @Nullable CraftingTreeNode tree, List<ICraftingProvider> temporaryProviders,
                        @Nullable CraftingMetadataReplayContext replayContext,
                        CraftingAttemptMetrics attemptMetrics) {
        this(finalOutput, bytes, simulation, multiplePaths, usedItems, emittedItems, missingItems,
            intermediateFinalOutputAmount, patternTimes, tree, temporaryProviders, replayContext, attemptMetrics, false);
    }

    public CraftingPlan(GenericStack finalOutput, long bytes, boolean simulation, boolean multiplePaths,
                        KeyCounter usedItems, KeyCounter emittedItems, KeyCounter missingItems,
                        long intermediateFinalOutputAmount, Object2LongMap<IPatternDetails> patternTimes,
                        @Nullable CraftingTreeNode tree, List<ICraftingProvider> temporaryProviders,
                        @Nullable CraftingMetadataReplayContext replayContext,
                        CraftingAttemptMetrics attemptMetrics, boolean circulatesFinalOutput) {
        this.circulatesFinalOutput = circulatesFinalOutput;
        this.finalOutput = finalOutput;
        this.bytes = bytes;
        this.simulation = simulation || !missingItems.isEmpty();
        this.multiplePaths = multiplePaths;
        this.usedItems = usedItems;
        this.emittedItems = emittedItems;
        this.missingItems = missingItems;
        this.intermediateFinalOutputAmount = intermediateFinalOutputAmount;
        this.patternTimes = patternTimes;
        this.tree = tree;
        this.temporaryProviders = List.copyOf(temporaryProviders);
        this.attemptMetrics = attemptMetrics;
        this.display = new CraftingPlanDisplay(replayContext, attemptMetrics);
    }

    public void captureReserveTargets(ImprovedCraftingCalculation calculation) {
        recursiveReserveTargets = calculation.recursiveReserveTargets();
    }

    boolean executionValidated() {
        return executionValidated;
    }

    void markExecutionValidated() {
        executionValidated = true;
    }

    void useActualAllocationsForDisplay(ImprovedCraftingCalculation calculation) {
        if (!inputAllocations.isEmpty()) display = CraftingPlanDisplay.repaired(this, calculation, attemptMetrics);
    }

    /** Called before publication, after actual grid remainders and repaired craft counts are known. */
    void normalizeFinalOutputLedger(ImprovedCraftingCalculation calculation) {
        boolean consumesFinal = inputAllocations.values().stream().anyMatch(inputs -> inputs.get(finalOutput.what()) > 0);
        for (var pattern : patternTimes.keySet()) {
            // Pseudo outputs follow a different, virtual insertion path.
            if (calculation.isPseudo(pattern)) return;
            for (var input : pattern.getInputs()) {
                for (var candidate : input.getPossibleInputs()) {
                    if (candidate.what().equals(finalOutput.what())) consumesFinal = true;
                }
            }
        }
        if (!consumesFinal) return;
        var key = finalOutput.what();
        long incoming = getFinalOutputCrafted(key, patternTimes);
        for (var remainders : remainderAllocations.values()) incoming = KeyAmounts.add(key, incoming, remainders.get(key));
        incoming = KeyAmounts.add(key, incoming, missingItems.get(key));
        incoming = KeyAmounts.add(key, incoming, emittedItems.get(key));
        intermediateFinalOutputAmount = Math.max(0, incoming - finalOutput.amount());
        circulatesFinalOutput = true;
    }

    void recordRequiredItems(KeyCounter required) {
        this.requiredItems = required;
    }

    void recordDispatchOrder(List<CraftingDispatchOrder.Batch> order) {
        this.dispatchOrder = List.copyOf(order);
    }

    public List<CraftingDispatchOrder.Batch> dispatchOrder() {
        return this.dispatchOrder;
    }

    void recordRemainderAllocations(Map<IPatternDetails, KeyCounter> allocations) {
        this.remainderAllocations = allocations;
    }

    Map<IPatternDetails, KeyCounter> remainderAllocations() {
        return Collections.unmodifiableMap(this.remainderAllocations);
    }

    void recordInputAllocations(Map<IPatternDetails, KeyCounter> allocations) {
        this.inputAllocations = allocations;
    }

    Map<IPatternDetails, KeyCounter> inputAllocations() {
        return this.inputAllocations;
    }

    @Nullable KeyCounter requiredItems() {
        return this.requiredItems;
    }

    KeyCounter recursiveReserveTargets() {
        return this.recursiveReserveTargets;
    }

    CraftingPlan withContents(KeyCounter usedItems, KeyCounter emittedItems, KeyCounter missingItems,
                              Object2LongMap<IPatternDetails> patternTimes, ImprovedCraftingCalculation calculation) {
        // Additional crafts also need storage; retain the original bound when a repair only reduces crafts.
        double additionalBytes = 0;
        for (var entry : patternTimes.object2LongEntrySet()) {
            long added = entry.getLongValue() - this.patternTimes.getLong(entry.getKey());
            if (added <= 0) continue;
            additionalBytes += added;
            for (var input : entry.getKey().getInputs()) {
                if (input.getPossibleInputs().length == 0) continue;
                var first = input.getPossibleInputs()[0];
                additionalBytes += (double) added * first.amount() * input.getMultiplier()
                    / first.what().getType().getAmountPerByte() * 8;
            }
        }
        long repairedBytes = LongMath.saturatedAdd(bytes, (long) Math.ceil(additionalBytes));
        boolean circulates = circulatesFinalOutput || patternTimes.keySet().stream()
            .flatMap(pattern -> java.util.Arrays.stream(pattern.getInputs()))
            .flatMap(input -> java.util.Arrays.stream(input.getPossibleInputs()))
            .anyMatch(input -> input.what().equals(finalOutput.what()));
        long intermediate = patternTimes.equals(this.patternTimes) ? this.intermediateFinalOutputAmount
            : Math.max(0, getFinalOutputCrafted(finalOutput.what(), patternTimes) - finalOutput.amount());
        if (circulates) {
            if (patternTimes.equals(this.patternTimes)) intermediate -= this.missingItems.get(finalOutput.what());
            intermediate = KeyAmounts.add(finalOutput.what(), intermediate, missingItems.get(finalOutput.what()));
        }
        var result = new CraftingPlan(finalOutput, repairedBytes, !missingItems.isEmpty(), multiplePaths,
            usedItems, emittedItems, missingItems, intermediate, patternTimes, null, temporaryProviders,
            null, attemptMetrics, circulates);
        result.display = CraftingPlanDisplay.repaired(result, calculation, attemptMetrics);
        // Later alternative attempts may have different cycle reserves. Keep the policy of this plan's attempt.
        result.recursiveReserveTargets = this.recursiveReserveTargets;
        if (patternTimes.equals(this.patternTimes)) {
            result.inputAllocations = this.inputAllocations;
            result.remainderAllocations = this.remainderAllocations;
        }
        return result;
    }

    /**
     * How much of the final output the crafts make. What they make beyond the request first returns to the CPU, for
     * the crafts that take it.
     */
    private static long getFinalOutputCrafted(AEKey finalOutput, Object2LongMap<IPatternDetails> patternTimes) {
        long crafted = 0;
        for (var entry : patternTimes.object2LongEntrySet()) {
            for (var output : entry.getKey().getOutputs()) {
                if (finalOutput.matches(output)) {
                    crafted = KeyAmounts.add(finalOutput, crafted,
                        KeyAmounts.multiply(finalOutput, entry.getLongValue(), output.amount()));
                }
            }
        }
        return crafted;
    }

    public GenericStack finalOutput() {
        return finalOutput;
    }

    public long bytes() {
        return bytes;
    }

    public boolean simulation() {
        return simulation;
    }

    public boolean multiplePaths() {
        return multiplePaths;
    }

    public KeyCounter usedItems() {
        return usedItems;
    }

    public KeyCounter emittedItems() {
        return emittedItems;
    }

    public KeyCounter missingItems() {
        return missingItems;
    }

    public long intermediateFinalOutputAmount() {
        return intermediateFinalOutputAmount;
    }

    /** Incoming final-key seeds enter through the same CPU insertion path as crafted outputs. */
    public long intermediateForSubmission(long waitingForFinalInput) {
        return circulatesFinalOutput
            ? KeyAmounts.add(finalOutput.what(), intermediateFinalOutputAmount - missingItems.get(finalOutput.what()),
                waitingForFinalInput)
            : intermediateFinalOutputAmount;
    }

    public Object2LongMap<IPatternDetails> patternTimes() {
        return patternTimes;
    }

    public CompletableFuture<CraftingPlanMetadata> requestMetadata() {
        return display.requestMetadata();
    }

    @Override
    public List<ICraftingProvider> ae2cpi$temporaryProviders() {
        return temporaryProviders;
    }

}
