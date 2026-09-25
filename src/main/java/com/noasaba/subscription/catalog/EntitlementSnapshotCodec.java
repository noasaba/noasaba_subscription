package com.noasaba.subscription.catalog;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Stable text encoding used to preserve accepted entitlements independent of later catalog edits. */
public final class EntitlementSnapshotCodec {
    private EntitlementSnapshotCodec() { }
    public static String encode(List<EntitlementDefinition> definitions) {
        return definitions.stream().map(definition -> definition.type() + "\t" + new TreeMap<>(definition.values()).entrySet().stream()
                .map(e -> encodePart(e.getKey()) + "=" + encodePart(e.getValue())).collect(java.util.stream.Collectors.joining("&")))
                .collect(java.util.stream.Collectors.joining("\n"));
    }
    public static List<EntitlementDefinition> decode(String snapshot) {
        if (snapshot == null || snapshot.isBlank()) return List.of();
        List<EntitlementDefinition> out = new ArrayList<>();
        for (String line : snapshot.split("\\n")) {
            String[] parts = line.split("\\t",2);
            if (parts.length != 2) throw new IllegalArgumentException("Invalid entitlement snapshot line");
            Map<String,String> values = new TreeMap<>();
            if (!parts[1].isEmpty()) for (String pair : parts[1].split("&")) {
                int separator = pair.indexOf('=');
                if (separator < 0) throw new IllegalArgumentException("Invalid entitlement snapshot value");
                values.put(decodePart(pair.substring(0,separator)), decodePart(pair.substring(separator+1)));
            }
            out.add(new EntitlementDefinition(parts[0],values));
        }
        return List.copyOf(out);
    }
    private static String encodePart(String value) { return URLEncoder.encode(value,StandardCharsets.UTF_8); }
    private static String decodePart(String value) { return URLDecoder.decode(value,StandardCharsets.UTF_8); }
}
