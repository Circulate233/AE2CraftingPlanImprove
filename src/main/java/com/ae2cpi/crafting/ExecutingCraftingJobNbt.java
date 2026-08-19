package com.ae2cpi.crafting;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

public final class ExecutingCraftingJobNbt {
    public static final String PSEUDO_INVENTORY = ExecutingCraftingJobState.PSEUDO_INVENTORY;
    public static final String TEMPORARY_PATTERNS = ExecutingCraftingJobState.TEMPORARY_PATTERNS;
    public static final String PSEUDO = ExecutingCraftingJobState.PSEUDO;
    public static final String REMAINING_INTERMEDIATE_FINAL_OUTPUT =
        ExecutingCraftingJobState.REMAINING_INTERMEDIATE_FINAL_OUTPUT;
    public static final String PLAN_BYTES = ExecutingCraftingJobState.PLAN_BYTES;
    public static final String TOTAL_FINAL_OUTPUT_AMOUNT = ExecutingCraftingJobState.TOTAL_FINAL_OUTPUT_AMOUNT;
    public static final String MERGED_TASKS = "ae2cpi$mergedTasks";
    public static final String CRAFTING_PROGRESS = "#craftingProgress";

    private ExecutingCraftingJobNbt() {
    }

    public static long readLongOrDefault(CompoundTag tag, String key, long fallback) {
        return ExecutingCraftingJobState.longOrDefault(tag.contains(key, Tag.TAG_LONG), tag.getLong(key), fallback);
    }
}
