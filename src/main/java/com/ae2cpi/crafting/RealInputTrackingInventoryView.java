package com.ae2cpi.crafting;

import appeng.api.config.Actionable;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.inv.ICraftingInventory;
import appeng.crafting.inv.ListCraftingInventory;

public final class RealInputTrackingInventoryView implements ICraftingInventory {
    private final ListCraftingInventory delegate;
    private final KeyCounter realExtracted = new KeyCounter();

    public RealInputTrackingInventoryView(ListCraftingInventory delegate) {
        this.delegate = delegate;
    }

    @Override
    public void insert(AEKey what, long amount, Actionable mode) {
        long tracked = Math.min(amount, realExtracted.get(what));
        if (tracked > 0) {
            realExtracted.remove(what, tracked);
        }
        delegate.insert(what, amount, mode);
    }

    @Override
    public long extract(AEKey what, long amount, Actionable mode) {
        long extracted = delegate.extract(what, amount, mode);
        if (mode == Actionable.MODULATE && extracted > 0) {
            realExtracted.add(what, extracted);
        }
        return extracted;
    }

    @Override
    public Iterable<AEKey> findFuzzyTemplates(AEKey input) {
        return delegate.findFuzzyTemplates(input);
    }

    public KeyCounter realExtracted() {
        return realExtracted;
    }

    public void reinjectRealInputs() {
        for (var entryIterator = KeyCounterOps.fastIterator(realExtracted); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            delegate.insert(entry.getKey(), entry.getLongValue(), Actionable.MODULATE);
        }
    }
}
