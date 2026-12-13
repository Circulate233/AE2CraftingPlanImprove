/*
 * This file is part of Applied Energistics 2.
 * Copyright (c) 2013 - 2014, AlgorithmX2, All rights reserved.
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

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.execution.InputTemplate;
import com.ae2cpi.crafting.inv.ChildCraftingSimulationState;
import com.ae2cpi.crafting.inv.CraftingSimulationState;
import com.ae2cpi.crafting.inv.ICraftingInventory;
import com.ae2cpi.util.ListTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * A crafting tree node is what represents a single requested stack in the crafting process. It can either be the
 * top-level requested stack (slot is then -1, parent is null), or a stack used in a pattern (slot is then the position
 * of this stack in the pattern, parent is the parent node).
 */
public class CraftingTreeNode {

    /**
     * what input this node is for. Null for the top-level node.
     */
    @Nullable
    final IPatternDetails.IInput parentInput;
    private final ImprovedCraftingCalculation job;
    // parent node.
    private final CraftingTreeProcess parent;
    private final Level level;
    /**
     * "Template" of the item this node is making. For top-level node: the count is always 1. For child nodes: the count
     * is that of the template of the corresponding input.
     */
    private final AEKey what;
    private final long amount;
    private final boolean canEmit;
    /**
     * The patterns that can make this node. Null if they haven't been computed yet.
     */
    private ObjectArrayList<CraftingTreeProcess> nodes = null;
    private @Nullable String invalidInput;
    private Boolean selfReturningRemainderInput;
    private CraftingTreeProcess remainderRequestOwner;
    private int remainderRequestSlot = -1;
    private boolean remainderRequestIncludesSiblingInputs;
    private boolean recursiveDisplayNodesInitialized;

    public CraftingTreeNode(ImprovedCraftingCalculation job, AEKey what, long amount,
                            CraftingTreeProcess par, int slot) {
        this.parent = par;
        this.parentInput = slot == -1 ? null : par.details.getInputs()[slot];
        this.level = job.getLevel();
        this.job = job;
        this.what = findCraftedStack(what);
        this.amount = amount;

        this.canEmit = job.canEmitFor(what);
    }

    private static long divideCeil(long dividend, long divisor) {
        long quotient = dividend / divisor;
        if (dividend % divisor == 0) {
            return quotient;
        }
        return quotient + 1;
    }

    private AEKey findCraftedStack(AEKey wat) {
        if (job.canEmitFor(wat)) {
            return wat; // if we can emit for something, use that.
        }

        var patterns = this.job.getCraftingFor(wat);

        if (patterns.isEmpty() && parentInput != null) {
            // No pattern for the exact encoded input. Try to find a pattern for a substitute ingredient. ;)
            long acceptableAmount = parentInput.getPossibleInputs()[0].amount();

            for (var possibleInput : parentInput.getPossibleInputs()) {
                if (possibleInput.amount() != acceptableAmount) {
                    // Skip if the amounts don't match (don't want to replace 1000 water by 1000 buckets for example).
                    continue;
                }

                var fuzzy = job.getFuzzyCraftable(possibleInput.what(),
                    fuzzyCandidate -> this.parentInput.isValid(fuzzyCandidate, level));

                if (fuzzy != null) {
                    return fuzzy;
                }
            }
        }

        return wat;
    }

    private void buildChildPatterns() {
        // Sanity check: this should never be called if this is emitable
        if (this.canEmit) {
            throw new IllegalStateException("Internal AE2 error: this node is emitable, it shouldn't use patterns!");
        }

        if (this.nodes == null) {
            boolean trackPerformance = this.job.isPerformanceTrackingEnabled();
            long start = trackPerformance ? System.nanoTime() : 0;
            this.nodes = new ObjectArrayList<>();

            var patterns = this.job.getCraftingFor(this.what);
            var patternsList = ListTraversal.randomAccess(patterns);
            Object[] patternsElements = ListTraversal.elements(patternsList);
            int patternsSize = patternsList.size();
            for (int i = 0, size = patternsSize; i < size; i++) {
                var details = ListTraversal.get(patternsList, patternsElements, i);
                if (this.parent == null || this.parent.notRecursive(details)) {
                    int emptySlot = CraftingTreeProcess.emptyInputSlot(details);
                    if (emptySlot >= 0) {
                        if (invalidInput == null) invalidInput = "inputSlot=" + emptySlot + ", pattern=" + details;
                        continue;
                    }
                    this.nodes.add(new CraftingTreeProcess(job, details, this));
                }
            }
            if (trackPerformance) {
                this.job.recordPerformanceCount("patterns-for-" + this.what, this.nodes.size());
                this.job.recordPerformanceStage("build-child-patterns " + this.what, System.nanoTime() - start);
            }
        }
    }

