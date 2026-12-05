package com.ae2cpi.crafting;

import net.minecraft.network.chat.Component;

public final class CraftingCalculationFailure extends RuntimeException {
    private static final String CRAFTING_NO_PLAN_KEY = "ae2cpi.crafting_no_plan";

    private final Component message;

    public CraftingCalculationFailure(Component message) {
        super(message.getString());
        this.message = message;
    }

    public Component getLocalizedMessageComponent() {
        return message;
    }

    public static CraftingCalculationFailure withDetails(String key, Object... arguments) {
        return new CraftingCalculationFailure(Component.translatable(key, arguments));
    }

    public static Component getCraftingErrorText(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof CraftingCalculationFailure failure) {
                return failure.getLocalizedMessageComponent();
            }
        }
        return Component.translatable(CRAFTING_NO_PLAN_KEY);
    }
}
