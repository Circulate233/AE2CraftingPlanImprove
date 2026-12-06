package com.ae2cpi.compat.ae2ct;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.CraftingPlan;
import com.ae2cpi.crafting.KeyCounterOps;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;

import java.util.Map;

/**
 * Builds the concrete AE2 plan required by AE2CT only when a plan summary is created.
 */
public final class NativeCraftingPlanProjection {
    private NativeCraftingPlanProjection() {
    }

    public static CraftingPlan project(ICraftingPlan plan) {
        if (plan instanceof CraftingPlan nativePlan) {
            return nativePlan;
        }
        return new CraftingPlan(
            plan.finalOutput(),
            plan.bytes(),
            plan.simulation(),
            plan.multiplePaths(),
            copy(plan.usedItems()),
            copy(plan.emittedItems()),
            copy(plan.missingItems()),
            copyPatternTimes(plan.patternTimes()));
    }

    private static KeyCounter copy(KeyCounter source) {
        var result = new KeyCounter();
        KeyCounterOps.addAll(result, source);
        return result;
    }

    private static Map<IPatternDetails, Long> copyPatternTimes(Map<IPatternDetails, Long> source) {
        var result = new Object2LongLinkedOpenHashMap<IPatternDetails>(source.size());
        if (source instanceof Object2LongMap<?> primitiveMap) {
            for (var entryIterator = Object2LongMaps.fastIterator(primitiveMap); entryIterator.hasNext(); ) {
                var entry = entryIterator.next();
                result.put((IPatternDetails) entry.getKey(), entry.getLongValue());
            }
        } else {
            result.putAll(source);
        }
        return Object2LongMaps.unmodifiable(result);
    }
}
