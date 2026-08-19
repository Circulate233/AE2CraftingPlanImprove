package com.ae2cpi.crafting;

import appeng.api.stacks.AEKey;
import appeng.core.AELog;

final class LoggingCraftingPerformanceListener implements CraftingPerformanceListener {
    private final CraftingPerformanceText text = CraftingPerformanceText.english();
    private AEKey output;
    private long amount;
    private long stages;

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public void start(AEKey output, long amount) {
        this.output = output;
        this.amount = amount;
        this.stages = 0;
        AELog.info("[AE2 Crafting Performance] %s", text.start(output, amount));
    }

    @Override
    public void stage(String name, long nanos) {
        this.stages++;
        AELog.info("[AE2 Crafting Performance] %s", text.stage(name, nanos));
    }

    @Override
    public void count(String name, long amount) {
        AELog.info("[AE2 Crafting Performance] %s", text.count(name, amount));
    }

    @Override
    public void finish(long nanos, ImprovedCraftingCalculation calculation) {
        AELog.info("[AE2 Crafting Performance] %s",
            text.summary(output, amount, nanos, calculation, stages));
    }
}
