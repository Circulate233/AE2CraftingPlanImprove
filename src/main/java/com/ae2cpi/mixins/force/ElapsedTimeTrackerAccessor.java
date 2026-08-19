package com.ae2cpi.mixins.force;

import appeng.api.stacks.AEKeyType;
import appeng.crafting.execution.ElapsedTimeTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ElapsedTimeTracker.class)
public interface ElapsedTimeTrackerAccessor {
    @Invoker("addMaxItems")
    void ae2cpi$addMaxItems(long amount, AEKeyType type);

    @Invoker("decrementItems")
    void ae2cpi$decrementItems(long amount, AEKeyType type);
}
