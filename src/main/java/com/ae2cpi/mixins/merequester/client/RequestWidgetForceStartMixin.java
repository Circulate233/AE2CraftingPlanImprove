package com.ae2cpi.mixins.merequester.client;

import appeng.client.gui.widgets.AECheckbox;
import com.ae2cpi.compat.merequester.ForceStartRequest;
import com.ae2cpi.compat.merequester.client.ForceStartButton;
import com.ae2cpi.network.RequesterForceStatePayload;
import com.almostreliable.merequester.client.abstraction.RequesterReference;
import com.almostreliable.merequester.client.widgets.RequestWidget;
import com.almostreliable.merequester.requester.Request;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Map;

@Mixin(RequestWidget.class)
public abstract class RequestWidgetForceStartMixin {
    @Unique
    private static final List<Component> AE2CPI_FORCE_START_ON_TOOLTIP = List.of(
        Component.translatable("ae2cpi.force_start"),
        Component.translatable("ae2cpi.requester.force_start.on").withStyle(ChatFormatting.GRAY));
    @Unique
    private static final List<Component> AE2CPI_FORCE_START_OFF_TOOLTIP = List.of(
        Component.translatable("ae2cpi.force_start"),
        Component.translatable("ae2cpi.requester.force_start.off").withStyle(ChatFormatting.GRAY));

    @Shadow @Final private int index;
    @Shadow @Final private Map<String, AbstractWidget> subWidgets;

    @Unique private AbstractWidget ae2cpi$forceStartButton;
    @Unique private Request ae2cpi$request;
    @Unique private long ae2cpi$requesterId;

    @Inject(method = "postInit", at = @At("TAIL"), require = 1)
    private void ae2cpi$replaceSubmitButton(CallbackInfo callback) {
        ae2cpi$forceStartButton = subWidgets.get("request_submit_" + index);
        ((ForceStartButton) ae2cpi$forceStartButton).ae2cpi$configure(
            AE2CPI_FORCE_START_ON_TOOLTIP, AE2CPI_FORCE_START_OFF_TOOLTIP);
    }

    @ModifyArg(method = "postInit", at = @At(value = "INVOKE",
        target = "Lcom/almostreliable/merequester/client/widgets/SubmitButton;<init>(IILappeng/client/gui/style/ScreenStyle;Ljava/lang/Runnable;)V"),
        index = 3, require = 1)
    private Runnable ae2cpi$replaceSubmitAction(Runnable originalAction) {
        return this::ae2cpi$forceStartChanged;
    }

    @Inject(method = "applyRequest", at = @At("TAIL"), require = 1)
    private void ae2cpi$applyForceStart(Request request, CallbackInfo callback) {
        ae2cpi$request = request;
        ae2cpi$requesterId = request.getRequesterReference() instanceof RequesterReference reference
            ? reference.getRequesterId()
            : 0;
        boolean editable = !request.getClientStatus().locksRequest()
            && request.getRequesterReference() instanceof RequesterReference;
        ae2cpi$forceStartButton.active = editable;
        ((ForceStartButton) ae2cpi$forceStartButton).ae2cpi$setState(
            ((Object) request) instanceof ForceStartRequest forceRequest
                && forceRequest.ae2cpi$isForceStart());
        if (!editable) {
            ae2cpi$request = null;
        }
    }

    @Unique
    private void ae2cpi$forceStartChanged() {
        var request = ae2cpi$request;
        if (request == null || ae2cpi$forceStartButton == null
            || !(((Object) request) instanceof ForceStartRequest forceRequest)) {
            return;
        }
        boolean forceStart = ((AECheckbox) ae2cpi$forceStartButton).isSelected();
        forceRequest.ae2cpi$setForceStart(forceStart);
        ((ForceStartButton) ae2cpi$forceStartButton).ae2cpi$setState(forceStart);
        var player = Minecraft.getInstance().player;
        if (player == null) {
            return;
        }
        PacketDistributor.sendToServer(new RequesterForceStatePayload(
            player.containerMenu.containerId, ae2cpi$requesterId, request.getIndex(),
            request.getState(), forceStart));
    }
}
