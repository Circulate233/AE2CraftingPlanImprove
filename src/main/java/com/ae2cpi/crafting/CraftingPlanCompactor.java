package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import appeng.core.AELog;
import appeng.crafting.pattern.AECraftingPattern;
import com.ae2cpi.util.ListTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.ints.Int2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongMap;
import it.unimi.dsi.fastutil.ints.Int2LongMaps;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntHeapPriorityQueue;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Map;

final class CraftingPlanCompactor {

    private static final int MAX_STEPS = 1_000_000;
    private static final int MAX_REPLAY_ROUNDS = 100_000;
    private static final int MAX_ALLOCATION_ROUNDS = 4096;
    private static final int MAX_CHAIN = 1024;
    private static final int MAX_BORROWS = 4096;
    private static final int MAX_OUTPUT_STOCK_ATTEMPTS = 8;
    private static final int PAUSE_INTERVAL = 1024;
    private static final int UNKNOWN = -2;

    private final ImprovedCraftingCalculation calculation;
    @Nullable
    private final Level level;
    private final List<Recipe> recipes = new ObjectArrayList<>();
    private final Object2IntOpenHashMap<AEKey> keyIndex = new Object2IntOpenHashMap<>();
    private final List<AEKey> keys = new ObjectArrayList<>();
    private final List<List<Recipe>> producers = new ObjectArrayList<>();
    private final Map<Object, IntArrayList> groups = new Object2ObjectOpenHashMap<>();
    private boolean flexible;
    private boolean planBalanced = true;
    private int unbalancedKey = -1;
    private long unbalancedAmount;
    private int steps;
    private long[] balance = new long[0];
    private long[] shortfall = new long[0];
    private int[] rank = new int[0];
    private long[] stock = new long[0];

    private CraftingPlanCompactor(ImprovedCraftingCalculation calculation) {
        this.calculation = calculation;
        this.level = calculation.getLevel();
        this.keyIndex.defaultReturnValue(-1);
    }

    /**
     * Checks a plan of the legacy tree the way a crafting CPU runs it, and only when it cannot run, replaces it by the
     * fewest crafts that balance and run. The legacy tree may miscount a cycle spanning several patterns, or an input
     * that can take the requested output itself, and leave the CPU stuck on a craft whose inputs never come.
     */
    static CraftingPlan repair(CraftingPlan plan, ImprovedCraftingCalculation calculation) throws InterruptedException {
        var repaired = repairContents(plan, calculation);
        if (!repaired.missingItems().isEmpty()) {
            var converted = CraftingStockConversion.tryPlan(repaired, calculation);
            if (converted != null) repaired = converted;
        }
        var minimized = removeReturnedShortages(repaired, calculation);
        return removeUnusedReturningStock(minimized, calculation);
    }

