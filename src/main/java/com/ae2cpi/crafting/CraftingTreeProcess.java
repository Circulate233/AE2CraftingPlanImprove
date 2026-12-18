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
import appeng.api.implementations.blockentities.PatternContainerGroup;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.networking.crafting.ICraftingService;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import appeng.crafting.pattern.AECraftingPattern;
import appeng.helpers.patternprovider.PatternProviderLogic;
import com.ae2cpi.crafting.execution.CraftingSupplierLocation;
import com.ae2cpi.crafting.inv.ChildCraftingSimulationState;
import com.ae2cpi.crafting.inv.CraftingSimulationState;
import com.ae2cpi.util.ListTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectLists;
import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.Set;

/**
 * A crafting tree process is what represents a pattern in the crafting process. It has a parent node (its output), and
 * a list of child nodes for its inputs.
 */
public class CraftingTreeProcess {

    private static final Comparator<PatternContainerGroup> MACHINE_GROUP_COMPARATOR =
        Comparator.comparing(group -> group.name().getString().toLowerCase(Locale.ROOT));
    final IPatternDetails details;
    private final CraftingTreeNode parent;
    private final ImprovedCraftingCalculation job;
    private final IPatternDetails.IInput[] inputs;
    private final List<GenericStack> outputs;
    // Use linked hashmap to ensure deterministic ordering of subcrafts
    private final Object2LongLinkedOpenHashMap<CraftingTreeNode> nodes = new Object2LongLinkedOpenHashMap<>();
    private final Object2LongLinkedOpenHashMap<CraftingTreeNode> treeInputDisplayAmounts =
        new Object2LongLinkedOpenHashMap<>();
    boolean possible = true;
    private @Nullable MachineInfo machineInfo;
    private final CraftingAssemblerSimulation assemblerSimulation;
    private boolean containerItems;
    private @Nullable Map<AEKey, Catalyst> reusableCatalysts;
    private @Nullable KeyCounter preciseContainers;
    private final CraftingTreeNode[] slotNodes;
    private final @Nullable List<GenericStack> craftableInputs;
    private long activeRequestTimes;
    private long assemblerOutput;
    private Preview reusablePreview;
    private long treeRequestTimes;
    /**
     * If true, we perform this pattern by 1 at the time. This ensures that container items or outputs get reused when
     * possible.
     */
    private boolean limitQty;

    static int emptyInputSlot(IPatternDetails pattern) {
        var inputs = pattern.getInputs();
        for (int i = 0; i < inputs.length; i++)
            if (inputs[i].getPossibleInputs().length == 0) return i;
        return -1;
    }

    public CraftingTreeProcess(ImprovedCraftingCalculation job,
                               IPatternDetails details,
                               CraftingTreeNode craftingTreeNode) {
        this.parent = craftingTreeNode;
        this.details = details;
        this.job = job;
        this.inputs = details.getInputs();
        this.slotNodes = new CraftingTreeNode[this.inputs.length];
        this.outputs = details.getOutputs();
        var unwrapped = PseudoPatternDetails.unwrap(details);
        this.assemblerSimulation = !job.isPseudo(details)
            && unwrapped instanceof IMolecularAssemblerSupportedPattern assembler
            ? job.assemblerSimulation(assembler) : null;
        if (assemblerSimulation == null) updateLimitQty();

        GenericStack[] replacements = null;
        for (int x = 0; x < this.inputs.length; ++x) {
            var input = this.inputs[x];
            var firstInput = input.getPossibleInputs()[0];
            var catalyst = reusableCatalysts == null ? null : reusableCatalysts.get(firstInput.what());
            // Precise catalysts are acquired in individual items, including an incomplete encoded input unit.
            var node = new CraftingTreeNode(job, firstInput.what(), catalyst == null ? firstInput.amount() : 1,
                this, catalyst == null ? x : -1);
            node.setRemainderRequestContext(this, x, false);
            this.slotNodes[x] = node;
            this.nodes.put(node, catalyst == null ? input.getMultiplier() : catalyst.consumed());
            if (assemblerSimulation != null && !node.getWhat().equals(firstInput.what())) {
                if (replacements == null) replacements = new GenericStack[this.inputs.length];
                replacements[x] = new GenericStack(node.getWhat(), firstInput.amount());
            }
        }
        this.craftableInputs = replacements == null ? null : Arrays.asList(replacements);
    }

    static MachineInfo collectMachineInfo(ImprovedCraftingCalculation calculation, ICraftingService craftingService,
                                          IPatternDetails details) {
        if (!(craftingService instanceof CraftingServiceIntrospection introspection)) {
            return new MachineInfo(List.of(), Map.of());
        }

        var providers = introspection.ae2cpi$getProvidersSnapshot(details);
        var entries = new ObjectArrayList<StableGroupedLocations.Entry<PatternContainerGroup,
            CraftingSupplierLocation>>(providers.size());
        var grid = introspection.ae2cpi$getIntrospectionGrid();
        var providerList = ListTraversal.randomAccess(providers);
        Object[] providerElements = ListTraversal.elements(providerList);
        for (int providerIndex = 0, providerCount = providerList.size(); providerIndex < providerCount; providerIndex++) {
            var provider = ListTraversal.get(providerList, providerElements, providerIndex);
            if (provider instanceof TemporaryPseudoCraftingProvider) {
                continue;
            }
            entries.add(new StableGroupedLocations.Entry<>(getMachineGroup(provider),
                calculation.resolveMachineLocation(grid, provider)));
        }
        var grouped = StableGroupedLocations.collect(entries, MACHINE_GROUP_COMPARATOR);
        var groups = new ObjectArrayList<PatternContainerGroup>(grouped.groups().size());
        var locations = new Object2ObjectLinkedOpenHashMap<PatternContainerGroup, List<CraftingSupplierLocation>>();
        var sourceGroupList = ListTraversal.randomAccess(grouped.groups());
        Object[] sourceGroupElements = ListTraversal.elements(sourceGroupList);
        for (int sourceGroupIndex = 0, sourceGroupCount = sourceGroupList.size(); sourceGroupIndex < sourceGroupCount; sourceGroupIndex++) {
            var sourceGroup = ListTraversal.get(sourceGroupList, sourceGroupElements, sourceGroupIndex);
            var tooltip = new ObjectArrayList<Component>(sourceGroup.tooltip().size());
            var componentList = ListTraversal.randomAccess(sourceGroup.tooltip());
            Object[] componentElements = ListTraversal.elements(componentList);
            for (int componentIndex = 0, componentCount = componentList.size(); componentIndex < componentCount; componentIndex++) {
                var component = ListTraversal.get(componentList, componentElements, componentIndex);
                tooltip.add(component.copy());
            }
            var group = new PatternContainerGroup(sourceGroup.icon(), sourceGroup.name().copy(), ObjectLists.unmodifiable(tooltip));
            groups.add(group);
            locations.put(group, grouped.locations().get(sourceGroup));
        }
        return new MachineInfo(groups, locations);
    }

