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
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.util.ListTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Map;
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
    private KeyCounter dispatchExtra = new KeyCounter();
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

    CraftingPlan finishTemporary(TemporaryCraftingRoot root) {
        if (patternTimes.getLong(root) != 1 || missingItems.get(finalOutput.what()) != 0) {
            throw new IllegalStateException("Temporary crafting must deliver its materials exactly once");
        }
        var placeholder = root.placeholder();
        var output = placeholder.getPrimaryOutput();
        var tasks = new Object2LongLinkedOpenHashMap<IPatternDetails>(patternTimes.size());
        for (var entry : Object2LongMaps.fastIterable(patternTimes)) {
            if (entry.getKey() != root) tasks.put(entry.getKey(), entry.getLongValue());
        }
        long intermediate = getFinalOutputCrafted(output.what(), tasks);
        tasks.put(placeholder, 1);
        var result = new CraftingPlan(output, bytes, simulation, multiplePaths, usedItems, emittedItems, missingItems,
            intermediate, tasks, null, temporaryProviders, null, attemptMetrics);
        result.display = display;
        result.display.setTemporaryRoot(root);
        result.recordDispatchOrder(root.replaceInOrder(dispatchOrder), dispatchExtra);
        result.recursiveReserveTargets = recursiveReserveTargets;
        result.executionValidated = executionValidated;
        ImprovedCraftingCalculation.validateAmounts(result);
        return result;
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

    /**
     * How much of the final output the crafts make. What they make beyond the request first returns to the CPU, for
     * the crafts that take it.
     */
    private static long getFinalOutputCrafted(AEKey finalOutput, Object2LongMap<IPatternDetails> patternTimes) {
        long crafted = 0;
        for (var entry : Object2LongMaps.fastIterable(patternTimes)) {
            var outputList = ListTraversal.randomAccess(entry.getKey().getOutputs());
            Object[] outputElements = ListTraversal.elements(outputList);
            for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                var output = ListTraversal.get(outputList, outputElements, outputIndex);
                if (finalOutput.matches(output)) {
                    crafted = KeyAmounts.add(finalOutput, crafted,
                        KeyAmounts.multiply(finalOutput, entry.getLongValue(), output.amount()));
                }
            }
        }
        return crafted;
    }

    void recordRequiredItems(KeyCounter required) {
        this.requiredItems = required;
    }

    /** Called before publication, after actual grid remainders and repaired craft counts are known. */
    void normalizeFinalOutputLedger(ImprovedCraftingCalculation calculation) {
        boolean consumesFinal = false;
        for (var inputs : inputAllocations.values())
            if (inputs.get(finalOutput.what()) > 0) {
                consumesFinal = true;
                break;
            }
        for (var pattern : patternTimes.keySet()) {
            // Pseudo outputs follow a different, virtual insertion path.
            if (calculation.isPseudo(pattern)) return;
            for (var input : pattern.getInputs()) {
                for (var candidate : input.getPossibleInputs()) {
                    if (candidate.what().equals(finalOutput.what())) {
                        consumesFinal = true;
                        break;
                    }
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

    void recordDispatchOrder(List<CraftingDispatchOrder.Batch> order) {
        this.dispatchOrder = order instanceof CraftingExecutionCache.EncodedOrder ? order : List.copyOf(order);
        this.dispatchExtra = new KeyCounter();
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

    void recordDispatchOrder(List<CraftingDispatchOrder.Batch> order, KeyCounter extra) {
        recordDispatchOrder(order);
        KeyCounterOps.addAll(this.dispatchExtra, extra);
    }

    CraftingPlan withContents(KeyCounter usedItems, KeyCounter emittedItems, KeyCounter missingItems,
                              Object2LongMap<IPatternDetails> patternTimes, ImprovedCraftingCalculation calculation) {
        // Additional crafts also need storage; retain the original bound when a repair only reduces crafts.
        double additionalBytes = 0;
        for (var entry : Object2LongMaps.fastIterable(patternTimes)) {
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
        boolean circulates = circulatesFinalOutput;
        if (!circulates) {
            outer:
            for (var pattern : patternTimes.keySet()) {
                for (var input : pattern.getInputs())
                    for (var candidate : input.getPossibleInputs()) {
                        if (candidate.what().equals(finalOutput.what())) {
                            circulates = true;
                            break outer;
                        }
                    }
            }
        }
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
            if (!this.dispatchOrder.isEmpty()) {
                var before = new KeyCounter();
                var counterList = ListTraversal.randomAccess(List.of(this.usedItems, this.emittedItems, this.missingItems, this.dispatchExtra));
                Object[] counterElements = ListTraversal.elements(counterList);
                for (int counterIndex = 0, counterCount = counterList.size(); counterIndex < counterCount; counterIndex++) {
                    var counter = ListTraversal.get(counterList, counterElements, counterIndex);
                    KeyCounterOps.addAll(before, counter);
                }
                var after = new KeyCounter();
                var counterList2 = ListTraversal.randomAccess(List.of(usedItems, emittedItems, missingItems));
                Object[] counterElements2 = ListTraversal.elements(counterList2);
                for (int counterIndex2 = 0, counterCount2 = counterList2.size(); counterIndex2 < counterCount2; counterIndex2++) {
                    var counter = ListTraversal.get(counterList2, counterElements2, counterIndex2);
                    KeyCounterOps.addAll(after, counter);
                }
                boolean covered = true;
                for (var entryIterator = KeyCounterOps.fastIterator(before); entryIterator.hasNext(); ) {
                    var entry = entryIterator.next();
                    if (after.get(entry.getKey()) < entry.getLongValue()) {
                        covered = false;
                        break;
                    }
                }
                if (covered) result.recordDispatchOrder(this.dispatchOrder);
            }
        }
        return result;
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