    private static CraftingPlan removeUnusedReturningStock(CraftingPlan plan, ImprovedCraftingCalculation calculation)
        throws InterruptedException {
        var required = plan.requiredItems();
        // Once missing inputs arrive, substitutions can change. Keep the already staged stock in previews.
        if (plan.simulation() || required == null || plan.remainderAllocations().isEmpty()) return plan;
        var returnedGroups = new ObjectOpenHashSet<>();
        for (var returns : plan.remainderAllocations().values()) {
            for (var key : returns.keySet()) returnedGroups.add(key.getPrimaryKey());
        }
        var primaryOutputs = new ObjectOpenHashSet<AEKey>();
        for (var pattern : plan.patternTimes().keySet()) {
            var outputList = ListTraversal.randomAccess(pattern.getOutputs());
            Object[] outputElements = ListTraversal.elements(outputList);
            for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                var output = ListTraversal.get(outputList, outputElements, outputIndex);
                primaryOutputs.add(output.what());
            }
        }
        var used = new KeyCounter();
        boolean changed = false;
        for (var entryIterator = KeyCounterOps.fastIterator(plan.usedItems()); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            var key = entry.getKey();
            long amount = entry.getLongValue();
            if (returnedGroups.contains(key.getPrimaryKey()) && !primaryOutputs.contains(key)) {
                long needed = Math.max(0, required.get(key) - plan.missingItems().get(key) - plan.emittedItems().get(key));
                if (needed < amount) {
                    amount = needed;
                    changed = true;
                }
            }
            if (amount > 0) KeyAmounts.addTo(used, key, amount);
        }
        if (!changed) return plan;
        var trimmed = plan.withContents(used, plan.emittedItems(), plan.missingItems(), plan.patternTimes(), calculation);
        return CraftingCpuReplay.runs(trimmed, calculation) ? trimmed : plan;
    }

    private static CraftingPlan repairContents(CraftingPlan plan, ImprovedCraftingCalculation calculation) throws InterruptedException {
        if (plan.patternTimes().isEmpty()) {
            // The request is never taken from storage, so without crafts only an emitter makes it, or it is missing
            var output = plan.finalOutput().what();
            long lacking = plan.finalOutput().amount() - plan.emittedItems().get(output)
                - plan.missingItems().get(output);
            return lacking <= 0 ? plan : withMissing(plan, output, lacking, calculation);
        }
        boolean craftableMissing = !plan.missingItems().isEmpty()
            && !calculation.getMissingProducers(plan.missingItems()).isEmpty();
        boolean hasAssembler = false;
        if (!plan.missingItems().isEmpty()) for (var pattern : plan.patternTimes().keySet()) {
            if (pattern instanceof IMolecularAssemblerSupportedPattern) {
                hasAssembler = true;
                break;
            }
        }
        if (hasAssembler) {
            // Discovery follows dependencies in tree order. The CPU can run a returning sibling before the
            // sibling that finally consumes its tool, so prove whether the discovered shortage is real.
            var supplied = plan.withContents(plan.usedItems(), plan.emittedItems(), new KeyCounter(), plan.patternTimes(), calculation);
            if (CraftingCpuReplay.runs(supplied, calculation)) return supplied;
        }
        if (!craftableMissing && CraftingCpuReplay.runs(plan, calculation)) {
            return plan;
        }
        AELog.crafting("Repairing a crafting plan for %s the crafting CPU could not run", plan.finalOutput());
        CraftingPlan compacted;
        try {
            compacted = compact(plan, calculation);
        } catch (AmountOverflowException overflow) {
            throw overflow;
        } catch (CraftingCalculationFailure | ArithmeticException unbalanced) {
            compacted = plan;
        }
        if (compacted != plan && CraftingCpuReplay.runs(compacted, calculation)) {
            return compacted;
        }
        try {
            var guarded = new CraftingPlanCompactor(calculation).repairInputChoices(plan);
            if (guarded != null) return guarded;
        } catch (AmountOverflowException overflow) {
            throw overflow;
        } catch (ArithmeticException overflow) {
            // A conservative bound may overflow even when a more specific allocation does not.
        }
        // Whatever the CPU would still lack is reported missing, rather than leaving it stuck on a craft
        var lacking = CraftingCpuReplay.lacking(compacted, calculation);
        if (lacking.isEmpty()) {
            return compacted;
        }
        var missing = new KeyCounter();
        KeyCounterOps.addAll(missing, compacted.missingItems());
        KeyCounterOps.addAll(missing, lacking);
        var result = compacted.withContents(compacted.usedItems(), compacted.emittedItems(), missing,
            compacted.patternTimes(), calculation);
        result.recordInputAllocations(compacted.inputAllocations());
        return result;
    }

    private static CraftingPlan removeReturnedShortages(CraftingPlan plan, ImprovedCraftingCalculation calculation)
        throws InterruptedException {
        if (plan.missingItems().isEmpty() || plan.remainderAllocations().isEmpty()) return plan;
        var returnedGroups = new ObjectOpenHashSet<>();
        for (var returns : plan.remainderAllocations().values()) {
            for (var key : returns.keySet()) returnedGroups.add(key.getPrimaryKey());
        }
        var candidates = new ObjectOpenHashSet<AEKey>();
        for (var key : plan.missingItems().keySet()) {
            if (returnedGroups.contains(key.getPrimaryKey())) candidates.add(key);
        }
        if (candidates.isEmpty()) return plan;
        var missing = new KeyCounter();
        KeyCounterOps.addAll(missing, plan.missingItems());
        for (var key : candidates) missing.remove(key, missing.get(key));
        missing.removeZeros();
        var supplied = plan.withContents(plan.usedItems(), plan.emittedItems(), missing, plan.patternTimes(), calculation);
        if (CraftingCpuReplay.runs(supplied, calculation)) return supplied;
        // Some simultaneous seeds really are missing. Find their minimum without iterating over item counts.
        for (var key : candidates) {
            long low = 0, high = plan.missingItems().get(key);
            while (low < high) {
                long middle = low + (high - low) / 2;
                missing = new KeyCounter();
                KeyCounterOps.addAll(missing, plan.missingItems());
                missing.set(key, middle);
                missing.removeZeros();
                supplied = plan.withContents(plan.usedItems(), plan.emittedItems(), missing, plan.patternTimes(), calculation);
                if (CraftingCpuReplay.runs(supplied, calculation)) {
                    high = middle;
                    plan = supplied;
                } else low = middle + 1;
            }
        }
        return plan;
    }

    static CraftingPlan compact(CraftingPlan plan, ImprovedCraftingCalculation calculation) throws InterruptedException {
        if (plan.patternTimes()
                .isEmpty()) {
            // The request is never taken from storage, so without crafts only an emitter makes it, or it is missing
            final AEKey output = plan.finalOutput()
                                     .what();
            final long lacking = plan.finalOutput()
                                     .amount()
                - plan.emittedItems()
                      .get(output)
                - plan.missingItems()
                      .get(output);
            return lacking <= 0 ? plan : withMissing(plan, output, lacking, calculation);
        }
        final CraftingPlanCompactor compactor = new CraftingPlanCompactor(calculation);
        try {
            final CraftingPlan compacted = compactor.run(plan);
            // Balanced as a whole, a catalyst the plan crafted looks like surplus, yet the first craft needs it
            if (!compactor.flexible && total(compacted.missingItems()) > total(plan.missingItems())
                && compactor.runsAsIs(plan)) {
                return plan;
            }
            return compacted;
        } catch (AmountOverflowException overflow) {
            throw overflow;
        } catch (ArithmeticException overflow) {
            // Raising crafts without limit overflows on a cycle that consumes more than it makes
            try {
                return compactor.repairAsIs(plan);
            } catch (AmountOverflowException materialOverflow) {
                throw materialOverflow;
            } catch (ArithmeticException again) {
                return compactor.keepOrFail(plan);
            }
        }
    }

    private static long total(KeyCounter counter) {
        long total = 0;
        for (var entryIterator2 = KeyCounterOps.fastIterator(counter); entryIterator2.hasNext(); ) {
            Object2LongMap.Entry<AEKey> entry = entryIterator2.next();
            total = LongMath.saturatedAdd(total, entry.getLongValue());
        }
        return total;
    }

    /**
     * An allocation to one input variant is not a reservation on the CPU. In an acyclic plan, reserve the maximum
     * consumption of each available variant and propagate those demands once, from consumers to producers. This
     * may add crafts, but cannot leave a consumer short when another consumer chooses its ingredient. Cycles,
     * containers and competing producers still need the general solver.
     */
    private @Nullable CraftingPlan repairInputChoices(CraftingPlan plan) throws InterruptedException {
        if (!prepare(plan) || !this.flexible) return null;
        int finalKey = this.keyIndex.getInt(plan.finalOutput().what());
        if (finalKey < 0 || this.producers.get(finalKey).size() != 1) return null;
        this.stock = new long[this.keys.size()];
        var keysList = ListTraversal.randomAccess(this.keys);
        Object[] keysElements = ListTraversal.elements(keysList);
        for (int key = 0; key < this.stock.length; key++) {
            this.stock[key] = key == finalKey ? plan.usedItems().get(ListTraversal.get(keysList, keysElements, key))
                : Math.max(plan.usedItems().get(ListTraversal.get(keysList, keysElements, key)), this.calculation.getNetworkAmount(ListTraversal.get(keysList, keysElements, key)));
        }
        var available = this.stock.clone();
        addAll(available, plan.emittedItems());
        var inputs = new ObjectArrayList<Int2LongLinkedOpenHashMap>(this.recipes.size());
        var dependencies = new ObjectArrayList<IntArrayList>(this.recipes.size());
        var consumers = new int[this.recipes.size()];
        var recipeList = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements = ListTraversal.elements(recipeList);
        for (int recipeIndex = 0, recipeCount = recipeList.size(); recipeIndex < recipeCount; recipeIndex++) {
            var recipe = ListTraversal.get(recipeList, recipeElements, recipeIndex);
            this.calculation.handlePausing();
            if (PseudoPatternDetails.isPseudo(recipe.pattern)
                || recipe.pattern instanceof IMolecularAssemblerSupportedPattern assembler
                && (!(assembler instanceof AECraftingPattern nativePattern) || nativePattern.canSubstitute() || nativePattern.canSubstituteFluids()))
                return null;
            for (int i = 0; i < recipe.keys.length; i++) {
                if (recipe.in[i] > 0 && recipe.out[i] > 0) return null;
            }
            var bound = new Int2LongLinkedOpenHashMap();
            for (var input : recipe.pattern.getInputs()) {
                var possible = input.getPossibleInputs();
                var included = new IntOpenHashSet(possible.length);
                for (var variant : possible) {
                    if (input.getRemainingKey(variant.what()) != null) return null;
                    int key = this.keyIndex.getInt(variant.what());
                    // A variant absent from both stock and planned outputs can never steal another input.
                    if (possible.length == 1 || available[key] > 0 || !this.producers.get(key).isEmpty()
                        || plan.missingItems().get(variant.what()) > 0) {
                        included.add(key);
                    }
                }
                if (included.isEmpty()) included.add(this.keyIndex.getInt(possible[0].what()));
                long amount = Math.multiplyExact(possible[0].amount(), input.getMultiplier());
                for (int key : included) {
                    long previous = bound.addTo(key, amount);
                    try {
                        Math.addExact(previous, amount);
                    } catch (ArithmeticException overflow) {
                        bound.addTo(key, -amount);
                        throw overflow;
                    }
                }
            }
            inputs.add(bound);
            var before = new IntArrayList();
            var seen = new IntOpenHashSet(bound.size());
            for (int key : bound.keySet()) {
                var makers = this.producers.get(key);
                if (makers.size() > 1) return null;
                if (!makers.isEmpty()) {
                    int producer = makers.getFirst().index;
                    if (seen.add(producer)) {
                        before.add(producer);
                        consumers[producer]++;
                    }
                }
            }
            dependencies.add(before);
        }
        var order = new IntArrayList();
        var pending = new IntArrayFIFOQueue();
        for (int i = 0; i < consumers.length; i++) {
            if (consumers[i] == 0) pending.enqueue(i);
        }
        var demand = new long[this.keys.size()];
        var produced = new long[this.keys.size()];
        var times = new long[this.recipes.size()];
        demand[finalKey] = plan.finalOutput().amount();
        while (!pending.isEmpty()) {
            this.calculation.handlePausing();
            int index = pending.dequeueInt();
            order.add(index);
            var recipe = this.recipes.get(index);
            long crafts = recipe.limit;
            for (int i = 0; i < recipe.keys.length; i++) {
                int key = recipe.keys[i];
                if (recipe.out[i] > 0 && demand[key] > available[key]) {
                    crafts = Math.max(crafts, ceilDiv(demand[key] - available[key], recipe.out[i]));
                }
            }
            times[index] = crafts;
            for (int i = 0; i < recipe.keys.length; i++) {
                int key = recipe.keys[i];
                produced[key] = Math.addExact(produced[key], Math.multiplyExact(recipe.out[i], crafts));
            }
            for (var inputIterator = Int2LongMaps.fastIterator(inputs.get(index)); inputIterator.hasNext(); ) {
                var input = inputIterator.next();
                int key = input.getIntKey();
                demand[key] = Math.addExact(demand[key], Math.multiplyExact(input.getLongValue(), crafts));
            }
            var producerList = ListTraversal.randomAccess(dependencies.get(index));
            Object[] producerElements = ListTraversal.elements(producerList);
            for (int producerIndex = 0, producerCount = producerList.size(); producerIndex < producerCount; producerIndex++) {
                int producer = ListTraversal.get(producerList, producerElements, producerIndex);
                if (--consumers[producer] == 0) pending.enqueue(producer);
            }
        }
        if (order.size() != this.recipes.size()) return null;
        var taken = new long[this.keys.size()];
        for (int key = 0; key < taken.length; key++) {
            taken[key] = Math.max(0, demand[key] - produced[key]);
        }
        var guarded = rebuild(plan, times, taken);
        // The bound includes mutually exclusive choices. The actual CPU order may need less stock than that bound.
        if (!guarded.missingItems().isEmpty()) {
            var supplied = guarded.withContents(guarded.usedItems(), guarded.emittedItems(), new KeyCounter(),
                guarded.patternTimes(), this.calculation);
            if (CraftingCpuReplay.runs(supplied, this.calculation)) return supplied;
        }
        return CraftingCpuReplay.runs(guarded, this.calculation) ? guarded : null;
    }

    /**
     * @return false when a pattern of the plan cannot be modelled, and the plan is kept as it is
     */
    private boolean prepare(CraftingPlan plan) {
        var included = new ObjectOpenHashSet<IPatternDetails>();
        for (var entryIterator3 = Object2LongMaps.fastIterator(plan.patternTimes()); entryIterator3.hasNext(); ) {
            Object2LongMap.Entry<IPatternDetails> entry = entryIterator3.next();
            if (entry.getLongValue() <= 0) continue;
            final Recipe recipe = Recipe.of(entry.getKey(), entry.getLongValue(), this);
            if (recipe == null) {
                return false;
            }
            this.recipes.add(recipe);
            included.add(entry.getKey());
            this.flexible |= recipe.slots.length > 0;
        }
        // A returned byproduct may have been declared missing before its producer was ever scheduled.
        // Admit only direct producers of the reported shortages; do not expand the whole network recipe catalog.
        if (!plan.missingItems().isEmpty()) {
            for (var pattern : this.calculation.getMissingProducers(plan.missingItems())) {
                if (!included.add(pattern)) continue;
                if (included.size() > MAX_STEPS) return false;
                var recipe = Recipe.of(pattern, 0, this);
                if (recipe == null) return false;
                this.recipes.add(recipe);
                this.flexible |= recipe.slots.length > 0;
            }
        }
        return true;
    }

    private CraftingPlan run(CraftingPlan plan) throws InterruptedException {
        if (!prepare(plan)) {
            return plan;
        }
        final int finalKey = this.keyIndex.getInt(
            plan.finalOutput()
                .what());
        if (finalKey < 0) {
            return plan;
        }
        var producersList = ListTraversal.randomAccess(this.producers);
        Object[] producersElements = ListTraversal.elements(producersList);
        int producersSize = producersList.size();
        var keysList2 = ListTraversal.randomAccess(this.keys);
        Object[] keysElements2 = ListTraversal.elements(keysList2);
        for (int key = 0; key < producersSize; key++) {
            final AEKey what = ListTraversal.get(keysList2, keysElements2, key);
            // A pattern made for the key comes before those that only make it on the side
            ListTraversal.get(producersList, producersElements, key)
                          .sort((a, b) -> Boolean.compare(!a.makesFirst(what), !b.makesFirst(what)));
        }
        this.rank = rankFrom(finalKey);

        // Everything the network held, not just what the plan took: the legacy tree takes whole crafts of each
        // variant and may report items missing that a different split covers. The requested output itself is never
        // taken from storage, see CraftingTreeNode#isTopLevelRequestedOutput.
        this.stock = new long[this.keys.size()];
        final long[] planUsed = new long[this.keys.size()];
        addAll(planUsed, plan.usedItems());
        var keysList3 = ListTraversal.randomAccess(this.keys);
        Object[] keysElements3 = ListTraversal.elements(keysList3);
        for (int key = 0; key < this.stock.length; key++) {
            this.stock[key] = key == finalKey ? planUsed[key]
                : Math.max(planUsed[key], this.calculation.getNetworkAmount(ListTraversal.get(keysList3, keysElements3, key)));
        }
        final long[] available = this.stock.clone();
        addAll(available, plan.emittedItems());
        final long[] initial = available.clone();
        initial[finalKey] = Math.subtractExact(
            initial[finalKey],
            plan.finalOutput()
                .amount());

        final long[] limits = new long[this.recipes.size()];
        var recipeList2 = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements2 = ListTraversal.elements(recipeList2);
        for (int recipeIndex2 = 0, recipeCount2 = recipeList2.size(); recipeIndex2 < recipeCount2; recipeIndex2++) {
            Recipe recipe = ListTraversal.get(recipeList2, recipeElements2, recipeIndex2);
            limits[recipe.index] = recipe.limit;
        }
        // Without variants a plan can be checked for balance as it is; with them, which variant each craft took is
        // not part of the plan
        if (!this.flexible) {
            final long[] planBalance = initial.clone();
            addAll(planBalance, plan.missingItems());
            var recipeList3 = ListTraversal.randomAccess(this.recipes);
            Object[] recipeElements3 = ListTraversal.elements(recipeList3);
            for (int recipeIndex3 = 0, recipeCount3 = recipeList3.size(); recipeIndex3 < recipeCount3; recipeIndex3++) {
                Recipe recipe = ListTraversal.get(recipeList3, recipeElements3, recipeIndex3);
                recipe.apply(planBalance, recipe.limit);
            }
            for (int key = 0; key < planBalance.length; key++) {
                if (planBalance[key] < 0) {
                    this.planBalanced = false;
                    this.unbalancedKey = key;
                    this.unbalancedAmount = planBalance[key];
                    break;
                }
            }
        }

        long[] times = null;
        // The stored requested output may only serve crafts consuming it: as long as more of it is stored than the
        // crafts consume, the rest went to the request, so solve again with less of it
        for (int attempt = 0; attempt < MAX_OUTPUT_STOCK_ATTEMPTS; attempt++) {
            // Below the crafts of the plan first. They bound the crafts from what the plan took while the fill starts
            // from what the network held, and the legacy tree may miscount the pattern closing a cycle, so without
            // that bound next.
            times = fill(initial, limits);
            if (times == null) {
                final long[] unlimited = new long[limits.length];
                Arrays.fill(unlimited, Long.MAX_VALUE);
                times = fill(initial, unlimited);
            }
            if (times == null) break;
            final long consumed = consumedOf(finalKey, times);
            if (this.stock[finalKey] <= consumed) break;
            final long excess = this.stock[finalKey] - consumed;
            this.stock[finalKey] = consumed;
            available[finalKey] -= excess;
            initial[finalKey] -= excess;
        }
        if (times == null) {
            return repairAsIs(plan);
        }

        // What nothing could make is missing, and the replay starts with it like the CPU does in missing mode. Even
        // crafts that are already the fewest are replayed: a catalyst nothing holds balances out, yet the first craft
        // needs one.
        final long[] grownSupply = Arrays.copyOf(available, this.keys.size());
        for (int key = 0; key < grownSupply.length; key++) {
            grownSupply[key] = Math.addExact(grownSupply[key], this.shortfall[key]);
        }
        if (!this.flexible) {
            // Running one recipe to exhaustion can consume the seeds its siblings need to return its inputs.
            // First try the balanced counts in CPU order, which interleaves mutually growing recipes.
            var balanced = rebuild(plan, times, grownSupply);
            var required = CraftingCpuReplay.requiredStock(balanced, this.calculation);
            if (required != null) {
                var taken = new long[grownSupply.length];
                addAll(taken, required);
                var trimmed = rebuild(plan, times, taken);
                return CraftingCpuReplay.runs(trimmed, this.calculation) ? trimmed : balanced;
            }
        }
        final long[] demand = new long[this.keys.size()];
        demand[finalKey] = plan.finalOutput()
                               .amount();
        final long[] borrowed = new long[grownSupply.length];
        if (replay(times, grownSupply, demand, borrowed) == null) {
            return repairAsIs(plan);
        }
        // Seeds the replay had to borrow are there from the start, like the missing items the CPU is given
        for (int key = 0; key < grownSupply.length; key++) {
            grownSupply[key] = Math.addExact(grownSupply[key], borrowed[key]);
        }
        final long[] lowest = replay(times, grownSupply, demand);
        if (lowest == null) {
            return repairAsIs(plan);
        }
        long[] taken = new long[grownSupply.length];
        for (int key = 0; key < grownSupply.length; key++) {
            taken[key] = grownSupply[key] - lowest[key];
        }
        if (replay(times, taken, demand) == null) {
            // Another order may need more than the first replay borrowed, keep the original amounts
            taken = grownSupply;
        }
        return rebuild(plan, times, taken);
    }

    private long consumedOf(int key, long[] times) {
        long consumed = 0;
        var recipeList4 = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements4 = ListTraversal.elements(recipeList4);
        for (int recipeIndex4 = 0, recipeCount4 = recipeList4.size(); recipeIndex4 < recipeCount4; recipeIndex4++) {
            Recipe recipe = ListTraversal.get(recipeList4, recipeElements4, recipeIndex4);
            for (int i = 0; i < recipe.keys.length; i++) {
                if (recipe.keys[i] == key && recipe.in[i] > 0) {
                    consumed = Math.addExact(consumed, Math.multiplyExact(recipe.in[i], times[recipe.index]));
                }
            }
            for (Slot slot : recipe.slots) {
                consumed = Math.addExact(consumed, Math.multiplyExact(slot.amount, slot.allocation.get(key)));
            }
        }
        return consumed;
    }

    private CraftingPlan repairAsIs(CraftingPlan plan) throws InterruptedException {
        final int finalKey = this.keyIndex.getInt(
            plan.finalOutput()
                .what());
        if (finalKey < 0 || this.recipes.isEmpty()) {
            return keepOrFail(plan);
        }
        final long[] times = new long[this.recipes.size()];
        var recipeList5 = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements5 = ListTraversal.elements(recipeList5);
        for (int recipeIndex5 = 0, recipeCount5 = recipeList5.size(); recipeIndex5 < recipeCount5; recipeIndex5++) {
            Recipe recipe = ListTraversal.get(recipeList5, recipeElements5, recipeIndex5);
            times[recipe.index] = recipe.limit;
            for (Slot slot : recipe.slots) {
                slot.allocation.clear();
            }
        }
        // The plan takes what it listed, nothing else
        this.stock = new long[this.keys.size()];
        addAll(this.stock, plan.usedItems());
        final long[] supply = this.stock.clone();
        addAll(supply, plan.emittedItems());
        addAll(supply, plan.missingItems());
        final long[] demand = new long[this.keys.size()];
        demand[finalKey] = plan.finalOutput()
                               .amount();
        final long[] borrowed = new long[this.keys.size()];
        if (replayGreedy(times, supply, demand, borrowed, finalKey) != Replay.DONE) {
            return keepOrFail(plan);
        }
        final long[] taken = Arrays.copyOf(supply, this.keys.size());
        for (int key = 0; key < taken.length; key++) {
            taken[key] = Math.addExact(taken[key], key < borrowed.length ? borrowed[key] : 0);
        }
        return rebuild(plan, times, taken);
    }

    // Whether every craft of the plan runs, in some order, from what the plan lists alone
    private boolean runsAsIs(CraftingPlan plan) throws InterruptedException {
        final int finalKey = this.keyIndex.getInt(
            plan.finalOutput()
                .what());
        if (finalKey < 0) {
            return false;
        }
        final long[] times = new long[this.recipes.size()];
        var recipeList6 = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements6 = ListTraversal.elements(recipeList6);
        for (int recipeIndex6 = 0, recipeCount6 = recipeList6.size(); recipeIndex6 < recipeCount6; recipeIndex6++) {
            Recipe recipe = ListTraversal.get(recipeList6, recipeElements6, recipeIndex6);
            times[recipe.index] = recipe.limit;
        }
        this.stock = new long[this.keys.size()];
        addAll(this.stock, plan.usedItems());
        final long[] supply = this.stock.clone();
        addAll(supply, plan.emittedItems());
        addAll(supply, plan.missingItems());
        final long[] demand = new long[this.keys.size()];
        demand[finalKey] = plan.finalOutput()
                               .amount();
        final long[] borrowed = new long[this.keys.size()];
        if (replayGreedy(times, supply, demand, borrowed, finalKey) != Replay.DONE) {
            return false;
        }
        for (long amount : borrowed) {
            if (amount > 0) {
                return false;
            }
        }
        return true;
    }

    private enum Replay {
        DONE,
        SHORT,
        LIMIT
    }

    private Replay replayGreedy(long[] times, long[] supply, long[] demand, long[] borrowed, int avoided)
        throws InterruptedException {
        this.steps = 0;
        final long[] inventory = Arrays.copyOf(supply, this.keys.size());
        final long[] lowest = inventory.clone();
        final long[] left = times.clone();
        long remaining = 0;
        for (long value : left) {
            remaining = Math.addExact(remaining, value);
        }
        final Batch batch = new Batch();
        int rounds = 0;
        int borrows = 0;
        while (remaining > 0) {
            if (++rounds > MAX_REPLAY_ROUNDS) return Replay.LIMIT;
            boolean progress = false;
            var recipeList7 = ListTraversal.randomAccess(this.recipes);
            Object[] recipeElements7 = ListTraversal.elements(recipeList7);
            for (int recipeIndex7 = 0, recipeCount7 = recipeList7.size(); recipeIndex7 < recipeCount7; recipeIndex7++) {
                Recipe recipe = ListTraversal.get(recipeList7, recipeElements7, recipeIndex7);
                while (left[recipe.index] > 0) {
                    final long crafts = recipe.slots.length == 0 ? recipe.runnable(inventory, left[recipe.index])
                        : prepareGreedyBatch(recipe, inventory, left[recipe.index], batch, avoided);
                    if (crafts <= 0) break;
                    if (recipe.slots.length == 0) {
                        recipe.run(inventory, lowest, crafts);
                    } else {
                        batch.run(inventory, lowest, crafts);
                        for (int s = 0; s < recipe.slots.length; s++) {
                            recipe.slots[s].allocation.addTo(batch.variants[s], crafts);
                        }
                    }
                    left[recipe.index] -= crafts;
                    remaining -= crafts;
                    progress = true;
                    if (!step()) return Replay.LIMIT;
                }
            }
            if (!progress) {
                if (++borrows > MAX_BORROWS) return Replay.LIMIT;
                if (!borrowGreedy(left, inventory, borrowed)) return Replay.SHORT;
            }
        }
        // Every craft ran and the request is still not covered: the rest of it is missing, as the legacy tree reports
        // a request it cannot make
        for (int key = 0; key < demand.length; key++) {
            if (inventory[key] < demand[key]) {
                borrow(key, demand[key] - inventory[key], inventory, borrowed);
            }
        }
        return Replay.DONE;
    }

    private long prepareGreedyBatch(Recipe recipe, long[] inventory, long wanted, Batch batch, int avoided) {
        batch.reset(recipe);
        for (int s = 0; s < recipe.slots.length; s++) {
            final Slot slot = recipe.slots[s];
            int chosen = -1;
            final IntArrayList candidates = candidates(slot);
            if (candidates.rem(avoided)) candidates.add(avoided);
            var candidatesList = candidates;
            int[] candidatesElements = candidatesList.elements();
            int candidatesSize = candidatesList.size();
            for (int i = 0; i < candidatesSize; i++) {
                final int variant = candidatesElements[i];
                if (variant < inventory.length && inventory[variant] >= slot.amount + batch.inputOf(variant)) {
                    chosen = variant;
                    break;
                }
            }
            if (chosen < 0) return 0;
            batch.variants[s] = chosen;
            batch.add(chosen, slot.amount, 0);
            final int remaining = remaining(slot, chosen);
            if (remaining >= 0 && remaining < inventory.length) {
                batch.add(remaining, 0, slot.amount);
            }
        }
        return batch.runnable(inventory, wanted);
    }

    private static CraftingPlan withMissing(CraftingPlan plan, AEKey what, long amount,
                                            ImprovedCraftingCalculation calculation) {
        final KeyCounter missing = new KeyCounter();
        KeyCounterOps.addAll(missing, plan.missingItems());
        KeyAmounts.addTo(missing, what, amount);
        return plan.withContents(plan.usedItems(), plan.emittedItems(), missing, plan.patternTimes(), calculation);
    }

    private boolean borrowGreedy(long[] left, long[] inventory, long[] borrowed) {
        var recipeList8 = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements8 = ListTraversal.elements(recipeList8);
        for (int recipeIndex8 = 0, recipeCount8 = recipeList8.size(); recipeIndex8 < recipeCount8; recipeIndex8++) {
            Recipe recipe = ListTraversal.get(recipeList8, recipeElements8, recipeIndex8);
            if (left[recipe.index] <= 0) continue;
            boolean any = false;
            for (int i = 0; i < recipe.keys.length; i++) {
                final long lacking = recipe.in[i] - inventory[recipe.keys[i]];
                if (lacking > 0) {
                    borrow(recipe.keys[i], lacking, inventory, borrowed);
                    any = true;
                }
            }
            for (Slot slot : recipe.slots) {
                boolean covered = false;
                for (int variant : slot.fixed) {
                    if (inventory[variant] >= slot.amount && valid(slot, variant)) {
                        covered = true;
                        break;
                    }
                }
                if (!covered) {
                    borrow(slot.fixed[0], slot.amount - inventory[slot.fixed[0]], inventory, borrowed);
                    any = true;
                }
            }
            if (any) return true;
        }
        return false;
    }

    private CraftingPlan keepOrFail(CraftingPlan plan) {
        if (this.planBalanced) {
            return plan;
        }
        AELog.info("Refusing an unbalanced crafting plan for %s", plan.finalOutput());
        throw CraftingCalculationFailure.withDetails("ae2cpi.crafting_plan_unbalanced",
            plan.finalOutput().what().getDisplayName().copy(), Long.toString(plan.finalOutput().amount()),
            this.keys.get(this.unbalancedKey).getDisplayName().copy(),
            BigInteger.valueOf(this.unbalancedAmount).negate().toString());
    }

    private void addAll(long[] target, KeyCounter counter) {
        KeyCounterOps.forEach(counter, (entryKey, entryAmount) -> {
            final int key = this.keyIndex.getInt(entryKey);
            if (key >= 0 && entryAmount > 0) {
                target[key] = Math.addExact(target[key], entryAmount);
            }
        });
    }

    private int indexOf(AEKey key) {
        int index = this.keyIndex.getInt(key);
        if (index < 0) {
            index = this.keys.size();
            this.keyIndex.put(key, index);
            this.keys.add(key);
            this.producers.add(new ObjectArrayList<>(1));
            this.groups.computeIfAbsent(key.getPrimaryKey(), k -> new IntArrayList(1))
                       .add(index);
            if (this.balance.length <= index) {
                this.balance = Arrays.copyOf(this.balance, Math.max(16, this.balance.length * 2));
                this.shortfall = Arrays.copyOf(this.shortfall, this.balance.length);
            }
        }
        return index;
    }

    private long[] fill(long[] initial, long[] limits) throws InterruptedException {
        this.steps = 0;
        this.balance = Arrays.copyOf(initial, Math.max(initial.length, this.balance.length));
        this.shortfall = new long[this.balance.length];
        var recipeList9 = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements9 = ListTraversal.elements(recipeList9);
        for (int recipeIndex9 = 0, recipeCount9 = recipeList9.size(); recipeIndex9 < recipeCount9; recipeIndex9++) {
            Recipe recipe = ListTraversal.get(recipeList9, recipeElements9, recipeIndex9);
            for (Slot slot : recipe.slots) {
                slot.allocation.clear();
                slot.pending = 0;
            }
        }
        final List<Slot> pending = new ObjectArrayList<>();
        final long[] times = new long[this.recipes.size()];
        // Keys closer to the requested output first, so a key is only raised once all of its consumers were, with
        // the whole shortfall known: raising it in pieces would round up every piece. Byproducts of crafts raised
        // later may still cover a key raised before, which the trim afterwards takes back.
        final IntHeapPriorityQueue queue = new IntHeapPriorityQueue((a, b) -> Integer.compare(rankOf(a), rankOf(b)));
        final BitSet queued = new BitSet();
        final IntArrayList touched = new IntArrayList();
        for (int key = 0; key < initial.length; key++) {
            if (initial[key] < 0) {
                queue.enqueue(key);
                queued.set(key);
            }
        }
        while (true) {
            if (queue.isEmpty()) {
                if (pending.isEmpty()) break;
                // Inputs with variants are given their variants once nothing else is short, all at once and those
                // taking the most per craft first, like packing the largest items first: given one at a time, an
                // early one may break up the variant a later one needed whole
                pending.sort((a, b) -> Long.compare(b.amount, a.amount));
                touched.clear();
                var slotList = ListTraversal.randomAccess(pending);
                Object[] slotElements = ListTraversal.elements(slotList);
                for (int slotIndex = 0, slotCount = slotList.size(); slotIndex < slotCount; slotIndex++) {
                    Slot slot = ListTraversal.get(slotList, slotElements, slotIndex);
                    final long crafts = slot.pending;
                    slot.pending = 0;
                    if (!allocate(slot, crafts, touched)) return null;
                }
                pending.clear();
                var touchedList = touched;
                int[] touchedElements = touchedList.elements();
                int touchedSize = touchedList.size();
                for (int i = 0; i < touchedSize; i++) {
                    final int other = touchedElements[i];
                    if (this.balance[other] < 0 && !queued.get(other)) {
                        queue.enqueue(other);
                        queued.set(other);
                    }
                }
                continue;
            }
            final int key = queue.dequeueInt();
            queued.clear(key);

            var recipeList10 = ListTraversal.randomAccess(this.producers.get(key));
            Object[] recipeElements10 = ListTraversal.elements(recipeList10);
            for (int recipeIndex10 = 0, recipeCount10 = recipeList10.size(); recipeIndex10 < recipeCount10; recipeIndex10++) {
                Recipe recipe = ListTraversal.get(recipeList10, recipeElements10, recipeIndex10);
                if (this.balance[key] >= 0) break;
                final long room = limits[recipe.index] - times[recipe.index];
                final long net = recipe.net(key);
                if (room <= 0 || net <= 0) continue;
                final long crafts = Math.min(room, ceilDiv(-this.balance[key], net));
                times[recipe.index] += crafts;
                recipe.apply(this.balance, crafts);
                touched.clear();
                for (int other : recipe.keys) {
                    touched.add(other);
                }
                for (Slot slot : recipe.slots) {
                    if (slot.pending == 0) pending.add(slot);
                    slot.pending = Math.addExact(slot.pending, crafts);
                }
                var touchedList2 = touched;
                int[] touchedElements2 = touchedList2.elements();
                int touchedSize2 = touchedList2.size();
                for (int i = 0; i < touchedSize2; i++) {
                    final int other = touchedElements2[i];
                    if (this.balance[other] < 0 && !queued.get(other)) {
                        queue.enqueue(other);
                        queued.set(other);
                    }
                }
                if (!step()) return null;
            }
            if (this.balance[key] < 0) {
                if (!this.producers.get(key)
                                   .isEmpty()) {
                    return null;
                }
                // Nothing in the plan makes it, so the rest is missing
                this.shortfall[key] = Math.subtractExact(this.shortfall[key], this.balance[key]);
                this.balance[key] = 0;
            }
        }
        trim(times);
        return times;
    }

    private void trim(long[] times) throws InterruptedException {
        final List<Recipe> order = new ObjectArrayList<>(this.recipes);
        order.sort((a, b) -> Integer.compare(rankOf(a.firstOutput()), rankOf(b.firstOutput())));
        boolean changed = true;
        for (int pass = 0; changed && pass < 64; pass++) {
            changed = false;
            var recipeList11 = ListTraversal.randomAccess(order);
            Object[] recipeElements11 = ListTraversal.elements(recipeList11);
            for (int recipeIndex11 = 0, recipeCount11 = recipeList11.size(); recipeIndex11 < recipeCount11; recipeIndex11++) {
                Recipe recipe = ListTraversal.get(recipeList11, recipeElements11, recipeIndex11);
                if (recipe.slots.length > 0 || times[recipe.index] <= 0) continue;
                long removable = times[recipe.index];
                for (int i = 0; i < recipe.keys.length && removable > 0; i++) {
                    final long net = recipe.out[i] - recipe.in[i];
                    if (net > 0) {
                        removable = Math.min(removable, Math.max(0, this.balance[recipe.keys[i]]) / net);
                    }
                }
                if (removable > 0) {
                    times[recipe.index] -= removable;
                    recipe.apply(this.balance, -removable);
                    changed = true;
                }
                if (!step()) return;
            }
        }
    }

    private int rankOf(int key) {
        return key < this.rank.length ? this.rank[key] : Integer.MAX_VALUE;
    }

    private int[] rankFrom(int root) {
        final int[] result = new int[this.keys.size()];
        Arrays.fill(result, Integer.MAX_VALUE);
        final BitSet visited = new BitSet();
        final IntArrayList postOrder = new IntArrayList();
        final IntArrayList stack = new IntArrayList();
        final IntArrayList next = new IntArrayList();
        stack.add(root);
        next.add(0);
        visited.set(root);
        while (!stack.isEmpty()) {
            final int top = stack.size() - 1;
            final int key = stack.getInt(top);
            final IntArrayList inputs = inputsOfProducers(key);
            final int index = next.getInt(top);
            if (index < inputs.size()) {
                next.set(top, index + 1);
                final int input = inputs.getInt(index);
                if (!visited.get(input)) {
                    visited.set(input);
                    stack.add(input);
                    next.add(0);
                }
            } else {
                postOrder.add(key);
                stack.removeInt(top);
                next.removeInt(top);
            }
        }
        var postOrderList = postOrder;
        int[] postOrderElements = postOrderList.elements();
        int postOrderSize = postOrderList.size();
        for (int i = 0; i < postOrderSize; i++) {
            result[postOrderElements[i]] = postOrder.size() - 1 - i;
        }
        return result;
    }

    private IntArrayList inputsOfProducers(int key) {
        final IntArrayList result = new IntArrayList();
        var recipeList12 = ListTraversal.randomAccess(this.producers.get(key));
        Object[] recipeElements12 = ListTraversal.elements(recipeList12);
        for (int recipeIndex12 = 0, recipeCount12 = recipeList12.size(); recipeIndex12 < recipeCount12; recipeIndex12++) {
            Recipe recipe = ListTraversal.get(recipeList12, recipeElements12, recipeIndex12);
            for (int i = 0; i < recipe.keys.length; i++) {
                if (recipe.in[i] > 0) result.add(recipe.keys[i]);
            }
            for (Slot slot : recipe.slots) {
                for (int variant : slot.fixed) result.add(variant);
            }
        }
        return result;
    }

    private boolean allocate(Slot slot, long crafts, IntArrayList touched) throws InterruptedException {
        long rest = crafts;
        boolean freshTaken = false;
        for (int round = 0; rest > 0 && round < MAX_ALLOCATION_ROUNDS; round++) {
            boolean progress = false;
            final IntArrayList candidates = candidates(slot);
            // The largest leftovers first: taking whole crafts from small ones leaves remainders no craft can use
            candidates.sort((a, b) -> Long.compare(this.balance[b], this.balance[a]));
            var candidatesList2 = candidates;
            int[] candidatesElements2 = candidatesList2.elements();
            int candidatesSize2 = candidatesList2.size();
            for (int i = 0; i < candidatesSize2 && rest > 0; i++) {
                final int variant = candidatesElements2[i];
                final int remaining = remaining(slot, variant);
                final long available = this.balance[variant];
                final long taken = remaining == variant ? available >= slot.amount ? rest : 0
                    : Math.min(rest, Math.max(0, available) / slot.amount);
                if (taken > 0) {
                    take(slot, variant, taken, touched);
                    rest -= taken;
                    progress = true;
                }
            }
            if (!progress) {
                if (freshTaken) break;
                // A tool that wears down serves several crafts, each turning it into the next variant of its chain:
                // only as many fresh ones as needed, the rounds after this one use them up
                final int fresh = defaultVariant(slot);
                final long uses = chainLength(slot, fresh);
                if (uses <= 1) break;
                final long freshCrafts = Math.min(rest, ceilDiv(rest, uses));
                take(slot, fresh, freshCrafts, touched);
                rest -= freshCrafts;
                freshTaken = true;
            }
            if (!step()) return false;
        }
        if (rest > 0) {
            take(slot, defaultVariant(slot), rest, touched);
        }
        return true;
    }

    private long chainLength(Slot slot, int variant) {
        long uses = 1;
        int current = variant;
        final BitSet seen = new BitSet();
        seen.set(current);
        while (uses < MAX_CHAIN) {
            final int next = remaining(slot, current);
            if (next < 0 || next == current || seen.get(next) || !valid(slot, next)) break;
            seen.set(next);
            current = next;
            uses++;
        }
        return uses;
    }

    private void take(Slot slot, int variant, long crafts, IntArrayList touched) {
        slot.allocation.addTo(variant, crafts);
        final long amount = Math.multiplyExact(slot.amount, crafts);
        final int remaining = remaining(slot, variant);
        if (remaining == variant) return;
        this.balance[variant] = Math.subtractExact(this.balance[variant], amount);
        touched.add(variant);
        if (remaining >= 0) {
            this.balance[remaining] = Math.addExact(this.balance[remaining], amount);
            touched.add(remaining);
        }
    }

    private int defaultVariant(Slot slot) {
        for (int variant : slot.fixed) {
            if (!this.producers.get(variant)
                               .isEmpty() && valid(slot, variant)) {
                return variant;
            }
        }
        return slot.fixed[0];
    }

    private IntArrayList candidates(Slot slot) {
        final IntArrayList result = new IntArrayList(slot.fixed.length);
        for (int variant : slot.fixed) {
            if (valid(slot, variant)) result.add(variant);
        }
        if (slot.dynamic) {
            for (Object group : slot.groupKeys) {
                final IntArrayList members = this.groups.get(group);
                if (members == null) continue;
                var membersList = members;
                int[] membersElements = membersList.elements();
                int membersSize = membersList.size();
                for (int i = 0; i < membersSize; i++) {
                    final int variant = membersElements[i];
                    if (!result.contains(variant) && valid(slot, variant)) result.add(variant);
                }
            }
        }
        return result;
    }

    private boolean valid(Slot slot, int variant) {
        if (slot.valid.containsKey(variant)) {
            return slot.valid.get(variant);
        }
        final boolean valid = slot.isFixed(variant) && !slot.dynamic
            || slot.dynamic && this.keys.get(variant) instanceof AEItemKey
            || CraftingRecipeCallbacks.call(this.level, () -> slot.input.isValid(this.keys.get(variant), this.level));
        slot.valid.put(variant, valid);
        return valid;
    }

    private int remaining(Slot slot, int variant) {
        int remaining = slot.remaining.get(variant);
        if (remaining == UNKNOWN) {
            final AEKey container = slot.input.getRemainingKey(this.keys.get(variant));
            remaining = container == null ? -1 : indexOf(container);
            slot.remaining.put(variant, remaining);
        }
        return remaining;
    }

    private long[] replay(long[] times, long[] supply, long[] demand) throws InterruptedException {
        return replay(times, supply, demand, null);
    }

    private long[] replay(long[] times, long[] supply, long[] demand, long[] borrowed)
        throws InterruptedException {
        this.steps = 0;
        final long[] inventory = supply.clone();
        final long[] lowest = supply.clone();
        int borrows = 0;
        final long[] left = times.clone();
        var byPattern = new Object2ObjectOpenHashMap<IPatternDetails, Recipe>();
        var recipeList13 = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements13 = ListTraversal.elements(recipeList13);
        for (int recipeIndex13 = 0, recipeCount13 = recipeList13.size(); recipeIndex13 < recipeCount13; recipeIndex13++) {
            var recipe = ListTraversal.get(recipeList13, recipeElements13, recipeIndex13);
            byPattern.put(recipe.pattern, recipe);
        }
        var seeds = new CraftingSeedReservations(byPattern.keySet(), pattern -> left[byPattern.get(pattern).index]);
        var reserved = new long[inventory.length];
        var masked = new IntArrayList();
        final List<Int2LongLinkedOpenHashMap[]> allocations = new ObjectArrayList<>(this.recipes.size());
        long remaining = 0;
        var recipeList14 = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements14 = ListTraversal.elements(recipeList14);
        for (int recipeIndex14 = 0, recipeCount14 = recipeList14.size(); recipeIndex14 < recipeCount14; recipeIndex14++) {
            Recipe recipe = ListTraversal.get(recipeList14, recipeElements14, recipeIndex14);
            remaining = Math.addExact(remaining, left[recipe.index]);
            final Int2LongLinkedOpenHashMap[] copies = new Int2LongLinkedOpenHashMap[recipe.slots.length];
            for (int s = 0; s < copies.length; s++) {
                copies[s] = new Int2LongLinkedOpenHashMap(recipe.slots[s].allocation);
            }
            allocations.add(copies);
        }
        final Batch batch = new Batch();
        int rounds = 0;
        while (remaining > 0) {
            if (++rounds > MAX_REPLAY_ROUNDS) return null;
            boolean progress = false;
            var recipeList15 = ListTraversal.randomAccess(this.recipes);
            Object[] recipeElements15 = ListTraversal.elements(recipeList15);
            for (int recipeIndex15 = 0, recipeCount15 = recipeList15.size(); recipeIndex15 < recipeCount15; recipeIndex15++) {
                Recipe recipe = ListTraversal.get(recipeList15, recipeElements15, recipeIndex15);
                final Int2LongLinkedOpenHashMap[] allocation = allocations.get(recipe.index);
                while (left[recipe.index] > 0) {
                    // Hide only this recipe's protected inputs, using reusable scratch space rather than copying
                    // the entire inventory for every recipe/pass. Restore before recording actual consumption.
                    for (int key : recipe.keys) maskSeed(recipe, key, seeds, inventory, reserved, masked);
                    for (var slot : allocation) {
                        for (int key : slot.keySet()) maskSeed(recipe, key, seeds, inventory, reserved, masked);
                    }
                    final long crafts = recipe.slots.length == 0 ? recipe.runnable(inventory, left[recipe.index])
                        : prepareBatch(recipe, allocation, inventory, left[recipe.index], batch);
                    var keyList = ListTraversal.randomAccess(masked);
                    Object[] keyElements = ListTraversal.elements(keyList);
                    for (int keyIndex2 = 0, keyCount = keyList.size(); keyIndex2 < keyCount; keyIndex2++) {
                        int key = ListTraversal.get(keyList, keyElements, keyIndex2);
                        inventory[key] += reserved[key];
                        reserved[key] = 0;
                    }
                    masked.clear();
                    if (crafts <= 0) break;
                    if (recipe.slots.length == 0) {
                        recipe.run(inventory, lowest, crafts);
                    } else {
                        batch.run(inventory, lowest, crafts);
                        for (int s = 0; s < recipe.slots.length; s++) {
                            allocation[s].addTo(batch.variants[s], -crafts);
                        }
                    }
                    left[recipe.index] -= crafts;
                    remaining -= crafts;
                    progress = true;
                    if (!step()) return null;
                }
            }
            if (!progress) {
                if (borrowed == null || ++borrows > MAX_BORROWS || !borrowFor(allocations, left, inventory, borrowed)) {
                    return null;
                }
            }
        }
        for (int key = 0; key < demand.length; key++) {
            if (inventory[key] < demand[key]) return null;
        }
        return lowest;
    }

    private void maskSeed(Recipe recipe, int key, CraftingSeedReservations seeds, long[] inventory,
                          long[] reserved, IntArrayList masked) {
        if (reserved[key] != 0) return;
        long amount = seeds.reserved(recipe.pattern, this.keys.get(key));
        if (amount > 0) {
            reserved[key] = amount;
            inventory[key] -= amount;
            masked.add(key);
        }
    }

    private boolean borrowFor(List<Int2LongLinkedOpenHashMap[]> allocations, long[] left, long[] inventory,
                              long[] borrowed) {
        var recipeList16 = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements16 = ListTraversal.elements(recipeList16);
        for (int recipeIndex16 = 0, recipeCount16 = recipeList16.size(); recipeIndex16 < recipeCount16; recipeIndex16++) {
            Recipe recipe = ListTraversal.get(recipeList16, recipeElements16, recipeIndex16);
            if (left[recipe.index] <= 0) continue;
            boolean any = false;
            for (int i = 0; i < recipe.keys.length; i++) {
                final long lacking = recipe.in[i] - inventory[recipe.keys[i]];
                if (lacking > 0) {
                    borrow(recipe.keys[i], lacking, inventory, borrowed);
                    any = true;
                }
            }
            final Int2LongLinkedOpenHashMap[] allocation = allocations.get(recipe.index);
            for (int s = 0; s < recipe.slots.length; s++) {
                final Slot slot = recipe.slots[s];
                for (var entryIterator4 = Int2LongMaps.fastIterator(allocation[s]); entryIterator4.hasNext(); ) {
                    Int2LongMap.Entry entry = entryIterator4.next();
                    if (entry.getLongValue() <= 0) continue;
                    final long lacking = slot.amount - inventory[entry.getIntKey()];
                    if (lacking > 0) {
                        borrow(entry.getIntKey(), lacking, inventory, borrowed);
                        any = true;
                    }
                    break;
                }
            }
            if (any) return true;
        }
        return false;
    }

    private static void borrow(int key, long amount, long[] inventory, long[] borrowed) {
        inventory[key] = Math.addExact(inventory[key], amount);
        borrowed[key] = Math.addExact(borrowed[key], amount);
    }

    private long prepareBatch(Recipe recipe, Int2LongLinkedOpenHashMap[] allocation, long[] inventory, long wanted,
                              Batch batch) {
        batch.reset(recipe);
        long crafts = wanted;
        for (int s = 0; s < recipe.slots.length; s++) {
            final Slot slot = recipe.slots[s];
            int chosen = -1;
            for (var entryIterator5 = Int2LongMaps.fastIterator(allocation[s]); entryIterator5.hasNext(); ) {
                Int2LongMap.Entry entry = entryIterator5.next();
                if (entry.getLongValue() > 0 && inventory[entry.getIntKey()] >= slot.amount) {
                    chosen = entry.getIntKey();
                    crafts = Math.min(crafts, entry.getLongValue());
                    break;
                }
            }
            if (chosen < 0) return 0;
            batch.variants[s] = chosen;
            batch.add(chosen, slot.amount, 0);
            final int remaining = remaining(slot, chosen);
            if (remaining >= 0) {
                batch.add(remaining, 0, slot.amount);
            }
        }
        return batch.runnable(inventory, crafts);
    }

    private boolean step() throws InterruptedException {
        if (++this.steps % PAUSE_INTERVAL == 0) {
            this.calculation.handlePausing();
        }
        return this.steps <= MAX_STEPS;
    }

    private CraftingPlan rebuild(CraftingPlan plan, long[] times, long[] taken) {
        final Object2LongLinkedOpenHashMap<IPatternDetails> patternTimes = new Object2LongLinkedOpenHashMap<>();
        var recipeList17 = ListTraversal.randomAccess(this.recipes);
        Object[] recipeElements17 = ListTraversal.elements(recipeList17);
        for (int recipeIndex17 = 0, recipeCount17 = recipeList17.size(); recipeIndex17 < recipeCount17; recipeIndex17++) {
            Recipe recipe = ListTraversal.get(recipeList17, recipeElements17, recipeIndex17);
            if (times[recipe.index] > 0) {
                patternTimes.put(recipe.pattern, times[recipe.index]);
            }
        }
        // Take from the network first, then from emitters, and only the rest is missing
        final long[] left = taken.clone();
        final KeyCounter used = new KeyCounter();
        var keysList4 = ListTraversal.randomAccess(this.keys);
        Object[] keysElements4 = ListTraversal.elements(keysList4);
        for (int key = 0; key < left.length; key++) {
            final long amount = Math.min(left[key], key < this.stock.length ? this.stock[key] : 0);
            if (amount > 0) {
                KeyAmounts.addTo(used, ListTraversal.get(keysList4, keysElements4, key), amount);
                left[key] -= amount;
            }
        }
        KeyCounterOps.forEach(plan.usedItems(), (entryKey, entryAmount) -> {
            if (this.keyIndex.getInt(entryKey) < 0) {
                // No craft touches it, so the replay knows nothing about it
                KeyAmounts.addTo(used, entryKey, entryAmount);
            }
        });
        final KeyCounter emitted = take(plan.emittedItems(), left);
        final KeyCounter missing = new KeyCounter();
        KeyCounterOps.forEach(plan.missingItems(), (entryKey, entryAmount) -> {
            if (this.keyIndex.getInt(entryKey) < 0) {
                KeyAmounts.addTo(missing, entryKey, entryAmount);
            }
        });
        var keysList5 = ListTraversal.randomAccess(this.keys);
        Object[] keysElements5 = ListTraversal.elements(keysList5);
        for (int key = 0; key < left.length; key++) {
            if (left[key] > 0) {
                KeyAmounts.addTo(missing, ListTraversal.get(keysList5, keysElements5, key), left[key]);
            }
        }
        return plan.withContents(used, emitted, missing, patternTimes, this.calculation);
    }

    private KeyCounter take(KeyCounter source, long[] left) {
        final KeyCounter result = new KeyCounter();
        KeyCounterOps.forEach(source, (entryKey, entryAmount) -> {
            final int key = this.keyIndex.getInt(entryKey);
            if (key < 0 || key >= left.length) {
                // No craft touches it, so the replay knows nothing about it
                KeyAmounts.addTo(result, entryKey, entryAmount);
                return;
            }
            final long amount = Math.min(entryAmount, left[key]);
            if (amount > 0) {
                KeyAmounts.addTo(result, entryKey, amount);
                left[key] -= amount;
            }
        });
        return result;
    }

    private static long ceilDiv(long dividend, long divisor) {
        final long quotient = dividend / divisor;
        return dividend % divisor == 0 ? quotient : quotient + 1;
    }

    private static final class Slot {

        private final IPatternDetails.IInput input;
        private final long amount;
        private final int[] fixed;
        private final boolean dynamic;
        private final Object[] groupKeys;
        private final Int2IntOpenHashMap remaining = new Int2IntOpenHashMap();
        private final Int2BooleanOpenHashMap valid = new Int2BooleanOpenHashMap();
        private final Int2LongLinkedOpenHashMap allocation = new Int2LongLinkedOpenHashMap();
        private long pending;

        private Slot(IPatternDetails.IInput input, long amount, int[] fixed, boolean dynamic, Object[] groupKeys) {
            this.input = input;
            this.amount = amount;
            this.fixed = fixed;
            this.dynamic = dynamic;
            this.groupKeys = groupKeys;
            this.remaining.defaultReturnValue(UNKNOWN);
        }

        boolean isFixed(int variant) {
            for (int key : this.fixed) {
                if (key == variant) return true;
            }
            return false;
        }
    }

    private static final class Batch {

        private int[] keys = new int[8];
        private long[] in = new long[8];
        private long[] out = new long[8];
        private int size;
        private int[] variants = new int[0];

        void reset(Recipe recipe) {
            this.size = 0;
            if (this.variants.length < recipe.slots.length) {
                this.variants = new int[recipe.slots.length];
            }
            for (int i = 0; i < recipe.keys.length; i++) {
                add(recipe.keys[i], recipe.in[i], recipe.out[i]);
            }
        }

        void add(int key, long in, long out) {
            for (int i = 0; i < this.size; i++) {
                if (this.keys[i] == key) {
                    this.in[i] = Math.addExact(this.in[i], in);
                    this.out[i] = Math.addExact(this.out[i], out);
                    return;
                }
            }
            if (this.size == this.keys.length) {
                this.keys = Arrays.copyOf(this.keys, this.size * 2);
                this.in = Arrays.copyOf(this.in, this.size * 2);
                this.out = Arrays.copyOf(this.out, this.size * 2);
            }
            this.keys[this.size] = key;
            this.in[this.size] = in;
            this.out[this.size] = out;
            this.size++;
        }

        long inputOf(int key) {
            for (int i = 0; i < this.size; i++) {
                if (this.keys[i] == key) return this.in[i];
            }
            return 0;
        }

        long runnable(long[] inventory, long wanted) {
            return Recipe.runnable(this.keys, this.in, this.out, this.size, inventory, wanted);
        }

        void run(long[] inventory, long[] lowest, long crafts) {
            Recipe.run(this.keys, this.in, this.out, this.size, inventory, lowest, crafts);
        }
    }

    private record Recipe(IPatternDetails pattern, int index, long limit, int[] keys, long[] in, long[] out,
                          Slot[] slots) {

        @Nullable
        static Recipe of(IPatternDetails pattern, long limit, CraftingPlanCompactor compactor) {
            final boolean substitutes = PseudoPatternDetails.unwrap(pattern) instanceof IMolecularAssemblerSupportedPattern assembler
                && (!(assembler instanceof AECraftingPattern nativePattern) || nativePattern.canSubstitute());
            final AEKey2LongMap inputs = new AEKey2LongMap.CheckedOpenHashMap();
            final AEKey2LongMap outputs = new AEKey2LongMap.CheckedOpenHashMap();
            final List<Slot> slots = new ObjectArrayList<>();
            for (IPatternDetails.IInput input : pattern.getInputs()) {
                final GenericStack[] possible = input.getPossibleInputs();
                if (possible.length == 0 || input.getMultiplier() <= 0) {
                    return null;
                }
                final long amount = Math.multiplyExact(possible[0].amount(), input.getMultiplier());
                for (GenericStack variant : possible) {
                    if (variant.amount() != possible[0].amount()) return null;
                }
                if (amount <= 0) {
                    return null;
                }
                if (possible.length == 1 && !substitutes) {
                    final AEKey key = possible[0].what();
                    inputs.addTo(key, amount);
                    final AEKey container = pattern instanceof IMolecularAssemblerSupportedPattern ? null : input.getRemainingKey(key);
                    if (container != null) {
                        outputs.addTo(container, amount);
                    }
                    continue;
                }
                final int[] fixed = new int[possible.length];
                final Object[] groupKeys = new Object[possible.length];
                for (int v = 0; v < possible.length; v++) {
                    fixed[v] = compactor.indexOf(possible[v].what());
                    groupKeys[v] = possible[v].what()
                                              .getPrimaryKey();
                }
                slots.add(new Slot(input, amount, fixed, substitutes, groupKeys));
            }
            var outputList2 = ListTraversal.randomAccess(pattern.getOutputs());
            Object[] outputElements2 = ListTraversal.elements(outputList2);
            for (int outputIndex2 = 0, outputCount2 = outputList2.size(); outputIndex2 < outputCount2; outputIndex2++) {
                GenericStack output = ListTraversal.get(outputList2, outputElements2, outputIndex2);
                if (output.amount() <= 0) {
                    return null;
                }
                outputs.addTo(output.what(), output.amount());
            }
            if (pattern instanceof IMolecularAssemblerSupportedPattern assembler) {
                var returned = compactor.calculation.assemblerSimulation(assembler).defaultRemainders();
                if (returned != null) KeyCounterOps.forEach(returned, outputs::addTo);
            }

            final List<AEKey> order = new ObjectArrayList<>(inputs.keySet());
            for (AEKey key : outputs.keySet()) {
                if (!inputs.containsKey(key)) {
                    order.add(key);
                }
            }
            final int[] keys = new int[order.size()];
            final long[] in = new long[order.size()];
            final long[] out = new long[order.size()];
            var orderList = ListTraversal.randomAccess(order);
            Object[] orderElements = ListTraversal.elements(orderList);
            for (int i = 0; i < keys.length; i++) {
                final AEKey key = ListTraversal.get(orderList, orderElements, i);
                keys[i] = compactor.indexOf(key);
                in[i] = inputs.getLong(key);
                out[i] = outputs.getLong(key);
            }
            final Recipe recipe = new Recipe(
                pattern,
                compactor.recipes.size(),
                limit,
                keys,
                in,
                out,
                slots.toArray(new Slot[0]));
            for (int i = 0; i < keys.length; i++) {
                if (out[i] > in[i]) {
                    compactor.producers.get(keys[i])
                                       .add(recipe);
                }
            }
            return recipe;
        }

        int firstOutput() {
            for (int i = 0; i < this.keys.length; i++) {
                if (this.out[i] > this.in[i]) return this.keys[i];
            }
            return this.keys.length == 0 ? 0 : this.keys[0];
        }

        boolean makesFirst(AEKey key) {
            final List<GenericStack> outputs = this.pattern.getOutputs();
            return !outputs.isEmpty() && outputs.getFirst()
                                                .what()
                                                .equals(key);
        }

        long net(int key) {
            for (int i = 0; i < this.keys.length; i++) {
                if (this.keys[i] == key) return this.out[i] - this.in[i];
            }
            return 0;
        }

        void apply(long[] balance, long crafts) {
            for (int i = 0; i < this.keys.length; i++) {
                final long delta = Math.multiplyExact(this.out[i] - this.in[i], crafts);
                balance[this.keys[i]] = Math.addExact(balance[this.keys[i]], delta);
            }
        }

        long runnable(long[] inventory, long wanted) {
            return runnable(this.keys, this.in, this.out, this.keys.length, inventory, wanted);
        }

        void run(long[] inventory, long[] lowest, long crafts) {
            run(this.keys, this.in, this.out, this.keys.length, inventory, lowest, crafts);
        }

        static long runnable(int[] keys, long[] in, long[] out, int size, long[] inventory, long wanted) {
            long crafts = wanted;
            for (int i = 0; i < size && crafts > 0; i++) {
                if (in[i] == 0) continue;
                final long available = inventory[keys[i]];
                if (available < in[i]) return 0;
                final long loss = in[i] - out[i];
                if (loss > 0) {
                    crafts = Math.min(crafts, (available - in[i]) / loss + 1);
                }
            }
            return crafts;
        }

        static void run(int[] keys, long[] in, long[] out, int size, long[] inventory, long[] lowest, long crafts) {
            for (int i = 0; i < size; i++) {
                final int key = keys[i];
                if (in[i] > 0) {
                    // The inputs of the last craft are out while its outputs are not back yet
                    final long loss = Math.max(0, in[i] - out[i]);
                    final long low = inventory[key] - in[i] - Math.multiplyExact(loss, crafts - 1);
                    lowest[key] = Math.min(lowest[key], low);
                }
                inventory[key] = Math.addExact(inventory[key], Math.multiplyExact(out[i] - in[i], crafts));
            }
        }
    }
}