    /**
     * Return true if adding this pattern as a child would not cause recursion.
     */
    @SuppressWarnings("unused")
    boolean notRecursive(IPatternDetails details) {
        return true;
    }

    /**
     * Request items. Will always succeed or throw an exception.
     *
     * @param inv             Current simulated inventory.
     * @param requestedAmount How many items. The raw amount for top-level requests, or the number of inputs for
     *                        requests that have a parent.
     * @param containerItems  A list where produced container items are written if it's not null.
     * @throws CraftBranchFailure If the request failed.
     */
    void request(CraftingSimulationState inv, long requestedAmount,
                 @Nullable KeyCounter containerItems)
        throws CraftBranchFailure, InterruptedException {
        this.job.handlePausing();

        long totalRequestedItems = getTotalRequestedItems(requestedAmount);
        if (this.job.interceptLocalBoundaryRequest(this.what, totalRequestedItems, inv)) {
            return;
        }

        if (this.job.isRequesting(this.what)) {
            if (this.job.resolveRecursiveRequest(this.what, inv, totalRequestedItems)) {
                this.job.addRecursiveDisplayRequest(this, totalRequestedItems);
                if (this.what.equals(this.job.getOutput())) {
                    var currentRequest = this.job.getCurrentRequestKey();
                    if (currentRequest != null) {
                        this.job.addRecursiveFinalOutputInput(currentRequest);
                    }
                    this.job.addRecursiveIntermediateFinalOutput(totalRequestedItems);
                }
                return;
            }
            if (this.job.cycleHasNetOutput(this.what) && this.job.canUseMissingItems()) {
                job.reportMissingRecursiveRequest(this.what, totalRequestedItems);
                return;
            }
            if (this.job.canUseMissingItems()) {
                throw new CraftBranchFailure(this.what, totalRequestedItems,
                    CraftBranchFailure.NO_NET_OUTPUT);
            }
            throw new CraftBranchFailure(this.what, totalRequestedItems);
        }

        this.job.pushRequest(this.what);
        try {
            requestInner(inv, requestedAmount, containerItems);
        } finally {
            this.job.popRequest();
        }
    }

    private void requestInner(CraftingSimulationState inv, long requestedAmount,
                              @Nullable KeyCounter containerItems)
        throws CraftBranchFailure, InterruptedException {
        if (!job.isMemoRecording()) {
            requestUncached(inv, requestedAmount, containerItems);
            return;
        }
        var key = new ImprovedCraftingCalculation.MemoKey(job.getOutput(), what, parentInput, amount,
            canUsePseudoInputs(), isTopLevelRequestedOutput());
        var cached = job.getMemoResult(key);
        if (cached != null && cached.isApplicable(inv, requestedAmount)) {
            cached.diff().applyTo(inv);
            if (containerItems != null) containerItems.addAll(cached.containers());
            return;
        }

        // Isolate the transaction so a returned catalyst still contributes its peak extraction.
        var child = new ChildCraftingSimulationState(inv);
        child.recordInventoryReads();
        var containers = new KeyCounter();
        long effects = job.memoSideEffects();
        requestUncached(child, requestedAmount, containers);
        var diff = child.freezeDiff();
        diff.applyTo(inv);
        if (containerItems != null) containerItems.addAll(containers);
        if (effects == job.memoSideEffects()) {
            job.putMemoResult(key, new ImprovedCraftingCalculation.MemoResult(diff, child.inventoryReads(),
                containers, requestedAmount));
        }
    }

