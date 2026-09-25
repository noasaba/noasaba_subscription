package com.noasaba.subscription.integration;

import java.util.*;
import java.util.stream.Collectors;

/** Deterministic priority policy over HuskHomes UUIDs; limit is the effective HuskHomes API limit. */
public final class HomeAccessPolicy {
    private HomeAccessPolicy() { }

    public record HomeRef(UUID id, String canonicalName, java.time.Instant creationTime) {
        public HomeRef(UUID id, String canonicalName) { this(id,canonicalName,null); }
    }

    public static List<HomeRef> order(Collection<HomeRef> homes, Map<UUID, String> explicitSelections) {
        Map<UUID,Integer> rank=new HashMap<>(); int i=0;
        for(UUID id:explicitSelections.keySet()) rank.put(id,i++);
        return homes.stream().sorted(Comparator.comparingInt((HomeRef home)->rank.getOrDefault(home.id(),Integer.MAX_VALUE))
                .thenComparing(HomeRef::creationTime,Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(home->home.canonicalName().toLowerCase(Locale.ROOT))).toList();
    }

    public static Set<UUID> active(Collection<HomeRef> homes, Map<UUID,String> explicitSelections, int effectiveLimit) {
        return order(homes,explicitSelections).stream().limit(Math.max(0,effectiveLimit)).map(HomeRef::id).collect(Collectors.toUnmodifiableSet());
    }

    /** Fails closed when access state has not been loaded yet. */
    public static boolean permitsTeleport(UUID homeId, Set<UUID> activeHomes, boolean bypass) {
        return bypass || activeHomes != null && activeHomes.contains(homeId);
    }

    public static boolean permitsTeleport(UUID homeId, Set<UUID> activeHomes, boolean publicHome,
                                          int effectivePublicLimit, boolean bypass) {
        return bypass || activeHomes != null && activeHomes.contains(homeId)
                && (!publicHome || effectivePublicLimit > 0);
    }

    public static boolean snapshotCurrent(String snapshotPlan, boolean snapshotPlanActive, long snapshotAt,
                                          String currentPlan, boolean currentPlanActive, long currentPeriodEnd,
                                          long currentUpdatedAt, long now) {
        if (currentPlan == null) return snapshotPlan == null || snapshotAt >= currentPeriodEnd;
        if (snapshotPlan != null && snapshotPlan.equals(currentPlan)
                && snapshotPlanActive && currentPlanActive && currentPeriodEnd > now) return true;
        long boundary = currentPlanActive && currentPeriodEnd <= now
                ? Math.max(currentUpdatedAt, currentPeriodEnd) : currentUpdatedAt;
        return snapshotAt >= boundary;
    }

    public static Set<UUID> transition(Collection<HomeRef> homes, Map<UUID,String> explicitSelections,
                                       Set<UUID> previouslyActive, Integer previousLimit,
                                       int effectiveLimit, boolean explicitReselect, boolean fillVacancies) {
        List<HomeRef> ordered=order(homes,explicitSelections);
        if(previousLimit==null || explicitReselect) return ordered.stream().limit(Math.max(0,effectiveLimit)).map(HomeRef::id).collect(Collectors.toUnmodifiableSet());
        Map<UUID,HomeRef> byId=homes.stream().collect(Collectors.toMap(HomeRef::id,home->home));
        List<HomeRef> survivors=ordered.stream().filter(home->previouslyActive.contains(home.id())&&byId.containsKey(home.id())).toList();
        int target=Math.max(0,effectiveLimit);
        if(target<=previousLimit) return survivors.stream().limit(target).map(HomeRef::id).collect(Collectors.toUnmodifiableSet());
        LinkedHashSet<UUID> result=survivors.stream().limit(target).map(HomeRef::id).collect(Collectors.toCollection(LinkedHashSet::new));
        if(fillVacancies || target>previousLimit) ordered.stream().map(HomeRef::id).filter(id->!result.contains(id)).limit(target-result.size()).forEach(result::add);
        return Set.copyOf(result);
    }
}
