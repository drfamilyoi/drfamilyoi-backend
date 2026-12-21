package com.dfoi.drfamilyoi.consultation;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

/** Every HTTP request is intercepted. No environment or actual Supabase client is loaded. */
class SupabaseConsultationCoverageReaderTest {
    static final UUID ACTOR = new UUID(0,1), HOST = new UUID(0,2);
    static final Instant NOW = Instant.parse("2026-10-19T08:00:00Z");
    static final String CATALOG = "[{\"code\":\"FREE\",\"sort\":1,\"includes_consultation\":false},{\"code\":\"GOLD\",\"sort\":3,\"includes_consultation\":true}]";
    MockRestServiceServer server;
    SupabaseClients clients;
    SupabaseConsultationCoverageReader reader;
    @BeforeEach void setup() {
        var builder = RestClient.builder().baseUrl("https://unused.invalid");
        server = MockRestServiceServer.bindTo(builder).build();
        clients = mock(SupabaseClients.class); when(clients.asAdmin()).thenReturn(builder.build());
        reader = new SupabaseConsultationCoverageReader(clients);
    }
    void catalog() { page("subscription_packages","code,sort,includes_consultation","code.asc",0,CATALOG,"0-1/2"); }
    void relationships(String body, String range) {
        server.expect(queryParam("patient_id","eq."+ACTOR)).andExpect(queryParam("select","caregiver_id"))
                .andExpect(method(HttpMethod.GET)).andRespond(withSuccess(body,MediaType.APPLICATION_JSON).header("Content-Range",range));
    }
    void page(String table, String select, String order, int offset, String body, String range) {
        server.expect(request -> assertEquals("/rest/v1/"+table,request.getURI().getPath()))
                .andExpect(method(HttpMethod.GET)).andExpect(queryParam("select",select)).andExpect(queryParam("order",order))
                .andExpect(queryParam("offset",String.valueOf(offset))).andExpect(queryParam("limit","200"))
                .andExpect(header("Prefer","count=exact"))
                .andRespond(withSuccess(body,MediaType.APPLICATION_JSON).header("Content-Range",range));
    }
    String period(int id, UUID owner) {
        return "{\"id\":\""+new UUID(0,id)+"\",\"user_id\":\""+owner+"\",\"package\":\"GOLD\","
                +"\"starts_at\":\"2026-10-19T08:00:00Z\",\"ends_at\":\"2026-11-19T08:00:00Z\"}";
    }
    void subscriptions(UUID owner, String body, String range) {
        server.expect(queryParam("user_id","eq."+owner)).andExpect(queryParam("ends_at","gt."+NOW))
                .andExpect(queryParam("select","id,user_id,package,starts_at,ends_at"))
                .andExpect(method(HttpMethod.GET)).andRespond(withSuccess(body,MediaType.APPLICATION_JSON).header("Content-Range",range));
    }
    @Test void readsOnlyActorAndTrustedLinkedHostWithNarrowFields() {
        catalog(); relationships("[{\"caregiver_id\":\""+HOST+"\"}]","0-0/1");
        subscriptions(ACTOR,"[]","*/0"); subscriptions(HOST,"["+period(5,HOST)+"]","0-0/1");
        var snapshot = reader.read(ACTOR,NOW);
        assertEquals(java.util.List.of(HOST),snapshot.hosts());
        assertEquals(1,snapshot.periods().size()); assertEquals(HOST,snapshot.periods().getFirst().owner());
        server.verify(); verify(clients,never()).asUser(any());
    }
    @Test void followsProviderCapRatherThanTreatingShortPageAsComplete() {
        catalog(); relationships("[]","*/0");
        page("subscriptions","id,user_id,package,starts_at,ends_at","id.asc",0,"["+period(5,ACTOR)+"]","0-0/3");
        page("subscriptions","id,user_id,package,starts_at,ends_at","id.asc",1,"["+period(6,ACTOR)+"]","1-1/3");
        page("subscriptions","id,user_id,package,starts_at,ends_at","id.asc",2,"["+period(7,ACTOR)+"]","2-2/3");
        assertEquals(3,reader.read(ACTOR,NOW).periods().size()); server.verify();
    }
    @Test void paginatesRelationshipsToo() {
        catalog();
        page("family_relationships","caregiver_id","caregiver_id.asc",0,"[{\"caregiver_id\":\""+HOST+"\"}]","0-0/2");
        page("family_relationships","caregiver_id","caregiver_id.asc",1,"[{\"caregiver_id\":\""+new UUID(0,3)+"\"}]","1-1/2");
        subscriptions(ACTOR,"[]","*/0"); subscriptions(HOST,"[]","*/0"); subscriptions(new UUID(0,3),"[]","*/0");
        assertEquals(2,reader.read(ACTOR,NOW).hosts().size()); server.verify();
    }
    @Test void unknownTotalCannotBeTrusted() {
        page("subscription_packages","code,sort,includes_consultation","code.asc",0,CATALOG,"0-1/*");
        assertThrows(IllegalStateException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
    @Test void missingRangeIsUnavailable() {
        server.expect(method(HttpMethod.GET)).andRespond(withSuccess(CATALOG,MediaType.APPLICATION_JSON));
        assertThrows(IllegalStateException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
    @Test void malformedRangeAndBodyCountAreUnavailable() {
        page("subscription_packages","code,sort,includes_consultation","code.asc",0,CATALOG,"0-0/2");
        assertThrows(IllegalStateException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
    @Test void changingTotalDuringPaginationIsUnavailable() {
        page("subscription_packages","code,sort,includes_consultation","code.asc",0,"[{\"code\":\"FREE\",\"sort\":1,\"includes_consultation\":false}]","0-0/3");
        page("subscription_packages","code,sort,includes_consultation","code.asc",1,"[{\"code\":\"GOLD\",\"sort\":3,\"includes_consultation\":true}]","1-1/2");
        assertThrows(IllegalStateException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
    @Test void silentlyTruncatedEmptyPageIsUnavailable() {
        page("subscription_packages","code,sort,includes_consultation","code.asc",0,CATALOG,"0-1/3");
        page("subscription_packages","code,sort,includes_consultation","code.asc",2,"[]","*/0");
        assertThrows(IllegalStateException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
    @Test void foreignOwnerResponseIsRejected() {
        catalog(); relationships("[]","*/0"); subscriptions(ACTOR,"["+period(5,HOST)+"]","0-0/1");
        assertThrows(IllegalStateException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
    @Test void duplicatePeriodIdsAreRejected() {
        catalog(); relationships("[]","*/0"); subscriptions(ACTOR,"["+period(5,ACTOR)+","+period(5,ACTOR)+"]","0-1/2");
        assertThrows(IllegalStateException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
    @Test void malformedScalarDoesNotCoerceToFalse() {
        page("subscription_packages","code,sort,includes_consultation","code.asc",0,
                "[{\"code\":\"GOLD\",\"sort\":3,\"includes_consultation\":\"true\"}]","0-0/1");
        assertThrows(IllegalStateException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
    @Test void inaccessibleReadPropagatesForServiceToSanitize() {
        server.expect(method(HttpMethod.GET)).andRespond(withForbiddenRequest());
        assertThrows(RuntimeException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
    @Test void malformedTimestampIsRejected() {
        catalog(); relationships("[]","*/0");
        subscriptions(ACTOR,"["+period(5,ACTOR).replace("2026-11-19T08:00:00Z","not-a-date")+"]","0-0/1");
        assertThrows(RuntimeException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
    @Test void malformedHostIdIsRejectedBeforeSubscriptionReads() {
        catalog(); relationships("[{\"caregiver_id\":\"1-1-1-1-1\"}]","0-0/1");
        assertThrows(IllegalStateException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
    @Test void nonArrayProviderResultIsRejected() {
        page("subscription_packages","code,sort,includes_consultation","code.asc",0,"{}","*/0");
        assertThrows(IllegalStateException.class,() -> reader.read(ACTOR,NOW)); server.verify();
    }
}
