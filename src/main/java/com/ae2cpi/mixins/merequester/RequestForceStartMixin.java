package com.ae2cpi.mixins.merequester;

import com.ae2cpi.compat.merequester.ForceStartRequest;
import com.almostreliable.merequester.requester.Request;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Request.class)
public abstract class RequestForceStartMixin implements ForceStartRequest {
    @Unique
    private static final String AE2CPI_FORCE_START_TAG = "ae2cpi_force";
    @Unique
    private boolean ae2cpi$forceStart;

    @Inject(method = "serializeNBT(Lnet/minecraft/core/HolderLookup$Provider;)Lnet/minecraft/nbt/CompoundTag;",
        at = @At("RETURN"), require = 1)
    private void ae2cpi$writeForceStart(HolderLookup.Provider registries,
                                        CallbackInfoReturnable<CompoundTag> callback) {
        callback.getReturnValue().putBoolean(AE2CPI_FORCE_START_TAG, ae2cpi$forceStart);
    }

    @Inject(method = "deserializeNBT(Lnet/minecraft/core/HolderLookup$Provider;Lnet/minecraft/nbt/CompoundTag;)V",
        at = @At("TAIL"), require = 1)
    private void ae2cpi$readForceStart(HolderLookup.Provider registries, CompoundTag tag, CallbackInfo callback) {
        ae2cpi$forceStart = tag.getBoolean(AE2CPI_FORCE_START_TAG);
    }

    @Inject(method = "isDifferent", at = @At("RETURN"), cancellable = true, require = 1)
    private void ae2cpi$compareForceStart(Request clientRequest, CallbackInfoReturnable<Boolean> callback) {
        if (!callback.getReturnValue()
            && ((Object) clientRequest) instanceof ForceStartRequest forceRequest
            && forceRequest.ae2cpi$isForceStart() != ae2cpi$forceStart) {
            callback.setReturnValue(true);
        }
    }

    @Inject(method = "resetSlot", at = @At("TAIL"), require = 1)
    private void ae2cpi$resetForceStart(CallbackInfo callback) {
        ae2cpi$forceStart = false;
    }

    @Override
    public boolean ae2cpi$isForceStart() {
        return ae2cpi$forceStart;
    }

    @Override
    public void ae2cpi$setForceStart(boolean forceStart) {
        ae2cpi$forceStart = forceStart;
    }
}