    private void requestUncached(CraftingSimulationState inv, long requestedAmount,
                                 @Nullable KeyCounter containerItems) throws CraftBranchFailure, InterruptedException {
        inv.addStackBytes(what, amount, requestedAmount);

        /*
         * 1) COLLECT ITEMS FROM THE INVENTORY
         */
        if (!isTopLevelRequestedOutput()) {
            // Templates: must copy before using!
            var templates = getValidItemTemplates(inv);
            var templatesList = ListTraversal.randomAccess(templates);
            Object[] templatesElements = ListTraversal.elements(templatesList);
            int templatesSize = templatesList.size();
            for (int i = 0, size = templatesSize; i < size; i++) {
                var template = ListTraversal.get(templatesList, templatesElements, i);
                long extracted = CraftingCpuTemplates.extractTemplates(inv, template, requestedAmount);

                if (extracted > 0) {
                    requestedAmount -= extracted;
                    addContainerItems(template.key(), extracted, containerItems);
                    this.job.addIntermediateFinalOutputInput(template.key(),
                        KeyAmounts.multiply(template.key(), extracted, template.amount()));

                    if (requestedAmount == 0) {
                        return;
                    }
                }
            }

            if (requestedAmount > 0 && canUsePseudoInputs()) {
                templates = getValidItemTemplates(inv);
                var templatesList2 = ListTraversal.randomAccess(templates);
                Object[] templatesElements2 = ListTraversal.elements(templatesList2);
                int templatesSize2 = templatesList2.size();
                for (int i = 0, size = templatesSize2; i < size; i++) {
                    var template = ListTraversal.get(templatesList2, templatesElements2, i);
                    long extracted = extractPseudoTemplates(inv, template, requestedAmount);
                    if (extracted <= 0) {
                        continue;
                    }

                    requestedAmount -= extracted;
                    addContainerItems(template.key(), extracted, containerItems);

                    if (requestedAmount == 0) {
                        return;
                    }
                }
            }
        }

        addContainerItems(what, requestedAmount, containerItems);

        /*
         * 2) EMITABLE ITEMS
         */
        if (this.canEmit) {
            inv.emitItems(this.what, getTotalRequestedItems(requestedAmount));
            return;
        }

        /*
         * 3) USE PATTERNS
         */
        buildChildPatterns();
        long totalRequestedItems = getTotalRequestedItems(requestedAmount);
        if (!this.nodes.isEmpty()) {
            if (this.job.isLocalUnitMode() && this.job.canUseMissingItems() && this.nodes.size() == 1
                && this.nodes.getFirst().canPlanFixedBatch()) {
                // Fixed nodes inside a compatibility SCC still use bulk arithmetic. There is no recipe choice
                // or returned-input lifetime to discover by recursively probing the same subtree first.
                this.job.recordLocalFixedBatch();
                requestMissingBranches(inv, totalRequestedItems);
                return;
            }
            var nodesList = this.nodes;
            Object[] nodesElements = nodesList.elements();
            int nodesSize = nodesList.size();
            for (int i = 0, size = nodesSize; i < size; i++) {
                var pro = (((CraftingTreeProcess) nodesElements[i]));
                totalRequestedItems = requestCraftingBranch(inv, pro, totalRequestedItems);
                if (totalRequestedItems <= 0) break;
            }
            if (totalRequestedItems <= 0) return;
        }

        if (totalRequestedItems > 0 && this.job.canUseMissingItems() && !this.nodes.isEmpty()) {
            requestMissingBranches(inv, totalRequestedItems);
            return;
        }

        if (totalRequestedItems > 0) {
            if (this.job.canUseMissingItems()) {
                if (invalidInput != null) {
                    job.unavailable(this.what, totalRequestedItems,
                        CraftBranchFailure.diagnosed(this.what, totalRequestedItems, "no input candidate", invalidInput));
                } else {
                    job.addMissing(this.what, totalRequestedItems);
                }
            } else {
                throw new CraftBranchFailure(this.what, totalRequestedItems);
            }
        }
    }

    private void requestMissingBranches(CraftingSimulationState inv, long totalRequestedItems)
        throws CraftBranchFailure, InterruptedException {
        CraftBranchFailure rejection = null;
        Object[] processes = this.nodes.elements();
        for (int i = 0, size = this.nodes.size(); i < size; i++) {
            var pro = (CraftingTreeProcess) processes[i];
            if (pro.getInputCount(this.what) >= pro.getOutputCount(this.what)) {
                continue;
            }
            var craftedPerPattern = getEffectiveOutputCount(pro);
            var recursiveBatch = this.job.getRecursivePatternBatch(pro.details, this.what);
            while (totalRequestedItems > 0) {
                long times = getRequestedPatternTimes(inv, pro, totalRequestedItems, craftedPerPattern, recursiveBatch);
                long available;
                try {
                    available = requestMissingBranch(inv, pro, times, totalRequestedItems);
                } catch (CraftBranchFailure failure) {
                    // A failed producer does not disqualify its siblings. A back edge belongs to the
                    // ancestor it revisits, otherwise the cycle could consume its own "missing" output.
                    if (rejection == null || failure.isNonProductiveCycle()) rejection = failure;
                    break;
                }
                if (available == 0) break;
                totalRequestedItems -= available;
                if (totalRequestedItems == 0) return;
            }
        }
        if (rejection != null && rejection.isNonProductiveCycle() && !rejection.what().equals(this.what))
            throw rejection;
        job.unavailable(this.what, totalRequestedItems, rejection);
    }

