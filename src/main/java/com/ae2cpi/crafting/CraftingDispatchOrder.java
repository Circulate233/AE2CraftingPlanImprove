package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.crafting.inv.ICraftingInventory;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.util.AbstractList;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;

/**
 * A CPU replay certificate for order-sensitive stock conversions. A batch repeats a short sequence without
 * expanding it per craft. Only accepted pushes advance the certificate, so delayed outputs and restored pattern
 * instances cannot change its execution order. Unordered batches form barriers around ordinary sub-plans when
 * jobs are merged; their independently supplied stock remains available to the later batches.
 */
public final class CraftingDispatchOrder {
    public record Step(IPatternDetails pattern, long crafts) {
        public Step {
            if (pattern == null || crafts <= 0) throw new IllegalArgumentException("Invalid dispatch step");
        }
    }

    public static List<Batch> unordered(Iterable<? extends IPatternDetails> patterns, ToLongFunction<IPatternDetails> count) {
        var steps = new ObjectArrayList<Step>();
        for (var pattern : patterns) {
            long crafts = count.applyAsLong(pattern);
            if (crafts > 0) steps.add(new Step(pattern, crafts));
        }
        return steps.isEmpty() ? List.of() : List.of(new Batch(steps, 1, false));
    }

    private final ArrayDeque<Batch> batches = new ArrayDeque<>();
    private long[] remaining;
    private long repetitions;
    private int cursor;
    private CraftingSeedReservations seeds;
    private final Object2IntOpenHashMap<IPatternDetails> indices = new Object2IntOpenHashMap<>();

    public CraftingDispatchOrder(List<Batch> batches) {
        this.batches.addAll(batches);
        this.indices.defaultReturnValue(-1);
        startBatch();
    }

    public static List<Batch> forPlan(ICraftingPlan plan) {
        if (plan instanceof CraftingPlan concrete) return concrete.dispatchOrder();
        return List.of();
    }

    private static long[] craftCounts(List<Step> steps) {
        var counts = new long[steps.size()];
        var stepsList = ListTraversal.randomAccess(steps);
        Object[] stepsElements = ListTraversal.elements(stepsList);
        for (int i = 0; i < counts.length; i++) counts[i] = ListTraversal.get(stepsList, stepsElements, i).crafts();
        return counts;
    }

    public void append(ICraftingPlan plan) {
        var order = forPlan(plan);
        boolean wasEmpty = this.batches.isEmpty();
        this.batches.addAll(order.isEmpty() ? unordered(plan.patternTimes().keySet(), pattern -> plan.patternTimes().getOrDefault(pattern, 0L)) : order);
        if (wasEmpty) startBatch();
    }

    private static void writeBatch(ListTag list, Batch batch, ToIntFunction<IPatternDetails> patternIndex) {
        var tag = new CompoundTag();
        tag.putLong("repetitions", batch.repetitions);
        tag.putBoolean("ordered", batch.ordered);
        var steps = new ListTag();
        var stepList3 = ListTraversal.randomAccess(batch.steps);
        Object[] stepElements3 = ListTraversal.elements(stepList3);
        for (int stepIndex3 = 0, stepCount3 = stepList3.size(); stepIndex3 < stepCount3; stepIndex3++) {
            var step = ListTraversal.get(stepList3, stepElements3, stepIndex3);
            var item = new CompoundTag();
            int index = patternIndex.applyAsInt(step.pattern);
            if (index < 0) throw new IllegalStateException("Dispatch certificate refers to an unknown task");
            item.putInt("task", index);
            item.putLong("crafts", step.crafts);
            steps.add(item);
        }
        tag.put("steps", steps);
        list.add(tag);
    }

    public static CraftingDispatchOrder readFromNBT(ListTag list, List<IPatternDetails> patterns,
                                                    ToLongFunction<IPatternDetails> remaining) {
        var batches = new ObjectArrayList<Batch>();
        var counts = new Object2LongOpenHashMap<IPatternDetails>();
        int availablePatternCount = patterns.size();
        int listSize = list.size();
        for (int i = 0; i < listSize; i++) {
            var tag = list.getCompound(i);
            if (!tag.contains("ordered", Tag.TAG_BYTE) || !tag.contains("repetitions", Tag.TAG_LONG)
                || !tag.contains("steps", Tag.TAG_LIST)) throw new IllegalArgumentException("Incomplete dispatch batch");
            var entries = tag.getList("steps", Tag.TAG_COMPOUND);
            var steps = new ObjectArrayList<Step>();
            int entriesSize = entries.size();
            for (int j = 0; j < entriesSize; j++) {
                var item = entries.getCompound(j);
                if (!item.contains("task", Tag.TAG_INT) || !item.contains("crafts", Tag.TAG_LONG)) {
                    throw new IllegalArgumentException("Incomplete dispatch step");
                }
                int index = item.getInt("task");
                if (index < 0 || index >= availablePatternCount)
                    throw new IllegalArgumentException("Invalid dispatch task index");
                steps.add(new Step(patterns.get(index), item.getLong("crafts")));
            }
            var batch = new Batch(steps, tag.getLong("repetitions"), tag.getBoolean("ordered"));
            var stepList4 = steps;
            Object[] stepElements4 = stepList4.elements();
            for (int stepIndex4 = 0, stepCount4 = stepList4.size(); stepIndex4 < stepCount4; stepIndex4++) {
                var step = (((Step) stepElements4[stepIndex4]));
                KeyCounterOps.addExact(counts, step.pattern, Math.multiplyExact(step.crafts, batch.repetitions));
            }
            batches.add(batch);
        }
        var patternList = ListTraversal.randomAccess(patterns);
        Object[] patternElements = ListTraversal.elements(patternList);
        for (int patternIndex2 = 0, patternCount = patternList.size(); patternIndex2 < patternCount; patternIndex2++) {
            var pattern = ListTraversal.get(patternList, patternElements, patternIndex2);
            if (counts.getLong(pattern) != remaining.applyAsLong(pattern)) {
                throw new IllegalArgumentException("Dispatch certificate does not match remaining tasks");
            }
        }
        return new CraftingDispatchOrder(batches);
    }

