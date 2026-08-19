package com.ae2cpi;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class Config {
    public static final ModConfigSpec.BooleanValue GRAPH_OPTIMIZATION_ENABLED;
    public static final ModConfigSpec.IntValue MEMOIZATION_CACHE_SIZE;
    public static final ModConfigSpec.IntValue CRAFTING_CALCULATION_PAUSING_INTERVAL;
    public static final ModConfigSpec.BooleanValue RECURSIVE_INGREDIENT_RESERVE_ENABLED;
    public static final ModConfigSpec.LongValue RECURSIVE_INGREDIENT_RESERVE_AMOUNT;
    public static final ModConfigSpec.BooleanValue PERFORMANCE_METRICS_ENABLED;
    static final ModConfigSpec SPEC;
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    static {
        BUILDER.push("crafting");

        GRAPH_OPTIMIZATION_ENABLED = BUILDER
            .comment("Use the graph and SCC based crafting planner before the complete tree planner.")
            .define("graphOptimizationEnabled", true);

        MEMOIZATION_CACHE_SIZE = BUILDER
            .comment("Maximum entries in each grid's crafting memoization cache. Set to 0 to disable it.")
            .defineInRange("memoizationCacheSize", 10_000, 0, 100_000);

        CRAFTING_CALCULATION_PAUSING_INTERVAL = BUILDER
            .comment("Planner iterations between AE2 pause checks. Higher values improve throughput at the cost of responsiveness.")
            .defineInRange("craftingCalculationPausingInterval", 10_000, 1, 10_000_000);

        RECURSIVE_INGREDIENT_RESERVE_ENABLED = BUILDER
            .comment("Keep recursive intermediate ingredients available after planning a recursive crafting chain.")
            .define("recursiveIngredientReserveEnabled", true);

        RECURSIVE_INGREDIENT_RESERVE_AMOUNT = BUILDER
            .comment("Minimum number of batches retained for every recursive intermediate ingredient.")
            .defineInRange("recursiveIngredientReserveAmount", 1L, 0L, Integer.MAX_VALUE);

        PERFORMANCE_METRICS_ENABLED = BUILDER
            .comment("Collect detailed crafting planner metrics for diagnostics.")
            .define("performanceMetricsEnabled", false);

        BUILDER.pop();
        SPEC = BUILDER.build();
    }

    private Config() {
    }

    public static long recursiveIngredientReserveAmount() {
        return RECURSIVE_INGREDIENT_RESERVE_ENABLED.get() ? RECURSIVE_INGREDIENT_RESERVE_AMOUNT.get() : 0;
    }
}
