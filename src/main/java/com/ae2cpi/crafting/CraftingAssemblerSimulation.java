package com.ae2cpi.crafting;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import appeng.crafting.inv.ICraftingInventory;
import appeng.crafting.pattern.AECraftingPattern;
import com.ae2cpi.util.ListTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import net.minecraft.core.NonNullList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Complete-grid allocation and deterministic state transitions. Caches belong to one calculation, never a world.
 */
public final class CraftingAssemblerSimulation {
    private static final int CACHE_SIZE = 256;
    private static final int MAX_GRID_CHOICES = 65_536;
    private final IMolecularAssemblerSupportedPattern pattern;
    private final Level level;
    private final CraftingEventSimulation events;
    private final Map<List<List<GenericStack>>, Evaluation> results = boundedCache();
    private final Map<Validity, Boolean> valid = boundedCache();
    private final Map<Selection, SelectionOutcome> selections = boundedCache();
    private @Nullable SelectionFailure lastFailure;
    private @Nullable Grid scratch;
    private boolean defaultEvaluated;
    private @Nullable Evaluation defaultEvaluation;

    CraftingAssemblerSimulation(IMolecularAssemblerSupportedPattern pattern, Level level) {
        this(pattern, level, new CraftingEventSimulation());
    }

    CraftingAssemblerSimulation(IMolecularAssemblerSupportedPattern pattern, Level level, CraftingEventSimulation events) {
        this.events = events;
        this.pattern = pattern;
        this.level = level;
    }

