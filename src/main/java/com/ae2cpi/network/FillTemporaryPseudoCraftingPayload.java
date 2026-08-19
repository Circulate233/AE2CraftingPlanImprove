package com.ae2cpi.network;

import appeng.api.stacks.GenericStack;
import com.ae2cpi.AE2CraftingPlanImprove;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.core.NonNullList;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

public record FillTemporaryPseudoCraftingPayload(
    int containerId,
    @Nullable ResourceLocation recipeId,
    NonNullList<ItemStack> ingredientTemplates,
    List<GenericStack> missingInputs,
    List<GenericStack> outputs) implements CustomPacketPayload {
    public static final int CRAFTING_GRID_SIZE = 9;
    public static final int MAX_OUTPUTS = 27;
    public static final Type<FillTemporaryPseudoCraftingPayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "fill_temporary_pseudo_crafting"));
    public static final StreamCodec<RegistryFriendlyByteBuf, FillTemporaryPseudoCraftingPayload> STREAM_CODEC =
        StreamCodec.of(FillTemporaryPseudoCraftingPayload::encode, FillTemporaryPseudoCraftingPayload::decode);

    public FillTemporaryPseudoCraftingPayload {
        if (containerId < 0) {
            throw new IllegalArgumentException("container id must not be negative");
        }
        if (ingredientTemplates.size() != CRAFTING_GRID_SIZE) {
            throw new IllegalArgumentException("ingredient template count must be " + CRAFTING_GRID_SIZE);
        }
        ingredientTemplates = NonNullList.copyOf(ingredientTemplates.stream().map(ItemStack::copy).toList());
        missingInputs = StartTemporaryPseudoCraftingPayload.validateAndCopy(
            missingInputs, false, "missingInputs", StartTemporaryPseudoCraftingPayload.MAX_INPUTS);
        outputs = StartTemporaryPseudoCraftingPayload.validateAndCopy(outputs, true, "outputs", MAX_OUTPUTS);
        if (outputs.getFirst().amount() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("primary output amount exceeds the crafting menu limit");
        }
    }

    private static FillTemporaryPseudoCraftingPayload decode(RegistryFriendlyByteBuf buffer) {
        try {
            StartTemporaryPseudoCraftingPayload.validatePayloadSize(buffer);
            int containerId = buffer.readVarInt();
            ResourceLocation recipeId = buffer.readBoolean() ? buffer.readResourceLocation() : null;
            int templateCount = buffer.readVarInt();
            if (templateCount != CRAFTING_GRID_SIZE) {
                throw new DecoderException("ingredient template count must be " + CRAFTING_GRID_SIZE);
            }
            var ingredientTemplates = NonNullList.withSize(CRAFTING_GRID_SIZE, ItemStack.EMPTY);
            ingredientTemplates.replaceAll(ignored -> ItemStack.OPTIONAL_STREAM_CODEC.decode(buffer));
            var missingInputs = readStacks(buffer, "missingInputs", 0, StartTemporaryPseudoCraftingPayload.MAX_INPUTS);
            var outputs = readStacks(buffer, "outputs", 1, MAX_OUTPUTS);
            var payload = new FillTemporaryPseudoCraftingPayload(
                containerId, recipeId, ingredientTemplates, missingInputs, outputs);
            StartTemporaryPseudoCraftingPayload.rejectTrailingBytes(buffer);
            return payload;
        } catch (DecoderException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DecoderException("Invalid temporary pseudo recipe transfer payload", e);
        }
    }

    private static List<GenericStack> readStacks(RegistryFriendlyByteBuf buffer, String name,
                                                 int minimumSize, int maximumSize) {
        int size = buffer.readVarInt();
        if (size < minimumSize || size > maximumSize) {
            throw new DecoderException(name + " count exceeds limit: " + size);
        }
        var stacks = new ArrayList<GenericStack>(size);
        for (int i = 0; i < size; i++) {
            var stack = GenericStack.readBuffer(buffer);
            if (stack == null || stack.what() == null || stack.amount() <= 0) {
                throw new DecoderException(name + " contains an invalid stack at index " + i);
            }
            stacks.add(stack);
        }
        return stacks;
    }

    private static void encode(RegistryFriendlyByteBuf buffer, FillTemporaryPseudoCraftingPayload payload) {
        int start = buffer.writerIndex();
        try {
            buffer.writeVarInt(payload.containerId);
            buffer.writeBoolean(payload.recipeId != null);
            if (payload.recipeId != null) {
                buffer.writeResourceLocation(payload.recipeId);
            }
            buffer.writeVarInt(payload.ingredientTemplates.size());
            for (var template : payload.ingredientTemplates) {
                ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, template);
            }
            writeStacks(buffer, payload.missingInputs);
            writeStacks(buffer, payload.outputs);
            if (buffer.writerIndex() - start > StartTemporaryPseudoCraftingPayload.MAX_PAYLOAD_BYTES) {
                throw new EncoderException("temporary pseudo recipe transfer payload exceeds byte limit");
            }
        } catch (RuntimeException e) {
            throw e instanceof EncoderException ? e
                : new EncoderException("Invalid temporary pseudo recipe transfer payload", e);
        }
    }

    private static void writeStacks(RegistryFriendlyByteBuf buffer, List<GenericStack> stacks) {
        buffer.writeVarInt(stacks.size());
        for (var stack : stacks) {
            GenericStack.writeBuffer(stack, buffer);
        }
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
