package com.ae2cpi.mixins.force;

import com.ae2cpi.crafting.ExecutingCraftingTaskExtension;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(targets = "appeng.crafting.execution.ExecutingCraftingJob$TaskProgress")
public abstract class ExecutingCraftingTaskMixin implements ExecutingCraftingTaskExtension {
    @Shadow
    long value;

    @Override
    public long ae2cpi$getValue() {
        return value;
    }

    @Override
    public void ae2cpi$setValue(long value) {
        this.value = value;
    }
}
