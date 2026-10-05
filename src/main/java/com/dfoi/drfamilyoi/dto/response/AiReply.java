package com.dfoi.drfamilyoi.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * What {@code POST /ai/chat} answers. Only the text in {@code reply} and the
 * starting {@code risk} come from Gemini; everything else is worked out by
 * {@link com.dfoi.drfamilyoi.ai.Verifier} from what was actually looked up this turn.
 *
 * @param reply      the model's text plus the fixed lines the verifier appends — complete on its own
 * @param risk       {@code NONE}, {@code CAUTION} or {@code HIGH}; code can raise the model's value, never lower it
 * @param citations  looked-up monographs and registered drugs that the reply names
 * @param unverified drug names in the reply with nothing looked up behind them
 * @param actions    {@code ASK_PHARMACIST} when the client should offer the pharmacist chip
 * @param trace      one line per step — S30's "Nhật ký agent"
 * @param schedule   a reminder the user asked for, checked by {@link com.dfoi.drfamilyoi.ai.ScheduleVerifier}; absent otherwise
 */
public record AiReply(String reply, String risk, List<Citation> citations, List<String> unverified,
                      List<String> actions, List<String> trace,
                      @JsonInclude(JsonInclude.Include.NON_NULL) ScheduleDraft schedule) {

    public AiReply(String reply, String risk, List<Citation> citations, List<String> unverified,
                   List<String> actions, List<String> trace) {
        this(reply, risk, citations, unverified, actions, trace, null);
    }

    /** @param type {@code monograph}, {@code drug} or {@code food} (label = the food's citation, verbatim) */
    public record Citation(String type, String id, String label) {
    }
}
