package com.ae2cpi.crafting.graph;

import appeng.api.crafting.IPatternDetails;
import appeng.api.implementations.blockentities.PatternContainerGroup;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.CraftingTreeNode;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.crafting.KeyLongMap;
import com.ae2cpi.crafting.execution.CraftingSupplierLocation;
import com.ae2cpi.util.ListTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable display-only projection of one legacy compatibility unit.
 */
public record LocalDisplayFragment(AEKey output, long amount, long missing, List<Process> processes) {
    public LocalDisplayFragment {
        processes = Collections.unmodifiableList(processes);
    }

    public static LocalDisplayFragment capture(CraftingTreeNode node, long amount) {
        return capture(node, amount, Set.of());
    }

    public static LocalDisplayFragment capture(CraftingTreeNode node, long amount, Set<AEKey> boundaryKeys) {
        return capture(node, amount, boundaryKeys, new CaptureContext());
    }

    public static LocalDisplayFragment capture(CraftingTreeNode node, long amount, Set<AEKey> boundaryKeys,
                                               CaptureContext context) {
        return capture(node, amount, boundaryKeys, new ReferenceOpenHashSet<>(),
            context.remainingMissing);
    }

    private static LocalDisplayFragment capture(CraftingTreeNode node, long amount, Set<AEKey> boundaryKeys,
                                                Set<CraftingTreeNode> path,
                                                KeyLongMap remainingMissing) {
        long missing = allocateMissing(node, amount, remainingMissing);
        if (!path.add(node)) {
            return new LocalDisplayFragment(node.getWhat(), amount, missing, List.of());
        }
        try {
            var processes = node.getDisplayNodes();
            if (processes == null || processes.isEmpty()) {
                return new LocalDisplayFragment(node.getWhat(), amount, missing, List.of());
            }
            var captured = new ObjectArrayList<Process>(processes.size());
            var processList = ListTraversal.randomAccess(processes);
            Object[] processElements = ListTraversal.elements(processList);
            for (int processIndex = 0, processCount = processList.size(); processIndex < processCount; processIndex++) {
                var process = ListTraversal.get(processList, processElements, processIndex);
                long processTimes = process.getTreeDisplayTimes();
                if (processTimes <= 0) continue;
                var inputs = new ObjectArrayList<LocalDisplayFragment>();
                for (var entryIterator2 = Object2LongMaps.fastIterator(process.getNodes()); entryIterator2.hasNext(); ) {
                    var entry = entryIterator2.next();
                    var child = entry.getKey();
                    if (boundaryKeys.contains(child.getWhat())) {
                        // Boundary leaves are supplied by the graph snapshot and are not duplicated here.
                        continue;
                    }
                    long childAmount = LongMath.saturatedMultiply(child.getAmount(), entry.getLongValue());
                    childAmount = LongMath.saturatedMultiply(childAmount, processTimes);
                    if (process.hasTreeInputDisplayAmount(child)) {
                        childAmount = process.getTreeInputDisplayAmount(child);
                    }
                    if (childAmount <= 0) continue;
                    inputs.add(capture(child, childAmount, boundaryKeys, path, remainingMissing));
                }
                captured.add(new Process(processTimes, process.getDetails(), List.of(), Map.of(), inputs));
            }
            return new LocalDisplayFragment(node.getWhat(), amount, missing, captured);
        } finally {
            path.remove(node);
        }
    }

    private static long allocateMissing(CraftingTreeNode node, long amount,
                                        KeyLongMap remainingMissing) {
        long remaining = remainingMissing.getLong(node.getWhat());
        long allocated = Math.clamp(amount, 0, remaining);
        remainingMissing.put(node.getWhat(), remaining - allocated);
        return allocated;
    }

    public record Process(long times, @Nullable IPatternDetails pattern,
                          List<PatternContainerGroup> machines,
                          Map<PatternContainerGroup, List<CraftingSupplierLocation>> locations,
                          List<LocalDisplayFragment> inputs) {

        public Process {
            var copiedLocations = new Object2ObjectLinkedOpenHashMap<PatternContainerGroup, List<CraftingSupplierLocation>>();
            var machineList = ListTraversal.randomAccess(machines);
            Object[] machineElements = ListTraversal.elements(machineList);
            for (int machineIndex = 0, machineCount = machineList.size(); machineIndex < machineCount; machineIndex++) {
                var machine = ListTraversal.get(machineList, machineElements, machineIndex);
                var machineLocations = locations.get(machine);
                if (machineLocations != null && !machineLocations.isEmpty()) {
                    copiedLocations.put(machine, machineLocations);
                }
            }
            machines = Collections.unmodifiableList(machines);
            locations = Object2ObjectMaps.unmodifiable(copiedLocations);
            inputs = Collections.unmodifiableList(inputs);
        }
    }

    public static final class CaptureContext {
        private final KeyLongMap remainingMissing = new KeyLongMap();

        public CaptureContext() {
        }

        public CaptureContext(KeyCounter missingBudget) {
            for (var entryIterator = KeyCounterOps.fastIterator(missingBudget); entryIterator.hasNext(); ) {
                var entry = entryIterator.next();
                remainingMissing.put(entry.getKey(), entry.getLongValue());
            }
        }
    }
}