    /**
     * CPU execution bridge; mutable simulation state and selected results stay inside the crafting package.
     */
    public static KeyCounter @Nullable [] extractInputs(IMolecularAssemblerSupportedPattern assembler, ICraftingInventory source,
                                                        Level level, KeyCounter outputs, KeyCounter containers,
                                                        int multiplier) {
        if (multiplier <= 0) return null;
        var simulation = new CraftingAssemblerSimulation(assembler, level);
        // A provider receives per-slot bags, not a sequence of grids. Keep a merged push homogeneous so
        // independently draining those bags cannot recombine two valid grids into an invalid one.
        var scaled = new ICraftingInventory() {
            public void insert(AEKey key, long amount, Actionable mode) {
                throw new UnsupportedOperationException();
            }

            public long extract(AEKey key, long amount, Actionable mode) {
                if (mode != Actionable.SIMULATE) throw new UnsupportedOperationException();
                return Math.min(amount, source.extract(key, Long.MAX_VALUE, Actionable.SIMULATE) / multiplier);
            }

            public Iterable<AEKey> findFuzzyTemplates(AEKey key) {
                return source.findFuzzyTemplates(key);
            }
        };
        var choice = simulation.select(scaled, false);
        if (choice == null) return null;
        var table = new KeyCounter[assembler.getInputs().length];
        var inputsList = ListTraversal.randomAccess(choice.inputs());
        Object[] inputsElements = ListTraversal.elements(inputsList);
        for (int i = 0; i < table.length; i++) {
            table[i] = new KeyCounter();
            var stackList = ListTraversal.randomAccess(ListTraversal.get(inputsList, inputsElements, i));
            Object[] stackElements = ListTraversal.elements(stackList);
            for (int stackIndex = 0, stackCount = stackList.size(); stackIndex < stackCount; stackIndex++) {
                var stack = ListTraversal.get(stackList, stackElements, stackIndex);
                long amount = KeyAmounts.multiply(stack.what(), stack.amount(), multiplier);
                long extracted = source.extract(stack.what(), amount, Actionable.MODULATE);
                table[i].add(stack.what(), extracted);
                if (extracted != amount) {
                    for (var bag : table) {
                        if (bag != null)
                            for (var entryIterator = KeyCounterOps.fastIterator(bag); entryIterator.hasNext(); ) {
                                var entry = entryIterator.next();
                                source.insert(entry.getKey(), entry.getLongValue(), Actionable.MODULATE);
                            }
                    }
                    return null;
                }
            }
        }
        KeyCounterOps.forEach(choice.returned(), (key, amount) -> KeyAmounts.addTo(containers, key, KeyAmounts.multiply(key, amount, multiplier)));
        var outputList = ListTraversal.randomAccess(assembler.getOutputs());
        Object[] outputElements = ListTraversal.elements(outputList);
        for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
            var output = ListTraversal.get(outputList, outputElements, outputIndex);
            KeyAmounts.addTo(outputs, output.what(),
                KeyAmounts.multiply(output.what(), output.amount(), multiplier));
        }
        return table;
    }

    private static <K, V> Map<K, V> boundedCache() {
        return new Object2ObjectLinkedOpenHashMap<>(0) {
            @Override
            public V put(K key, V value) {
                V previous = putAndMoveToLast(key, value);
                if (size() > CACHE_SIZE) removeFirst();
                return previous;
            }
        };
    }

    @Nullable Result select(ICraftingInventory inventory, boolean allowMissing) {
        return CraftingRecipeCallbacks.call(level, () -> selectOnMainThread(inventory, allowMissing));
    }

    private @Nullable Result selectOnMainThread(ICraftingInventory inventory, boolean allowMissing) {
        lastFailure = null;
        var inputs = pattern.getInputs();
        long capacity = 0;
        for (var input : inputs) {
            long largest = 0;
            for (var possible : input.getPossibleInputs()) largest = Math.max(largest, possible.amount());
            capacity = LongMath.saturatedAdd(capacity, LongMath.saturatedMultiply(largest, input.getMultiplier()));
        }
        var available = new Object2LongOpenHashMap<AEKey>();
        var choices = new ObjectArrayList<List<GenericStack>>(inputs.length);
        for (var input : inputs) {
            var options = new ObjectArrayList<GenericStack>();
            var seen = new ObjectOpenHashSet<GenericStack>();
            for (var possible : input.getPossibleInputs()) {
                for (var key : inventory.findFuzzyTemplates(possible.what())) {
                    if (!available.containsKey(key)) {
                        available.put(key, inventory.extract(key, capacity, Actionable.SIMULATE));
                    }
                    if (available.getLong(key) < possible.amount()) continue;
                    var option = new GenericStack(key, possible.amount());
                    if (seen.add(option) && accepts(input, key)) options.add(option);
                }
            }
            options.sort(Comparator.comparingInt(o -> o.what() instanceof AEItemKey item && item.toStack().isDamageableItem()
                ? item.toStack().getDamageValue() : 0));
            if (allowMissing && input.getPossibleInputs().length > 0) {
                var first = input.getPossibleInputs()[0];
                if (!available.containsKey(first.what())) {
                    available.put(first.what(), inventory.extract(first.what(), capacity, Actionable.SIMULATE));
                }
                if (!options.contains(first)) options.add(first);
            }
            if (options.isEmpty()) {
                lastFailure = new SelectionFailure("no input candidate", choices.size(), allowMissing, available,
                    null, null, 0);
                return null;
            }
            choices.add(options);
        }
        // Only simultaneous input capacity matters to a grid choice. Larger stock counts may change between
        // crafts without changing this search. New variants, depleted inputs and missing-item mode remain in the key.
        var selection = new Selection(choices, available, allowMissing);
        var cached = selections.get(selection);
        if (cached instanceof Result result) return result;
        if (cached instanceof SelectionFailure failure) {
            lastFailure = failure;
            return null;
        }
        var order = new Integer[inputs.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, Comparator.comparingInt(i -> choices.get(i).size()));
        var search = new Search(available, inputs, choices, order, allowMissing);
        search.visit(0, 0);
        var result = search.best == null ? null : result(search.bestInputs, search.best);
        // A large search may have evicted its winning grid. Keep that evaluation for narrower replay inventories.
        if (search.best != null) results.put(search.bestInputs, search.best);
        if (result == null) {
            String reason = search.completeChoices >= MAX_GRID_CHOICES ? "grid search limit"
                : search.completeChoices == 0 ? "insufficient combined stock" : "recipe rejected grid";
            lastFailure = new SelectionFailure(reason, -1, allowMissing, available, search.firstRejectedInputs,
                search.firstRejected, search.completeChoices);
            selections.put(selection, lastFailure);
            return null;
        }
        selections.put(selection, result);
        // An exhaustive missing-mode search that found a fully stocked grid also solved real-stock mode,
        // provided that mode enumerates exactly the same choices. A truncated search cannot prove this.
        if (allowMissing && search.bestMissing == 0 && search.completeChoices < MAX_GRID_CHOICES) {
            selections.put(new Selection(choices, available, false), result);
        }
        return result;
    }

    private boolean accepts(IPatternDetails.IInput input, AEKey key) {
        var probe = new Validity(input, key);
        var cached = valid.get(probe);
        if (cached != null) return cached;
        boolean accepted = pattern instanceof AECraftingPattern nativePattern
            ? (key.matches(input.getPossibleInputs()[0]) || nativePattern.canSubstitute() && key instanceof AEItemKey) : input.isValid(key, level);
        valid.put(probe, accepted);
        return accepted;
    }

    boolean acceptsReplacement(AEKey seed, AEKey returned) {
        return CraftingRecipeCallbacks.call(level, () -> acceptsReplacementOnMainThread(seed, returned));
    }

    private boolean acceptsReplacementOnMainThread(AEKey seed, AEKey returned) {
        for (var input : pattern.getInputs()) {
            for (var candidate : input.getPossibleInputs()) {
                if (candidate.what().equals(seed) && accepts(input, returned)) return true;
            }
        }
        return false;
    }

    long defaultRemainderAmount(AEKey key) {
        var remainders = defaultRemainders();
        return remainders == null ? 0 : remainders.get(key);
    }

    @Nullable KeyCounter defaultRemainders() {
        return CraftingRecipeCallbacks.call(level, this::evaluateDefaultRemainders);
    }

    private @Nullable KeyCounter evaluateDefaultRemainders() {
        var result = defaultEvaluation;
        if (!defaultEvaluated) {
            var inputs = pattern.getInputs();
            var selected = new ObjectArrayList<List<GenericStack>>(inputs.length);
            for (var input : inputs) {
                var possible = input.getPossibleInputs();
                var bag = new ObjectArrayList<GenericStack>(possible.length == 0 ? 0 : 1);
                if (possible.length > 0) bag.add(new GenericStack(possible[0].what(),
                    KeyAmounts.multiply(possible[0].what(), possible[0].amount(), input.getMultiplier())));
                selected.add(bag);
            }
            defaultEvaluation = result = evaluate(selected);
            defaultEvaluated = true;
        }
        return result == null ? null : result.returned;
    }

    boolean hasFixedResultWithoutRemainders() {
        for (var input : pattern.getInputs()) {
            if (input.getPossibleInputs().length > 1) return false;
        }
        var returned = defaultRemainders();
        return returned != null && returned.isEmpty();
    }

    private Evaluation evaluate(List<List<GenericStack>> inputs) {
        if (results.containsKey(inputs)) return results.get(inputs);
        if (scratch == null) scratch = new Grid(inputs.size());
        var evaluated = evaluateUncached(inputs, scratch);
        results.put(inputs, evaluated);
        return evaluated;
    }

    private Evaluation evaluateUncached(List<List<GenericStack>> inputs, Grid scratch) {
        // The adapter may consume its input table or write only occupied grid slots. Reset both before reuse.
        // No scratch counter or ItemStack is retained in an evaluation or a selected result.
        scratch.fill(inputs);
        var grid = scratch.inventory;
        String stage = "fillCraftingGrid";
        try {
            pattern.fillCraftingGrid(scratch.table, grid::set);
            stage = "assemble";
            var craftingInput = CraftingInput.ofPositioned(3, 3, grid).input();
            var output = pattern.assemble(craftingInput, level).copy();
            try {
                events.process(output, grid, level);
            } catch (RuntimeException rejected) {
                return new Evaluation(null, 0, GenericStack.fromItemStack(output), rejected);
            }
            var actual = GenericStack.fromItemStack(output);
            if (!pattern.getPrimaryOutput().equals(actual)) return new Evaluation(null, 0, actual, null);
            stage = "getRemainingItems";
            var returns = new KeyCounter();
            var remainingList = ListTraversal.randomAccess(pattern.getRemainingItems(craftingInput));
            Object[] remainingElements = ListTraversal.elements(remainingList);
            for (int remainingIndex = 0, remainingCount = remainingList.size(); remainingIndex < remainingCount; remainingIndex++) {
                var remaining = ListTraversal.get(remainingList, remainingElements, remainingIndex);
                var stack = GenericStack.fromItemStack(remaining);
                if (stack != null) KeyAmounts.addTo(returns, stack.what(), stack.amount());
            }
            stage = "validateRemainder";
            long reusable = 0;
            for (var returnedIterator = KeyCounterOps.fastIterator(returns); returnedIterator.hasNext(); ) {
                var returned = returnedIterator.next();
                for (var input : pattern.getInputs()) {
                    if (accepts(input, returned.getKey())) {
                        reusable = LongMath.saturatedAdd(reusable, returned.getLongValue());
                        break;
                    }
                }
            }
            return new Evaluation(returns, reusable, null, null);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Assembler callback failed: stage=" + stage + ", " + describePattern()
                + ", selectedInputs=" + inputs, failure);
        }
    }

    String describePattern() {
        return "pattern=" + pattern + ", expectedOutput=" + pattern.getPrimaryOutput();
    }

    CraftBranchFailure selectionFailure(AEKey what, long amount, String stage) {
        var failure = java.util.Objects.requireNonNull(lastFailure);
        var rejected = failure.rejected();
        var reported = CraftBranchFailure.diagnosed(what, amount, failure.reason(),
            "stage=" + stage + ", " + describePattern() + ", inputSlot=" + failure.slot()
                + ", allowMissing=" + failure.allowMissing() + ", available=" + failure.available()
                + ", explored=" + failure.explored() + ", inputs=" + failure.inputs()
                + ", actualOutput=" + (rejected == null ? null : rejected.actualOutput()));
        if (rejected != null && rejected.cause() != null) reported.initCause(rejected.cause());
        return reported;
    }

    private Result result(List<List<GenericStack>> inputs, Evaluation evaluated) {
        // Only the selected grid needs full material accounting. Candidate evaluations retain their returns alone.
        var consumed = new KeyCounter();
        var bagList = ListTraversal.randomAccess(inputs);
        Object[] bagElements = ListTraversal.elements(bagList);
        for (int bagIndex = 0, bagCount = bagList.size(); bagIndex < bagCount; bagIndex++) {
            var bag = ListTraversal.get(bagList, bagElements, bagIndex);
            var stackList2 = ListTraversal.randomAccess(bag);
            Object[] stackElements2 = ListTraversal.elements(stackList2);
            for (int stackIndex2 = 0, stackCount2 = stackList2.size(); stackIndex2 < stackCount2; stackIndex2++) {
                var stack = ListTraversal.get(stackList2, stackElements2, stackIndex2);
                KeyAmounts.addTo(consumed, stack.what(), stack.amount());
            }
        }
        var output = new KeyCounter();
        KeyCounterOps.addAll(output, evaluated.returned);
        var stackList3 = ListTraversal.randomAccess(pattern.getOutputs());
        Object[] stackElements3 = ListTraversal.elements(stackList3);
        for (int stackIndex3 = 0, stackCount3 = stackList3.size(); stackIndex3 < stackCount3; stackIndex3++) {
            var stack = ListTraversal.get(stackList3, stackElements3, stackIndex3);
            KeyAmounts.addTo(output, stack.what(), stack.amount());
        }
        return new Result(inputs, consumed, evaluated.returned, output);
    }

    /**
     * Required stock before this same complete grid can execute a sequential batch.
     */
    long required(Result result, AEKey key, long crafts) {
        return CraftingRecipeCallbacks.call(level, () -> requiredOnMainThread(result, key, crafts));
    }

    private long requiredOnMainThread(Result result, AEKey key, long crafts) {
        long in = result.consumed.get(key);
        for (var input : pattern.getInputs()) {
            boolean samePrimary = false;
            for (var candidate : input.getPossibleInputs()) {
                if (candidate.what().getPrimaryKey() == key.getPrimaryKey()) {
                    samePrimary = true;
                    break;
                }
            }
            if (!samePrimary) continue;
            for (var returnedIterator2 = KeyCounterOps.fastIterator(result.returned); returnedIterator2.hasNext(); ) {
                var returned = returnedIterator2.next();
                if (!returned.getKey().equals(key) && (accepts(input, returned.getKey())
                    || returned.getKey().getPrimaryKey() == key.getPrimaryKey())) return in;
            }
        }
        return KeyAmounts.add(key, in, KeyAmounts.multiply(key, Math.max(0, in - result.output.get(key)), crafts - 1));
    }

    // Borrowed, read-only material accounts. The simulator never changes a published result.
    record Result(List<List<GenericStack>> inputs, KeyCounter consumed, KeyCounter returned, KeyCounter output) implements SelectionOutcome {
        long batchSize(ICraftingInventory inventory, long limit) {
            for (var entryIterator2 = KeyCounterOps.fastIterator(consumed); entryIterator2.hasNext(); ) {
                var entry = entryIterator2.next();
                long held = inventory.extract(entry.getKey(), Long.MAX_VALUE, Actionable.SIMULATE);
                if (held < entry.getLongValue()) return 0;
                long loss = entry.getLongValue() - output.get(entry.getKey());
                if (loss > 0) limit = Math.min(limit, (held - entry.getLongValue()) / loss + 1);
            }
            return limit;
        }
    }

    private record Validity(IPatternDetails.IInput input, AEKey key) {
    }

    private sealed interface SelectionOutcome permits Result, SelectionFailure {
    }

    private record SelectionFailure(String reason, int slot, boolean allowMissing, Object2LongMap<AEKey> available,
                                    @Nullable List<List<GenericStack>> inputs, @Nullable Evaluation rejected,
                                    int explored) implements SelectionOutcome {
    }

    private record Evaluation(@Nullable KeyCounter returned, long reusable, @Nullable GenericStack actualOutput,
                              @Nullable RuntimeException cause) {
    }

    private static final class Grid {
        private final KeyCounter[] table;
        private final NonNullList<ItemStack> inventory = NonNullList.withSize(9, ItemStack.EMPTY);

        private Grid(int inputs) {
            table = new KeyCounter[inputs];
            Arrays.setAll(table, i -> new KeyCounter());
        }

        private void fill(List<List<GenericStack>> inputs) {
            Collections.fill(inventory, ItemStack.EMPTY);
            var inputsList2 = ListTraversal.randomAccess(inputs);
            Object[] inputsElements2 = ListTraversal.elements(inputsList2);
            for (int i = 0; i < table.length; i++) {
                table[i].clear();
                var stackList4 = ListTraversal.randomAccess(ListTraversal.get(inputsList2, inputsElements2, i));
                Object[] stackElements4 = ListTraversal.elements(stackList4);
                for (int stackIndex4 = 0, stackCount4 = stackList4.size(); stackIndex4 < stackCount4; stackIndex4++) {
                    var stack = ListTraversal.get(stackList4, stackElements4, stackIndex4);
                    table[i].add(stack.what(), stack.amount());
                }
            }
        }
    }

    private record Selection(List<List<GenericStack>> choices, Object2LongMap<AEKey> available, boolean allowMissing) {
    }

    private final class Search {
        final Object2LongMap<AEKey> available;
        final IPatternDetails.IInput[] inputs;
        final List<List<GenericStack>> options;
        final Integer[] order;
        final boolean allowMissing;
        final KeyCounter[] selected;
        final KeyCounter taken = new KeyCounter();
        long bestMissing = Long.MAX_VALUE;
        int completeChoices;
        Evaluation firstRejected;
        List<List<GenericStack>> firstRejectedInputs;
        Evaluation best;
        List<List<GenericStack>> bestInputs;

        Search(Object2LongMap<AEKey> available, IPatternDetails.IInput[] inputs, List<List<GenericStack>> options,
               Integer[] order, boolean allowMissing) {
            this.available = available;
            this.inputs = inputs;
            this.options = options;
            this.order = order;
            this.allowMissing = allowMissing;
            selected = new KeyCounter[inputs.length];
            Arrays.setAll(selected, i -> new KeyCounter());
        }

        void visit(int depth, long missing) {
            if (missing > bestMissing || completeChoices >= MAX_GRID_CHOICES) return;
            if (depth == order.length) {
                if (++completeChoices > MAX_GRID_CHOICES) return;
                var key = new ObjectArrayList<List<GenericStack>>(selected.length);
                for (var bag : selected) {
                    var stacks = new ObjectArrayList<GenericStack>();
                    for (var entryIterator3 = KeyCounterOps.fastIterator(bag); entryIterator3.hasNext(); ) {
                        var entry = entryIterator3.next();
                        if (entry.getLongValue() > 0) stacks.add(new GenericStack(entry.getKey(), entry.getLongValue()));
                    }
                    key.add(stacks);
                }
                var result = evaluate(key);
                // Damage values and NBT are opaque recipe state. Prefer grids that return usable inputs,
                // so a consumable alternative cannot crowd a circulating tool out of every slot.
                if (result.returned() == null) {
                    if (firstRejected == null) {
                        firstRejected = result;
                        firstRejectedInputs = key;
                    }
                } else if (missing < bestMissing || best == null || result.reusable() > best.reusable()) {
                    best = result;
                    bestInputs = key;
                    bestMissing = missing;
                }
                return;
            }
            int index = order[depth];
            visitUnits(depth, index, inputs[index].getMultiplier(), 0, missing);
        }

        private void visitUnits(int depth, int index, long units, int start, long missing) {
            if (missing > bestMissing || completeChoices >= MAX_GRID_CHOICES) return;
            if (units == 0) {
                visit(depth + 1, missing);
                return;
            }
            var getindexList = ListTraversal.randomAccess(options.get(index));
            Object[] getindexElements = ListTraversal.elements(getindexList);
            int getindexSize = getindexList.size();
            for (int optionIndex = start; optionIndex < getindexSize; optionIndex++) {
                var option = ListTraversal.get(getindexList, getindexElements, optionIndex);
                long count = option.amount();
                long held = this.available.getLong(option.what());
                long already = taken.get(option.what());
                long available = Math.max(0, held - already);
                long addedMissing = Math.max(0, count - available);
                if (addedMissing > 0 && !allowMissing) continue;
                if (addedMissing > 0 && !option.equals(inputs[index].getPossibleInputs()[0])) continue;
                KeyAmounts.addTo(taken, option.what(), count);
                selected[index].add(option.what(), count);
                visitUnits(depth, index, units - 1, optionIndex, LongMath.saturatedAdd(missing, addedMissing));
                selected[index].remove(option.what(), count);
                taken.remove(option.what(), count);
            }
        }
    }
}
