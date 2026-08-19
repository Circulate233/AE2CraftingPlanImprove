package com.ae2cpi.crafting;

import appeng.api.stacks.AEKey;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

public class CraftBranchFailure extends Exception {
    private static final String CRAFTING_NO_PLAN_KEY = "ae2cpi.crafting_no_plan";

    private final AEKey what;
    private final long howMany;
    private final @Nullable String messageKey;

    public CraftBranchFailure(AEKey what, long howMany) {
        this(what, howMany, null);
    }

    public CraftBranchFailure(AEKey what, long howMany, @Nullable String messageKey) {
        super("Failed: " + what + " x " + howMany + (messageKey == null ? "" : " (" + messageKey + ")"));
        this.what = what;
        this.howMany = howMany;
        this.messageKey = messageKey;
    }

    public AEKey what() {
        return what;
    }

    public long howMany() {
        return howMany;
    }

    public @Nullable String getLocalizedMessageKey() {
        return messageKey;
    }

    public boolean hasExplicitMessageKey() {
        return messageKey != null;
    }

    public CraftingCalculationFailure asCalculationFailure() {
        var key = messageKey != null ? messageKey : CRAFTING_NO_PLAN_KEY;
        return new CraftingCalculationFailure(Component.translatable(key));
    }
}
