package com.ae2cpi.mixins.merequester;

import appeng.api.stacks.KeyCounter;
import com.ae2cpi.compat.merequester.ForceStartRequest;
import com.ae2cpi.compat.merequester.ForceStartRequesterHost;
import com.almostreliable.merequester.requester.RequesterBlockEntity;
import com.almostreliable.merequester.requester.status.PlanState;
import com.almostreliable.merequester.requester.status.StatusState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlanState.class)
public abstract class PlanStateForceStartMixin {
    @Unique
    private boolean ae2cpi$forceStart;

    @Inject(method = "handle", at = @At("HEAD"), require = 1)
    private void ae2cpi$beginSubmit(RequesterBlockEntity host, int index,
                                    CallbackInfoReturnable<StatusState> callback) {
        var request = host.getRequestManager().get(index);
        ae2cpi$forceStart = ((Object) request) instanceof ForceStartRequest forceRequest
            && forceRequest.ae2cpi$isForceStart();
        if (host instanceof ForceStartRequesterHost forceHost) {
            forceHost.ae2cpi$beginForceSubmit(ae2cpi$forceStart ? index : -1);
        }
    }

    @Redirect(method = "handle", at = @At(value = "INVOKE",
        target = "Lappeng/api/stacks/KeyCounter;isEmpty()Z"), require = 1)
    private boolean ae2cpi$allowForceStart(KeyCounter missingItems) {
        return ae2cpi$forceStart || missingItems.isEmpty();
    }

    @Inject(method = "handle", at = @At("RETURN"), require = 1)
    private void ae2cpi$endSubmit(RequesterBlockEntity host, int index,
                                  CallbackInfoReturnable<StatusState> callback) {
        if (host instanceof ForceStartRequesterHost forceHost) {
            forceHost.ae2cpi$endForceSubmit();
        }
        ae2cpi$forceStart = false;
    }
}
