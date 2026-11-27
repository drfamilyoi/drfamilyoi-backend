import io.sentry.ISpan;
import io.sentry.ITransaction;
import io.sentry.Sentry;
import io.sentry.SpanStatus;
import io.sentry.TransactionOptions;
import io.sentry.protocol.SentryId;
import io.sentry.protocol.User;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.IntConsumer;

public class SentrySmoke {

    private record Scenario(String name, IntConsumer trigger) {}

    private static final List<Scenario> SCENARIOS = List.of(
            new Scenario("ConsultationCheckout", i -> { throw new IllegalStateException("Smoke #" + i + ": checkout session already closed"); }),
            new Scenario("GeminiRagVerifier", i -> { throw new IllegalArgumentException("Smoke #" + i + ": empty pgvector monograph citation"); }),
            new Scenario("PayosWebhookSignature", i -> { throw new SecurityException("Smoke #" + i + ": invalid PayOS HMAC signature"); }),
            new Scenario("PostgrestRlsTimeout", i -> { throw new RuntimeException("Smoke #" + i + ": PostgREST query timed out"); }),
            new Scenario("DrugCsvImportParser", i -> { throw new NumberFormatException("Smoke #" + i + ": invalid BigDecimal price column"); }),
            new Scenario("PharmacistLicenseUpload", i -> { throw new NullPointerException("Smoke #" + i + ": CCHN bucket key is null"); }),
            new Scenario("ZegoTokenMint", i -> { throw new UnsupportedOperationException("Smoke #" + i + ": Zego token version unsupported"); }),
            new Scenario("ReminderCronBatch", i -> { throw new IndexOutOfBoundsException("Smoke #" + i + ": reminder batch slice out of bounds"); }),
            new Scenario("SupabaseJwtRefresh", i -> { throw new NoSuchElementException("Smoke #" + i + ": user JWT subject missing"); }),
            new Scenario("WalletPayoutReconcile", i -> { throw new ArithmeticException("Smoke #" + i + ": BigDecimal scale overflow"); })
    );

    private static Map<String, String> readEnv(Path path) throws Exception {
        if (!Files.exists(path)) {
            throw new IllegalStateException("Missing " + path);
        }
        Map<String, String> env = new HashMap<>();
        for (String line : Files.readAllLines(path)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int idx = trimmed.indexOf('=');
            if (idx > 0) env.put(trimmed.substring(0, idx).trim(), trimmed.substring(idx + 1).trim());
        }
        return env;
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> env = readEnv(Path.of(".env"));
        String dsn = env.getOrDefault("SENTRY_DSN", "");
        String environment = env.getOrDefault("SENTRY_ENVIRONMENT", "local");
        if (dsn.isBlank()) {
            System.err.println("Missing SENTRY_DSN in .env");
            System.exit(1);
        }

        Sentry.init(o -> {
            o.setDsn(dsn);
            o.setEnvironment(environment);
            o.setTracesSampleRate(1.0);
            o.getLogs().setEnabled(true);
        });
        Sentry.configureScope(s -> {
            s.setTag("smoke_test", "true");
            User u = new User();
            u.setId("00000000-0000-0000-0000-smokebe00001");
            s.setUser(u);
        });

        int sent = 0;
        for (int i = 0; i < 50; i++) {
            Scenario sc = SCENARIOS.get(i % SCENARIOS.size());
            TransactionOptions opts = new TransactionOptions();
            opts.setBindToScope(true);
            ITransaction tx = Sentry.startTransaction("POST /api/smoke/" + sc.name(), "http.server", opts);
            ISpan child = tx.startChild(i % 2 == 0 ? "db.postgrest" : "ai.gemini", sc.name());
            Thread.sleep(10);
            child.finish(SpanStatus.OK);

            Sentry.logger().info("[BE Smoke #{}] Starting {}", i, sc.name());
            Sentry.logger().warn("[BE Smoke #{}] Elevated latency in {}", i, sc.name());
            try {
                sc.trigger().accept(i);
            } catch (Throwable err) {
                Sentry.logger().error("[BE Smoke #{}] {} failed: {}", i, sc.name(), err.getMessage());
                SentryId id = Sentry.captureException(err);
                if (!SentryId.EMPTY_ID.equals(id)) sent++;
                tx.finish(SpanStatus.INTERNAL_ERROR);
            }
        }

        Sentry.close();
        System.out.printf("Backend smoke done: %d/50 errors, 150 logs, 50 traces, environment=%s, tag=smoke_test:true%n",
                sent, environment);
    }
}