    private static PatternContainerGroup getMachineGroup(ICraftingProvider provider) {
        // AE2 19.2.17 does not expose getTerminalGroup on ICraftingProvider.
        return provider instanceof PatternProviderLogic logic
            ? logic.getTerminalGroup()
            : PatternContainerGroup.nothing();
    }

    private static KeyCounter copyPositiveDelta(KeyCounter after, KeyCounter before) {
        var delta = new KeyCounter();
        for (var entryIterator = KeyCounterOps.fastIterator(after); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            long valueDelta = entry.getLongValue() - before.get(entry.getKey());
            if (valueDelta > 0) {
                delta.add(entry.getKey(), valueDelta);
            }
        }
        return delta;
    }

    /**
     * @see CraftingTreeNode#notRecursive
     */
    boolean notRecursive(IPatternDetails details) {
        return this.parent == null || this.parent.notRecursive(details);
    }

    /**
     * Check if this pattern has one of its outputs as input. If that's the case, update {@code limitQty} to make sure
     * we simulate this pattern one by one. Also check for container items.
     */
    private void updateLimitQty() {
        for (var input : inputs) {
            var possible = input.getPossibleInputs();
            for (var stack : possible) {
                var key = stack.what();
                var remainder = input.getRemainingKey(key);
                long output = getOutputCount(key);
                if (remainder == null && output == 0) continue;

                // A precise returned input needs an initial seed plus only the net loss of later crafts.
                long perCraft = KeyAmounts.multiply(key, input.getMultiplier(), stack.amount());
                long returned = KeyAmounts.add(key, output, remainder == null ? 0 : input.getMultiplier());
                if (possible.length == 1 && (!key.equals(parent.getWhat()) || returned > perCraft)
                    && (!key.equals(job.getOutput()) || returned > perCraft)
                    && (remainder == null || key.equals(remainder))
                    && getInputCount(key) == perCraft && !job.isPseudo(details)
                    && !(details instanceof AECraftingPattern assembler
                        && (assembler.canSubstitute() || assembler.canSubstituteFluids()))) {
                    if (reusableCatalysts == null) reusableCatalysts = new Object2ObjectLinkedOpenHashMap<>();
                    reusableCatalysts.put(key, new Catalyst(key, perCraft, returned));
                } else if (possible.length == 1 && output == 0 && remainder != null
                    && !key.equals(remainder) && !job.isPseudo(details)) {
                    if (preciseContainers == null) preciseContainers = new KeyCounter();
                    KeyAmounts.addTo(preciseContainers, remainder, input.getMultiplier());
                    containerItems = true;
                } else {
                    limitQty = true;
                    containerItems |= remainder != null;
                }
            }
        }
    }

    private boolean reusesCatalyst(AEKey key) {
        return reusableCatalysts != null && reusableCatalysts.containsKey(key);
    }

    private record Catalyst(AEKey key, long consumed, long returned) {
        long required(long times) {
            if (times <= 0) return 0;
            return KeyAmounts.add(key, consumed,
                KeyAmounts.multiply(key, Math.max(0, consumed - returned), times - 1));
        }

        long craftable(long available) {
            if (available < consumed) return 0;
            long loss = consumed - returned;
            return loss <= 0 ? Long.MAX_VALUE : 1 + (available - consumed) / loss;
        }

        long left(long times) {
            return KeyAmounts.add(key, required(times), KeyAmounts.multiply(key, returned - consumed, times));
        }
    }

    private @Nullable KeyCounter creditContainers(CraftingSimulationState inv, long times) {
        if (preciseContainers == null || times <= 1) return null;
        var credited = new KeyCounter();
        for (var entryIterator2 = KeyCounterOps.fastIterator(preciseContainers); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            long amount = KeyAmounts.multiply(entry.getKey(), entry.getLongValue(), times - 1);
            inv.insert(entry.getKey(), amount, Actionable.MODULATE);
            credited.set(entry.getKey(), amount);
        }
        return credited;
    }

    private long batchCraftableTimes(CraftingSimulationState inv, long maxTimes) throws InterruptedException {
        var marker = job.createCalculationMarker();
        long times = maxTimes;
        for (int attempt = 0; attempt <= 8; attempt++) {
            job.restoreCalculationMarker(marker);
            if (attempt == 8) times = 1;
            var shared = new ChildCraftingSimulationState(inv);
            creditContainers(shared, times);
            long craftable = times;
            for (var entry : Object2LongMaps.fastIterable(nodes)) {
                var node = entry.getKey();
                var catalyst = reusableCatalysts == null ? null : reusableCatalysts.get(node.getWhat());
                long needed = catalyst == null
                    ? KeyAmounts.multiply(node.getWhat(), entry.getLongValue(), craftable) : catalyst.required(craftable);
                long available = node.extractAvailableForCrafting(shared, needed);
                craftable = Math.min(craftable, catalyst == null ? available / entry.getLongValue()
                    : catalyst.craftable(available));
                if (craftable == 0) return 0;
            }
            if (craftable == times) return times;
            times = craftable;
        }
        return 0;
    }

