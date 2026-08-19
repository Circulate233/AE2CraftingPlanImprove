package com.ae2cpi.force;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.stacks.AEKey;
import appeng.menu.me.crafting.CraftingPlanSummary;
import appeng.menu.me.crafting.CraftingPlanSummaryEntry;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public final class ExecutableCraftingPlanSummary {
    private ExecutableCraftingPlanSummary() {
    }

    public static CraftingPlanSummary create(ICraftingPlan plan) {
        var stats = new Object2ObjectOpenHashMap<AEKey, KeyStats>();
        for (var entry : plan.usedItems()) {
            stats.computeIfAbsent(entry.getKey(), ignored -> new KeyStats()).stored =
                LongMath.saturatedAdd(stats.get(entry.getKey()).stored, entry.getLongValue());
        }
        for (var entry : plan.missingItems()) {
            stats.computeIfAbsent(entry.getKey(), ignored -> new KeyStats()).missing =
                LongMath.saturatedAdd(stats.get(entry.getKey()).missing, entry.getLongValue());
        }
        for (var entry : plan.emittedItems()) {
            var value = stats.computeIfAbsent(entry.getKey(), ignored -> new KeyStats());
            value.stored = LongMath.saturatedAdd(value.stored, entry.getLongValue());
            value.crafting = LongMath.saturatedAdd(value.crafting, entry.getLongValue());
        }
        addPatternOutputs(stats, plan.patternTimes());

        var entries = new ArrayList<CraftingPlanSummaryEntry>(stats.size());
        for (var entry : stats.object2ObjectEntrySet()) {
            var value = entry.getValue();
            entries.add(new CraftingPlanSummaryEntry(
                entry.getKey(), value.missing, value.stored, value.crafting));
        }
        Collections.sort(entries);
        return new CraftingPlanSummary(plan.bytes(), plan.simulation(), List.copyOf(entries));
    }

    private static void addPatternOutputs(Object2ObjectOpenHashMap<AEKey, KeyStats> stats,
                                          Map<IPatternDetails, Long> patternTimes) {
        if (patternTimes instanceof Object2LongMap<?> primitiveMap) {
            for (var entry : primitiveMap.object2LongEntrySet()) {
                addPatternOutputs(stats, (IPatternDetails) entry.getKey(), entry.getLongValue());
            }
        } else {
            for (var entry : patternTimes.entrySet()) {
                addPatternOutputs(stats, entry.getKey(), entry.getValue());
            }
        }
    }

    private static void addPatternOutputs(Object2ObjectOpenHashMap<AEKey, KeyStats> stats,
                                          IPatternDetails pattern, long times) {
        for (var output : pattern.getOutputs()) {
            var value = stats.computeIfAbsent(output.what(), ignored -> new KeyStats());
            value.crafting = LongMath.saturatedAdd(value.crafting,
                LongMath.saturatedMultiply(output.amount(), times));
        }
    }

    private static final class KeyStats {
        private long stored;
        private long missing;
        private long crafting;
    }
}