    private long requestMissingBranch(CraftingSimulationState inv, CraftingTreeProcess pro, long times, long wanted)
        throws CraftBranchFailure, InterruptedException {
        var marker = this.job.createCalculationMarker();
        var child = new ChildCraftingSimulationState(inv);
        try {
            if (this.job.isPerformanceTrackingEnabled()) {
                this.job.runTimedCrafting("request-missing-branch " + this.what, () -> pro.request(child, times));
            } else {
                pro.request(child, times);
            }
        } catch (CraftBranchFailure failure) {
            this.job.restoreCalculationMarker(marker);
            throw failure;
        }
        long available = extractCraftedBranchOutput(child, pro.batchesAssemblerStates()
            ? Math.min(wanted, pro.producedForRequest(times)) : wanted);
        if (available == 0) {
            this.job.restoreCalculationMarker(marker);
            return 0;
        }
        child.applyDiff(inv);
        pro.addTreeRequestTimes(times);
        return available;
    }

    long extractAvailableForCrafting(CraftingSimulationState inv, long maxAmount)
        throws InterruptedException {
        this.job.handlePausing();

        if (this.job.interceptLocalBoundaryAvailability(this.what)) {
            if (!this.canEmit && this.job.getCraftingFor(this.what).isEmpty()) {
                long available = 0;
                var templateList = ListTraversal.randomAccess(getValidItemTemplates(inv));
                Object[] templateElements = ListTraversal.elements(templateList);
                for (int templateIndex = 0, templateCount = templateList.size(); templateIndex < templateCount; templateIndex++) {
                    var template = ListTraversal.get(templateList, templateElements, templateIndex);
                    available = LongMath.saturatedAdd(available,
                        CraftingCpuTemplates.extractTemplates(inv, template, maxAmount - available));
                    if (available >= maxAmount) break;
                }
                return available;
            }
            return maxAmount;
        }

        if (this.job.isCheckingAvailability(this.what)) {
            return 0;
        }

        this.job.pushAvailabilityCheck(this.what);
        try {
            return extractAvailableForCraftingInner(inv, maxAmount);
        } finally {
            this.job.popAvailabilityCheck();
        }
    }

    private long requestCraftingBranch(CraftingSimulationState inv, CraftingTreeProcess pro, long totalRequestedItems)
        throws InterruptedException {
        if (!pro.possible || totalRequestedItems <= 0) {
            return totalRequestedItems;
        }

        var craftedPerPattern = getEffectiveOutputCount(pro);
        while (totalRequestedItems > 0) {
            var recursiveBatch = this.job.getRecursivePatternBatch(pro.details, this.what);
            long requestedTimes = getRequestedPatternTimes(inv, pro, totalRequestedItems, craftedPerPattern, recursiveBatch);
            long times;
            if (this.job.isPerformanceTrackingEnabled()) {
                times = this.job.timed("max-craftable " + this.what,
                    () -> pro.getMaximumCraftableTimes(inv, requestedTimes));
            } else {
                times = pro.getMaximumCraftableTimes(inv, requestedTimes);
            }
            if (times <= 0) {
                pro.possible = false;
                return totalRequestedItems;
            }

            long available;
            long missingSeedAmount = pro.getReusablePreviewRecursiveMissingSeedAmount(this.what);
            if (missingSeedAmount > 0) {
                long usedMissingSeed = Math.min(totalRequestedItems, missingSeedAmount);
                pro.applyReusablePreviewRecursiveMissingSeedsOnly();
                totalRequestedItems -= usedMissingSeed;
                if (totalRequestedItems <= 0) {
                    return 0;
                }
                continue;
            } else if (pro.applyReusablePreview(inv, times)) {
                pro.addTreeRequestTimes(times);
                available = extractCraftedBranchOutput(inv, totalRequestedItems);
            } else {
                final ChildCraftingSimulationState child = new ChildCraftingSimulationState(inv);
                long intermediateFinalOutputMarker = this.job.getIntermediateFinalOutputMarker();
                try {
                    this.job.pushMissingSuppression();
                    if (this.job.isPerformanceTrackingEnabled()) {
                        this.job.runTimedCrafting("request-branch " + this.what, () -> pro.request(child, times));
                    } else {
                        pro.request(child, times);
                    }
                    pro.addTreeRequestTimes(times);
                } catch (CraftBranchFailure failure) {
                    this.job.restoreIntermediateFinalOutputMarker(intermediateFinalOutputMarker);
                    pro.possible = false;
                    return totalRequestedItems;
                } finally {
                    this.job.popMissingSuppression();
                }

                available = extractCraftedBranchOutput(child, pro.batchesAssemblerStates()
                    ? Math.min(totalRequestedItems, pro.producedForRequest(times)) : totalRequestedItems);
                if (craftedPerPattern > 0) {
                    available = Math.min(available, KeyAmounts.multiply(this.what, craftedPerPattern, times));
                }
                if (available > 0) {
                    child.applyDiff(inv);
                } else {
                    this.job.restoreIntermediateFinalOutputMarker(intermediateFinalOutputMarker);
                }
            }

            if (available <= 0) {
                pro.possible = false;
                return totalRequestedItems;
            }

            totalRequestedItems -= available;

            if (!pro.limitsQuantity() && !pro.batchesAssemblerStates()) {
                return totalRequestedItems;
            }
        }
        return totalRequestedItems;
    }

