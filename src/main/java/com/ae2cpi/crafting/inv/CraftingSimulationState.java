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

package com.ae2cpi.crafting.inv;

import appeng.api.config.Actionable;
import appeng.api.config.FuzzyMode;
import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.AEKey2LongMap;
import com.ae2cpi.crafting.CraftingMetadataReplayContext;
import com.ae2cpi.crafting.CraftingPlan;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.ae2cpi.crafting.KeyAmounts;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.util.CollectionLoops;
import com.ae2cpi.util.ListTraversal;
import com.google.common.collect.Iterables;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.RandomAccess;
import java.util.function.Consumer;

public abstract class CraftingSimulationState implements ICraftingSimulationState {
    /**
     * Partial cache of the parent's items, never modified.
     */
    private final KeyCounter unmodifiedCache;
    private List<AEKey> readGroups;
    /**
     * Partial cache of the parent's items, but modifiable. The different between this cache and the unmodified cache is
     * the items that were injected/extracted.
     */
    private final KeyCounter modifiableCache;
    /**
     * Primary keys whose fuzzy variants have been loaded into the local caches.
     */
    private final ReferenceOpenHashSet<Object> loadedFuzzyGroups;
    /**
     * List of items to emit.
     */
    private final KeyCounter emittedItems;
    /**
     * Virtual outputs produced by pseudo patterns during planning. They may satisfy later pseudo-pattern inputs, but do
     * not count as real simulated inventory or as network extraction requirements.
     */
    private final KeyCounter pseudoItems;
    /**
     * Initial pseudo inventory loaded from the parent, used to freeze signed pseudo deltas.
     */
    private final KeyCounter unmodifiedPseudoItems;
    private final ReferenceOpenHashSet<AEKey> loadedPseudoKeys;
    /**
     * Inputs supplied by graph boundaries while previewing a local compatibility unit.
     */
    private final KeyCounter boundaryItems;
    private final Object2LongOpenHashMap<IPatternDetails> crafts = new Object2LongOpenHashMap<>();
    /**
     * Minimum amount of each item that needs to be extracted from the network. This is the maximum of (unmodified -
     * modifiable).
     */
    private final KeyCounter requiredExtract;
    /**
     * Byte count.
     */
    private double bytes = 0;

    protected CraftingSimulationState() {
        this.unmodifiedCache = new KeyCounter();
        this.modifiableCache = new KeyCounter();
        this.loadedFuzzyGroups = new ReferenceOpenHashSet<>();
        this.emittedItems = new KeyCounter();
        this.pseudoItems = new KeyCounter();
        this.unmodifiedPseudoItems = new KeyCounter();
        this.loadedPseudoKeys = new ReferenceOpenHashSet<>();
        this.boundaryItems = new KeyCounter();
        this.requiredExtract = new KeyCounter();
        this.crafts.defaultReturnValue(0);
    }

    public static CraftingPlan buildCraftingPlan(CraftingSimulationState state,
                                                 ImprovedCraftingCalculation calculation, long calculatedAmount) {
        return buildCraftingPlan(state, calculation, calculatedAmount,
            calculation.metadataReplayContext(calculatedAmount));
    }

    public static CraftingPlan buildCraftingPlan(CraftingSimulationState state,
                                                 ImprovedCraftingCalculation calculation, long calculatedAmount,
                                                 @Nullable CraftingMetadataReplayContext replayContext) {
        var plan = new CraftingPlan(
            new GenericStack(calculation.getOutput(), calculatedAmount),
            (long) Math.ceil(state.bytes),
            calculation.isSimulation(),
            calculation.hasMultiplePaths(),
            state.requiredExtract,
            state.emittedItems,
            calculation.getMissingItems(),
            calculation.getIntermediateFinalOutputAmount(),
            state.crafts,
            calculation.getTree(),
            calculation.getTemporaryProviders(),
            replayContext,
            calculation.getAttemptMetrics(), calculation.circulatesFinalOutput());
        plan.captureReserveTargets(calculation);
        return plan;
    }

