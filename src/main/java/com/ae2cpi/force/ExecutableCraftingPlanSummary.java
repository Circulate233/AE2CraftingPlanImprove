package com.ae2cpi.force;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.stacks.AEKey;
import appeng.menu.me.crafting.CraftingPlanSummary;
import appeng.menu.me.crafting.CraftingPlanSummaryEntry;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.util.ListTraversal;
import com.ae2cpi.util.MapTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public final class ExecutableCraftingPlanSummary {
    private ExecutableCraftingPlanSummary() {
    }

    public static CraftingPlanSummary create(ICraftingPlan plan) {
        var stats = new Object2ObjectOpenHashMap<AEKey, KeyStats>();
        for (var entryIterator = KeyCounterOps.fastIterator(plan.usedItems()); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            stats.computeIfAbsent(entry.getKey(), ignored -> new KeyStats()).stored =
                LongMath.saturatedAdd(stats.get(entry.getKey()).stored, entry.getLongValue());
        }
        for (var entryIterator2 = KeyCounterOps.fastIterator(plan.missingItems()); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            stats.computeIfAbsent(entry.getKey(), ignored -> new KeyStats()).missing =
                LongMath.saturatedAdd(stats.get(entry.getKey()).missing, entry.getLongValue());
        }
        for (var entryIterator3 = KeyCounterOps.fastIterator(plan.emittedItems()); entryIterator3.hasNext(); ) {
            var entry = entryIterator3.next();
            var value = stats.computeIfAbsent(entry.getKey(), ignored -> new KeyStats());
            value.stored = LongMath.saturatedAdd(value.stored, entry.getLongValue());
            value.crafting = LongMath.saturatedAdd(value.crafting, entry.getLongValue());
        }
        addPatternOutputs(stats, plan.patternTimes());

        var entries = new ObjectArrayList<CraftingPlanSummaryEntry>(stats.size());
        for (var entryIterator4 = Object2ObjectMaps.fastIterator(stats); entryIterator4.hasNext(); ) {
            var entry = entryIterator4.next();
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
            for (var entryIterator5 = Object2LongMaps.fastIterator(primitiveMap); entryIterator5.hasNext(); ) {
                var entry = entryIterator5.next();
                addPatternOutputs(stats, (IPatternDetails) entry.getKey(), entry.getLongValue());
            }
        } else {
            for (var entryIterator6 = MapTraversal.fastIterator(patternTimes); entryIterator6.hasNext(); ) {
                var entry = entryIterator6.next();
                addPatternOutputs(stats, entry.getKey(), entry.getValue());
            }
        }
    }

    private static void addPatternOutputs(Object2ObjectOpenHashMap<AEKey, KeyStats> stats,
                                          IPatternDetails pattern, long times) {
        var outputList = ListTraversal.randomAccess(pattern.getOutputs());
        Object[] outputElements = ListTraversal.elements(outputList);
        for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
            var output = ListTraversal.get(outputList, outputElements, outputIndex);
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