    boolean limitsQuantity() {
        return this.limitQty;
    }

    boolean batchesAssemblerStates() {
        return assemblerSimulation != null;
    }

    long producedForRequest(long times) {
        return assemblerSimulation == null
            ? KeyAmounts.multiply(parent.getWhat(), getEffectiveOutputCount(parent.getWhat()), times)
            : Math.max(0, assemblerOutput);
    }

    boolean canReusePreview() {
        return assemblerSimulation == null && !this.job.isLocalUnitMode() && !this.limitQty && !this.containerItems && reusableCatalysts == null;
    }

    boolean canPlanFixedBatch() {
        if (assemblerSimulation != null || limitQty || containerItems || reusableCatalysts != null || outputs.size() != 1)
            return false;
        for (var input : inputs) {
            var possible = input.getPossibleInputs();
            if (possible.length != 1 || input.getRemainingKey(possible[0].what()) != null) return false;
            // A local cycle can convert a finite amount of stock even if it cannot meet the full request.
            if (!job.interceptLocalBoundaryAvailability(possible[0].what())) return false;
        }
        return true;
    }

    long getMaximumCraftableTimes(CraftingSimulationState inv, long maxTimes)
        throws InterruptedException {
        this.job.handlePausing();

        boolean trackPerformance = this.job.isPerformanceTrackingEnabled();
        long start = trackPerformance ? System.nanoTime() : 0;
        long intermediateFinalOutputMarker = this.job.getIntermediateFinalOutputMarker();
        var recursiveMissingSeedsMarker = this.job.getRecursiveMissingSeedsMarker();
        var realSeededRecursiveRequestsMarker = this.job.getRealSeededRecursiveRequestsMarker();
        var realRecursiveSeedsMarker = this.job.getRealRecursiveSeedsMarker();
        var realSeededRecursiveKeysMarker = this.job.getRealSeededRecursiveKeysMarker();
        var recursiveDisplayRequestsMarker = this.job.getRecursiveDisplayRequestsMarker();
        var sharedInputs = new ChildCraftingSimulationState(inv);
        long previousRequestTimes = activeRequestTimes;
        activeRequestTimes = maxTimes;
        this.job.pushProcess(this);
        try {
            this.reusablePreview = null;
            if (assemblerSimulation != null) {
                var marker = job.createCalculationMarker();
                job.pushMissingSuppression();
                try {
                    return requestAssembler(sharedInputs, maxTimes, true);
                } catch (CraftBranchFailure failure) {
                    return 0;
                } finally {
                    job.popMissingSuppression();
                    job.restoreCalculationMarker(marker);
                }
            }
            if (reusableCatalysts != null || preciseContainers != null) return batchCraftableTimes(inv, maxTimes);
            long craftableTimes = maxTimes;
            if (canReusePreview() && this.nodes.size() == 1) {
                var entry = Object2LongMaps.fastIterator(this.nodes).next();
                long requiredPerPattern = entry.getLongValue();
                long availableInputs = entry.getKey().extractAvailableForCrafting(sharedInputs,
                    KeyAmounts.multiply(entry.getKey().getWhat(), requiredPerPattern, craftableTimes));
                craftableTimes = availableInputs / requiredPerPattern;
                if (craftableTimes > 0 && availableInputs % requiredPerPattern == 0) {
                    cacheReusablePreview(inv, sharedInputs, craftableTimes, intermediateFinalOutputMarker,
                        recursiveMissingSeedsMarker, realSeededRecursiveRequestsMarker, realRecursiveSeedsMarker,
                        realSeededRecursiveKeysMarker, recursiveDisplayRequestsMarker);
                }
                return craftableTimes;
            }

            for (var entry : Object2LongMaps.fastIterable(this.nodes)) {
                long multiplier = entry.getLongValue();
                var node = entry.getKey();
                long needed = KeyAmounts.multiply(node.getWhat(), multiplier, craftableTimes);
                long units = node.extractAvailableForCrafting(sharedInputs, needed);
                craftableTimes = Math.min(craftableTimes, units / multiplier);
                if (craftableTimes == 0) {
                    return 0;
                }
            }
            if (canReusePreview() && craftableTimes == maxTimes && craftableTimes > 0) {
                cacheReusablePreview(inv, sharedInputs, craftableTimes, intermediateFinalOutputMarker,
                    recursiveMissingSeedsMarker, realSeededRecursiveRequestsMarker, realRecursiveSeedsMarker,
                    realSeededRecursiveKeysMarker, recursiveDisplayRequestsMarker);
            }
            return craftableTimes;
        } finally {
            activeRequestTimes = previousRequestTimes;
            this.job.popProcess();
            this.job.restoreIntermediateFinalOutputMarker(intermediateFinalOutputMarker);
            this.job.restoreRecursiveMissingSeedsMarker(recursiveMissingSeedsMarker);
            this.job.restoreRealSeededRecursiveRequestsMarker(realSeededRecursiveRequestsMarker);
            this.job.restoreRealRecursiveSeedsMarker(realRecursiveSeedsMarker);
            this.job.restoreRealSeededRecursiveKeysMarker(realSeededRecursiveKeysMarker);
            this.job.restoreRecursiveDisplayRequestsMarker(recursiveDisplayRequestsMarker);
            if (trackPerformance) {
                this.job.recordPerformanceStage("process-max-craftable inputs=" + this.nodes.size(),
                    System.nanoTime() - start);
            }
        }
    }

