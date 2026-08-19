package com.ae2cpi.items;

import appeng.items.materials.UpgradeCardItem;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import java.util.List;

public final class ForceCraftingCardItem extends UpgradeCardItem {
    public ForceCraftingCardItem(Properties properties) {
        super(properties);
    }

    @OnlyIn(Dist.CLIENT)
    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> lines,
                                TooltipFlag advancedTooltips) {
        super.appendHoverText(stack, context, lines, advancedTooltips);
        lines.add(Component.translatable("ae2cpi.force_crafting",
            Component.translatable("ae2cpi.yes").withStyle(ChatFormatting.GREEN)).withStyle(ChatFormatting.GRAY));
        lines.add(Component.translatable("ae2cpi.force_crafting.desc").withStyle(ChatFormatting.DARK_GRAY));
    }
}
