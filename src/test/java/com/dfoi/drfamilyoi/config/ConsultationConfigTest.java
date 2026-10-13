package com.dfoi.drfamilyoi.config;

import com.dfoi.drfamilyoi.consultation.ConsultationEligibility.Decision;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.node.BooleanNode;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ConsultationConfigTest {
    private final ConsultationConfig config = new ConsultationConfig();

    @Test void devStubAllowsWithoutCallingTheDatabase() {
        var rpc = mock(ConsultationRpc.class);
        var env = new MockEnvironment(); env.setActiveProfiles("dev");
        assertEquals(Decision.ALLOWED, config.consultationEligibility(env, true, rpc).check(UUID.randomUUID()));
        verifyNoInteractions(rpc);
    }

    @Test void everythingElseAsksTheDatabase() {
        var id = UUID.randomUUID();
        for (String[] profiles : new String[][] {{},{"prod"},{"staging"},{"dev","prod"},{"dev","unknown"},{"dev"}}) {
            var env = new MockEnvironment(); env.setActiveProfiles(profiles);
            // allow-in-dev=true must not matter outside a dev-only profile; "dev" alone with false must ask too.
            boolean flag = profiles.length != 1 || !profiles[0].equals("dev");
            var rpc = mock(ConsultationRpc.class);
            when(rpc.call(eq("consultation_covered"), any())).thenReturn(BooleanNode.TRUE);
            assertEquals(Decision.ALLOWED, config.consultationEligibility(env, flag, rpc).check(id));
            when(rpc.call(eq("consultation_covered"), any())).thenReturn(BooleanNode.FALSE);
            assertEquals(Decision.DENIED, config.consultationEligibility(env, flag, rpc).check(id));
            verify(rpc, times(2)).call(eq("consultation_covered"), eq(ConsultationRpc.args("p_user", id.toString())));
        }
    }

    @Test void failingCallPropagates() {
        var rpc = mock(ConsultationRpc.class);
        when(rpc.call(any(), any())).thenThrow(new IllegalStateException("db down"));
        assertThrows(IllegalStateException.class,
                () -> config.consultationEligibility(new MockEnvironment(), false, rpc).check(UUID.randomUUID()));
    }
}
