package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyType;

import java.util.List;

public final class MergedPlanDelta {
    private MergedPlanDelta() {
    }

    public record Waiting(AEKey key, long amount, AEKeyType type) {
    }

    public record Output(long amount, AEKeyType type) {
    }

    public record Task(IPatternDetails pattern, long times, List<Output> outputs) {
    }
}