    // Only item stacks are supported.
    private void addContainerItems(AEKey template, long multiplier,
                                   @Nullable KeyCounter outputList) {
        if (outputList != null && this.parentInput != null) {
            var containerItem = parentInput.getRemainingKey(template);
            if (containerItem != null) {
                KeyAmounts.addTo(outputList, containerItem, multiplier);
            }
        }
    }

    private long extractAvailableForCraftingInner(CraftingSimulationState inv, long maxAmount)
        throws InterruptedException {
        if (this.what.equals(this.job.getOutput()) && this.job.isRequesting(this.what)
            && !this.job.cycleHasNetOutput(this.what)) return 0;
        long available = 0;

        if (!isTopLevelRequestedOutput()) {
            var intermediateFinalOutputMarker = this.job.getIntermediateFinalOutputMarker();
            var templates = getValidItemTemplates(inv);
            var templatesList3 = ListTraversal.randomAccess(templates);
            Object[] templatesElements3 = ListTraversal.elements(templatesList3);
            int templatesSize3 = templatesList3.size();
            for (int i = 0, size = templatesSize3; i < size; i++) {
                var template = ListTraversal.get(templatesList3, templatesElements3, i);
                long extracted = CraftingCpuTemplates.extractTemplates(inv, template, maxAmount - available);
                available = LongMath.saturatedAdd(available, extracted);
                this.job.addIntermediateFinalOutputInput(template.key(),
                    KeyAmounts.multiply(template.key(), extracted, template.amount()));
                if (available >= maxAmount) {
                    return maxAmount;
                }
            }
            if (available < maxAmount && canUsePseudoInputs()) {
                templates = getValidItemTemplates(inv);
                var templatesList4 = ListTraversal.randomAccess(templates);
                Object[] templatesElements4 = ListTraversal.elements(templatesList4);
                int templatesSize4 = templatesList4.size();
                for (int i = 0, size = templatesSize4; i < size; i++) {
                    var template = ListTraversal.get(templatesList4, templatesElements4, i);
                    long extracted = extractPseudoTemplates(inv, template, maxAmount - available);
                    available = LongMath.saturatedAdd(available, extracted);
                    if (available >= maxAmount) {
                        return maxAmount;
                    }
                }
            }
            if (available == 0) {
                this.job.restoreIntermediateFinalOutputMarker(intermediateFinalOutputMarker);
            }
        }

        if (this.job.isRequesting(this.what)) {
            if (this.job.canResolveRecursiveRequest(this.what, inv, getTotalRequestedItems(available))) {
                long remainingAmount = maxAmount - available;
                if (remainingAmount > 0) {
                    this.job.addRecursiveDisplayRequest(this, getTotalRequestedItems(maxAmount));
                    inv.insert(this.what, getTotalRequestedItems(remainingAmount), Actionable.MODULATE);
                    if (this.what.equals(this.job.getOutput())) {
                        var currentRequest = this.job.getCurrentRequestKey();
                        if (currentRequest != null) {
                            this.job.addRecursiveFinalOutputInput(currentRequest);
                        }
                        this.job.addRecursiveIntermediateFinalOutput(getTotalRequestedItems(remainingAmount));
                    }
                }
                return maxAmount;
            }
            return available;
        }

        if (this.canEmit) {
            inv.emitItems(what, getTotalRequestedItems(maxAmount - available));
            return maxAmount;
        }

        buildChildPatterns();
        long totalRequestedItems = getTotalRequestedItems(maxAmount - available);
        var nodesList3 = this.nodes;
        Object[] nodesElements3 = nodesList3.elements();
        int nodesSize3 = nodesList3.size();
        for (int i = 0, size = nodesSize3; i < size; i++) {
            var pro = (((CraftingTreeProcess) nodesElements3[i]));
            if (!pro.possible || totalRequestedItems <= 0) {
                continue;
            }
            long craftedPerPattern = getEffectiveOutputCount(pro);
            var recursiveBatch = this.job.getRecursivePatternBatch(pro.details, this.what);
            long requestedTimes = getRequestedPatternTimes(inv, pro, totalRequestedItems, craftedPerPattern, recursiveBatch);
            long times;
            if (this.job.isPerformanceTrackingEnabled()) {
                times = this.job.timed("max-craftable-for-input " + this.what,
                    () -> pro.getMaximumCraftableTimes(inv, requestedTimes));
            } else {
                times = pro.getMaximumCraftableTimes(inv, requestedTimes);
            }
            if (times <= 0) {
                continue;
            }
            long missingSeedAmount = pro.getReusablePreviewRecursiveMissingSeedAmount(this.what);
            if (missingSeedAmount > 0) {
                long usedMissingSeed = Math.min(totalRequestedItems, missingSeedAmount);
                pro.applyReusablePreviewRecursiveMissingSeedsOnly();
                totalRequestedItems -= usedMissingSeed;
                available = LongMath.saturatedAdd(available, usedMissingSeed / this.amount);
                if (totalRequestedItems <= 0) {
                    break;
                }
                continue;
            }
            if (pro.applyReusablePreview(inv, times)) {
                pro.addTreeRequestTimes(times);
            } else {
                try {
                    this.job.pushMissingSuppression();
                    if (this.job.isPerformanceTrackingEnabled()) {
                        this.job.runTimedCrafting("request-input-branch " + this.what,
                            () -> pro.request(inv, times));
                    } else {
                        pro.request(inv, times);
                    }
                    pro.addTreeRequestTimes(times);
                } catch (CraftBranchFailure ignored) {
                    continue;
                } finally {
                    this.job.popMissingSuppression();
                }
            }
            long produced = extractCraftedBranchOutput(inv, pro.batchesAssemblerStates()
                ? Math.min(totalRequestedItems, pro.producedForRequest(times)) : totalRequestedItems);
            if (produced > 0) {
                totalRequestedItems -= produced;
                available = LongMath.saturatedAdd(available, produced / this.amount);
            }
        }

        return Math.min(maxAmount, available);
    }