    private void cacheReusablePreview(CraftingSimulationState parent, ChildCraftingSimulationState state, long times,
                                      long intermediateFinalOutputMarker, KeyCounter recursiveMissingSeedsMarker,
                                      Set<AEKey> realSeededRecursiveRequestsMarker, Set<AEKey> realRecursiveSeedsMarker,
                                      Set<AEKey> realSeededRecursiveKeysMarker,
                                      Reference2LongMap<CraftingTreeNode> recursiveDisplayRequestsMarker) {
        var recursiveMissingSeeds = copyPositiveDelta(this.job.getRecursiveMissingSeedsMarker(),
            recursiveMissingSeedsMarker);
        var clearedRecursiveMissingSeeds = copyPositiveDelta(recursiveMissingSeedsMarker,
            this.job.getRecursiveMissingSeedsMarker());
        var realSeededRecursiveRequests = this.job.getRealSeededRecursiveRequestsMarker();
        realSeededRecursiveRequests.removeAll(realSeededRecursiveRequestsMarker);
        var realRecursiveSeeds = this.job.getRealRecursiveSeedsMarker();
        realRecursiveSeeds.removeAll(realRecursiveSeedsMarker);
        var realSeededRecursiveKeys = this.job.getRealSeededRecursiveKeysMarker();
        realSeededRecursiveKeys.removeAll(realSeededRecursiveKeysMarker);
        this.reusablePreview = new Preview(parent, state, times,
            this.job.getIntermediateFinalOutputMarker() - intermediateFinalOutputMarker,
            recursiveMissingSeeds, clearedRecursiveMissingSeeds, realSeededRecursiveRequests,
            realRecursiveSeeds, realSeededRecursiveKeys,
            this.job.getRecursiveDisplayRequestsDelta(recursiveDisplayRequestsMarker));
    }

    boolean applyReusablePreview(CraftingSimulationState inv, long times) {
        var preview = this.reusablePreview;
        if (preview == null || preview.parent() != inv || preview.times() != times) {
            return false;
        }

        if (this.outputs instanceof RandomAccess) {
            var outputsList = ListTraversal.randomAccess(this.outputs);
            Object[] outputsElements = ListTraversal.elements(outputsList);
            int outputsSize = outputsList.size();
            for (int i = 0, size = outputsSize; i < size; i++) {
                var out = ListTraversal.get(outputsList, outputsElements, i);
                long outputAmount = KeyAmounts.multiply(out.what(), out.amount(), times);
                if (isFinalOutputPseudoPattern()) {
                    preview.state().insertPseudo(out.what(), outputAmount, Actionable.MODULATE);
                } else {
                    preview.state().insert(out.what(), outputAmount, Actionable.MODULATE);
                }
            }
        } else {
            var outList = ListTraversal.randomAccess(this.outputs);
            Object[] outElements = ListTraversal.elements(outList);
            for (int outIndex = 0, outCount = outList.size(); outIndex < outCount; outIndex++) {
                var out = ListTraversal.get(outList, outElements, outIndex);
                long outputAmount = KeyAmounts.multiply(out.what(), out.amount(), times);
                if (isFinalOutputPseudoPattern()) {
                    preview.state().insertPseudo(out.what(), outputAmount, Actionable.MODULATE);
                } else {
                    preview.state().insert(out.what(), outputAmount, Actionable.MODULATE);
                }
            }
        }

        preview.state().addCrafting(details, times);
        preview.state().addBytes(times);
        preview.state().applyDiff(inv);
        this.job.addIntermediateFinalOutput(preview.intermediateFinalOutputAmount());
        this.job.applyRecursiveMissingSeedPreview(preview.clearedRecursiveMissingSeeds(),
            preview.recursiveMissingSeeds());
        this.job.addRealSeededRecursiveRequests(preview.realSeededRecursiveRequests());
        this.job.addRealRecursiveSeeds(preview.realRecursiveSeeds());
        this.job.addRealSeededRecursiveKeys(preview.realSeededRecursiveKeys());
        this.job.addRecursiveDisplayRequests(preview.recursiveDisplayRequestsDelta());
        this.reusablePreview = null;
        return true;
    }

    long getReusablePreviewRecursiveMissingSeedAmount(AEKey what) {
        return this.reusablePreview == null ? 0 : this.reusablePreview.recursiveMissingSeeds().get(what);
    }

    void applyReusablePreviewRecursiveMissingSeedsOnly() {
        var preview = this.reusablePreview;
        if (preview == null) {
            return;
        }

        this.job.addIntermediateFinalOutput(preview.intermediateFinalOutputAmount());
        this.job.applyRecursiveMissingSeedPreview(preview.clearedRecursiveMissingSeeds(),
            preview.recursiveMissingSeeds());
        this.reusablePreview = null;
    }

