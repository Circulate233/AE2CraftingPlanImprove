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
import com.ae2cpi.crafting.CraftingMetadataReplayContext;
import com.ae2cpi.crafting.CraftingPlan;
import com.ae2cpi.crafting.KeyAmounts;
import com.ae2cpi.crafting.ImprovedCraftingCalculation;
import com.google.common.collect.Iterables;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.RandomAccess;

public abstract class CraftingSimulationState implements ICraftingSimulationState {
    /**
     * Partial cache of the parent's items, never modified.
     */
    private final KeyCounter unmodifiedCache;
    private java.util.List<AEKey> readGroups;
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
        result.addAll(source);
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
        for (Object2LongMap.Entry<IPatternDetails> entry : this.crafts.object2LongEntrySet()) {
            var outputs = entry.getKey().getOutputs();
            if (outputs instanceof RandomAccess) {
                for (int i = 0, size = outputs.size(); i < size; i++) {
                    var output = outputs.get(i);
                    if (what.matches(output)) {
                        amount = KeyAmounts.add(what, amount,
                            KeyAmounts.multiply(what, output.amount(), entry.getLongValue()));
                    }
                }
            } else {
                for (var output : outputs) {
                    if (what.matches(output)) {
                        amount = KeyAmounts.add(what, amount,
                            KeyAmounts.multiply(what, output.amount(), entry.getLongValue()));
                    }
                }
            }
        }
        return amount;
    }

    public long getNetCraftedAmount(AEKey what) {
        long amount = 0;
        for (Object2LongMap.Entry<IPatternDetails> entry : this.crafts.object2LongEntrySet()) {
            var pattern = entry.getKey();
            long net = 0;
            for (var output : pattern.getOutputs()) {
                if (what.matches(output)) {
                    net = KeyAmounts.add(what, net, output.amount());
                }
            }
            if (net <= 0) {
                continue;
            }
            for (var input : pattern.getInputs()) {
                var possibleInputs = input.getPossibleInputs();
                if (possibleInputs.length > 0 && what.matches(possibleInputs[0])) {
                    net = KeyAmounts.subtract(what, net,
                        KeyAmounts.multiply(what, possibleInputs[0].amount(), input.getMultiplier()));
                }
            }
            if (net > 0) {
                amount = KeyAmounts.add(what, amount, KeyAmounts.multiply(what, net, entry.getLongValue()));
            }
        }
        return amount;
    }

    public void ignore(AEKey stack) {
        cacheFuzzy(stack);
        unmodifiedCache.set(stack, 0);
        modifiableCache.set(stack, 0);
    }

    public void recordInventoryReads() {
        readGroups = new java.util.ArrayList<>();
    }

    public InventorySnapshot inventoryReads() {
        return new InventorySnapshot(copy(unmodifiedCache), java.util.List.copyOf(readGroups),
            copy(unmodifiedPseudoItems), java.util.List.copyOf(loadedPseudoKeys));
    }

    public record InventorySnapshot(KeyCounter amounts, java.util.List<AEKey> groups,
                                    KeyCounter pseudoAmounts, java.util.List<AEKey> pseudoKeys) {
        public boolean matches(CraftingSimulationState inventory) {
            for (var entry : amounts) {
                if (inventory.getAvailableAmount(entry.getKey()) != entry.getLongValue()) return false;
            }
            for (var group : groups) {
                for (var key : inventory.findFuzzyTemplates(group)) {
                    if (inventory.getAvailableAmount(key) != amounts.get(key)) return false;
                }
            }
            for (var key : pseudoKeys) {
                if (inventory.extractPseudo(key, Long.MAX_VALUE, Actionable.SIMULATE) != pseudoAmounts.get(key)) return false;
            }
            return true;
        }
    }

    public void applyDiff(CraftingSimulationState parent) {
        freezeDiff().applyTo(parent);
    }

    public CraftingSimulationDiff freezeDiff() {
        var inventoryDelta = new KeyCounter();
        var inventoryKeys = new ReferenceOpenHashSet<AEKey>();
        for (var entry : unmodifiedCache) inventoryKeys.add(entry.getKey());
        for (var entry : modifiableCache) inventoryKeys.add(entry.getKey());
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

    void applyDiff(CraftingSimulationDiff diff) {
        // Preflight only the entries that can overflow. Replaying a small branch must not copy unrelated inventory.
        for (var entry : diff.inventoryDelta) {
            if (entry.getLongValue() > 0) {
                var key = entry.getKey();
                cacheFuzzy(key);
                KeyAmounts.add(key, modifiableCache.get(key), entry.getLongValue());
            }
        }
        for (var entry : diff.pseudoItems) {
            if (entry.getLongValue() > 0) {
                var key = entry.getKey();
                cachePseudo(key);
                KeyAmounts.add(key, pseudoItems.get(key), entry.getLongValue());
            }
        }
        for (var entry : diff.emittedItems) {
            KeyAmounts.add(entry.getKey(), emittedItems.get(entry.getKey()), entry.getLongValue());
        }
        for (var entry : diff.crafts.object2LongEntrySet()) {
            Math.addExact(crafts.getLong(entry.getKey()), entry.getLongValue());
        }

        // It's important to apply this here to ensure that the extract below doesn't make us count some stacks twice.
        for (var entry : diff.requiredExtract) {
            var key = entry.getKey();
            // To compute the new parent max difference during the processing of the child's queries:
            // Take current parent difference, and add required extract (= max difference observed in the child).
            long currentDifference = LongMath.saturatedSubtract(
                this.unmodifiedCache.get(key), this.modifiableCache.get(key));
            long delta = LongMath.saturatedAdd(currentDifference, entry.getLongValue());
            this.updateRequiredExtract(key, delta);
        }

        for (var entry : diff.inventoryDelta) {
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

        for (var toEmit : diff.emittedItems) {
            this.emitItems(toEmit.getKey(), toEmit.getLongValue());
        }

        for (var pseudoItem : diff.pseudoItems) {
            long delta = pseudoItem.getLongValue();
            if (delta > 0) {
                this.insertPseudo(pseudoItem.getKey(), delta, Actionable.MODULATE);
            } else if (delta < 0
                && this.extractPseudo(pseudoItem.getKey(), -delta, Actionable.MODULATE) != -delta) {
                throw new IllegalStateException("Failed to extract pseudo item from parent. This is a bug!");
            }
        }

        this.addBytes(diff.bytes);

        for (Object2LongMap.Entry<IPatternDetails> entry : diff.crafts.object2LongEntrySet()) {
            this.addCrafting(entry.getKey(), entry.getLongValue());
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