    private boolean canUsePseudoInputs() {
        return this.parent != null && this.job.isPseudo(this.parent.details);
    }

    /**
     * Get all stack templates that can be used for this node.
     *
     * @param inv Crafting inventory, used for fuzzy matching.
     */
    private List<InputTemplate> getValidItemTemplates(ICraftingInventory inv) {
        if (this.parentInput == null)
            return List.of(new InputTemplate(what, 1));
        if (this.job.isPerformanceTrackingEnabled()) {
            long start = System.nanoTime();
            var templates = this.job.collectValidTemplates(
                CraftingCpuTemplates.getValidItemTemplates(inv, this.parentInput, level));
            this.job.recordPerformanceStage("fuzzy-templates " + this.what, System.nanoTime() - start);
            return templates;
        }
        return this.job.collectValidTemplates(CraftingCpuTemplates.getValidItemTemplates(inv, this.parentInput, level));
    }

    private long extractCraftedBranchOutput(CraftingSimulationState inv, long amount) {
        long extracted = inv.extract(this.what, amount, Actionable.MODULATE);
        if (extracted >= amount) {
            return extracted;
        }
        return LongMath.saturatedAdd(extracted, inv.extractPseudo(this.what, amount - extracted, Actionable.MODULATE));
    }

    private long getEffectiveOutputCount(CraftingTreeProcess pro) {
        if (usesFinalOutputAsIntermediateInput(pro)) {
            return pro.getOutputCount(this.what);
        }
        if (pro.hasReturnedPrimaryOutput(this.what)) return pro.getEffectiveOutputCount(this.what);
        long recursiveNetOutput = this.job.getCycleNetOutput(this.what);
        if (recursiveNetOutput > 0) {
            return recursiveNetOutput;
        }
        var recursiveBatch = this.job.getRecursivePatternBatch(pro.details, this.what);
        if (recursiveBatch.netOutput() > 0) {
            return recursiveBatch.netOutput();
        }
        long expandedPatternNetOutput = this.job.getExpandedPatternNetOutput(pro.details, this.what);
        if (expandedPatternNetOutput > 0) {
            return expandedPatternNetOutput;
        }
        return pro.getEffectiveOutputCount(this.what);
    }

