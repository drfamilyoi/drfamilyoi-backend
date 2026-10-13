package com.dfoi.drfamilyoi.controller;

import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Two controllers once both mapped /consultations/{id}/messages and Spring refused to start. Chat is
 * ConsultationChatController's alone (DFOI-239); no other controller may claim the path.
 */
class ConsultationMessagesMappingTest {

    private static final String PATH = "/api/v1/consultations/{id}/messages";

    @Test
    void exactlyOneHandlerPerMethodServesMessages() {
        assertEquals(1, count(GetMapping.class));
        assertEquals(1, count(PostMapping.class));
    }

    private static long count(Class<? extends java.lang.annotation.Annotation> type) {
        long n = 0;
        for (Class<?> c : List.of(ConsultationChatController.class, ConsultationWorkspaceController.class)) {
            RequestMapping base = c.getAnnotation(RequestMapping.class);
            String prefix = base == null || base.value().length == 0 ? "" : base.value()[0];
            for (Method m : c.getDeclaredMethods()) {
                java.lang.annotation.Annotation a = m.getAnnotation(type);
                if (a == null) continue;
                String[] paths = a instanceof GetMapping g ? g.value() : ((PostMapping) a).value();
                if (paths.length == 0) paths = new String[]{""};
                for (String p : paths) if ((prefix + p).equals(PATH)) n++;
            }
        }
        return n;
    }
}
