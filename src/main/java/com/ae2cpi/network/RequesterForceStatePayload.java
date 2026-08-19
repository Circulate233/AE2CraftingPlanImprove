package com.ae2cpi.network;

import com.ae2cpi.AE2CraftingPlanImprove;
import com.ae2cpi.compat.merequester.ForceStartRequesterMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

public record RequesterForceStatePayload(int containerId, long requesterId, int requestIndex,
                                         boolean enabled, boolean forceStart)
    implements CustomPacketPayload {
    public static final Type<RequesterForceStatePayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "requester_force_state"));
    public static final StreamCodec<FriendlyByteBuf, RequesterForceStatePayload> STREAM_CODEC =
        StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RequesterForceStatePayload::containerId,
            ByteBufCodecs.VAR_LONG, RequesterForceStatePayload::requesterId,
            ByteBufCodecs.VAR_INT, RequesterForceStatePayload::requestIndex,
            ByteBufCodecs.BOOL, RequesterForceStatePayload::enabled,
            ByteBufCodecs.BOOL, RequesterForceStatePayload::forceStart,
            RequesterForceStatePayload::new);

    public static void handle(RequesterForceStatePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)
                || player.containerMenu.containerId != payload.containerId()
                || !(player.containerMenu instanceof ForceStartRequesterMenu menu)) {
                return;
            }
            menu.ae2cpi$updateRequesterState(payload.requesterId(), payload.requestIndex(),
                payload.enabled(), payload.forceStart());
        });
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
