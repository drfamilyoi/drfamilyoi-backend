package com.dfoi.drfamilyoi.payment;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The three gateways of DFOI-51, by code ({@code VNPAY}, {@code MOMO}, {@code PAYOS}; case-insensitive). */
@Component
public class Gateways {

    private final Map<String, PaymentGateway> byCode;

    public Gateways(PaymentProperties props, RestClient.Builder builder) {
        // A gateway that hangs must not hold a request thread forever.
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        factory.setReadTimeout(Duration.ofSeconds(20));
        RestClient http = builder.clone().requestFactory(factory).build();
        this.byCode = List.of(new VnpayGateway(props, http), new MomoGateway(props, http), new PayosGateway(props, http))
                .stream().collect(Collectors.toUnmodifiableMap(PaymentGateway::code, Function.identity()));
    }

    public Optional<PaymentGateway> get(String code) {
        return code == null ? Optional.empty() : Optional.ofNullable(byCode.get(code.toUpperCase(Locale.ROOT)));
    }
}
