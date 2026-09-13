package com.dfoi.drfamilyoi.payment;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;

/** The gateways this service accepts callbacks from, keyed by the name in the webhook URL. */
@Component
public class Gateways {

    private final Map<String, GatewayVerifier> verifiers;
    private final PaymentProperties props;

    public Gateways(PaymentProperties props) {
        this.props = props;
        this.verifiers = Map.of(
                "vnpay", new VnpayVerifier(),
                "momo", new MomoVerifier(props.momoAccessKey()));
    }

    public Optional<GatewayVerifier> verifierFor(String gateway) {
        return Optional.ofNullable(verifiers.get(gateway));
    }

    /** Each gateway's shared secret. Empty when unset, so a project using only one gateway still boots. */
    public Optional<String> secretFor(String gateway) {
        String secret = gateway.equals("vnpay") ? props.vnpayHashSecret() : props.momoSecretKey();
        return secret == null || secret.isBlank() ? Optional.empty() : Optional.of(secret);
    }
}
