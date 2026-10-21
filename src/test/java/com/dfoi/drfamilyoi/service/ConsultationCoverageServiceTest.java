package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.*;
import com.dfoi.drfamilyoi.consultation.ConsultationCoverageReader.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.BooleanNode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Fixed time and mock-only dependencies. No Spring application, credentials or provider sockets. */
class ConsultationCoverageServiceTest {
    static final UUID ACTOR = new UUID(0,1), HOST = new UUID(0,2), OTHER = new UUID(0,3);
    static final Instant NOW = Instant.parse("2026-10-19T08:00:00Z");
    final ConsultationCoverageReader reader = mock(ConsultationCoverageReader.class);
    final ConsultationRpc rpc = mock(ConsultationRpc.class);
    final ConsultationCoverageService service = new ConsultationCoverageService(reader,rpc,Clock.fixed(NOW,ZoneOffset.UTC));
    final Jwt jwt = Jwt.withTokenValue("test").header("alg","RS256").subject(ACTOR.toString()).build();
    final List<ConsultationCoverageReader.Package> catalog = List.of(
            new ConsultationCoverageReader.Package("FREE",1,false),
            new ConsultationCoverageReader.Package("FAMILY",2,false),
            new ConsultationCoverageReader.Package("GOLD",3,true));
    Period period(UUID owner, String code, long start, long end) {
        return new Period(UUID.randomUUID(),owner,code,NOW.plusSeconds(start),NOW.plusSeconds(end));
    }
    Snapshot snapshot(List<UUID> hosts, Period... periods) { return new Snapshot(catalog,hosts,List.of(periods)); }
    void given(boolean covered, Snapshot snapshot) {
        when(rpc.call(eq("consultation_covered"),eq(ConsultationRpc.args("p_user",ACTOR.toString()))))
                .thenReturn(BooleanNode.valueOf(covered));
        when(reader.read(ACTOR,NOW)).thenReturn(snapshot);
    }
    void unavailable() {
        var failure = assertThrows(ConsultationFailure.class,() -> service.eligibility(jwt));
        assertEquals(503,failure.status()); assertEquals(4003,failure.code());
        assertEquals("eligibility unavailable",failure.getMessage());
    }
    @Test void ownGoldAndRpcActorAreExact() {
        given(true,snapshot(List.of(),period(ACTOR,"GOLD",-10,100)));
        assertEquals(new ConsultationCoverageService.Coverage(true,"OWN","GOLD",NOW.plusSeconds(100)),service.eligibility(jwt));
        verify(rpc,times(2)).call("consultation_covered",ConsultationRpc.args("p_user",ACTOR.toString()));
        verify(reader,times(2)).read(ACTOR,NOW);
    }
    @Test void familyOnlyWithMultipleHostsUsesCombinedExpiry() {
        given(true,snapshot(List.of(HOST,OTHER),period(ACTOR,"FAMILY",-10,1000),
                period(HOST,"GOLD",-10,100),period(OTHER,"GOLD",-20,200)));
        assertEquals(new ConsultationCoverageService.Coverage(true,"FAMILY","GOLD",NOW.plusSeconds(200)),service.eligibility(jwt));
    }
    @Test void ownAttributionWinsEvenWhenFamilyExtendsExpiry() {
        given(true,snapshot(List.of(HOST),period(ACTOR,"GOLD",-10,100),period(HOST,"GOLD",50,200)));
        assertEquals(new ConsultationCoverageService.Coverage(true,"OWN","GOLD",NOW.plusSeconds(200)),service.eligibility(jwt));
    }
    @Test void bothCurrentPreferOwn() {
        given(true,snapshot(List.of(HOST),period(ACTOR,"GOLD",-10,100),period(HOST,"GOLD",-10,200)));
        assertEquals("OWN",service.eligibility(jwt).source());
    }
    @Test void noPeriodsAndNonQualifyingAndExpiredAndFutureAreUncovered() {
        for (Snapshot s : List.of(snapshot(List.of()), snapshot(List.of(),period(ACTOR,"FAMILY",-10,100)),
                snapshot(List.of(),period(ACTOR,"GOLD",-100,0)),snapshot(List.of(),period(ACTOR,"GOLD",1,100)))) {
            given(false,s);
            assertEquals(new ConsultationCoverageService.Coverage(false,null,null,null),service.eligibility(jwt));
        }
    }
    @Test void exactStartIsIncludedAndExactEndExcluded() {
        given(true,snapshot(List.of(),period(ACTOR,"GOLD",0,100)));
        assertTrue(service.eligibility(jwt).covered());
        given(false,snapshot(List.of(),period(ACTOR,"GOLD",-100,0)));
        assertFalse(service.eligibility(jwt).covered());
    }
    @Test void adjacentAndOverlappingRenewalsExtendUntilFirstGap() {
        given(true,snapshot(List.of(HOST),period(ACTOR,"GOLD",-10,100),period(ACTOR,"GOLD",100,200),
                period(HOST,"GOLD",180,300),period(HOST,"GOLD",301,1000)));
        assertEquals(NOW.plusSeconds(300),service.eligibility(jwt).endsAt());
    }
    @Test void singleNanosecondGapStopsCoverage() {
        var future = new Period(UUID.randomUUID(),ACTOR,"GOLD",NOW.plusSeconds(100).plusNanos(1),NOW.plusSeconds(200));
        given(true,snapshot(List.of(),period(ACTOR,"GOLD",0,100),future));
        assertEquals(NOW.plusSeconds(100),service.eligibility(jwt).endsAt());
    }
    @Test void moreThanFiftyPurchasedRenewalsAreIncluded() {
        var periods = new ArrayList<Period>();
        for (int i=0;i<151;i++) periods.add(period(ACTOR,"GOLD",i*100L,(i+1)*100L));
        given(true,new Snapshot(catalog,List.of(),periods));
        assertEquals(NOW.plusSeconds(15100),service.eligibility(jwt).endsAt());
    }
    @Test void highestCatalogRankControlsCurrentAndFutureQualification() {
        var packages = new ArrayList<>(catalog);
        packages.add(new ConsultationCoverageReader.Package("HIGHER",4,false));
        given(true,new Snapshot(packages,List.of(),List.of(period(ACTOR,"GOLD",-10,500),period(ACTOR,"HIGHER",100,200))));
        assertEquals(NOW.plusSeconds(100),service.eligibility(jwt).endsAt());
        given(false,new Snapshot(packages,List.of(),List.of(period(ACTOR,"GOLD",-10,500),period(ACTOR,"HIGHER",-10,200))));
        assertFalse(service.eligibility(jwt).covered());
    }
    @Test void familyPackageChoiceIsDeterministicByRank() {
        var packages = new ArrayList<>(catalog);
        packages.add(new ConsultationCoverageReader.Package("PREMIUM",4,true));
        given(true,new Snapshot(packages,List.of(HOST,OTHER),List.of(period(HOST,"GOLD",-10,100),period(OTHER,"PREMIUM",-10,200))));
        assertEquals("PREMIUM",service.eligibility(jwt).packageCode());
    }
    @Test void rpcDisagreementInEitherDirectionIsUnavailable() {
        given(true,snapshot(List.of())); unavailable();
        given(false,snapshot(List.of(),period(ACTOR,"GOLD",0,100))); unavailable();
    }
    @Test void relationshipRemovalEvenWithSameBooleanCannotSucceed() {
        var own = period(ACTOR,"GOLD",-10,100);
        given(true,snapshot(List.of(HOST),own,period(HOST,"GOLD",-10,200)));
        when(reader.read(ACTOR,NOW)).thenReturn(snapshot(List.of(HOST),own),snapshot(List.of(),own));
        unavailable();
    }
    @Test void periodAndCatalogChangesAreUnavailable() {
        given(true,snapshot(List.of(),period(ACTOR,"GOLD",-10,100)));
        when(reader.read(ACTOR,NOW)).thenReturn(snapshot(List.of(),period(ACTOR,"GOLD",-10,100)),
                snapshot(List.of(),period(ACTOR,"GOLD",-10,200)));
        unavailable();
    }
    @Test void rpcChangeAcrossEvaluationIsUnavailable() {
        given(true,snapshot(List.of(),period(ACTOR,"GOLD",-10,100)));
        when(rpc.call(anyString(),anyMap())).thenReturn(BooleanNode.TRUE,BooleanNode.FALSE);
        unavailable();
    }
    @Test void catalogChangeAcrossReadsIsUnavailable() {
        var period = period(ACTOR,"GOLD",-10,100);
        given(true,snapshot(List.of(),period));
        var changed = new ArrayList<>(catalog);
        changed.set(2,new ConsultationCoverageReader.Package("GOLD",3,false));
        when(reader.read(ACTOR,NOW)).thenReturn(snapshot(List.of(),period),new Snapshot(changed,List.of(),List.of(period)));
        unavailable();
    }
    @Test void ambiguousRankingAndConsultationFreeFallbackAreUnavailable() {
        given(false,new Snapshot(List.of(new ConsultationCoverageReader.Package("FREE",1,false),
                new ConsultationCoverageReader.Package("GOLD",1,true)),List.of(),List.of()));
        unavailable();
        given(false,new Snapshot(List.of(new ConsultationCoverageReader.Package("FREE",1,true)),List.of(),List.of()));
        unavailable();
    }
    @Test void malformedOrFailedAuthorityIsSanitized() {
        given(false,snapshot(List.of()));
        when(rpc.call(anyString(),anyMap())).thenReturn(new ObjectMapper().readTree("{\"secret\":\"provider detail\"}"));
        unavailable();
        when(rpc.call(anyString(),anyMap())).thenReturn(null); unavailable();
        when(rpc.call(anyString(),anyMap())).thenThrow(new IllegalStateException("private SQL")); unavailable();
    }
    @Test void failedMetadataNeverBecomesUncovered() {
        given(false,snapshot(List.of()));
        when(reader.read(ACTOR,NOW)).thenThrow(new IllegalStateException("secret provider failure"));
        unavailable();
    }
    @Test void missingCatalogUnknownPackageForeignOwnerAndBrokenWindowFailClosed() {
        for (Snapshot s : List.of(new Snapshot(List.of(),List.of(),List.of()),
                snapshot(List.of(),period(ACTOR,"UNKNOWN",-10,100)),snapshot(List.of(),period(OTHER,"GOLD",-10,100)),
                snapshot(List.of(),period(ACTOR,"GOLD",100,0)))) {
            given(false,s); unavailable();
        }
    }
    @Test void actorValidationOccursBeforeAnyDependency() {
        assertEquals(401,assertThrows(ConsultationFailure.class,() -> service.eligibility(null)).status());
        var bad = Jwt.withTokenValue("test").header("alg","RS256").subject("1-1-1-1-1").build();
        assertEquals(400,assertThrows(ConsultationFailure.class,() -> service.eligibility(bad)).status());
        verifyNoInteractions(reader,rpc);
    }
}