    private static KeyCounter copy(KeyCounter source) {
        var result = new KeyCounter();
        KeyCounterOps.addAll(result, source);
        return result;
    }

    protected abstract long simulateExtractParent(AEKey what);

    protected abstract Iterable<AEKey> findFuzzyParent(AEKey input);

    protected long simulateExtractPseudoParent(AEKey what) {
        return 0;
    }

    private void cachePseudo(AEKey what) {
        if (this.loadedPseudoKeys.add(what)) {
            long amount = simulateExtractPseudoParent(what);
            KeyAmounts.addTo(pseudoItems, what, amount);
            this.unmodifiedPseudoItems.add(what, amount);
        }
    }

    private void cacheFuzzy(AEKey what) {
        if (!loadedFuzzyGroups.add(what.getPrimaryKey())) {
            return;
        }

        if (readGroups != null) readGroups.add(what);
        for (var keyToCache : findFuzzyParent(what)) {
            var extracted = simulateExtractParent(keyToCache);
            modifiableCache.add(keyToCache, extracted);
            unmodifiedCache.add(keyToCache, extracted);
        }
    }

    @Override
    public void insert(AEKey what, long amount, Actionable mode) {
        cacheFuzzy(what);

        if (mode == Actionable.MODULATE) {
            KeyAmounts.addTo(modifiableCache, what, amount);
        }
    }

    private void updateRequiredExtract(AEKey key, long delta) {
        if (delta > 0) {
            long max = Math.max(delta, this.requiredExtract.get(key));
            this.requiredExtract.set(key, max);
        }
    }

    @Override
    public long extract(AEKey what, long amount, Actionable mode) {
        long boundaryExtracted = Math.min(this.boundaryItems.get(what), amount);
        if (mode == Actionable.MODULATE && boundaryExtracted > 0) {
            this.boundaryItems.remove(what, boundaryExtracted);
        }
        if (boundaryExtracted == amount) {
            return boundaryExtracted;
        }

        cacheFuzzy(what);

        var cachedAmount = modifiableCache.get(what);
        if (cachedAmount == 0)
            return boundaryExtracted;

        long extracted = Math.min(cachedAmount, amount - boundaryExtracted);
        if (mode == Actionable.MODULATE) {
            modifiableCache.remove(what, extracted);
        }

        if (mode == Actionable.MODULATE) {
            updateRequiredExtract(what, unmodifiedCache.get(what) - modifiableCache.get(what));
        }

        return boundaryExtracted + extracted;
    }

    @Nullable
    @Override
    public Iterable<AEKey> findFuzzyTemplates(AEKey input) {
        if (input == null)
            return Collections.emptyList();
        cacheFuzzy(input);

        return Iterables.transform(
            Iterables.filter(modifiableCache.findFuzzy(input, FuzzyMode.IGNORE_ALL), entry -> entry.getLongValue() > 0),
            Object2LongMap.Entry::getKey);
    }

    @Override
    public void emitItems(AEKey what, long amount) {
        KeyAmounts.addTo(emittedItems, what, amount);
    }

    public void insertPseudo(AEKey what, long amount, Actionable mode) {
        cachePseudo(what);
        if (mode == Actionable.MODULATE) {
            KeyAmounts.addTo(pseudoItems, what, amount);
        }
    }

    public void insertBoundary(AEKey what, long amount) {
        if (amount > 0) {
            KeyAmounts.addTo(boundaryItems, what, amount);
        }
    }

    /**
     * Extracts virtual pseudo outputs. This intentionally does not update requiredExtract because pseudo outputs are
     * never pulled from network storage.
     */
    public long extractPseudo(AEKey what, long amount, Actionable mode) {
        cachePseudo(what);
        var available = this.pseudoItems.get(what);
        if (available == 0) {
            return 0;
        }

        long extracted = Math.min(available, amount);
        if (mode == Actionable.MODULATE) {
            this.pseudoItems.remove(what, extracted);
        }
        return extracted;
    }

    public double getBytes() {
        return bytes;
    }

    @Override
    public void addBytes(double bytes) {
        this.bytes += bytes;
    }

