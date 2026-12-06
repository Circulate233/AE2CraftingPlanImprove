package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import com.ae2cpi.util.CollectionLoops;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.RandomAccess;

/**
 * Bounded, grid-local proofs. Recipe selection always precedes lookup; supply is checked on every hit.
 */
final class CraftingExecutionCache {
    static final Object CACHE_KEY = new Object();
    private static final long MAX_BYTES = 32L * 1024 * 1024;
    private static final int MAX_ENTRIES = 8;
    private final ObjectArrayList<Proof> proofs = new ObjectArrayList<>();
    private long retainedBytes;

    synchronized boolean apply(CraftingPlan plan, ImprovedCraftingCalculation calculation) {
        Object[] elements = proofs.elements();
        for (int i = 0, size = proofs.size(); i < size; i++) {
            var proof = (Proof) elements[i];
            if (!proof.matches(plan, calculation) || !proof.suppliedBy(plan)) continue;
            plan.recordDispatchOrder(proof.order.decode());
            // A required-items result belongs to this proof, never a mutable counter borrowed from another plan.
            var required = new KeyCounter();
            proof.required.forEachEntry(required::add);
            plan.recordRequiredItems(required);
            proofs.remove(i);
            proofs.add(proof);
            return true;
        }
        return false;
    }

    /**
     * Reuses a proved sequence to report its exact startup shortage without repeating the CPU search.
     */
    synchronized @Nullable CraftingPlan repair(CraftingPlan plan, ImprovedCraftingCalculation calculation) {
        Object[] elements = proofs.elements();
        for (int i = 0, size = proofs.size(); i < size; i++) {
            var proof = (Proof) elements[i];
            if (!proof.matches(plan, calculation)) continue;
            try {
                var supplied = new AEKey2LongMap.CheckedOpenHashMap();
                KeyCounterOps.forEach(plan.usedItems(), supplied::addTo);
                KeyCounterOps.forEach(plan.emittedItems(), supplied::addTo);
                KeyCounterOps.forEach(plan.missingItems(), supplied::addTo);
                var missing = new KeyCounter();
                KeyCounterOps.addAll(missing, plan.missingItems());
                proof.required.forEachEntry((key, amount) -> {
                    long extra = Math.max(0, KeyAmounts.subtract(key, amount, supplied.getLong(key)));
                    if (extra > 0) {
                        KeyAmounts.addTo(missing, key, extra);
                        supplied.addTo(key, extra);
                    }
                });
                var output = plan.finalOutput();
                long produced = KeyAmounts.add(output.what(), supplied.getLong(output.what()), proof.delta.getLong(output.what()));
                long extra = Math.max(0, KeyAmounts.subtract(output.what(), output.amount(), produced));
                if (extra > 0) {
                    KeyAmounts.addTo(missing, output.what(), extra);
                    supplied.addTo(output.what(), extra);
                }
                var repaired = plan.withContents(plan.usedItems(), plan.emittedItems(), missing, plan.patternTimes(), calculation);
                if (!proof.suppliedBy(repaired)) continue;
                repaired.recordDispatchOrder(proof.order.decode());
                var required = new KeyCounter();
                proof.required.forEachEntry((key, amount) -> KeyAmounts.addTo(required, key, amount));
                repaired.recordRequiredItems(required);
                proofs.remove(i);
                proofs.add(proof);
                return repaired;
            } catch (ArithmeticException unusableSupply) {
                // The caller retains the normal checked repair path for a different supply or capacity bound.
            }
        }
        return null;
    }

    void remember(CraftingPlan plan, ImprovedCraftingCalculation calculation) throws InterruptedException {
        try {
            rememberChecked(plan, calculation);
        } catch (ArithmeticException unusableLongProof) {
        }
    }