    void request(CraftingSimulationState inv, long times)
        throws CraftBranchFailure, InterruptedException {
        this.job.handlePausing();

        long previousRequestTimes = activeRequestTimes;
        activeRequestTimes = times;
        this.job.pushProcess(this);
        try {
            if (assemblerSimulation != null) {
                requestAssembler(inv, times, false);
                return;
            }
            var containerItems = this.containerItems ? new KeyCounter() : null;
            long intermediateFinalOutputMarker = this.job.getIntermediateFinalOutputMarker();
            var credited = creditContainers(inv, times);

            // request and remove inputs...
            requestInputs(inv, times, containerItems, null);

            // by now we must have succeeded, otherwise an exception would have been thrown by request() above

            // add container items
            if (containerItems != null) {
                for (var stackIterator = KeyCounterOps.fastIterator(containerItems); stackIterator.hasNext(); ) {
                    var stack = stackIterator.next();
                    long amount = stack.getLongValue() - (credited == null ? 0 : credited.get(stack.getKey()));
                    if (amount > 0) inv.insert(stack.getKey(), amount, Actionable.MODULATE);
                    inv.addStackBytes(stack.getKey(), stack.getLongValue(), 1);
                }
            }
            if (credited != null) {
                for (var creditIterator = KeyCounterOps.fastIterator(credited); creditIterator.hasNext(); ) {
                    var credit = creditIterator.next();
                    long excess = credit.getLongValue() - (containerItems == null ? 0 : containerItems.get(credit.getKey()));
                    if (excess <= 0) continue;
                    long withdrawn = inv.extract(credit.getKey(), excess, Actionable.MODULATE);
                    if (withdrawn < excess) job.addMissing(credit.getKey(), excess - withdrawn);
                }
            }

            // add crafting results.
            var outputList = ListTraversal.randomAccess(this.outputs);
            Object[] outputElements = ListTraversal.elements(outputList);
            for (int outputIndex = 0, outputCount2 = outputList.size(); outputIndex < outputCount2; outputIndex++) {
                var output = ListTraversal.get(outputList, outputElements, outputIndex);
                if (reusesCatalyst(output.what())) continue;
                long amount = KeyAmounts.multiply(output.what(), output.amount(), times);
                if (isFinalOutputPseudoPattern()) {
                    inv.insertPseudo(output.what(), amount, Actionable.MODULATE);
                } else {
                    inv.insert(output.what(), amount, Actionable.MODULATE);
                }
            }
            if (reusableCatalysts != null) {
                for (var catalyst : reusableCatalysts.values()) {
                    inv.insert(catalyst.key(), catalyst.left(times), Actionable.MODULATE);
                }
            }

            inv.addCrafting(details, times);
            inv.addBytes(times);
            requestIntermediateFinalOutputReplacements(inv,
                this.job.getIntermediateFinalOutputMarker() - intermediateFinalOutputMarker);
        } finally {
            activeRequestTimes = previousRequestTimes;
            this.job.popProcess();
        }
    }

    boolean hasReturnedPrimaryOutput(AEKey key) {
        if (assemblerSimulation == null || assemblerSimulation.defaultRemainderAmount(key) <= 0) return false;
        var outputList2 = ListTraversal.randomAccess(outputs);
        Object[] outputElements2 = ListTraversal.elements(outputList2);
        for (int outputIndex2 = 0, outputCount3 = outputList2.size(); outputIndex2 < outputCount3; outputIndex2++) {
            var output = ListTraversal.get(outputList2, outputElements2, outputIndex2);
            if (output.what().equals(key)) return true;
        }
        return false;
    }

    long getTimesRequiredForSiblingRemainders(CraftingTreeNode outputNode, CraftingSimulationState inventory,
                                              long requestedItems, long times) {
        if (assemblerSimulation == null || times <= 0) return times;
        var remainders = assemblerSimulation.defaultRemainders();
        if (remainders == null || remainders.isEmpty()) return times;
        var owner = outputNode.getParentProcess();
        if (owner == null || owner.activeRequestTimes <= 0) return times;
        int requestedSlot = outputNode.getParentSlot();
        for (int slot = 0; slot < owner.slotNodes.length; slot++) {
            if (slot == requestedSlot) continue;
            var key = owner.slotNodes[slot].getWhat();
            boolean seen = false;
            for (int previous = 0; previous < slot; previous++) {
                if (previous != requestedSlot && owner.slotNodes[previous].getWhat().equals(key)) {
                    seen = true;
                    break;
                }
            }
            if (seen || remainders.get(key) <= 0) continue;
            long netOutput = getEffectiveOutputCount(key);
            if (netOutput <= 0) continue;
            long required = 0;
            for (int matching = slot; matching < owner.slotNodes.length; matching++) {
                var sibling = owner.slotNodes[matching];
                if (matching == requestedSlot || !sibling.getWhat().equals(key)) continue;
                var catalyst = owner.reusableCatalysts == null ? null : owner.reusableCatalysts.get(key);
                long amount = catalyst == null ? KeyAmounts.multiply(key, sibling.getTemplateAmount(),
                    KeyAmounts.multiply(key, owner.inputs[matching].getMultiplier(), owner.activeRequestTimes))
                    : catalyst.required(owner.activeRequestTimes);
                required = KeyAmounts.add(key, required, amount);
            }
            long missing = Math.max(0, required - inventory.getAvailableAmount(key));
            if (missing == 0) continue;
            if (key.equals(outputNode.getWhat())) {
                if (outputNode.remainderRequestIncludesSiblingInputs()) continue;
                missing = KeyAmounts.add(key, missing, requestedItems);
            }
            times = Math.max(times, Math.ceilDiv(missing, netOutput));
        }
        return times;
    }

    private long requestAssembler(CraftingSimulationState inventory, long requested, boolean partial)
        throws InterruptedException, CraftBranchFailure {
        assemblerOutput = 0;
        long done = 0;
        while (done < requested) {
            this.job.handlePausing();
            var marker = this.job.createCalculationMarker();
            var step = new ChildCraftingSimulationState(inventory);
            try {
                var selected = Objects.requireNonNull(this.assemblerSimulation).select(step, true, craftableInputs);
                if (selected == null) throw this.assemblerSimulation.selectionFailure(this.parent.getWhat(),
                    requested - done, "select-with-missing");
                var keys = acquisitionOrder(selected.consumed());
                acquireInputs(step, keys, selected, null, requested - done, false);
                var result = this.assemblerSimulation.select(step, false, craftableInputs);
                if (result == null && acquireInputs(step, keys, selected, null, requested - done, true))
                    result = this.assemblerSimulation.select(step, false, craftableInputs);
                if (result == null) throw this.assemblerSimulation.selectionFailure(this.parent.getWhat(),
                    requested - done, "select-after-acquiring-inputs");
                var batch = CraftingAssemblerBatch.plan(this.assemblerSimulation, result, step, requested - done);
                batch = extendAssemblerLifetime(step, batch, result, requested - done);
                long times = batch.crafts;
                if (times <= 0) {
                    var stock = new StringBuilder();
                    KeyCounterOps.forEach(result.consumed(), (key, amount) -> stock.append(key).append(" required=").append(amount)
                        .append(" available=").append(step.getAvailableAmount(key)).append(';'));
                    throw CraftBranchFailure.diagnosed(this.parent.getWhat(), requested - done,
                        "zero assembler batch",
                        "stage=assembler-batch, crafts=" + times + ", remaining=" + (requested - done)
                            + ", " + this.assemblerSimulation.describePattern() + ", stock=[" + stock + "]");
                }
                batch.apply(step);
                KeyCounterOps.forEach(batch.consumed, (key, amount) -> step.addStackBytes(key, amount, 1));
                step.addCrafting(this.details, times);
                step.addBytes(times);
                step.applyDiff(inventory);
                assemblerOutput = KeyAmounts.add(parent.getWhat(), assemblerOutput, batch.delta.get(parent.getWhat()));
                done += times;
            } catch (CraftBranchFailure failure) {
                this.job.restoreCalculationMarker(marker);
                if (partial) return done;
                throw failure;
            }
        }
        return done;
    }

