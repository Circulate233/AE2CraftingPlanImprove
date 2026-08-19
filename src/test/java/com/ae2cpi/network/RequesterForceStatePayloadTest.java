package com.ae2cpi.network;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class RequesterForceStatePayloadTest {
    @Test
    void roundTripsAllStateFields() {
        var expected = new RequesterForceStatePayload(37, 123456789L, 8, true, true);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());

        RequesterForceStatePayload.STREAM_CODEC.encode(buffer, expected);
        var actual = RequesterForceStatePayload.STREAM_CODEC.decode(buffer);

        assertEquals(expected, actual);
    }
}