    private int index(IPatternDetails pattern) {
        var batch = this.batches.peekFirst();
        if (batch == null) return -1;
        if (batch.ordered) return batch.steps.get(this.cursor).pattern.equals(pattern) ? this.cursor : -1;
        return this.indices.getInt(pattern);
    }

    public int limit(IPatternDetails pattern, int maximum) {
        int index = index(pattern);
        return index < 0 ? 0 : (int) Math.min(maximum, this.remaining[index]);
    }

    private void startBatch() {
        this.cursor = 0;
        this.seeds = null;
        this.indices.clear();
        var batch = this.batches.peekFirst();
        if (batch == null) {
            this.remaining = new long[0];
            this.repetitions = 0;
            return;
        }
        this.remaining = craftCounts(batch.steps);
        this.repetitions = batch.repetitions;
        if (!batch.ordered) {
            var stepsList2 = ListTraversal.randomAccess(batch.steps);
            Object[] stepsElements2 = ListTraversal.elements(stepsList2);
            int stepsSize = stepsList2.size();
            for (int i = 0; i < stepsSize; i++)
                this.indices.put(ListTraversal.get(stepsList2, stepsElements2, i).pattern, i);
        }
    }

    public ICraftingInventory protect(IPatternDetails pattern, ICraftingInventory inventory) {
        var batch = this.batches.peekFirst();
        // The ordered certificate already accounts for every input. Rebuilding SCC reservations from only the
        // undispatched tail can split the original cycle and forbid a step proven safe by the replay.
        if (batch == null || batch.ordered) return inventory;
        if (this.seeds == null) {
            var patterns = new ObjectArrayList<IPatternDetails>(batch.steps.size());
            var stepList2 = ListTraversal.randomAccess(batch.steps);
            Object[] stepElements2 = ListTraversal.elements(stepList2);
            for (int stepIndex2 = 0, stepCount2 = stepList2.size(); stepIndex2 < stepCount2; stepIndex2++) {
                var step = ListTraversal.get(stepList2, stepElements2, stepIndex2);
                patterns.add(step.pattern());
            }
            this.seeds = new CraftingSeedReservations(patterns, p -> {
                int index = index(p);
                return index < 0 ? 0 : this.remaining[index];
            });
        }
        return this.seeds.protect(pattern, inventory);
    }

    public void accepted(IPatternDetails pattern, int count) {
        int index = index(pattern);
        if (index < 0 || count <= 0 || count > this.remaining[index]) {
            throw new IllegalStateException("Push does not match dispatch certificate");
        }
        this.remaining[index] -= count;
        while (this.cursor < this.remaining.length && this.remaining[this.cursor] == 0) this.cursor++;
        if (this.cursor < this.remaining.length) return;
        if (--this.repetitions > 0) {
            this.remaining = craftCounts(this.batches.getFirst().steps);
            this.cursor = 0;
            this.seeds = null;
        } else {
            this.batches.removeFirst();
            startBatch();
        }
    }

    public ListTag writeToNBT(ToIntFunction<IPatternDetails> patternIndex) {
        var list = new ListTag();
        boolean first = true;
        for (var batch : this.batches) {
            if (first) {
                var tail = new ObjectArrayList<Step>();
                var stepsList3 = ListTraversal.randomAccess(batch.steps);
                Object[] stepsElements3 = ListTraversal.elements(stepsList3);
                for (int i = 0; i < this.remaining.length; i++) {
                    if (this.remaining[i] > 0)
                        tail.add(new Step(ListTraversal.get(stepsList3, stepsElements3, i).pattern, this.remaining[i]));
                }
                writeBatch(list, new Batch(tail, 1, batch.ordered), patternIndex);
                if (this.repetitions > 1) writeBatch(list, new Batch(batch.steps, this.repetitions - 1, batch.ordered), patternIndex);
                first = false;
            } else writeBatch(list, batch, patternIndex);
        }
        return list;
    }

    public record Batch(List<Step> steps, long repetitions, boolean ordered) {
        public Batch {
            if (!(steps instanceof PackedSteps)) steps = List.copyOf(steps);
            if (steps.isEmpty() || repetitions <= 0) throw new IllegalArgumentException("Invalid dispatch batch");
            if (!ordered) {
                var seen = new ObjectOpenHashSet<IPatternDetails>();
                var stepList = ListTraversal.randomAccess(steps);
                Object[] stepElements = ListTraversal.elements(stepList);
                for (int stepIndex = 0, stepCount = stepList.size(); stepIndex < stepCount; stepIndex++) {
                    var step = ListTraversal.get(stepList, stepElements, stepIndex);
                    if (!seen.add(step.pattern()))
                        throw new IllegalArgumentException("Duplicate unordered dispatch task");
                }
            }
        }
    }

    /**
     * Owned integer-coded step storage. No mutable arrays or collections escape to callers.
     */
    static final class PackedSteps extends AbstractList<Step> implements RandomAccess {
        private final Step[] table;
        private final int[] indices;
        private final int offset, size;

        PackedSteps(Step[] table, int[] indices, int start, int end) {
            this.table = table;
            this.indices = indices;
            offset = start;
            size = end - start;
        }

        @Override
        public int size() {
            return size;
        }

        @Override
        public Step get(int index) {
            Objects.checkIndex(index, size);
            return table[indices[offset + index]];
        }
    }
}