    private ObjectArrayList<AEKey> acquisitionOrder(KeyCounter inputs) {
        var keys = new ObjectArrayList<AEKey>(inputs.size());
        KeyCounterOps.forEach(inputs, (key, amount) -> keys.add(key));
        keys.sort(Comparator.comparingInt(key -> this.job.getCraftingFor(key).isEmpty() ? 1 : 0));
        return keys;
    }

    /**
     * First let siblings use and return each other's tools. If a later craft consumed a prepared input
     * and no complete grid remains, keep each replacement outside the inventory until they are all ready.
     * A replacement can itself consume an earlier input, but each distinct key is set aside at most once.
     * Both callers discard the child inventory and restore the calculation marker on failure.
     */
    private boolean acquireInputs(ChildCraftingSimulationState inventory, ObjectArrayList<AEKey> keys,
                                  CraftingAssemblerSimulation.Result selected, @Nullable CraftingAssemblerBatch batch,
                                  long count, boolean replaceConsumed) throws InterruptedException, CraftBranchFailure {
        Object[] elements = keys.elements();
        int size = keys.size();
        int limit = size;
        long[] held = null;
        while (limit > 0) {
            int recheck = 0;
            for (int i = 0; i < limit; i++) {
                if (held != null && held[i] != 0) continue;
                var key = (AEKey) elements[i];
                long needed = batch == null ? selected.consumed().get(key) : batch.required(key, count);
                if (inventory.getAvailableAmount(key) >= needed) continue;
                long amount = batch == null ? Objects.requireNonNull(assemblerSimulation).required(selected, key, count) : needed;
                var node = new CraftingTreeNode(job, key, 1, null, -1);
                if (batch == null) {
                    int slot = findSelectedInputSlot(selected, key);
                    if (slot >= 0) node.setRemainderRequestContext(this, slot, true);
                }
                node.request(inventory, amount, null);
                // Local boundary requests already insert the reserved amount.
                if (job.interceptLocalBoundaryAvailability(key)) continue;
                if (replaceConsumed) {
                    if (held == null) held = new long[size];
                    held[i] = amount;
                    recheck = i;
                } else {
                    inventory.insert(key, amount, Actionable.MODULATE);
                }
            }
            limit = recheck;
        }
        if (held == null) return false;
        for (int i = 0; i < held.length; i++)
            if (held[i] > 0) inventory.insert((AEKey) elements[i], held[i], Actionable.MODULATE);
        return true;
    }

    private int findSelectedInputSlot(CraftingAssemblerSimulation.Result result, AEKey key) {
        var inputsList = ListTraversal.randomAccess(result.inputs());
        Object[] inputsElements = ListTraversal.elements(inputsList);
        int inputsSize = inputsList.size();
        for (int slot = 0; slot < inputsSize; slot++) {
            var inputList = ListTraversal.randomAccess(ListTraversal.get(inputsList, inputsElements, slot));
            Object[] inputElements = ListTraversal.elements(inputList);
            for (int inputIndex = 0, inputCount = inputList.size(); inputIndex < inputCount; inputIndex++) {
                var input = ListTraversal.get(inputList, inputElements, inputIndex);
                if (input.what().equals(key)) return slot;
            }
        }
        return -1;
    }

    /**
     * Repeat a fully observed tool lifetime, acquiring replacements in bulk instead of rediscovering it per tool.
     */
    private CraftingAssemblerBatch extendAssemblerLifetime(CraftingSimulationState inventory, CraftingAssemblerBatch batch,
                                                           CraftingAssemblerSimulation.Result first, long limit)
        throws InterruptedException {
        if (batch.crafts <= 0 || limit / batch.crafts < 2 || batch.returned.isEmpty()) return batch;
        boolean wearsOut = false;
        for (var peakIterator = KeyCounterOps.fastIterator(batch.peak); peakIterator.hasNext(); ) {
            var peak = peakIterator.next();
            if (peak.getLongValue() <= 0) continue;
            var key = peak.getKey();
            if (first.consumed().get(key) == 0) return batch; // The observed run mixed different initial states.
            if (batch.delta.get(key) >= 0) continue;
            boolean encoded = false;
            for (var input : this.inputs) if (input.getPossibleInputs()[0].what().equals(key)) encoded = true;
            if (!encoded) return batch;
            for (var returnedIterator = KeyCounterOps.fastIterator(batch.returned); returnedIterator.hasNext(); ) {
                var returned = returnedIterator.next();
                if (returned.getKey().getPrimaryKey() == key.getPrimaryKey()
                    || Objects.requireNonNull(this.assemblerSimulation).acceptsReplacement(key, returned.getKey())) {
                    // A still-usable (or rechargeable) remainder means this is only a lifetime prefix.
                    if (batch.delta.get(returned.getKey()) > 0) return batch;
                    wearsOut = true;
                }
            }
        }
        if (!wearsOut) return batch;
        long repeats = limit / batch.crafts;
        var marker = this.job.createCalculationMarker();
        var expanded = new ChildCraftingSimulationState(inventory);
        try {
            var keys = acquisitionOrder(batch.peak);
            acquireInputs(expanded, keys, first, batch, repeats, false);
            boolean ready = batch.repeats(expanded, repeats) == repeats;
            if (!ready && acquireInputs(expanded, keys, first, batch, repeats, true))
                ready = batch.repeats(expanded, repeats) == repeats;
            if (ready) {
                expanded.applyDiff(inventory);
                return batch.repeated(repeats);
            }
        } catch (CraftBranchFailure failure) {
            // The original batch is still feasible, including when CRAFT_LESS reaches a real resource limit.
        }
        this.job.restoreCalculationMarker(marker);
        return batch;
    }

