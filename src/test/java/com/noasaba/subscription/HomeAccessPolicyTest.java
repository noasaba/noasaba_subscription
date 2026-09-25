package com.noasaba.subscription;

import com.noasaba.subscription.integration.HomeAccessPolicy;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class HomeAccessPolicyTest {
    private final UUID home1=UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final UUID home2=UUID.fromString("00000000-0000-0000-0000-000000000002");
    private final UUID home3=UUID.fromString("00000000-0000-0000-0000-000000000003");
    private final List<HomeAccessPolicy.HomeRef> homes=List.of(new HomeAccessPolicy.HomeRef(home3,"z-village"),new HomeAccessPolicy.HomeRef(home2,"b-warehouse"),new HomeAccessPolicy.HomeRef(home1,"a-house"));

    @Test void fallbackIsCanonicalAndStable() {
        assertEquals(List.of(home1,home2,home3),HomeAccessPolicy.order(homes,Map.of()).stream().map(HomeAccessPolicy.HomeRef::id).toList());
    }

    @Test void fallbackPrefersOldestCreationTimeWhenAvailable() {
        var created=List.of(
                new HomeAccessPolicy.HomeRef(home1,"a-house",java.time.Instant.parse("2024-01-03T00:00:00Z")),
                new HomeAccessPolicy.HomeRef(home2,"b-warehouse",java.time.Instant.parse("2024-01-01T00:00:00Z")),
                new HomeAccessPolicy.HomeRef(home3,"z-village",java.time.Instant.parse("2024-01-02T00:00:00Z")));
        assertEquals(List.of(home2,home3,home1),HomeAccessPolicy.order(created,Map.of()).stream().map(HomeAccessPolicy.HomeRef::id).toList());
    }

    @Test void explicitSelectionWinsFallback() {
        LinkedHashMap<UUID,String> selected=new LinkedHashMap<>(); selected.put(home3,"village"); selected.put(home1,"house");
        assertEquals(List.of(home3,home1,home2),HomeAccessPolicy.order(homes,selected).stream().map(HomeAccessPolicy.HomeRef::id).toList());
    }

    @Test void limitThreeToOneAndTwoUsesStableSelection() {
        Map<UUID,String> selected=Map.of(home3,"village");
        assertEquals(Set.of(home3),HomeAccessPolicy.active(homes,selected,1));
        assertEquals(Set.of(home1,home3),HomeAccessPolicy.active(homes,selected,2));
    }

    @Test void upgradeRestoresHomesAndDonorEffectiveLimitIsRespected() {
        assertEquals(Set.of(home1),HomeAccessPolicy.active(homes,Map.of(),1));
        assertEquals(Set.of(home1,home2,home3),HomeAccessPolicy.active(homes,Map.of(),3));
        assertEquals(Set.of(home1,home2,home3),HomeAccessPolicy.active(homes,Map.of(),10));
    }

    @Test void downgradePreservesExplicitChoiceAndAssignsDormantHomes() {
        Map<UUID,String> selected=Map.of(home1,"house");
        assertEquals(Set.of(home1),HomeAccessPolicy.transition(homes,selected,Set.of(home1,home2,home3),3,1,false,false));
        assertEquals(Set.of(home1,home2),HomeAccessPolicy.transition(homes,selected,Set.of(home1,home2,home3),3,2,false,false));
    }

    @Test void deletingActiveHomeDoesNotPromoteDormantHomeAtSameLimit() {
        List<HomeAccessPolicy.HomeRef> remaining=homes.stream().filter(home->!home.id().equals(home1)).toList();
        assertTrue(HomeAccessPolicy.transition(remaining,Map.of(),Set.of(home1),1,1,false,false).isEmpty());
    }

    @Test void explicitReselectAndUpgradeFillAvailableSlots() {
        assertEquals(Set.of(home2),HomeAccessPolicy.transition(homes,Map.of(home2,"warehouse"),Set.of(home1),1,1,true,false));
        assertEquals(Set.of(home1,home2,home3),HomeAccessPolicy.transition(homes,Map.of(),Set.of(home1),1,3,false,false));
    }

    @Test void dormantHomeCannotBeReachedThroughPublicTeleportButActiveAndBypassCan() {
        Set<UUID> active=Set.of(home1);
        assertTrue(HomeAccessPolicy.permitsTeleport(home1,active,false));
        assertFalse(HomeAccessPolicy.permitsTeleport(home2,active,false));
        assertFalse(HomeAccessPolicy.permitsTeleport(home2,null,false));
        assertTrue(HomeAccessPolicy.permitsTeleport(home2,active,true));
        assertFalse(HomeAccessPolicy.permitsTeleport(home1,active,true,0,false));
        assertTrue(HomeAccessPolicy.permitsTeleport(home1,active,true,1,false));
        assertTrue(HomeAccessPolicy.permitsTeleport(home1,active,true,0,true));
    }

    @Test void staleOfflineSnapshotExpiresAtSubscriptionTransition() {
        long now=10_000L;
        assertTrue(HomeAccessPolicy.snapshotCurrent("home_3",true,5_000L,"home_3",true,20_000L,4_000L,now));
        assertFalse(HomeAccessPolicy.snapshotCurrent("home_3",true,5_000L,"home_3",true,8_000L,4_000L,now));
        assertFalse(HomeAccessPolicy.snapshotCurrent("home_3",true,5_000L,"home_2",true,20_000L,6_000L,now));
        assertTrue(HomeAccessPolicy.snapshotCurrent("home_3",true,7_000L,"home_2",true,20_000L,6_000L,now));
        assertTrue(HomeAccessPolicy.snapshotCurrent("home_3",true,9_000L,"home_3",true,30_000L,8_000L,now));
    }
}
