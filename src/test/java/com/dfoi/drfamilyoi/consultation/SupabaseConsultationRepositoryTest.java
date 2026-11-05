package com.dfoi.drfamilyoi.consultation;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

/** HTTP is intercepted by MockRestServiceServer: no real socket, Supabase or auth fetch. */
class SupabaseConsultationRepositoryTest {
    @Test void rankedDirectoryHasDedicatedRpcAndActorBinding() {
        RestClient.Builder builder=RestClient.builder().baseUrl("https://unused.invalid");
        MockRestServiceServer server=MockRestServiceServer.bindTo(builder).build();
        var clients=mock(SupabaseClients.class); when(clients.asAdmin()).thenReturn(builder.build());
        UUID actor=UUID.randomUUID();
        server.expect(requestTo("https://unused.invalid/rest/v1/rpc/consultation_ranked_directory_api"))
                .andExpect(content().json("{\"p_operation\":\"ranked_directory\",\"p_actor\":\""+actor+"\",\"p_arguments\":{\"cursor\":\"opaque\"}}"))
                .andRespond(withSuccess("{\"code\":0,\"data\":{}}",MediaType.APPLICATION_JSON));
        new SupabaseConsultationRepository(clients).call("ranked_directory",actor,Map.of("cursor","opaque"));
        server.verify();
    }
    @Test void customerProfileUsesOnlyDedicatedRestrictedRpc() {
        RestClient.Builder builder=RestClient.builder().baseUrl("https://unused.invalid");
        MockRestServiceServer server=MockRestServiceServer.bindTo(builder).build();
        var clients=mock(SupabaseClients.class); when(clients.asAdmin()).thenReturn(builder.build());
        server.expect(requestTo("https://unused.invalid/rest/v1/rpc/consultation_profile_api"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"code\":0,\"data\":{}}",MediaType.APPLICATION_JSON));
        assertEquals(0,new SupabaseConsultationRepository(clients).call("profile",UUID.randomUUID(),Map.of()).path("code").asInt());
        server.verify();
    }
    @Test void chatOperationsUseOnlyNarrowChatRpc() {
        RestClient.Builder builder=RestClient.builder().baseUrl("https://unused.invalid");
        MockRestServiceServer server=MockRestServiceServer.bindTo(builder).build();
        var clients=mock(SupabaseClients.class);when(clients.asAdmin()).thenReturn(builder.build());
        UUID actor=UUID.randomUUID();
        for(String op:java.util.List.of("send_message","message_history","claim_message_event","ack_message_event"))
            server.expect(requestTo("https://unused.invalid/rest/v1/rpc/consultation_chat_api"))
                    .andExpect(method(HttpMethod.POST)).andExpect(content().json(
                            "{\"p_operation\":\""+op+"\",\"p_actor\":\""+actor+"\",\"p_arguments\":{}}"))
                    .andRespond(withSuccess("{\"code\":0,\"data\":{}}",MediaType.APPLICATION_JSON));
        var repository=new SupabaseConsultationRepository(clients);
        for(String op:java.util.List.of("send_message","message_history","claim_message_event","ack_message_event"))
            repository.call(op,actor,Map.of());
        server.verify();verify(clients,never()).asUser(any());
    }
    @Test void onlyNamedRpcWithVerifiedActorIsSent() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://unused.invalid");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var clients = mock(SupabaseClients.class); when(clients.asAdmin()).thenReturn(builder.build());
        UUID actor = UUID.fromString("00000000-0000-4000-8000-000000000001");
        server.expect(requestTo("https://unused.invalid/rest/v1/rpc/consultation_request_api"))
                .andExpect(method(HttpMethod.POST)).andExpect(content().json(
                        "{\"p_operation\":\"detail\",\"p_actor\":\""+actor+"\",\"p_arguments\":{\"id\":\"session\"}}"))
                .andRespond(withSuccess("{\"code\":0,\"data\":{}}",MediaType.APPLICATION_JSON));
        assertEquals(0,new SupabaseConsultationRepository(clients).call("detail",actor,Map.of("id","session")).path("code").asInt());
        server.verify(); verify(clients,never()).asUser(any());
    }
    @Test void callerCannotChooseGenericTableOrArbitraryRpc() {
        var clients = mock(SupabaseClients.class);
        var repository = new SupabaseConsultationRepository(clients);
        assertThrows(IllegalArgumentException.class, () -> repository.call("users",UUID.randomUUID(),Map.of()));
        verifyNoInteractions(clients);
    }
    @Test void decisionOperationsUseOnlyExistingRestrictedRpc() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://unused.invalid");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var clients = mock(SupabaseClients.class); when(clients.asAdmin()).thenReturn(builder.build());
        UUID actor = UUID.fromString("00000000-0000-4000-8000-000000000002");
        for (String op : java.util.List.of("pending","accept","reject"))
            server.expect(requestTo("https://unused.invalid/rest/v1/rpc/consultation_request_api"))
                    .andExpect(method(HttpMethod.POST)).andExpect(content().json(
                            "{\"p_operation\":\""+op+"\",\"p_actor\":\""+actor+"\",\"p_arguments\":{}}"))
                    .andRespond(withSuccess("{\"code\":0,\"data\":{}}",MediaType.APPLICATION_JSON));
        var repository = new SupabaseConsultationRepository(clients);
        for (String op : java.util.List.of("pending","accept","reject")) repository.call(op,actor,Map.of());
        server.verify(); verify(clients,never()).asUser(any());
    }
}