    private void rememberChecked(CraftingPlan plan, ImprovedCraftingCalculation calculation) throws InterruptedException {
        if (plan.dispatchOrder().isEmpty() || !plan.inputAllocations().isEmpty()
            || !plan.remainderAllocations().isEmpty()) return;
        var shapes = new ObjectArrayList<Shape>();
        var counts = new Reference2LongOpenHashMap<IPatternDetails>();
        var flows = new Reference2ObjectOpenHashMap<IPatternDetails, CraftingFlow>();
        var index = new CraftingFlow.Index();
        for (var iterator = KeyCounterOps.longEntries(plan.patternTimes()).iterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            var shape = Shape.capture(entry.getKey());
            if (shape == null || entry.getLongValue() <= 0) return;
            shapes.add(shape);
            counts.put(entry.getKey(), entry.getLongValue());
            var delta = new AEKey2LongMap.CheckedOpenHashMap();
            var peak = new KeyCounter();
            for (int i = 0; i < shape.inputs.length; i++) {
                var stack = shape.inputs[i];
                long amount = KeyAmounts.multiply(stack.what(), stack.amount(), shape.multipliers[i]);
                delta.addTo(stack.what(), -amount);
                KeyAmounts.addTo(peak, stack.what(), amount);
            }
            for (var stack : shape.outputs) delta.addTo(stack.what(), stack.amount());
            flows.put(shape.pattern, CraftingFlow.of(index, delta, peak));
        }
        var totalFlow = new CraftingFlow.Builder(index);
        var pass = new CraftingFlow.Builder(index);
        var actualCounts = new Reference2LongOpenHashMap<IPatternDetails>();
        var order = plan.dispatchOrder();
        var encoded = new EncodedOrder(order, calculation);
        long bytes = 128L + 96L * counts.size() + 64L * index.keys.size() + encoded.bytes();
        if (bytes > MAX_BYTES) return;
        var orderList = ListTraversal.randomAccess(order);
        Object[] orderElements = ListTraversal.elements(orderList);
        int orderSize = orderList.size();
        for (int b = 0, batches = orderSize; b < batches; b++) {
            calculation.handlePausing();
            var batch = ListTraversal.get(orderList, orderElements, b);
            if (!batch.ordered() && !CraftingOrderReplay.independent(batch.steps())) return;
            pass.clear();
            var steps = batch.steps();
            var stepsList = ListTraversal.randomAccess(steps);
            Object[] stepsElements = ListTraversal.elements(stepsList);
            int stepsSize = stepsList.size();
            for (int s = 0, size = stepsSize; s < size; s++) {
                calculation.handlePausing();
                var step = ListTraversal.get(stepsList, stepsElements, s);
                var flow = flows.get(step.pattern());
                if (flow == null) return;
                pass.append(flow, step.crafts());
                long count = Math.multiplyExact(step.crafts(), batch.repetitions());
                Math.addExact(actualCounts.addTo(step.pattern(), count), count);
            }
            totalFlow.append(pass, batch.repetitions());
        }
        var total = totalFlow.freeze();
        Object[] materials = index.keys.elements();
        if (!counts.equals(actualCounts) || bytes > MAX_BYTES) return;
        var required = new AEKey2LongMap.CheckedOpenHashMap();
        var change = new AEKey2LongMap.CheckedOpenHashMap();
        var maximumRise = new AEKey2LongMap.CheckedOpenHashMap();
        for (int i = 0; i < total.keys.length; i++) {
            var key = (AEKey) materials[total.keys[i]];
            if (total.peak[i] > 0) required.put(key, total.peak[i]);
            if (total.delta[i] != 0) change.put(key, total.delta[i]);
            if (total.rise[i] > 0) maximumRise.put(key, total.rise[i]);
        }
        var proof = new Proof(calculation.getLevel(), calculation.executionSession(), calculation.getRecursiveIngredientReserveAmount(),
            plan.finalOutput(), shapes.toArray(Shape[]::new), counts, required, change, maximumRise, encoded, bytes);
        if (!proof.suppliedBy(plan)) return;
        synchronized (this) {
            int count = proofs.size();
            while (count > 0 && (count >= MAX_ENTRIES || retainedBytes + bytes > MAX_BYTES)) {
                retainedBytes -= proofs.removeFirst().bytes;
                count--;
            }
            proofs.add(proof);
            retainedBytes += bytes;
        }
    }

    private record Proof(Object world, Object session, long reservePolicy, GenericStack output, Shape[] shapes,
                         Reference2LongOpenHashMap<IPatternDetails> counts, AEKey2LongMap required,
                         AEKey2LongMap delta, AEKey2LongMap rise, EncodedOrder order, long bytes) {
        boolean matches(CraftingPlan plan, ImprovedCraftingCalculation calculation) {
            if (world != calculation.getLevel() || session != calculation.executionSession()
                || reservePolicy != calculation.getRecursiveIngredientReserveAmount()
                || !output.equals(plan.finalOutput()) || counts.size() != plan.patternTimes().size()
                || !plan.inputAllocations().isEmpty() || !plan.remainderAllocations().isEmpty()) return false;
            for (var iterator = KeyCounterOps.longEntries(plan.patternTimes()).iterator(); iterator.hasNext(); ) {
                var entry = iterator.next();
                if (entry.getLongValue() <= 0 || entry.getLongValue() != counts.getLong(entry.getKey())) return false;
            }
            for (var shape : shapes) if (!shape.matches()) return false;
            return true;
        }

        boolean suppliedBy(CraftingPlan plan) {
            var stock = new AEKey2LongMap.CheckedOpenHashMap();
            KeyCounterOps.forEach(plan.usedItems(), stock::addTo);
            KeyCounterOps.forEach(plan.missingItems(), stock::addTo);
            KeyCounterOps.forEach(plan.emittedItems(), stock::addTo);
            for (var iterator = Object2LongMaps.fastIterator(required); iterator.hasNext(); ) {
                var entry = iterator.next();
                if (stock.getLong(entry.getKey()) < entry.getLongValue()) return false;
            }
            for (var iterator = Object2LongMaps.fastIterator(stock); iterator.hasNext(); )
                if (iterator.next().getLongValue() < 0) return false;
            for (var iterator = Object2LongMaps.fastIterator(rise); iterator.hasNext(); ) {
                var entry = iterator.next();
                if (stock.getLong(entry.getKey()) > Long.MAX_VALUE - entry.getLongValue()) return false;
            }
            var output = plan.finalOutput();
            try {
                if (KeyAmounts.add(output.what(), stock.getLong(output.what()), delta.getLong(output.what())) < output.amount())
                    return false;

            } catch (ArithmeticException invalidSupply) {
                return false;
            }
            return true;
        }
    }

