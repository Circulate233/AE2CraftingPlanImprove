package com.ae2cpi.mixins.crafting;

import appeng.crafting.pattern.AECraftingPattern;
import net.minecraft.world.item.crafting.CraftingRecipe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AECraftingPattern.class)
public interface CraftingPatternAccessor {
    @Accessor(value = "recipe", remap = false)
    CraftingRecipe ae2cpi$getRecipe();
}
