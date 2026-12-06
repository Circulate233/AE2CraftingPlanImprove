package com.ae2cpi.crafting.inv;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.KeyAmounts;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.crafting.PseudoPatternDetails;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.util.Set;

/**
 * Frozen, repeatable changes produced by an isolated crafting simulation.
 */
public final class CraftingSimulationDiff {
    final KeyCounter requiredExtract;
    final KeyCounter inventoryDelta;
    final KeyCounter emittedItems;
    final KeyCounter pseudoItems;
    final Object2LongMap<IPatternDetails> crafts;
    final double bytes;

    CraftingSimulationDiff(KeyCounter requiredExtract, KeyCounter inventoryDelta,
                           KeyCounter emittedItems, KeyCounter pseudoItems,
                           Object2LongMap<IPatternDetails> crafts, double bytes) {
        this.requiredExtract = copy(requiredExtract);
        this.inventoryDelta = copy(inventoryDelta);
        this.emittedItems = copy(emittedItems);
        this.pseudoItems = copy(pseudoItems);
        this.crafts = new Object2LongOpenHashMap<>(crafts);
        this.bytes = bytes;
    }

    private static KeyCounter copy(KeyCounter source) {
        var result = new KeyCounter();
        KeyCounterOps.addAll(result, source);
        return result;
    }

    private static KeyCounter divide(KeyCounter source, long divisor) {
        var result = new KeyCounter();
        for (var entryIterator = KeyCounterOps.fastIterator(source); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            if (entry.getLongValue() % divisor != 0) {
                throw new ArithmeticException("Crafting diff is not divisible");
            }
            result.add(entry.getKey(), entry.getLongValue() / divisor);
        }
        return result;
    }

    private static KeyCounter scaleCeil(KeyCounter source, long targetTimes, long baseTimes) {
        var result = new KeyCounter();
        for (var entryIterator2 = KeyCounterOps.fastIterator(source); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            result.add(entry.getKey(), scalePositiveCeil(entry.getLongValue(), targetTimes, baseTimes));
        }
        return result;
    }

    private static KeyCounter scaleSignedCeil(KeyCounter source, long targetTimes, long baseTimes) {
        var result = new KeyCounter();
        for (var entryIterator3 = KeyCounterOps.fastIterator(source); entryIterator3.hasNext(); ) {
            var entry = entryIterator3.next();
            long value = entry.getLongValue();
            long scaled = value < 0
                ? Math.negateExact(scalePositiveCeil(Math.negateExact(value), targetTimes, baseTimes))
                : scalePositiveCeil(value, targetTimes, baseTimes);
            result.add(entry.getKey(), scaled);
        }
        return result;
    }

    private static long scalePositiveCeil(long value, long targetTimes, long baseTimes) {
        if (value < 0) {
            throw new ArithmeticException("Expected non-negative bundle value");
        }
        long quotient = value / baseTimes;
        long remainder = value % baseTimes;
        long scaled = Math.multiplyExact(quotient, targetTimes);
        if (remainder != 0) {
            scaled = Math.addExact(scaled,
                Math.floorDiv(Math.addExact(Math.multiplyExact(remainder, targetTimes), baseTimes - 1), baseTimes));
        }
        return scaled;
    }

    private static KeyCounter scale(KeyCounter source, long multiplier) {
        var result = new KeyCounter();
        for (var entryIterator4 = KeyCounterOps.fastIterator(source); entryIterator4.hasNext(); ) {
            var entry = entryIterator4.next();
            result.add(entry.getKey(), Math.multiplyExact(entry.getLongValue(), multiplier));
        }
        return result;
    }

    public void applyTo(CraftingSimulationState parent) {
        if (!canApplyTo(parent)) {
            throw new IllegalStateException("Crafting diff cannot be applied to parent state");
        }
        parent.applyDiff(this);
    }

