package com.ae2cpi.mixins.merequester.client;

import appeng.client.gui.style.Blitter;
import appeng.client.gui.widgets.AECheckbox;
import com.ae2cpi.compat.merequester.client.ForceStartButton;
import com.almostreliable.merequester.Utils;
import com.almostreliable.merequester.client.widgets.SubmitButton;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(SubmitButton.class)
public abstract class SubmitButtonForceStartMixin implements ForceStartButton {
    @Unique
    private static final Blitter AE2CPI_STATE_BOX =
        Blitter.texture(Utils.getRL("textures/gui/state_box.png"), 28, 28);
    @Unique private static final Blitter AE2CPI_UNCHECKED = AE2CPI_STATE_BOX.copy().src(0, 0, 14, 14);
    @Unique private static final Blitter AE2CPI_UNCHECKED_FOCUS = AE2CPI_STATE_BOX.copy().src(14, 0, 14, 14);
    @Unique private static final Blitter AE2CPI_CHECKED = AE2CPI_STATE_BOX.copy().src(0, 14, 14, 14);
    @Unique private static final Blitter AE2CPI_CHECKED_FOCUS = AE2CPI_STATE_BOX.copy().src(14, 14, 14, 14);

    @Unique private List<Component> ae2cpi$tooltipOn = List.of();
    @Unique private List<Component> ae2cpi$tooltipOff = List.of();
    @Unique private boolean ae2cpi$configured;
    @Unique private boolean ae2cpi$forceStart;

    @Override
    public void ae2cpi$configure(List<Component> tooltipOn, List<Component> tooltipOff) {
        ae2cpi$tooltipOn = tooltipOn;
        ae2cpi$tooltipOff = tooltipOff;
        ae2cpi$configured = true;
    }

    @Override
    public void ae2cpi$setState(boolean forceStart) {
        ae2cpi$forceStart = forceStart;
        ((AECheckbox) (Object) this).setSelected(forceStart);
    }

    @Inject(method = "renderWidget", at = @At("HEAD"), cancellable = true, require = 1)
    private void ae2cpi$renderForceStart(GuiGraphics guiGraphics, int mX, int mY, float partial,
                                         CallbackInfo callback) {
        if (!ae2cpi$configured) {
            return;
        }
        var self = (AbstractWidget) (Object) this;
        boolean focused = self.isMouseOver(mX, mY) || self.isFocused();
        var icon = ae2cpi$forceStart
            ? focused ? AE2CPI_CHECKED_FOCUS : AE2CPI_CHECKED
            : focused ? AE2CPI_UNCHECKED_FOCUS : AE2CPI_UNCHECKED;
        if (!self.isMouseOver(mX, mY)) {
            self.setFocused(false);
        }
        icon.dest(self.getX(), self.getY(), 12, 12)
            .opacity(self.isActive() ? 1.0f : 0.5f)
            .blit(guiGraphics);
        callback.cancel();
    }

    @Inject(method = "getTooltipMessage", at = @At("HEAD"), cancellable = true, require = 1)
    private void ae2cpi$forceStartTooltip(CallbackInfoReturnable<List<Component>> callback) {
        if (ae2cpi$configured) {
            callback.setReturnValue(ae2cpi$forceStart ? ae2cpi$tooltipOn : ae2cpi$tooltipOff);
        }
    }
}
