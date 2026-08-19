package com.ae2cpi.crafting;

public final class MergedCraftingTask implements ExecutingCraftingTaskExtension {
    private long value;

    public MergedCraftingTask(long value) {
        this.value = value;
    }

    @Override
    public long ae2cpi$getValue() {
        return value;
    }

    @Override
    public void ae2cpi$setValue(long value) {
        this.value = value;
    }
}
