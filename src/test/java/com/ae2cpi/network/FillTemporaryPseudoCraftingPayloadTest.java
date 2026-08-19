package com.ae2cpi.network;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

final class FillTemporaryPseudoCraftingPayloadTest {
    private static GenericStack stack(long amount) {
        return new GenericStack(mock(AEKey.class), amount);
    }

    private static RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
    }

    @Test
    void rejectsWrongTemplateCountBeforeItemInitialization() {
        assertThrows(IllegalArgumentException.class,
            () -> new FillTemporaryPseudoCraftingPayload(0, null, NonNullList.create(), List.of(), List.of(stack(1))));
    }

    @Test
    void decoderRejectsWrongTemplateCount() {
        var buffer = buffer();
        buffer.writeVarInt(0);
        buffer.writeBoolean(false);
        buffer.writeVarInt(FillTemporaryPseudoCraftingPayload.CRAFTING_GRID_SIZE - 1);

        assertThrows(DecoderException.class,
            () -> FillTemporaryPseudoCraftingPayload.STREAM_CODEC.decode(buffer));
    }
}