    private static boolean hasNonUnitOutput(IPatternDetails pattern) {
        var outputList = ListTraversal.randomAccess(pattern.getOutputs());
        Object[] outputElements = ListTraversal.elements(outputList);
        for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
            var output = ListTraversal.get(outputList, outputElements, outputIndex);
            if (output.amount() != 1) return true;
        }
        return false;
    }

    /**
     * Moves outside stock withdrawals into the graph boundary, retaining returned items as local outputs.
     */
    public CraftingSimulationDiff separateBoundaryInputs(Set<AEKey> scope, KeyCounter boundaries) {
        var required = copy(requiredExtract);
        var delta = copy(inventoryDelta);
        for (var entryIterator5 = KeyCounterOps.fastIterator(requiredExtract); entryIterator5.hasNext(); ) {
            var entry = entryIterator5.next();
            var key = entry.getKey();
            if (scope.contains(key) || entry.getLongValue() <= 0) continue;
            long amount = entry.getLongValue();
            required.set(key, 0);
            KeyAmounts.addTo(boundaries, key, amount);
            KeyAmounts.addTo(delta, key, amount);
        }
        return new CraftingSimulationDiff(required, delta, emittedItems, pseudoItems, crafts, bytes);
    }

    public double getBytes() {
        return this.bytes;
    }

    public boolean canApplyTo(CraftingSimulationState parent) {
        // Directly check the peak extraction requirements instead of replaying the whole diff into a child state.
        // requiredExtract records the maximum amount each key needs to be available at any point during the recorded
        // simulation, so it also covers net-negative inventory deltas below.
        for (var entryIterator6 = KeyCounterOps.fastIterator(this.requiredExtract); entryIterator6.hasNext(); ) {
            var entry = entryIterator6.next();
            if (parent.getAvailableAmount(entry.getKey()) < entry.getLongValue()) {
                return false;
            }
        }
        for (var entryIterator7 = KeyCounterOps.fastIterator(this.pseudoItems); entryIterator7.hasNext(); ) {
            var entry = entryIterator7.next();
            if (entry.getLongValue() < 0
                && parent.extractPseudo(entry.getKey(), -entry.getLongValue(), Actionable.SIMULATE) < -entry.getLongValue()) {
                return false;
            }
        }
        return true;
    }

    @Nullable
    public CraftingSimulationDiff normalizeStrict(long divisor) {
        if (divisor <= 0 || !Double.isFinite(this.bytes)) {
            return null;
        }
        try {
            var normalized = new CraftingSimulationDiff(
                divide(this.requiredExtract, divisor),
                divide(this.inventoryDelta, divisor),
                divide(this.emittedItems, divisor),
                divide(this.pseudoItems, divisor),
                divideCrafts(divisor),
                this.bytes / divisor);
            return normalized.isStrictLinearUnit() ? normalized : null;
        } catch (ArithmeticException notDivisible) {
            return null;
        }
    }

    @Nullable
    public CraftingSimulationDiff scaleCeil(long targetTimes, long baseTimes) {
        if (targetTimes <= 0 || baseTimes <= 0) {
            return null;
        }
        if (targetTimes == baseTimes) {
            return this;
        }
        try {
            double multiplier = (double) targetTimes / baseTimes;
            double scaledBytes = this.bytes * multiplier;
            if (!Double.isFinite(scaledBytes)) {
                return null;
            }
            return new CraftingSimulationDiff(
                scaleCeil(this.requiredExtract, targetTimes, baseTimes),
                scaleSignedCeil(this.inventoryDelta, targetTimes, baseTimes),
                scaleCeil(this.emittedItems, targetTimes, baseTimes),
                scaleCeil(this.pseudoItems, targetTimes, baseTimes),
                scaleCraftsCeil(targetTimes, baseTimes),
                scaledBytes);
        } catch (ArithmeticException overflow) {
            return null;
        }
    }

    @Nullable
    public CraftingSimulationDiff scaleStrict(long multiplier) {
        if (multiplier <= 0 || !isStrictLinearUnit()) {
            return null;
        }
        try {
            double scaledBytes = this.bytes * multiplier;
            if (!Double.isFinite(scaledBytes)) {
                return null;
            }
            return new CraftingSimulationDiff(
                scale(this.requiredExtract, multiplier),
                scale(this.inventoryDelta, multiplier),
                scale(this.emittedItems, multiplier),
                scale(this.pseudoItems, multiplier),
                scaleCrafts(multiplier),
                scaledBytes);
        } catch (ArithmeticException overflow) {
            return null;
        }
    }

    public boolean isStrictLinearUnit() {
        if (!Double.isFinite(this.bytes)) {
            return false;
        }
        for (var entryIterator8 = KeyCounterOps.fastIterator(this.inventoryDelta); entryIterator8.hasNext(); ) {
            var entry = entryIterator8.next();
            if (entry.getLongValue() == Long.MIN_VALUE) {
                return false;
            }
            long expectedExtract = entry.getLongValue() < 0 ? -entry.getLongValue() : 0;
            if (this.requiredExtract.get(entry.getKey()) != expectedExtract) {
                return false;
            }
        }
        for (var entryIterator9 = KeyCounterOps.fastIterator(this.requiredExtract); entryIterator9.hasNext(); ) {
            var entry = entryIterator9.next();
            if (entry.getLongValue() != Math.max(0, -this.inventoryDelta.get(entry.getKey()))) {
                return false;
            }
        }
        for (var entry : Object2LongMaps.fastIterable(this.crafts)) {
            if (entry.getLongValue() < 0
                || PseudoPatternDetails.isPseudo(entry.getKey())
                || hasNonUnitOutput(entry.getKey())) {
                return false;
            }
        }
        return true;
    }

    private Object2LongMap<IPatternDetails> divideCrafts(long divisor) {
        var result = new Object2LongOpenHashMap<IPatternDetails>();
        for (var entry : Object2LongMaps.fastIterable(this.crafts)) {
            if (entry.getLongValue() % divisor != 0) {
                throw new ArithmeticException("Crafting count is not divisible");
            }
            result.put(entry.getKey(), entry.getLongValue() / divisor);
        }
        return result;
    }

    private Object2LongMap<IPatternDetails> scaleCraftsCeil(long targetTimes, long baseTimes) {
        var result = new Object2LongOpenHashMap<IPatternDetails>();
        for (var entry : Object2LongMaps.fastIterable(this.crafts)) {
            result.put(entry.getKey(), scalePositiveCeil(entry.getLongValue(), targetTimes, baseTimes));
        }
        return result;
    }

    private Object2LongMap<IPatternDetails> scaleCrafts(long multiplier) {
        var result = new Object2LongOpenHashMap<IPatternDetails>();
        for (var entry : Object2LongMaps.fastIterable(this.crafts)) {
            result.put(entry.getKey(), Math.multiplyExact(entry.getLongValue(), multiplier));
        }
        return result;
    }

}