    private void requestInputs(CraftingSimulationState inv, long times, @Nullable KeyCounter containerItems,
                               @Nullable AEKey skippedInput)
        throws CraftBranchFailure, InterruptedException {
        for (var entry : Object2LongMaps.fastIterable(this.nodes)) {
            var node = entry.getKey();
            if (node.getWhat().equals(skippedInput)) {
                continue;
            }
            var key = node.getWhat();
            long requiredExtractBefore = inv.getRequiredExtractAmount(key);
            long missingBefore = this.job.getMissingItems().get(key);
            var catalyst = reusableCatalysts == null ? null : reusableCatalysts.get(key);
            long units = catalyst == null ? KeyAmounts.multiply(key, entry.getLongValue(), times)
                : catalyst.required(times);
            node.request(inv, units, catalyst == null ? containerItems : null);
            recordTreeInputDisplayAmount(inv, node, requiredExtractBefore, missingBefore);
        }
    }

    private void requestIntermediateFinalOutputReplacements(CraftingSimulationState inv, long intermediateAmount)
        throws CraftBranchFailure, InterruptedException {
        // The catalyst batch already requested every craft's other inputs. Its seed is not an extra craft.
        if (reusesCatalyst(this.job.getOutput())) return;
        long outputCount = getOutputCount(this.job.getOutput());
        if (intermediateAmount <= 0 || outputCount <= 0 || !this.parent.getWhat().equals(this.job.getOutput())) {
            return;
        }
        var skippedInput = getSkippedRecursiveFinalOutputInput();
        if (skippedInput == null || this.nodes.size() <= 1) {
            return;
        }

        long extraTimes = Math.ceilDiv(intermediateAmount, outputCount);
        long marker = this.job.getIntermediateFinalOutputMarker();
        requestInputs(inv, extraTimes, null, skippedInput);
        this.job.restoreIntermediateFinalOutputMarker(marker);
        inv.addCrafting(details, extraTimes);
        inv.addBytes(extraTimes);
    }

    @Nullable
    private AEKey getSkippedRecursiveFinalOutputInput() {
        for (CraftingTreeNode node : this.nodes.keySet()) {
            if (this.job.isRecursiveFinalOutputInput(node.getWhat())) {
                return node.getWhat();
            }
        }
        return null;
    }

    void addTreeRequestTimes(long times) {
        this.treeRequestTimes = LongMath.saturatedAdd(this.treeRequestTimes, times);
    }

    DisplayMarker createDisplayMarker() {
        return new DisplayMarker(this.treeRequestTimes,
            new Object2LongLinkedOpenHashMap<>(this.treeInputDisplayAmounts));
    }

    void restoreDisplayMarker(DisplayMarker marker) {
        this.treeRequestTimes = marker.treeRequestTimes();
        this.treeInputDisplayAmounts.clear();
        this.treeInputDisplayAmounts.putAll(marker.treeInputDisplayAmounts());
    }

    private void recordTreeInputDisplayAmount(CraftingSimulationState inv, CraftingTreeNode node,
                                              long requiredExtractBefore, long missingBefore) {
        if (!node.hasSelfReturningRemainderInput()) {
            return;
        }

        var key = node.getWhat();
        long extractedDelta = inv.getRequiredExtractAmount(key) - requiredExtractBefore;
        long missingDelta = this.job.getMissingItems().get(key) - missingBefore;
        long delta = LongMath.saturatedAdd(Math.max(0, extractedDelta), Math.max(0, missingDelta));
        long previous = this.treeInputDisplayAmounts.getLong(node);
        this.treeInputDisplayAmounts.put(node, LongMath.saturatedAdd(previous, delta));
    }

    public boolean hasTreeInputDisplayAmount(CraftingTreeNode node) {
        return reusesCatalyst(node.getWhat()) || this.treeInputDisplayAmounts.containsKey(node);
    }

    public long getTreeInputDisplayAmount(CraftingTreeNode node) {
        if (reusesCatalyst(node.getWhat())) return reusableCatalysts.get(node.getWhat()).required(treeRequestTimes);
        return this.treeInputDisplayAmounts.getLong(node);
    }

    public long getTreeDisplayTimes() {
        return treeRequestTimes;
    }

    public long getTreeRequestTimes() {
        return treeRequestTimes;
    }

    private boolean isFinalOutputPseudoPattern() {
        return this.job.isFinalOutputPseudo(this.details)
            && getOutputCount(this.job.getOutput()) > 0;
    }

    long getNodeCount() {
        long tot = 0;

        for (CraftingTreeNode node : this.nodes.keySet()) {
            tot += node.getNodeCount();
        }

        return tot;
    }

    int getDepth() {
        int depth = 1;
        for (CraftingTreeNode node : this.nodes.keySet()) {
            depth = Math.max(depth, 1 + node.getDepth());
        }
        return depth;
    }

    long getPatternNodeCount() {
        long total = 0;
        for (CraftingTreeNode node : this.nodes.keySet()) {
            total += node.getPatternNodeCount();
        }
        return total;
    }

