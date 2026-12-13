package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A bounded fallback for exact, non-growing stock conversions. Reserving a downstream input too early can prevent
 * the tree from discovering a cycle which temporarily consumes that input and then returns enough for the request.
 * Search whole inventories instead, and publish a replacement only after proving its task counts run on the CPU.
 * Unsupported recipes are omitted from the search. Limits or a missing witness leave the original plan intact;
 * search exhaustion is never a shortage proof.
 */
final class CraftingStockConversion {
    private static final int MAX_KEYS = 64;
    private static final int MAX_PATTERNS = 64;
    private static final int MAX_PATTERN_CANDIDATES = 4096;
    private static final int MAX_STATES = 10_000;
    private static final int MAX_TRANSITIONS = 100_000;

    private final CraftingPlan original;
    private final ImprovedCraftingCalculation calculation;
    private final Map<AEKey, Integer> indices = new Object2ObjectLinkedOpenHashMap<>();
    private final List<Recipe> recipes = new ObjectArrayList<>();
    private List<AEKey> keys;
    private long[] initial;
    private long[] reserves;
    private KeyCounter supplied;
    private boolean allowPartial;
    private boolean fullyModeled = true;

    private CraftingStockConversion(CraftingPlan original, ImprovedCraftingCalculation calculation) {
        this.original = original;
        this.calculation = calculation;
    }

    static @Nullable CraftingPlan tryPlan(CraftingPlan plan, ImprovedCraftingCalculation calculation) throws InterruptedException {
        return tryPlan(plan, calculation, false);
    }

    static @Nullable CraftingPlan tryPlan(CraftingPlan plan, ImprovedCraftingCalculation calculation,
                                         boolean allowPartial) throws InterruptedException {
        if (!plan.emittedItems().isEmpty()) return null;
        var search = new CraftingStockConversion(plan, calculation);
        search.allowPartial = allowPartial;
        try {
            if (!search.prepare()) return null;
        } catch (ArithmeticException overflow) {
            // An unused alternative may not fit this exact-input model. Keep the already validated original plan.
            return null;
        }
        return search.search();
    }

