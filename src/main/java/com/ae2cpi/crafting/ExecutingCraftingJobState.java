package com.ae2cpi.crafting;

import java.util.List;
import java.util.function.Supplier;

public final class ExecutingCraftingJobState {
    public static final String PSEUDO_INVENTORY = "pseudoInventory";
    public static final String TEMPORARY_PATTERNS = "temporaryPatterns";
    public static final String PSEUDO = "pseudo";
    public static final String REMAINING_INTERMEDIATE_FINAL_OUTPUT = "remainingIntermediateFinalOutput";
    public static final String PLAN_BYTES = "planBytes";
    public static final String TOTAL_FINAL_OUTPUT_AMOUNT = "totalFinalOutputAmount";

    private ExecutingCraftingJobState() {
    }

    public static long longOrDefault(boolean presentAsLong, long value, long fallback) {
        return presentAsLong ? value : fallback;
    }

    public static <T> Iterable<T> preferTemporary(T temporary, Supplier<? extends Iterable<T>> networkProviders) {
        return temporary != null ? List.of(temporary) : networkProviders.get();
    }

    public static long completedAmount(long produced, long remaining) {
        return Math.max(0, Math.min(produced, remaining));
    }

    public static long remainingAfterCompletion(long produced, long remaining) {
        return Math.max(0, remaining - completedAmount(produced, remaining));
    }

}
