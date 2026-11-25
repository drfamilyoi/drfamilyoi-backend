package com.dfoi.drfamilyoi.ai;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** DFOI-456 Q36: the medicine shop must never be promoted by the assistant. */
class SystemPromptBuyRuleTest {
    @Test
    void thePromptForbidsSuggestingAPurchase() {
        String p = SystemPrompt.build(null, List.of(), JsonMapper.builder().build());
        assertTrue(p.contains("Không gợi ý mua thuốc"), p);
    }
}