    private @Nullable Recipe readRecipe(IPatternDetails pattern, AEKey target) {
        if (pattern instanceof IMolecularAssemblerSupportedPattern || PseudoPatternDetails.isPseudo(pattern)) return null;
        var structure = calculation.patternStructure(pattern);
        if (structure != null) {
            if (!structure.nonGrowing || structure.inputs.isEmpty() || structure.produced.isEmpty()
                || structure.consumes(target)) return null;
            return new Recipe(pattern, structure.inputs, structure.produced);
        }
        var inputs = new KeyCounter();
        var outputs = new KeyCounter();
        for (var input : pattern.getInputs()) {
            var variants = input.getPossibleInputs();
            if (variants.length != 1 || variants[0].amount() <= 0 || input.getMultiplier() <= 0
                || input.getRemainingKey(variants[0].what()) != null) return null;
            var stack = variants[0];
            // The final request is new production, never an extraction of stored output.
            // Cycles consuming the requested output keep using the general recursive planner.
            if (stack.what().equals(target)) return null;
            KeyAmounts.addTo(inputs, stack.what(), KeyAmounts.multiply(stack.what(), stack.amount(), input.getMultiplier()));
        }
        var outputList = ListTraversal.randomAccess(pattern.getOutputs());
        Object[] outputElements = ListTraversal.elements(outputList);
        for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
            var output = ListTraversal.get(outputList, outputElements, outputIndex);
            if (output.amount() <= 0) return null;
            KeyAmounts.addTo(outputs, output.what(), output.amount());
        }
        if (inputs.isEmpty() || outputs.isEmpty() || total(outputs).compareTo(total(inputs)) > 0) return null;
        return new Recipe(pattern, inputs, outputs);
    }

    private static BigInteger total(KeyCounter counter) {
        var total = BigInteger.ZERO;
        for (var entryIterator = KeyCounterOps.fastIterator(counter); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            total = total.add(BigInteger.valueOf(entry.getLongValue()));
        }
        return total;
    }

    private int index(AEKey key) {
        return this.indices.computeIfAbsent(key, ignored -> this.indices.size());
    }

    private boolean prepare() throws InterruptedException {
        var pending = new ArrayDeque<AEKey>();
        var visited = new ObjectOpenHashSet<AEKey>();
        var patterns = new ObjectOpenHashSet<IPatternDetails>();
        var target = this.original.finalOutput().what();
        index(target);
        pending.add(target);
        while (!pending.isEmpty()) {
            this.calculation.handlePausing();
            var key = pending.removeFirst();
            if (!visited.add(key)) continue;
            var patternList = ListTraversal.randomAccess(this.calculation.getCraftingFor(key));
            Object[] patternElements = ListTraversal.elements(patternList);
            for (int patternIndex = 0, patternCount = patternList.size(); patternIndex < patternCount; patternIndex++) {
                var pattern = ListTraversal.get(patternList, patternElements, patternIndex);
                if (!patterns.add(pattern)) continue;
                if (patterns.size() > MAX_PATTERN_CANDIDATES) return false;
                Recipe recipe;
                try {
                    recipe = readRecipe(pattern, target);
                } catch (ArithmeticException overflow) {
                    fullyModeled = false;
                    // An unused alternative cannot invalidate a witness made entirely of supported recipes.
                    continue;
                }
                if (recipe == null) {
                    fullyModeled = false;
                    continue;
                }
                if (this.recipes.size() == MAX_PATTERNS) return false;
                for (var input : recipe.inputs.keySet()) {
                    pending.add(input);
                    index(input);
                }
                for (var output : recipe.outputs.keySet()) index(output);
                if (this.indices.size() > MAX_KEYS) return false;
                this.recipes.add(recipe);
            }
        }
        if (this.recipes.isEmpty()) return false;
        this.keys = List.copyOf(this.indices.keySet());
        this.initial = new long[this.keys.size()];
        this.reserves = new long[this.keys.size()];
        this.supplied = new KeyCounter();
        var targets = this.original.recursiveReserveTargets();
        var keysList = ListTraversal.randomAccess(this.keys);
        Object[] keysElements = ListTraversal.elements(keysList);
        int keysSize = keysList.size();
        for (int i = 1; i < keysSize; i++) {
            var key = ListTraversal.get(keysList, keysElements, i);
            this.initial[i] = this.calculation.getNetworkAmount(key);
            this.reserves[i] = targets.get(key);
            if (this.initial[i] > 0) KeyAmounts.addTo(this.supplied, key, this.initial[i]);
        }
        var recipeList = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements = ListTraversal.elements(recipeList);
        for (int recipeIndex = 0, recipeCount = recipeList.size(); recipeIndex < recipeCount; recipeIndex++) {
            var recipe = ListTraversal.get(recipeList, recipeElements, recipeIndex);
            recipe.compile(this.indices);
        }
        return true;
    }

    private @Nullable CraftingPlan search() throws InterruptedException {
        var pending = new ArrayDeque<State>();
        var visited = new ObjectOpenHashSet<State>();
        var start = new State(this.initial, new long[this.recipes.size()], null);
        var best = start;
        pending.add(start);
        visited.add(start);
        int transitions = 0;
        while (!pending.isEmpty()) {
            this.calculation.handlePausing();
            var current = pending.removeFirst();
            var recipesList = ListTraversal.randomAccess(this.recipes);
            Object[] recipesElements = ListTraversal.elements(recipesList);
            int recipesSize = recipesList.size();
            for (int i = 0; i < recipesSize; i++) {
                if (++transitions > MAX_TRANSITIONS) return null;
                var recipe = ListTraversal.get(recipesList, recipesElements, i);
                long maximum = recipe.runnable(current.inventory);
                if (recipe.outputs.get(this.keys.getFirst()) > 0) {
                    long remaining = this.original.finalOutput().amount() - current.inventory[0];
                    if (remaining <= 0) continue;
                    maximum = Math.min(maximum, 1 + (remaining - 1) / recipe.outputs.get(this.keys.getFirst()));
                }
                if (maximum == 0) continue;
                // Unit steps preserve all possible interleavings; a full batch shortcuts large conversions.
                for (long times : maximum == 1 ? new long[]{1} : new long[]{1, maximum}) {
                    long[] inventory = recipe.run(current.inventory, times);
                    if (inventory == null) continue;
                    // Do not explore a sequence that returns to an ancestor's identical inventory.
                    // It contributes no production and can repeat forever even in a finite inventory space.
                    boolean repeated = false;
                    for (var ancestor = current; ancestor != null; ancestor = ancestor.parent) {
                        if (Arrays.equals(inventory, ancestor.inventory)) { repeated = true; break; }
                    }
                    if (repeated || times > Long.MAX_VALUE - current.crafts[i]) continue;
                    var crafts = current.crafts.clone();
                    crafts[i] += times;
                    var next = new State(inventory, crafts, current);
                    if (!visited.add(next)) continue;
                    if (visited.size() > MAX_STATES) return null;
                    if (coversRequest(inventory)) {
                        var result = buildPlan(next);
                        if (result != null) return result;
                    }
                    if (inventory[0] > best.inventory[0]) best = next;
                    pending.addLast(next);
                }
            }
        }
        return allowPartial && fullyModeled && best != start ? buildPlan(best) : null;
    }

    private boolean coversRequest(long[] inventory) {
        if (inventory[0] < this.original.finalOutput().amount()) return false;
        for (int i = 1; i < inventory.length; i++) if (inventory[i] < this.reserves[i]) return false;
        return true;
    }

    private @Nullable CraftingPlan buildPlan(State end) throws InterruptedException {
        var counts = end.crafts;
        try {
            var times = new Object2LongLinkedOpenHashMap<IPatternDetails>();
            var recipesList2 = ListTraversal.randomAccess(this.recipes);
            Object[] recipesElements2 = ListTraversal.elements(recipesList2);
            for (int i = 0; i < counts.length; i++)
                if (counts[i] > 0) times.put(ListTraversal.get(recipesList2, recipesElements2, i).pattern, counts[i]);
            var missing = new KeyCounter();
            long shortfall = original.finalOutput().amount() - end.inventory[0];
            if (shortfall > 0) missing.add(original.finalOutput().what(), shortfall);
            var candidate = this.original.withContents(this.supplied, new KeyCounter(), missing,
                times, this.calculation);
            ImprovedCraftingCalculation.validateAmounts(candidate);
            var required = CraftingCpuReplay.requiredStock(candidate, this.calculation);
            if (required == null) {
                // The search found an executable path. A different greedy hash order need not execute the same
                // count vector, so retain and independently validate the actual witness instead of rejecting it.
                var steps = new ObjectArrayList<CraftingDispatchOrder.Step>();
                for (var current = end; current.parent != null; current = current.parent) {
                    var recipesList3 = ListTraversal.randomAccess(this.recipes);
                    Object[] recipesElements3 = ListTraversal.elements(recipesList3);
                    for (int i = 0; i < counts.length; i++) {
                        long crafts = current.crafts[i] - current.parent.crafts[i];
                        if (crafts > 0)
                            steps.add(new CraftingDispatchOrder.Step(ListTraversal.get(recipesList3, recipesElements3, i).pattern, crafts));
                    }
                }
                Collections.reverse(steps);
                candidate.recordDispatchOrder(List.of(new CraftingDispatchOrder.Batch(steps, 1, true)));
                required = CraftingCpuReplay.requiredStock(candidate, this.calculation);
                if (required == null) return null;
            }
            var keysList2 = ListTraversal.randomAccess(this.keys);
            Object[] keysElements2 = ListTraversal.elements(keysList2);
            for (int i = 1; i < this.initial.length; i++) {
                long keep = Math.max(0, this.initial[i] - (end.inventory[i] - this.reserves[i]));
                if (keep > required.get(ListTraversal.get(keysList2, keysElements2, i)))
                    required.set(ListTraversal.get(keysList2, keysElements2, i), keep);
            }
            var trimmed = candidate.withContents(required, new KeyCounter(), missing, times, this.calculation);
            trimmed.recordDispatchOrder(candidate.dispatchOrder());
            return CraftingCpuReplay.runs(trimmed, this.calculation) ? trimmed : candidate;
        } catch (ArithmeticException overflow) {
            // A speculative path may overflow aggregate crafted totals even though individual inventories fit.
            return null;
        }
    }

    private static final class State {
        final long[] inventory;
        final long[] crafts;
        final @Nullable State parent;
        private final int hash;

        State(long[] inventory, long[] crafts, @Nullable State parent) {
            this.inventory = inventory;
            this.crafts = crafts;
            this.parent = parent;
            this.hash = Arrays.hashCode(crafts);
        }

        @Override
        public int hashCode() { return this.hash; }

        @Override
        public boolean equals(Object other) {
            // Equal recipe counts imply equal inventory, but equal inventory alone does not imply equal CPU tasks.
            return other instanceof State state && Arrays.equals(this.crafts, state.crafts);
        }
    }

    private static final class Recipe {
        final IPatternDetails pattern;
        final KeyCounter inputs;
        final KeyCounter outputs;
        int[] keys;
        long[] in;
        long[] out;

        Recipe(IPatternDetails pattern, KeyCounter inputs, KeyCounter outputs) {
            this.pattern = pattern;
            this.inputs = inputs;
            this.outputs = outputs;
        }

        void compile(Map<AEKey, Integer> indices) {
            var entries = new ObjectArrayList<>(this.inputs.keySet());
            for (var key : this.outputs.keySet()) if (this.inputs.get(key) == 0) entries.add(key);
            this.keys = new int[entries.size()];
            this.in = new long[entries.size()];
            this.out = new long[entries.size()];
            var entriesList = entries;
            Object[] entriesElements = entriesList.elements();
            int entriesSize = entriesList.size();
            for (int i = 0; i < entriesSize; i++) {
                this.keys[i] = indices.get((((AEKey) entriesElements[i])));
                this.in[i] = this.inputs.get((((AEKey) entriesElements[i])));
                this.out[i] = this.outputs.get((((AEKey) entriesElements[i])));
            }
        }

        long runnable(long[] inventory) {
            long maximum = Long.MAX_VALUE;
            for (int i = 0; i < this.keys.length; i++) {
                if (this.in[i] > 0) maximum = Math.min(maximum, inventory[this.keys[i]] / this.in[i]);
            }
            return maximum;
        }

        long[] run(long[] inventory, long times) {
            var result = inventory.clone();
            try {
                for (int i = 0; i < this.keys.length; i++) {
                    result[this.keys[i]] = Math.addExact(result[this.keys[i]] - Math.multiplyExact(this.in[i], times),
                        Math.multiplyExact(this.out[i], times));
                }
            } catch (ArithmeticException overflow) {
                return null;
            }
            return result;
        }
    }
}
