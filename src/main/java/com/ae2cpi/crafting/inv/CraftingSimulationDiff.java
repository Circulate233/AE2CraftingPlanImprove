package com.ae2cpi.crafting.inv;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.PseudoPatternDetails;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import org.jetbrains.annotations.Nullable;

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
        result.addAll(source);
        return result;
    }

    private static KeyCounter divide(KeyCounter source, long divisor) {
        var result = new KeyCounter();
        for (var entry : source) {
            if (entry.getLongValue() % divisor != 0) {
                throw new ArithmeticException("Crafting diff is not divisible");
            }
            result.add(entry.getKey(), entry.getLongValue() / divisor);
        }
        return result;
    }

    private static KeyCounter scaleCeil(KeyCounter source, long targetTimes, long baseTimes) {
        var result = new KeyCounter();
        for (var entry : source) {
            result.add(entry.getKey(), scalePositiveCeil(entry.getLongValue(), targetTimes, baseTimes));
        }
        return result;
    }

    private static KeyCounter scaleSignedCeil(KeyCounter source, long targetTimes, long baseTimes) {
        var result = new KeyCounter();
        for (var entry : source) {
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
        for (var entry : source) {
            result.add(entry.getKey(), Math.multiplyExact(entry.getLongValue(), multiplier));
        }
        return result;
    }

    public void applyTo(CraftingSimulationState parent) {
        if (!canApplyTo(parent)) {
            throw new IllegalStateException("Crafting diff cannot be applied to parent state");
        }
        var snapshot = parent.snapshot();
        try {
            parent.applyDiff(this);
        } catch (RuntimeException | Error failure) {
            parent.restore(snapshot);
            throw failure;
        }
    }

    public boolean canApplyTo(CraftingSimulationState parent) {
        // Directly check the peak extraction requirements instead of replaying the whole diff into a child state.
        // requiredExtract records the maximum amount each key needs to be available at any point during the recorded
        // simulation, so it also covers net-negative inventory deltas below.
        for (var entry : this.requiredExtract) {
            if (parent.getAvailableAmount(entry.getKey()) < entry.getLongValue()) {
                return false;
            }
        }
        for (var entry : this.pseudoItems) {
            if (entry.getLongValue() < 0
                && parent.getPseudoItems().get(entry.getKey()) < -entry.getLongValue()) {
                return false;
            }
        }
        return true;
    }

    public double getBytes() {
        return this.bytes;
    }

    public boolean isStrictLinearUnit() {
        if (!Double.isFinite(this.bytes)) {
            return false;
        }
        for (var entry : this.inventoryDelta) {
            if (entry.getLongValue() == Long.MIN_VALUE) {
                return false;
            }
            long expectedExtract = entry.getLongValue() < 0 ? -entry.getLongValue() : 0;
            if (this.requiredExtract.get(entry.getKey()) != expectedExtract) {
                return false;
            }
        }
        for (var entry : this.requiredExtract) {
            if (entry.getLongValue() != Math.max(0, -this.inventoryDelta.get(entry.getKey()))) {
                return false;
            }
        }
        for (var entry : this.crafts.object2LongEntrySet()) {
            if (entry.getLongValue() < 0
                || PseudoPatternDetails.isPseudo(entry.getKey())
                || entry.getKey().getOutputs().stream().anyMatch(output -> output.amount() != 1)) {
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

    private Object2LongMap<IPatternDetails> divideCrafts(long divisor) {
        var result = new Object2LongOpenHashMap<IPatternDetails>();
        for (var entry : this.crafts.object2LongEntrySet()) {
            if (entry.getLongValue() % divisor != 0) {
                throw new ArithmeticException("Crafting count is not divisible");
            }
            result.put(entry.getKey(), entry.getLongValue() / divisor);
        }
        return result;
    }

    private Object2LongMap<IPatternDetails> scaleCraftsCeil(long targetTimes, long baseTimes) {
        var result = new Object2LongOpenHashMap<IPatternDetails>();
        for (var entry : this.crafts.object2LongEntrySet()) {
            result.put(entry.getKey(), scalePositiveCeil(entry.getLongValue(), targetTimes, baseTimes));
        }
        return result;
    }

    private Object2LongMap<IPatternDetails> scaleCrafts(long multiplier) {
        var result = new Object2LongOpenHashMap<IPatternDetails>();
        for (var entry : this.crafts.object2LongEntrySet()) {
            result.put(entry.getKey(), Math.multiplyExact(entry.getLongValue(), multiplier));
        }
        return result;
    }
}
