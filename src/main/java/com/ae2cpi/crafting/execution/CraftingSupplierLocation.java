package com.ae2cpi.crafting.execution;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

public record CraftingSupplierLocation(ResourceKey<Level> dimension, BlockPos position) {
    public static CraftingSupplierLocation read(FriendlyByteBuf data) {
        var dimension = ResourceKey.create(Registries.DIMENSION, data.readResourceLocation());
        return new CraftingSupplierLocation(dimension, data.readBlockPos());
    }

    public void write(FriendlyByteBuf data) {
        data.writeResourceLocation(dimension.location());
        data.writeBlockPos(position);
    }
}