    @Override
    public void addCrafting(IPatternDetails details, long crafts) {
        KeyAmounts.addExact(this.crafts, details, crafts);
    }

    public void prepareCraftingCapacity(int expected) {
        this.crafts.ensureCapacity(expected);
    }

    public void applyIndexedResult(AEKey key, long initial, long remaining, long required) {
        cacheFuzzy(key);
        if (remaining < 0 || required < 0 || required > initial
            || boundaryItems.get(key) != 0 || modifiableCache.get(key) != initial)
            throw new IllegalStateException("Indexed inventory does not match its source");
        // Intermediate items produced and fully consumed inside the numeric ledger need no variant-map entry.
        if (remaining != initial) modifiableCache.set(key, remaining);
        updateRequiredExtract(key, KeyAmounts.add(key, unmodifiedCache.get(key) - initial, required));
    }

    public long getOriginalAmount(AEKey what) {
        cacheFuzzy(what);
        return this.unmodifiedCache.get(what);
    }

    public long getRequiredExtractAmount(AEKey what) {
        return this.requiredExtract.get(what);
    }

    public long getAvailableAmount(AEKey what) {
        cacheFuzzy(what);
        return LongMath.saturatedAdd(this.modifiableCache.get(what), this.boundaryItems.get(what));
    }

    public long getAvailableNonProducedAmount(AEKey what) {
        cacheFuzzy(what);
        return Math.max(0, this.unmodifiedCache.get(what) - this.requiredExtract.get(what));
    }

    public long returnExtractedForReserve(AEKey what, long amount) {
        cacheFuzzy(what);
        long returned = Math.min(amount, this.requiredExtract.get(what));
        if (returned <= 0) {
            return 0;
        }

        this.requiredExtract.remove(what, returned);
        this.modifiableCache.add(what, returned);
        return returned;
    }

