package com.ae2cpi.crafting.graph;

import appeng.api.stacks.AEKey;
import com.ae2cpi.crafting.KeyAmounts;
import org.jetbrains.annotations.Nullable;

public final class CraftingGraphEdge {
    private final AEKey inputKey;
    private final long amountPerCraft;
    private final @Nullable CraftingGraphNode producer;
    private final boolean pseudoLane;
    private long returnedPerCraft;
    private long nativeAmountPerCraft;
    private long extractionUnit = 1;
    private boolean cycleCut;
    private long seedDemand;
    private long seedRequired;
    private long seedAllocated;
    private long seedMissing;
    private long reserveDemand;

    public CraftingGraphEdge(AEKey inputKey, long amountPerCraft,
                             @Nullable CraftingGraphNode producer, boolean pseudoLane) {
        this.inputKey = inputKey;
        this.amountPerCraft = amountPerCraft;
        this.nativeAmountPerCraft = amountPerCraft;
        this.producer = producer;
        this.pseudoLane = pseudoLane;
    }

    public AEKey inputKey() {
        return inputKey;
    }

    public long amountPerCraft() {
        return amountPerCraft;
    }

    public void setNativeAmountPerCraft(long amount) {
        if (amount < 0) throw new IllegalArgumentException("Negative native input quantity");
        nativeAmountPerCraft = amount;
    }

    public long nativeAmountPerCraft() {
        return nativeAmountPerCraft;
    }

    public void setReturnedPerCraft(long amount, long extractionUnit) {
        this.returnedPerCraft = Math.min(nativeAmountPerCraft, Math.max(0, amount));
        this.extractionUnit = extractionUnit;
    }

    long netInputPerCraft() {
        return nativeAmountPerCraft - returnedPerCraft;
    }

    public long reusedForCrafts(long crafts) {
        if (crafts <= 1 || returnedPerCraft == 0) return 0;
        long reusable = KeyAmounts.multiply(inputKey, returnedPerCraft, crafts - 1);
        return reusable - reusable % extractionUnit;
    }

    public long requiredForCrafts(long crafts) {
        if (crafts <= 0) return 0;
        if (returnedPerCraft == 0) return KeyAmounts.multiply(inputKey, nativeAmountPerCraft, crafts);
        long needed = KeyAmounts.add(inputKey, nativeAmountPerCraft,
            KeyAmounts.multiply(inputKey, nativeAmountPerCraft - returnedPerCraft, crafts - 1));
        long remainder = needed % extractionUnit;
        return remainder == 0 ? needed : KeyAmounts.add(inputKey, needed, extractionUnit - remainder);
    }

    public @Nullable CraftingGraphNode producer() {
        return producer;
    }

    public boolean pseudoLane() {
        return pseudoLane;
    }

    public boolean cycleCut() {
        return cycleCut;
    }

    public long seedDemand() {
        return seedDemand;
    }

    public void markCycleCut(long seedDemand) {
        this.cycleCut = true;
        this.seedDemand = seedDemand;
        this.seedRequired = seedDemand;
    }

    public long seedRequired() {
        return seedRequired;
    }

    public long seedAllocated() {
        return seedAllocated;
    }

    public long seedMissing() {
        return seedMissing;
    }

    public long reserveDemand() {
        return reserveDemand;
    }

    public void recordSeedResult(long allocated, long missing) {
        this.seedAllocated = allocated;
        this.seedMissing = missing;
    }

    public void setReserveDemand(long reserveDemand) {
        this.reserveDemand = reserveDemand;
    }

    public void resetPlanning() {
        this.cycleCut = false;
        this.seedDemand = 0;
        this.seedRequired = 0;
        this.seedAllocated = 0;
        this.seedMissing = 0;
        this.reserveDemand = 0;
    }
}