    long getOutputCount(AEKey what) {
        long tot = 0;

        if (this.outputs instanceof RandomAccess) {
            var outputsList2 = ListTraversal.randomAccess(this.outputs);
            Object[] outputsElements2 = ListTraversal.elements(outputsList2);
            int outputsSize2 = outputsList2.size();
            for (int i = 0, size = outputsSize2; i < size; i++) {
                var output = ListTraversal.get(outputsList2, outputsElements2, i);
                if (what.matches(output)) {
                    tot = KeyAmounts.add(what, tot, output.amount());
                }
            }
        } else {
            var outputList3 = ListTraversal.randomAccess(this.outputs);
            Object[] outputElements3 = ListTraversal.elements(outputList3);
            for (int outputIndex3 = 0, outputCount4 = outputList3.size(); outputIndex3 < outputCount4; outputIndex3++) {
                var output = ListTraversal.get(outputList3, outputElements3, outputIndex3);
                if (what.matches(output)) {
                    tot = KeyAmounts.add(what, tot, output.amount());
                }
            }
        }

        if (assemblerSimulation != null) {
            tot = KeyAmounts.add(what, tot, assemblerSimulation.defaultRemainderAmount(what));
        }
        return tot;
    }

    long getEffectiveOutputCount(AEKey what) {
        long output = getOutputCount(what);
        long input = getInputCount(what);
        if (input <= 0 || output <= input) {
            return output;
        }
        return output - input;
    }

    long getInputCount(AEKey what) {
        long total = 0;

        for (var input : this.inputs) {
            for (var possibleInput : input.getPossibleInputs()) {
                if (what.matches(possibleInput)) {
                    total = KeyAmounts.add(what, total,
                        KeyAmounts.multiply(what, possibleInput.amount(), input.getMultiplier()));
                    break;
                }
            }
        }

        return total;
    }

    void accumulateNet(KeyCounter netByKey) {
        accumulateNet(netByKey, 1);
    }

    void accumulateNet(KeyCounter netByKey, long times) {
        var outputList4 = ListTraversal.randomAccess(this.outputs);
        Object[] outputElements4 = ListTraversal.elements(outputList4);
        for (int outputIndex4 = 0, outputCount5 = outputList4.size(); outputIndex4 < outputCount5; outputIndex4++) {
            var output = ListTraversal.get(outputList4, outputElements4, outputIndex4);
            KeyAmounts.addTo(netByKey, output.what(), KeyAmounts.multiply(output.what(), output.amount(), times));
        }
        if (assemblerSimulation != null) {
            var returned = assemblerSimulation.defaultRemainders();
            if (returned != null)
                for (var entryIterator3 = KeyCounterOps.fastIterator(returned); entryIterator3.hasNext(); ) {
                    var entry = entryIterator3.next();
                KeyAmounts.addTo(netByKey, entry.getKey(), KeyAmounts.multiply(entry.getKey(), entry.getLongValue(), times));
            }
        }
        for (var entry : Object2LongMaps.fastIterable(this.nodes)) {
            var node = entry.getKey();
            KeyAmounts.addTo(netByKey, node.getWhat(),
                -KeyAmounts.multiply(node.getWhat(), node.getTemplateAmount(),
                    KeyAmounts.multiply(node.getWhat(), entry.getLongValue(), times)));
        }
    }

    void accumulateInputKeys(Set<AEKey> inputKeys) {
        for (CraftingTreeNode node : this.nodes.keySet()) {
            inputKeys.add(node.getWhat());
        }
    }

    boolean hasMultiplePaths() {
        for (var entry : Object2LongMaps.fastIterable(nodes)) {
            if (entry.getKey().hasMultiplePaths()) {
                return true;
            }
        }
        return false;
    }

    void resetPossible() {
        this.possible = true;
        this.reusablePreview = null;
        this.treeRequestTimes = 0;
        this.treeInputDisplayAmounts.clear();
        for (CraftingTreeNode node : this.nodes.keySet()) {
            node.resetPossible();
        }
    }

    public IPatternDetails getDetails() {
        return this.details;
    }

    @Nullable AEKey getRequestedKey() {
        return parent == null ? null : parent.getWhat();
    }

    public List<PatternContainerGroup> getMachineGroups() {
        return getMachineInfo().groups();
    }

    public Map<PatternContainerGroup, List<CraftingSupplierLocation>> getMachineLocations() {
        return getMachineInfo().locations();
    }

    private MachineInfo getMachineInfo() {
        var result = this.machineInfo;
        if (result == null) {
            result = this.job.getMachineInfo(this.details);
            this.machineInfo = result;
        }
        return result;
    }

    public Object2LongLinkedOpenHashMap<CraftingTreeNode> getNodes() {
        return nodes;
    }

    public record MachineInfo(List<PatternContainerGroup> groups,
                              Map<PatternContainerGroup, List<CraftingSupplierLocation>> locations) {
        public MachineInfo {
            groups = List.copyOf(groups);
            var copiedLocations = new Object2ObjectLinkedOpenHashMap<PatternContainerGroup,
                List<CraftingSupplierLocation>>();
            var groupList = ListTraversal.randomAccess(groups);
            Object[] groupElements = ListTraversal.elements(groupList);
            for (int groupIndex = 0, groupCount = groupList.size(); groupIndex < groupCount; groupIndex++) {
                var group = ListTraversal.get(groupList, groupElements, groupIndex);
                var groupLocations = locations.get(group);
                if (groupLocations != null) {
                    copiedLocations.put(group, List.copyOf(groupLocations));
                }
            }
            locations = Collections.unmodifiableMap(copiedLocations);
        }
    }

    private record Preview(CraftingSimulationState parent, ChildCraftingSimulationState state, long times,
                           long intermediateFinalOutputAmount, KeyCounter recursiveMissingSeeds,
                           KeyCounter clearedRecursiveMissingSeeds,
                           Set<AEKey> realSeededRecursiveRequests,
                           Set<AEKey> realRecursiveSeeds,
                           Set<AEKey> realSeededRecursiveKeys,
                           Reference2LongMap<CraftingTreeNode> recursiveDisplayRequestsDelta) {
    }

    record DisplayMarker(long treeRequestTimes,
                         Object2LongLinkedOpenHashMap<CraftingTreeNode> treeInputDisplayAmounts) {
    }
}
