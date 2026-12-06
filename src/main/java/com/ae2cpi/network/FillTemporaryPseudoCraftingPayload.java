package com.ae2cpi.network;

import appeng.api.stacks.GenericStack;
import com.ae2cpi.AE2CraftingPlanImprove;
import com.ae2cpi.util.ListTraversal;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.NonNullList;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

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
        var copiedTemplates = new ObjectArrayList<ItemStack>(ingredientTemplates.size());
        var templateList = ListTraversal.randomAccess(ingredientTemplates);
        Object[] templateElements = ListTraversal.elements(templateList);
        for (int templateIndex = 0, templateCount2 = templateList.size(); templateIndex < templateCount2; templateIndex++) {
            var template = ListTraversal.get(templateList, templateElements, templateIndex);
            copiedTemplates.add(template.copy());
        }
        ingredientTemplates = NonNullList.copyOf(copiedTemplates);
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
        var stacks = new ObjectArrayList<GenericStack>(size);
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
            var templateList2 = ListTraversal.randomAccess(payload.ingredientTemplates);
            Object[] templateElements2 = ListTraversal.elements(templateList2);
            for (int templateIndex2 = 0, templateCount3 = templateList2.size(); templateIndex2 < templateCount3; templateIndex2++) {
                var template = ListTraversal.get(templateList2, templateElements2, templateIndex2);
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
        var stackList = ListTraversal.randomAccess(stacks);
        Object[] stackElements = ListTraversal.elements(stackList);
        for (int stackIndex = 0, stackCount = stackList.size(); stackIndex < stackCount; stackIndex++) {
            var stack = ListTraversal.get(stackList, stackElements, stackIndex);
            GenericStack.writeBuffer(stack, buffer);
        }
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
