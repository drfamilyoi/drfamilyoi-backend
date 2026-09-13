package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.dto.request.CreatePaymentRequest;
import com.dfoi.drfamilyoi.dto.request.WithdrawalRequest;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Payments and withdrawals.
 *
 * Three operations, one rule: this class does no arithmetic on money. Every
 * balance change happens inside a Postgres function from the Flutter repo's
 * {@code migrations/006_money_functions.sql}, because a single SQL statement is
 * atomic and a read-modify-write across the network is not.
 *
 * These are the operations that legitimately use {@code service_role}.
 * {@code payments}, {@code wallets} and {@code withdraw_requests} are
 * server-written tables — no client may insert into them — so RLS is not doing
 * the checking here. The ownership checks below are. Read them as if they were
 * policies, because that is their job.
 */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private static final Pattern UUID = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$", Pattern.CASE_INSENSITIVE);
    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<Map<String, Object>> ROW = new ParameterizedTypeReference<>() {};

    private final SupabaseClients supabase;
    private final Gateways gateways;
    private final PaymentProperties props;

    public PaymentService(SupabaseClients supabase, Gateways gateways, PaymentProperties props) {
        this.supabase = supabase;
        this.gateways = gateways;
        this.props = props;
    }

    /** A pending payment: either newly created ({@code created}) or an open one handed back. */
    public record OpenPayment(Object paymentId, Object amount, boolean created) {
    }

    /**
     * {@code POST /payments} — open a payment for a consultation, before sending
     * the user to the gateway. Returns the id the gateway must echo back to us.
     */
    public OpenPayment createPayment(String userId, CreatePaymentRequest body) {
        String sessionId = body == null || body.sessionId() == null ? "" : body.sessionId();
        String method = (body == null || body.paymentMethod() == null ? "MOMO" : body.paymentMethod()).toUpperCase();

        if (!UUID.matcher(sessionId).matches()) throw HttpError.badRequest("session_id must be a uuid");
        if (!method.equals("MOMO") && !method.equals("VNPAY")) {
            throw HttpError.badRequest("payment_method must be MOMO or VNPAY");
        }

        RestClient db = supabase.asAdmin();

        // consultation_sessions has RLS on and zero policies, so reading it as
        // the user would return nothing — this is the unpoliced-table case, not
        // RLS refusing. Hence service_role, and hence the explicit patient check
        // below, which is the only thing stopping one user from paying against
        // another user's session and crediting the wrong pharmacist.
        List<Map<String, Object>> sessions = db.get()
                .uri(u -> u.path("/rest/v1/consultation_sessions")
                        .queryParam("select", "id,patient_id,pharmacist_id")
                        .queryParam("id", "eq." + sessionId)
                        .build())
                .retrieve().body(ROWS);
        if (sessions == null || sessions.isEmpty()) throw new HttpError(HttpStatus.NOT_FOUND, "session not found");
        Map<String, Object> session = sessions.get(0);
        if (!userId.equals(session.get("patient_id"))) throw new HttpError(HttpStatus.FORBIDDEN, "not your session");
        // Without a payee, settle_payment would mark the money received and
        // have nobody to credit. Refuse early rather than clean up later.
        if (session.get("pharmacist_id") == null) {
            throw new HttpError(HttpStatus.CONFLICT, "session has no pharmacist yet");
        }

        List<Map<String, Object>> prior = db.get()
                .uri(u -> u.path("/rest/v1/payments")
                        .queryParam("select", "id,amount,status")
                        .queryParam("session_id", "eq." + sessionId)
                        .queryParam("status", "in.(PENDING,PAID)")
                        .queryParam("order", "created_at.desc")
                        .queryParam("limit", "1")
                        .build())
                .retrieve().body(ROWS);
        if (prior != null && !prior.isEmpty()) {
            Map<String, Object> open = prior.get(0);
            if ("PAID".equals(open.get("status"))) throw new HttpError(HttpStatus.CONFLICT, "session is already paid");
            // Reusing the open payment is what keeps a user tapping "Thanh toán"
            // twice from filling the table with orphans — the duplicate-payment
            // complaint the prototype's admin screen already lists.
            return new OpenPayment(open.get("id"), open.get("amount"), false);
        }

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("patient_id", userId);
        row.put("session_id", sessionId);
        row.put("amount", props.consultationPriceVnd());
        row.put("currency", "VND");
        row.put("payment_method", method);
        row.put("status", "PENDING");
        Map<String, Object> created = db.post()
                .uri(u -> u.path("/rest/v1/payments").queryParam("select", "id,amount").build())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(SupabaseClients.SINGLE_OBJECT)
                .header("Prefer", "return=representation")
                .body(row)
                .retrieve().body(ROW);
        return new OpenPayment(created.get("id"), created.get("amount"), true);
    }

    /**
     * {@code POST} or {@code GET /payments/webhook/{gateway}} — the gateway
     * telling us money moved.
     *
     * Unauthenticated by necessity: the caller is MoMo or VNPay, not a user. The
     * HMAC in the verifier is the entire authentication, so nothing below may
     * run before it passes.
     *
     * @return the body of a 200. Everything after a good signature is a 200:
     *         the gateway did its job and retrying will not change the answer.
     */
    public Map<String, Object> webhook(String gateway, Map<String, String> query, Map<String, Object> body) {
        GatewayVerifier verifier = gateways.verifierFor(gateway)
                .orElseThrow(() -> new HttpError(HttpStatus.NOT_FOUND, "unknown gateway"));
        String secret = gateways.secretFor(gateway).orElseThrow(() -> {
            log.error("[webhook] {} secret is not configured", gateway);
            return new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "gateway not configured");
        });

        Callback callback;
        try {
            callback = verifier.verify(query, body == null ? Map.of() : body, secret);
        } catch (InvalidCallbackException e) {
            log.error("[webhook] rejected: {}", e.getMessage());
            throw HttpError.badRequest("invalid callback");
        }

        if (!callback.paid()) {
            // A failed or cancelled attempt. The payment stays PENDING so the
            // user can retry with the same id.
            log.warn("[webhook] {} reported failure for {}", gateway, callback.ref());
            return Map.of("ok", true);
        }

        String outcome;
        try {
            outcome = rpc("settle_payment", Map.of(
                    "p_payment", callback.ref(),
                    "p_amount", callback.amount(),
                    "p_txn", callback.txnId())).asString();
        } catch (PostgrestException e) {
            // 502 on purpose: gateways retry on 5xx, and a database blip is
            // exactly the case where we want to be told again.
            log.error("[webhook] settle_payment failed for {}: {}", callback.ref(), e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "could not settle");
        }

        // MISMATCH and UNKNOWN mean something is wrong on our side, so they are loud.
        if (outcome.equals("MISMATCH") || outcome.equals("UNKNOWN")) {
            log.error("[webhook] {} for payment {}, gateway said {}", outcome, callback.ref(), callback.amount());
        } else if (outcome.equals("PAID_NO_PAYEE")) {
            log.error("[webhook] payment {} is paid but has no pharmacist", callback.ref());
        }
        return Map.of("ok", true, "outcome", outcome);
    }

    /**
     * {@code POST /withdrawals} — a pharmacist cashing out. The balance check
     * lives in the SQL function, so two taps cannot both pass it.
     *
     * @return the new withdraw_requests id
     */
    public String createWithdrawal(String userId, WithdrawalRequest body) {
        if (body == null || body.amount() == null || body.amount().signum() <= 0) {
            throw HttpError.badRequest("amount must be a positive number");
        }
        if (isBlank(body.bankName())) throw HttpError.badRequest("bank_name is required");
        if (isBlank(body.bankAccountNumber())) throw HttpError.badRequest("bank_account_number is required");
        if (isBlank(body.bankAccountName())) throw HttpError.badRequest("bank_account_name is required");

        try {
            return rpc("request_withdrawal", Map.of(
                    // From the verified token, never from the body — otherwise
                    // anyone could withdraw against someone else's wallet.
                    "p_pharmacist", userId,
                    "p_amount", body.amount(),
                    "p_bank_name", body.bankName(),
                    "p_account_number", body.bankAccountNumber(),
                    "p_account_name", body.bankAccountName())).asString();
        } catch (PostgrestException e) {
            HttpStatus status = classifyWithdrawalError(e.getMessage());
            if (status == HttpStatus.BAD_GATEWAY) {
                log.error("[withdrawals] {}", e.getMessage());
                throw new HttpError(status, "could not file request");
            }
            throw new HttpError(status, e.getMessage());
        }
    }

    /**
     * The SQL function signals refusals by raising. Anything it did not raise on
     * purpose is our problem, not the caller's, and becomes a 502.
     */
    public static HttpStatus classifyWithdrawalError(String message) {
        if (message.contains("insufficient balance")) return HttpStatus.CONFLICT;
        if (message.contains("not a pharmacist")) return HttpStatus.FORBIDDEN;
        if (message.contains("amount must be positive")) return HttpStatus.BAD_REQUEST;
        return HttpStatus.BAD_GATEWAY;
    }

    private JsonNode rpc(String function, Map<String, Object> args) {
        return supabase.asAdmin().post()
                .uri("/rest/v1/rpc/" + function)
                .contentType(MediaType.APPLICATION_JSON)
                .body(args)
                .retrieve().body(JsonNode.class);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