    private boolean usesFinalOutputAsIntermediateInput(CraftingTreeProcess pro) {
        return !this.what.equals(this.job.getOutput()) && pro.getInputCount(this.job.getOutput()) > 0;
    }

    private long extractPseudoTemplates(CraftingSimulationState inv, InputTemplate template, long multiplier) {
        long maxTotal = KeyAmounts.multiply(template.key(), template.amount(), multiplier);
        long extracted = inv.extractPseudo(template.key(), maxTotal, Actionable.SIMULATE);
        if (extracted == 0) {
            return 0;
        }

        multiplier = extracted / template.amount();
        maxTotal = KeyAmounts.multiply(template.key(), template.amount(), multiplier);
        if (maxTotal == 0) {
            return 0;
        }

        extracted = inv.extractPseudo(template.key(), maxTotal, Actionable.MODULATE);
        if (extracted == 0 || extracted != maxTotal) {
            throw new IllegalStateException("Failed to correctly extract pseudo templates. Invalid simulation!");
        }
        return multiplier;
    }

    private long getRequestedPatternTimes(CraftingSimulationState inventory, CraftingTreeProcess pro,
                                          long totalRequestedItems, long craftedPerPattern,
                                          ImprovedCraftingCalculation.RecursivePatternBatch recursiveBatch) {
        long times;
        if (pro.limitsQuantity()) {
            times = 1;
        } else if (usesFinalOutputAsIntermediateInput(pro)) {
            times = divideCeil(totalRequestedItems, craftedPerPattern);
        } else {
            boolean returnedAsOutput = pro.hasReturnedPrimaryOutput(this.what);
            long netOutput = !returnedAsOutput && recursiveBatch.netOutput() > 0
                ? recursiveBatch.netOutput() : craftedPerPattern;
            long rootTimes = returnedAsOutput ? 1 : Math.max(1, recursiveBatch.rootTimes());
            times = KeyAmounts.multiply(this.what, divideCeil(totalRequestedItems, netOutput), rootTimes);
        }
        return pro.getTimesRequiredForSiblingRemainders(this, inventory, totalRequestedItems, times);
    }

    CraftingTreeProcess getParentProcess() {
        return remainderRequestOwner != null ? remainderRequestOwner : parent;
    }

    int getParentSlot() {
        return remainderRequestSlot;
    }

    boolean remainderRequestIncludesSiblingInputs() {
        return remainderRequestIncludesSiblingInputs;
    }

    void setRemainderRequestContext(CraftingTreeProcess owner, int slot, boolean includesSiblingInputs) {
        remainderRequestOwner = owner;
        remainderRequestSlot = slot;
        remainderRequestIncludesSiblingInputs = includesSiblingInputs;
    }

    int getDepth() {
        int depth = 1;
        if (this.nodes != null) {
            var nodesList4 = this.nodes;
            Object[] nodesElements4 = nodesList4.elements();
            int nodesSize4 = nodesList4.size();
            for (int i = 0, size = nodesSize4; i < size; i++) {
                var pro = (((CraftingTreeProcess) nodesElements4[i]));
                depth = Math.max(depth, 1 + pro.getDepth());
            }
        }
        return depth;
    }

    long getNodeCount() {
        long tot = 1;
        if (this.nodes != null) {
            var nodesList5 = this.nodes;
            Object[] nodesElements5 = nodesList5.elements();
            int nodesSize5 = nodesList5.size();
            for (int i = 0, size = nodesSize5; i < size; i++) {
                var pro = (((CraftingTreeProcess) nodesElements5[i]));
                tot = LongMath.saturatedAdd(tot, pro.getNodeCount());
            }
        }
        return tot;
    }

