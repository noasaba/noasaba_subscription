package com.noasaba.subscription.catalog;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Immutable catalog definition. Revision excludes display-only fields. */
public record ProductDefinition(String id, boolean enabled, String groupId, String displayName,
                                String material, int order, List<String> description,
                                String billingProvider, int price, long periodMillis,
                                boolean autoRenewAllowed, boolean autoRenewDefault,
                                List<EntitlementDefinition> entitlements, String revision) {
    public ProductDefinition {
        description = List.copyOf(description);
        entitlements = List.copyOf(entitlements);
        revision = revision == null || revision.isBlank() ? fingerprint(billingProvider, price, periodMillis,
                autoRenewAllowed, autoRenewDefault, entitlements) : revision;
    }

    public boolean purchasable() { return enabled && price > 0 && periodMillis > 0; }

    public String termsSnapshot() {
        StringBuilder out = new StringBuilder();
        out.append("provider=").append(billingProvider).append('\n')
                .append("price=").append(price).append('\n')
                .append("periodMillis=").append(periodMillis).append('\n')
                .append("autoRenewAllowed=").append(autoRenewAllowed).append('\n')
                .append("autoRenewDefault=").append(autoRenewDefault);
        entitlements.stream().map(EntitlementDefinition::canonical).sorted()
                .forEach(value -> out.append("\nentitlement=").append(value.replace("\n", "|")));
        return out.toString();
    }

    private static String fingerprint(String provider, int price, long period, boolean autoAllowed,
                                      boolean autoDefault, List<EntitlementDefinition> entitlements) {
        StringBuilder canonical = new StringBuilder(String.valueOf(provider)).append('\n').append(price)
                .append('\n').append(period).append('\n').append(autoAllowed).append('\n').append(autoDefault);
        entitlements.stream().map(EntitlementDefinition::canonical).sorted()
                .forEach(value -> canonical.append('\n').append(value));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
