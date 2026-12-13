package com.ae2cpi.crafting;

import appeng.api.stacks.AEKey;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

public class CraftBranchFailure extends Exception {
    static final String NO_NET_OUTPUT = "ae2cpi.crafting_no_net_output";
    private static final String CRAFTING_NO_PLAN_KEY = "ae2cpi.crafting_no_plan";

    private final AEKey what;
    private final long howMany;
    private final @Nullable String messageKey;

    private final @Nullable String diagnosticReason;
    private final @Nullable String diagnosticDetails;

    public static CraftBranchFailure diagnosed(AEKey what, long howMany, String reason, String details) {
        return new CraftBranchFailure(what, howMany, null, reason, details);
    }

    public @Nullable String getDiagnosticReason() {
        return diagnosticReason;
    }

    public @Nullable String getDiagnosticDetails() {
        return diagnosticDetails;
    }

    @Override
    public String getMessage() {
        return diagnosticReason == null ? super.getMessage()
            : super.getMessage() + " [" + diagnosticReason + "] " + diagnosticDetails;
    }

    public CraftBranchFailure(AEKey what, long howMany) {
        this(what, howMany, null);
    }

    public CraftBranchFailure(AEKey what, long howMany, @Nullable String messageKey) {
        this(what, howMany, messageKey, null, null);
    }

    private CraftBranchFailure(AEKey what, long howMany, @Nullable String messageKey,
                               @Nullable String diagnosticReason, @Nullable String diagnosticDetails) {
        super("Failed: " + what + " x " + howMany + (messageKey == null ? "" : " (" + messageKey + ")"));
        this.what = what;
        this.howMany = howMany;
        this.messageKey = messageKey;
        this.diagnosticReason = diagnosticReason;
        this.diagnosticDetails = diagnosticDetails;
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

    boolean isNonProductiveCycle() {
        return NO_NET_OUTPUT.equals(messageKey);
    }

    public boolean hasExplicitMessageKey() {
        return messageKey != null;
    }

    public CraftingCalculationFailure asCalculationFailure() {
        var key = messageKey != null ? messageKey : CRAFTING_NO_PLAN_KEY;
        var failure = new CraftingCalculationFailure(Component.translatable(key));
        failure.initCause(this);
        return failure;
    }
}