    public long getCraftedAmount(AEKey what) {
        long amount = 0;
        for (var entryIterator9 = Object2LongMaps.fastIterator(this.crafts); entryIterator9.hasNext(); ) {
            Object2LongMap.Entry<IPatternDetails> entry = entryIterator9.next();
            var outputs = entry.getKey().getOutputs();
            if (outputs instanceof RandomAccess) {
                var outputsList = ListTraversal.randomAccess(outputs);
                Object[] outputsElements = ListTraversal.elements(outputsList);
                int outputsSize = outputsList.size();
                for (int i = 0, size = outputsSize; i < size; i++) {
                    var output = ListTraversal.get(outputsList, outputsElements, i);
                    if (what.matches(output)) {
                        amount = KeyAmounts.add(what, amount,
                            KeyAmounts.multiply(what, output.amount(), entry.getLongValue()));
                    }
                }
            } else {
                var outputList = ListTraversal.randomAccess(outputs);
                Object[] outputElements = ListTraversal.elements(outputList);
                for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                    var output = ListTraversal.get(outputList, outputElements, outputIndex);
                    if (what.matches(output)) {
                        amount = KeyAmounts.add(what, amount,
                            KeyAmounts.multiply(what, output.amount(), entry.getLongValue()));
                    }
                }
            }
        }
        return amount;
    }

    /**
     * Sum positive per-recipe net output for all requested keys in one pass over the plan.
     * A returned catalyst contributes no net output and must be present before the first craft.
     */
    public void addNetCraftedAmounts(AEKey2LongMap requested) {
        if (requested.isEmpty()) return;
        var produced = new AEKey2LongMap.CheckedOpenHashMap();
        Consumer<GenericStack> collect = output -> {
            if (requested.containsKey(output.what())) produced.addTo(output.what(), output.amount());
        };
        for (var it = Object2LongMaps.fastIterator(crafts); it.hasNext(); ) {
            var entry = it.next();
            var pattern = entry.getKey();
            CollectionLoops.forEach(pattern.getOutputs(), collect);
            if (produced.isEmpty()) continue;
            for (var input : pattern.getInputs()) {
                var options = input.getPossibleInputs();
                if (options.length == 0) continue;
                var first = options[0];
                var key = first.what();
                if (produced.containsKey(key))
                    produced.addTo(key, -KeyAmounts.multiply(key, first.amount(), input.getMultiplier()));
            }
            for (var outputs = Object2LongMaps.fastIterator(produced); outputs.hasNext(); ) {
                var output = outputs.next();
                long net = output.getLongValue();
                if (net > 0) requested.addTo(output.getKey(),
                    KeyAmounts.multiply(output.getKey(), net, entry.getLongValue()));
            }
            produced.clear();
        }
    }

    public void ignore(AEKey stack) {
        cacheFuzzy(stack);
        unmodifiedCache.set(stack, 0);
        modifiableCache.set(stack, 0);
    }

    public void recordInventoryReads() {
        readGroups = new ObjectArrayList<>();
    }

    public InventorySnapshot inventoryReads() {
        return new InventorySnapshot(copy(unmodifiedCache), List.copyOf(readGroups),
            copy(unmodifiedPseudoItems), List.copyOf(loadedPseudoKeys));
    }

    public CraftingSimulationDiff freezeDiff() {
        var inventoryDelta = new KeyCounter();
        var inventoryKeys = new ReferenceOpenHashSet<AEKey>();
        for (var entryIterator2 = KeyCounterOps.fastIterator(unmodifiedCache); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            inventoryKeys.add(entry.getKey());
        }
        for (var entryIterator3 = KeyCounterOps.fastIterator(modifiableCache); entryIterator3.hasNext(); ) {
            var entry = entryIterator3.next();
            inventoryKeys.add(entry.getKey());
        }
        for (var key : inventoryKeys) {
            long delta = modifiableCache.get(key) - unmodifiedCache.get(key);
            if (delta != 0) {
                inventoryDelta.add(key, delta);
            }
        }
        var pseudoDelta = new KeyCounter();
        for (var key : loadedPseudoKeys) {
            long delta = pseudoItems.get(key) - unmodifiedPseudoItems.get(key);
            if (delta != 0) {
                pseudoDelta.add(key, delta);
            }
        }
        return new CraftingSimulationDiff(requiredExtract, inventoryDelta, emittedItems, pseudoDelta, crafts, bytes);
    }

    public void applyDiff(CraftingSimulationState parent) {
        freezeDiff().applyTo(parent);
    }

    void applyDiff(CraftingSimulationDiff diff) {
        // Preflight only the entries that can overflow. Replaying a small branch must not copy unrelated inventory.
        for (var entryIterator4 = KeyCounterOps.fastIterator(diff.inventoryDelta); entryIterator4.hasNext(); ) {
            var entry = entryIterator4.next();
            if (entry.getLongValue() > 0) {
                var key = entry.getKey();
                cacheFuzzy(key);
                KeyAmounts.add(key, modifiableCache.get(key), entry.getLongValue());
            }
        }
        for (var entryIterator5 = KeyCounterOps.fastIterator(diff.pseudoItems); entryIterator5.hasNext(); ) {
            var entry = entryIterator5.next();
            if (entry.getLongValue() > 0) {
                var key = entry.getKey();
                cachePseudo(key);
                KeyAmounts.add(key, pseudoItems.get(key), entry.getLongValue());
            }
        }
        for (var entryIterator6 = KeyCounterOps.fastIterator(diff.emittedItems); entryIterator6.hasNext(); ) {
            var entry = entryIterator6.next();
            KeyAmounts.add(entry.getKey(), emittedItems.get(entry.getKey()), entry.getLongValue());
        }
        for (var entryIterator11 = Object2LongMaps.fastIterator(diff.crafts); entryIterator11.hasNext(); ) {
            var entry = entryIterator11.next();
            Math.addExact(crafts.getLong(entry.getKey()), entry.getLongValue());
        }

        // It's important to apply this here to ensure that the extract below doesn't make us count some stacks twice.
        for (var entryIterator7 = KeyCounterOps.fastIterator(diff.requiredExtract); entryIterator7.hasNext(); ) {
            var entry = entryIterator7.next();
            var key = entry.getKey();
            // To compute the new parent max difference during the processing of the child's queries:
            // Take current parent difference, and add required extract (= max difference observed in the child).
            long currentDifference = LongMath.saturatedSubtract(
                this.unmodifiedCache.get(key), this.modifiableCache.get(key));
            long delta = LongMath.saturatedAdd(currentDifference, entry.getLongValue());
            this.updateRequiredExtract(key, delta);
        }

        for (var entryIterator8 = KeyCounterOps.fastIterator(diff.inventoryDelta); entryIterator8.hasNext(); ) {
            var entry = entryIterator8.next();
            long sizeDelta = entry.getLongValue();

            if (sizeDelta > 0) {
                this.insert(entry.getKey(), sizeDelta, Actionable.MODULATE);
            } else if (sizeDelta < 0) {
                long newStackSize = -sizeDelta;
                var reallyExtracted = this.extract(entry.getKey(), newStackSize, Actionable.MODULATE);

                if (reallyExtracted != -sizeDelta) {
                    throw new IllegalStateException("Failed to extract from parent. This is a bug!");
                }
            }
        }

        for (var toEmitIterator = KeyCounterOps.fastIterator(diff.emittedItems); toEmitIterator.hasNext(); ) {
            var toEmit = toEmitIterator.next();
            this.emitItems(toEmit.getKey(), toEmit.getLongValue());
        }

        for (var pseudoItemIterator = KeyCounterOps.fastIterator(diff.pseudoItems); pseudoItemIterator.hasNext(); ) {
            var pseudoItem = pseudoItemIterator.next();
            long delta = pseudoItem.getLongValue();
            if (delta > 0) {
                this.insertPseudo(pseudoItem.getKey(), delta, Actionable.MODULATE);
            } else if (delta < 0
                && this.extractPseudo(pseudoItem.getKey(), -delta, Actionable.MODULATE) != -delta) {
                throw new IllegalStateException("Failed to extract pseudo item from parent. This is a bug!");
            }
        }

        this.addBytes(diff.bytes);

        for (var entryIterator12 = Object2LongMaps.fastIterator(diff.crafts); entryIterator12.hasNext(); ) {
            Object2LongMap.Entry<IPatternDetails> entry = entryIterator12.next();
            this.addCrafting(entry.getKey(), entry.getLongValue());
        }
    }

    public record InventorySnapshot(KeyCounter amounts, List<AEKey> groups,
                                    KeyCounter pseudoAmounts, List<AEKey> pseudoKeys) {
        public boolean matches(CraftingSimulationState inventory) {
            for (var entryIterator = KeyCounterOps.fastIterator(amounts); entryIterator.hasNext(); ) {
                var entry = entryIterator.next();
                if (inventory.getAvailableAmount(entry.getKey()) != entry.getLongValue()) return false;
            }
            var groupList = ListTraversal.randomAccess(groups);
            Object[] groupElements = ListTraversal.elements(groupList);
            for (int groupIndex = 0, groupCount = groupList.size(); groupIndex < groupCount; groupIndex++) {
                var group = ListTraversal.get(groupList, groupElements, groupIndex);
                for (var key : inventory.findFuzzyTemplates(group)) {
                    if (inventory.getAvailableAmount(key) != amounts.get(key)) return false;
                }
            }
            var keyList = ListTraversal.randomAccess(pseudoKeys);
            Object[] keyElements = ListTraversal.elements(keyList);
            for (int keyIndex = 0, keyCount = keyList.size(); keyIndex < keyCount; keyIndex++) {
                var key = ListTraversal.get(keyList, keyElements, keyIndex);
                if (inventory.extractPseudo(key, Long.MAX_VALUE, Actionable.SIMULATE) != pseudoAmounts.get(key)) return false;
            }
            return true;
        }
    }

    public Object2LongMap<IPatternDetails> getCrafts() {
        return crafts;
    }

    public KeyCounter getExtractedItems() {
        return requiredExtract;
    }

    public KeyCounter getEmittedItems() {
        return emittedItems;
    }

    public KeyCounter getPseudoItems() {
        return pseudoItems;
    }

    public KeyCounter getModifiableCache() {
        return modifiableCache;
    }
}
