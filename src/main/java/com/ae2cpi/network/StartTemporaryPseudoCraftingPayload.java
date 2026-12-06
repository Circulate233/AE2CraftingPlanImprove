package com.ae2cpi.network;

import appeng.api.stacks.GenericStack;
import com.ae2cpi.AE2CraftingPlanImprove;
import com.ae2cpi.util.ListTraversal;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

public record StartTemporaryPseudoCraftingPayload(int containerId, List<GenericStack> inputs,
                                                  List<GenericStack> outputs)
    implements CustomPacketPayload {
    public static final int MAX_INPUTS = 81;
    public static final int MAX_OUTPUTS = 27;
    public static final int MAX_PAYLOAD_BYTES = 1024 * 1024;
    public static final Type<StartTemporaryPseudoCraftingPayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "start_temporary_pseudo_crafting"));
    public static final StreamCodec<RegistryFriendlyByteBuf, StartTemporaryPseudoCraftingPayload> STREAM_CODEC =
        StreamCodec.of(StartTemporaryPseudoCraftingPayload::encode, StartTemporaryPseudoCraftingPayload::decode);

    public StartTemporaryPseudoCraftingPayload {
        if (containerId < 0) {
            throw new IllegalArgumentException("container id must not be negative");
        }
        inputs = validateAndCopy(inputs, true, "inputs", MAX_INPUTS);
        outputs = validateAndCopy(outputs, true, "outputs", MAX_OUTPUTS);
        if (outputs.getFirst().amount() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("primary output amount exceeds the crafting menu limit");
        }
    }

    private static StartTemporaryPseudoCraftingPayload decode(RegistryFriendlyByteBuf buffer) {
        try {
            validatePayloadSize(buffer);
            var payload = new StartTemporaryPseudoCraftingPayload(
                buffer.readVarInt(),
                readStacks(buffer, "inputs", MAX_INPUTS),
                readStacks(buffer, "outputs", MAX_OUTPUTS));
            rejectTrailingBytes(buffer);
            return payload;
        } catch (DecoderException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DecoderException("Invalid temporary pseudo crafting payload", e);
        }
    }

    private static void encode(RegistryFriendlyByteBuf buffer, StartTemporaryPseudoCraftingPayload payload) {
        int start = buffer.writerIndex();
        try {
            buffer.writeVarInt(payload.containerId);
            writeStacks(buffer, payload.inputs);
            writeStacks(buffer, payload.outputs);
            if (buffer.writerIndex() - start > MAX_PAYLOAD_BYTES) {
                throw new EncoderException("temporary pseudo crafting payload exceeds byte limit");
            }
        } catch (RuntimeException e) {
            throw e instanceof EncoderException ? e
                : new EncoderException("Invalid temporary pseudo crafting payload", e);
        }
    }

    private static List<GenericStack> readStacks(RegistryFriendlyByteBuf buffer, String name, int maximumSize) {
        int size = buffer.readVarInt();
        if (size < 0 || size > maximumSize) {
            throw new DecoderException(name + " count exceeds limit: " + size);
        }

        var stacks = new ObjectArrayList<GenericStack>(size);
        for (int i = 0; i < size; i++) {
            var stack = GenericStack.readBuffer(buffer);
            if (stack == null) {
                throw new DecoderException(name + " contains an invalid key at index " + i);
            }
            validateStack(stack, name, i);
            stacks.add(stack);
        }
        return stacks;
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

    static List<GenericStack> validateAndCopy(List<GenericStack> stacks, boolean requireNonEmpty, String name,
                                              int maximumSize) {
        Objects.requireNonNull(stacks, name);
        if (stacks.size() > maximumSize) {
            throw new IllegalArgumentException(name + " count exceeds limit: " + stacks.size());
        }
        if (requireNonEmpty && stacks.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be empty");
        }
        var stacksList = ListTraversal.randomAccess(stacks);
        Object[] stacksElements = ListTraversal.elements(stacksList);
        int stacksSize = stacksList.size();
        for (int i = 0; i < stacksSize; i++) {
            validateStack(ListTraversal.get(stacksList, stacksElements, i), name, i);
        }
        return List.copyOf(stacks);
    }

    static void validatePayloadSize(RegistryFriendlyByteBuf buffer) {
        if (buffer.readableBytes() > MAX_PAYLOAD_BYTES) {
            throw new DecoderException("temporary pseudo crafting payload exceeds byte limit");
        }
    }

    static void rejectTrailingBytes(RegistryFriendlyByteBuf buffer) {
        if (buffer.isReadable()) {
            throw new DecoderException("temporary pseudo crafting payload contains trailing bytes");
        }
    }

    private static void validateStack(GenericStack stack, String name, int index) {
        if (stack == null || stack.what() == null) {
            throw new IllegalArgumentException(name + " contains an invalid key at index " + index);
        }
        if (stack.amount() <= 0) {
            throw new IllegalArgumentException(name + " contains a non-positive amount at index " + index);
        }
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