    private static final class EncodedOrder {
        private final CraftingDispatchOrder.Step[] table;
        private final int[] steps, offsets;
        private final long[] repetitions;
        private final boolean[] ordered;

        EncodedOrder(List<CraftingDispatchOrder.Batch> order, ImprovedCraftingCalculation calculation) throws InterruptedException {
            int batches = order.size();
            offsets = new int[batches + 1];
            repetitions = new long[batches];
            ordered = new boolean[batches];
            var indices = new Object2IntOpenHashMap<CraftingDispatchOrder.Step>();
            indices.defaultReturnValue(-1);
            var unique = new ObjectArrayList<CraftingDispatchOrder.Step>();
            var encoded = new IntArrayList();
            var orderList2 = ListTraversal.randomAccess(order);
            Object[] orderElements2 = ListTraversal.elements(orderList2);
            for (int i = 0; i < batches; i++) {
                var batch = ListTraversal.get(orderList2, orderElements2, i);
                var list = batch.steps();
                offsets[i] = encoded.size();
                repetitions[i] = batch.repetitions();
                ordered[i] = batch.ordered();
                var listList = ListTraversal.randomAccess(list);
                Object[] listElements = ListTraversal.elements(listList);
                int listSize = listList.size();
                for (int s = 0, size = listSize; s < size; s++) {
                    calculation.handlePausing();
                    var step = ListTraversal.get(listList, listElements, s);
                    int id = indices.getInt(step);
                    if (id < 0) {
                        id = unique.size();
                        indices.put(step, id);
                        unique.add(step);
                    }
                    encoded.add(id);
                }
            }
            offsets[batches] = encoded.size();
            steps = encoded.toIntArray();
            table = unique.toArray(CraftingDispatchOrder.Step[]::new);
        }

        long bytes() {
            return 128L + 64L * table.length + 4L * steps.length + 4L * offsets.length + 8L * repetitions.length;
        }

        List<CraftingDispatchOrder.Batch> decode() {
            var order = new ObjectArrayList<CraftingDispatchOrder.Batch>(repetitions.length);
            for (int b = 0; b < repetitions.length; b++) {
                var list = new ObjectArrayList<CraftingDispatchOrder.Step>(offsets[b + 1] - offsets[b]);
                for (int i = offsets[b]; i < offsets[b + 1]; i++) list.add(table[steps[i]]);
                order.add(new CraftingDispatchOrder.Batch(list, repetitions[b], ordered[b]));
            }
            return order;
        }
    }

    private record Shape(IPatternDetails pattern, GenericStack[] inputs, long[] multipliers, GenericStack[] outputs) {
        static @Nullable Shape capture(IPatternDetails pattern) {
            if (!CraftingCompatibilityRegistry.supportsStaticExecution(pattern) || pattern instanceof IMolecularAssemblerSupportedPattern || PseudoPatternDetails.isPseudo(pattern))
                return null;
            var slots = pattern.getInputs();
            var inputs = new GenericStack[slots.length];
            long[] multipliers = new long[slots.length];
            for (int i = 0; i < slots.length; i++) {
                var options = slots[i].getPossibleInputs();
                if (options.length != 1 || slots[i].getRemainingKey(options[0].what()) != null) return null;
                inputs[i] = options[0];
                multipliers[i] = slots[i].getMultiplier();
                if (inputs[i].amount() <= 0 || multipliers[i] <= 0) return null;
            }
            var outputs = CollectionLoops.copy(pattern.getOutputs()).toArray(GenericStack[]::new);
            for (var output : outputs) if (output.amount() <= 0) return null;
            return new Shape(pattern, inputs, multipliers, outputs);
        }

        boolean matches() {
            if (!CraftingCompatibilityRegistry.supportsStaticExecution(pattern)) return false;
            var slots = pattern.getInputs();
            if (slots.length != inputs.length) return false;
            for (int i = 0; i < slots.length; i++) {
                var options = slots[i].getPossibleInputs();
                if (options.length != 1 || !inputs[i].equals(options[0]) || multipliers[i] != slots[i].getMultiplier()
                    || slots[i].getRemainingKey(options[0].what()) != null) return false;
            }
            var current = pattern.getOutputs();
            if (current.size() != outputs.length) return false;
            if (current instanceof ObjectArrayList<?> list) {
                Object[] elements = list.elements();
                for (int i = 0; i < outputs.length; i++) if (!outputs[i].equals(elements[i])) return false;
            } else if (current instanceof RandomAccess) {
                var currentList = ListTraversal.randomAccess(current);
                Object[] currentElements = ListTraversal.elements(currentList);
                for (int i = 0; i < outputs.length; i++)
                    if (!outputs[i].equals(ListTraversal.get(currentList, currentElements, i))) return false;
            } else {
                var iterator = current.iterator();
                for (var output : outputs) if (!output.equals(iterator.next())) return false;
            }
            return true;
        }
    }
}
