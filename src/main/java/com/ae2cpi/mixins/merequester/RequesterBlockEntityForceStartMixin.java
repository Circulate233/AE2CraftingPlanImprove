package com.ae2cpi.mixins.merequester;

import appeng.api.networking.crafting.ICraftingPlan;
import com.ae2cpi.compat.merequester.ForceStartRequest;
import com.ae2cpi.compat.merequester.ForceStartRequesterHost;
import com.ae2cpi.force.ForceCraftingRequester;
import com.almostreliable.merequester.requester.RequestManager;
import com.almostreliable.merequester.requester.RequesterBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(RequesterBlockEntity.class)
public abstract class RequesterBlockEntityForceStartMixin
    implements ForceCraftingRequester, ForceStartRequesterHost {
    @Shadow
    public abstract RequestManager getRequestManager();

    @Unique
    private int ae2cpi$submittingRequest = -1;

    @Override
    public boolean ae2cpi$canForceStartCrafting(ICraftingPlan plan) {
        int requestIndex = ae2cpi$submittingRequest;
        if (requestIndex < 0 || requestIndex >= getRequestManager().size()) {
            return false;
        }
        var request = getRequestManager().get(requestIndex);
        return ((Object) request) instanceof ForceStartRequest forceRequest
            && forceRequest.ae2cpi$isForceStart();
    }

    @Override
    public void ae2cpi$beginForceSubmit(int requestIndex) {
        ae2cpi$submittingRequest = requestIndex;
    }

    @Override
    public void ae2cpi$endForceSubmit() {
        ae2cpi$submittingRequest = -1;
    }
}
