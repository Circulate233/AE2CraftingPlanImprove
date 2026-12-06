package com.ae2cpi.force;

import appeng.api.config.Actionable;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;
import appeng.crafting.execution.CraftingCpuLogic;
import com.ae2cpi.crafting.KeyCounterOps;

public final class ForceCraftingCpuHelper {
    private ForceCraftingCpuHelper() {
    }

    public static PreparedInputs prepareInitialItems(ICraftingPlan plan, IGrid grid,
                                                     CraftingCpuLogic cpu, IActionSource source) {
        var remainingMissing = new KeyCounter();
        var extractedItems = new KeyCounter();
        var cpuBaseline = new KeyCounter();
        KeyCounterOps.addAll(cpuBaseline, cpu.getInventory().list);
        var storage = grid.getStorageService().getInventory();
        try {
            extract(plan.usedItems(), storage, cpu, source, remainingMissing, extractedItems);
            extract(plan.missingItems(), storage, cpu, source, remainingMissing, extractedItems);
            return new PreparedInputs(storage, cpu, source, remainingMissing, extractedItems, cpuBaseline);
        } catch (RuntimeException | Error failure) {
            rollback(storage, cpu, source, extractedItems, cpuBaseline);
            throw failure;
        }
    }

    private static void extract(KeyCounter requested, MEStorage storage, CraftingCpuLogic cpu,
                                IActionSource source, KeyCounter remainingMissing, KeyCounter extractedItems) {
        for (var entryIterator = KeyCounterOps.fastIterator(requested); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            var what = entry.getKey();
            long requestedAmount = entry.getLongValue();
            long extracted = storage.extract(what, requestedAmount, Actionable.MODULATE, source);
            if (extracted > 0) {
                cpu.getInventory().insert(what, extracted, Actionable.MODULATE);
                extractedItems.add(what, extracted);
            }
            if (extracted < requestedAmount) {
                remainingMissing.add(what, requestedAmount - extracted);
            }
        }
    }

    private static void rollback(MEStorage storage, CraftingCpuLogic cpu, IActionSource source,
                                 KeyCounter extractedItems, KeyCounter cpuBaseline) {
        for (var entryIterator2 = KeyCounterOps.fastIterator(extractedItems); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            var what = entry.getKey();
            long current = cpu.getInventory().extract(what, Long.MAX_VALUE, Actionable.SIMULATE);
            long ownedAmount = Math.clamp(current - cpuBaseline.get(what), 0, entry.getLongValue());
            long fromCpu = cpu.getInventory().extract(what, ownedAmount, Actionable.MODULATE);
            long inserted = storage.insert(what, fromCpu, Actionable.MODULATE, source);
            if (inserted < fromCpu) {
                cpu.getInventory().insert(what, fromCpu - inserted, Actionable.MODULATE);
            }
        }
    }

    public static final class PreparedInputs {
        private final MEStorage storage;
        private final CraftingCpuLogic cpu;
        private final IActionSource source;
        private final KeyCounter remainingMissing;
        private final KeyCounter extractedItems;
        private final KeyCounter cpuBaselines;
        private boolean committed;

        private PreparedInputs(MEStorage storage, CraftingCpuLogic cpu, IActionSource source,
                               KeyCounter remainingMissing, KeyCounter extractedItems,
                               KeyCounter cpuBaselines) {
            this.storage = storage;
            this.cpu = cpu;
            this.source = source;
            this.remainingMissing = remainingMissing;
            this.extractedItems = extractedItems;
            this.cpuBaselines = cpuBaselines;
        }

        public KeyCounter remainingMissing() {
            return this.remainingMissing;
        }

        public void commit() {
            this.committed = true;
        }

        public void rollback() {
            if (!this.committed) {
                ForceCraftingCpuHelper.rollback(
                    this.storage, this.cpu, this.source, this.extractedItems, this.cpuBaselines);
                this.committed = true;
            }
        }
    }
}
