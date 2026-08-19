package com.ae2cpi.network;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

final class StartTemporaryPseudoCraftingPayloadTest {
    private static GenericStack stack(long amount) {
        return new GenericStack(mock(AEKey.class), amount);
    }

    private static RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
    }

    @Test
    void rejectsEmptySidesAndNonPositiveAmounts() {
        assertThrows(IllegalArgumentException.class,
            () -> new StartTemporaryPseudoCraftingPayload(0, List.of(), List.of(stack(1))));
        assertThrows(IllegalArgumentException.class,
            () -> new StartTemporaryPseudoCraftingPayload(0, List.of(stack(1)), List.of()));
        assertThrows(IllegalArgumentException.class,
            () -> new StartTemporaryPseudoCraftingPayload(0, List.of(stack(-1)), List.of(stack(1))));
        assertThrows(IllegalArgumentException.class,
            () -> new StartTemporaryPseudoCraftingPayload(0, List.of(), List.of(stack(0))));
    }

    @Test
    void rejectsTooManyStacksBeforeEncoding() {
        var tooMany = Collections.nCopies(StartTemporaryPseudoCraftingPayload.MAX_INPUTS + 1, stack(1));
        assertThrows(IllegalArgumentException.class,
            () -> new StartTemporaryPseudoCraftingPayload(0, tooMany, List.of(stack(1))));
    }

    @Test
    void decoderRejectsOversizedLists() {
        var buffer = buffer();
        buffer.writeVarInt(0);
        buffer.writeVarInt(StartTemporaryPseudoCraftingPayload.MAX_INPUTS + 1);

        assertThrows(DecoderException.class,
            () -> StartTemporaryPseudoCraftingPayload.STREAM_CODEC.decode(buffer));
    }

    @Test
    void decoderRejectsInvalidKeys() {
        var buffer = buffer();
        buffer.writeVarInt(0);
        buffer.writeVarInt(1);
        buffer.writeBoolean(false);

        assertThrows(DecoderException.class,
            () -> StartTemporaryPseudoCraftingPayload.STREAM_CODEC.decode(buffer));
    }

    @Test
    void rejectsNegativeContainerId() {
        assertThrows(IllegalArgumentException.class,
            () -> new StartTemporaryPseudoCraftingPayload(-1, List.of(stack(1)), List.of(stack(1))));
    }

    @Test
    void decoderRejectsTrailingBytes() {
        var buffer = buffer();
        buffer.writeByte(1);

        assertThrows(DecoderException.class,
            () -> StartTemporaryPseudoCraftingPayload.rejectTrailingBytes(buffer));
    }
}
