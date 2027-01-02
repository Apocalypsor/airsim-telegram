package moe.dov.telesim.phonecontrol;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The name and number the user gave a SIM, shown instead of what the carrier provides; empty where
 * the carrier's are fine. Display only: which SIM is used never depends on them.
 */
record CustomSIM(String name, String number) {
    static final int MAX_NAME_LENGTH = 30;

    static CustomSIM of(Context context, String accountKey) {
        SharedPreferences saved = preferences(context);
        return new CustomSIM(
                saved.getString("name:" + accountKey, ""),
                saved.getString("number:" + accountKey, ""));
    }

    void save(Context context, String accountKey) {
        preferences(context)
                .edit()
                .putString("name:" + accountKey, name)
                .putString("number:" + accountKey, number)
                .apply();
    }

    DefaultCallAccount.Account apply(DefaultCallAccount.Account account) {
        String slot =
                account.slotIndex() < 0
                        ? ""
                        : (account.embedded() ? "eSIM " : "SIM ")
                                + (account.slotIndex() + 1)
                                + " · ";
        return new DefaultCallAccount.Account(
                account.key(),
                name.isEmpty() ? account.label() : slot + name,
                number.isEmpty() ? account.number() : number,
                account.handle(),
                account.slotIndex(),
                account.subscriptionId(),
                name.isEmpty() ? account.carrierName() : name,
                account.embedded(),
                account.defaultVoice(),
                account.defaultSms());
    }

    /** The number grouped the way the user typed it, or null when it is not a phone number. */
    static String cleanNumber(String typed) {
        String digits = typed.replaceAll("[\\s\\u00a0().-]", "");
        if (digits.isEmpty()) return "";
        return digits.matches("\\+?[0-9]{3,20}")
                ? typed.replaceAll("[\\s\\u00a0]+", " ").trim()
                : null;
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("custom_sims", Context.MODE_PRIVATE);
    }
}
