package com.ae2cpi.mixins.merequester;

import com.ae2cpi.compat.merequester.ForceStartRequest;
import com.ae2cpi.compat.merequester.ForceStartRequesterMenu;
import com.almostreliable.merequester.requester.abstraction.AbstractRequesterMenu;
import com.almostreliable.merequester.requester.abstraction.RequestTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(AbstractRequesterMenu.class)
public abstract class AbstractRequesterMenuForceStartMixin implements ForceStartRequesterMenu {
    @Shadow
    protected abstract RequestTracker getRequestTracker(long requesterId);

    @Override
    public boolean ae2cpi$updateRequesterState(long requesterId, int requestIndex,
                                               boolean enabled, boolean forceStart) {
        var tracker = getRequestTracker(requesterId);
        if (tracker == null || tracker.getId() != requesterId
            || requestIndex < 0 || requestIndex >= tracker.getServer().size()) {
            return false;
        }
        var request = tracker.getServer().get(requestIndex);
        if (request.getIndex() != requestIndex || request.getClientStatus().locksRequest()
            || !(((Object) request) instanceof ForceStartRequest forceRequest)) {
            return false;
        }
        request.updateState(enabled);
        forceRequest.ae2cpi$setForceStart(forceStart);
        request.getRequesterReference().saveChanges();
        return true;
    }
}
