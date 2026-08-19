package com.ae2cpi.compat.ae2ct;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.CraftingPlan;
import it.unimi.dsi.fastutil.objects.Object2LongMap;

import java.util.LinkedHashMap;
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
        result.addAll(source);
        return result;
    }

    private static Map<IPatternDetails, Long> copyPatternTimes(Map<IPatternDetails, Long> source) {
        var result = new LinkedHashMap<IPatternDetails, Long>(source.size());
        if (source instanceof Object2LongMap<?> primitiveMap) {
            for (var entry : primitiveMap.object2LongEntrySet()) {
                result.put((IPatternDetails) entry.getKey(), entry.getLongValue());
            }
        } else {
            result.putAll(source);
        }
        return Map.copyOf(result);
    }
}
