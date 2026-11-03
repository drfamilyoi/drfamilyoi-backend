package com.dfoi.drfamilyoi.jobs;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class InboxTest {
    static final String DB = "https://example.supabase.co/rest/v1";

    private static Object[] inbox() {
        RestClient.Builder b = RestClient.builder();
        MockRestServiceServer db = MockRestServiceServer.bindTo(b).build();
        SupabaseClients s = new SupabaseClients(new SupabaseProperties("https://example.supabase.co", "sb_publishable_test",
                "sb_secret_test"), b, JsonMapper.builder().build());
        return new Object[]{new Inbox(s), db};
    }

    @Test
    void recordsWithUserIdAndData() {
        Object[] x = inbox();
        Inbox inbox = (Inbox) x[0];
        MockRestServiceServer db = (MockRestServiceServer) x[1];
        db.expect(requestTo(DB + "/rpc/record_notification"))
                .andExpect(content().json("{\"p_user\":\"u1\",\"p_type\":\"PAYOUT_PAID\",\"p_title\":\"T\",\"p_body\":\"B\","
                        + "\"p_data\":{\"type\":\"PAYOUT_PAID\",\"payoutId\":\"p\"},\"p_token\":null}"))
                .andRespond(withSuccess("\"id\"", MediaType.APPLICATION_JSON));
        inbox.record("u1", null, "T", "B", Map.of("type", "PAYOUT_PAID", "payoutId", "p"));
        db.verify();
    }

    @Test
    void neverThrows() {
        Object[] x = inbox();
        MockRestServiceServer db = (MockRestServiceServer) x[1];
        db.expect(requestTo(DB + "/rpc/record_notification")).andRespond(withServerError());
        ((Inbox) x[0]).record(null, "tok", "T", "B", Map.of("type", "X"));   // must not throw
        db.verify();
    }

    @Test
    void ephemeralAndDataOnlyAreNotRecorded() {
        Object[] x = inbox();
        MockRestServiceServer db = (MockRestServiceServer) x[1];
        ((Inbox) x[0]).recordPush(Notification.dataOnly("tok", Map.of("type", "CALL_ENDED")));
        ((Inbox) x[0]).recordPush(new Notification("tok", "t", "b", Map.of("type", "INCOMING_CALL")));
        db.verify();   // no request expected
    }
}