    boolean hasMultiplePaths() {
        if (this.nodes == null) {
            return false;
        }
        if (this.nodes.size() > 1) {
            return true;
        }
        var nodesList6 = this.nodes;
        Object[] nodesElements6 = nodesList6.elements();
        int nodesSize6 = nodesList6.size();
        for (int i = 0, size = nodesSize6; i < size; i++) {
            var pro = (((CraftingTreeProcess) nodesElements6[i]));
            if (pro.hasMultiplePaths()) {
                return true;
            }
        }
        return false;
    }

    void resetPossible() {
        this.recursiveDisplayNodesInitialized = false;
        if (this.nodes != null) {
            var nodesList7 = this.nodes;
            Object[] nodesElements7 = nodesList7.elements();
            int nodesSize7 = nodesList7.size();
            for (int i = 0, size = nodesSize7; i < size; i++) {
                var pro = (((CraftingTreeProcess) nodesElements7[i]));
                pro.resetPossible();
            }
        }
    }

    public List<CraftingTreeProcess> getNodes() {
        return this.nodes;
    }

    long getPatternNodeCount() {
        long total = this.nodes == null ? 0 : this.nodes.size();
        if (this.nodes != null) {
            var nodesList8 = this.nodes;
            Object[] nodesElements8 = nodesList8.elements();
            int nodesSize8 = nodesList8.size();
            for (int i = 0, size = nodesSize8; i < size; i++) {
                var pro = (((CraftingTreeProcess) nodesElements8[i]));
                total = LongMath.saturatedAdd(total, pro.getPatternNodeCount());
            }
        }
        return total;
    }

    CraftingTreeNode findDisplayNodeFor(AEKey key) {
        return findDisplayNodeFor(key, true);
    }

    private CraftingTreeNode findDisplayNodeFor(AEKey key, boolean skipSelf) {
        if (!skipSelf && this.what.equals(key)) {
            return this;
        }
        if (this.nodes == null) {
            return null;
        }
        var nodesList9 = this.nodes;
        Object[] nodesElements9 = nodesList9.elements();
        int nodesSize9 = nodesList9.size();
        for (int i = 0, size = nodesSize9; i < size; i++) {
            var process = (((CraftingTreeProcess) nodesElements9[i]));
            for (CraftingTreeNode node : process.getNodes().keySet()) {
                var found = node.findDisplayNodeFor(key, false);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    public long getRecursiveDisplayAmount() {
        return this.job.getRecursiveDisplayRequest(this);
    }

    public AEKey getWhat() {
        return this.what;
    }

    public long getAmount() {
        return this.amount;
    }

    public long getMissing() {
        return job.getMissingItems().get(what);
    }

    public boolean hasSelfReturningRemainderInput() {
        if (this.parentInput == null) {
            return false;
        }

        if (selfReturningRemainderInput != null) {
            return selfReturningRemainderInput;
        }

        for (var possibleInput : this.parentInput.getPossibleInputs()) {
            if (possibleInput.what().equals(this.parentInput.getRemainingKey(possibleInput.what()))) {
                return selfReturningRemainderInput = true;
            }
        }
        return selfReturningRemainderInput = this.what.equals(this.parentInput.getRemainingKey(this.what));
    }

    long getTemplateAmount() {
        return this.amount;
    }

    public List<CraftingTreeProcess> getDisplayNodes() {
        long recursiveDisplayAmount = getRecursiveDisplayAmount();
        if (this.nodes == null && recursiveDisplayAmount > 0) {
            buildChildPatterns();
        }
        if (this.nodes != null && recursiveDisplayAmount > 0 && !this.recursiveDisplayNodesInitialized) {
            this.recursiveDisplayNodesInitialized = true;
            var nodesList10 = this.nodes;
            Object[] nodesElements10 = nodesList10.elements();
            int nodesSize10 = nodesList10.size();
            for (int i = 0, size = nodesSize10; i < size; i++) {
                var process = (((CraftingTreeProcess) nodesElements10[i]));
                long outputCount = process.getOutputCount(this.what);
                if (outputCount <= 0) {
                    continue;
                }
                process.addTreeRequestTimes(divideCeil(recursiveDisplayAmount, outputCount));
                break;
            }
        }
        return this.nodes;
    }

    private long getTotalRequestedItems(long requestedAmount) {
        return KeyAmounts.multiply(this.what, requestedAmount, this.amount);
    }

    private boolean isTopLevelRequestedOutput() {
        return this.parent == null && this.parentInput == null && this.what.equals(this.job.getOutput());
    }

}
