package com.dfoi.drfamilyoi.call;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ZegoCloud, from Render env (DFOI-255). Optional at boot like the payment gateways: without the app id and
 * server secret the call endpoints answer 503; without the callback secret {@code /zego/callback} does.
 * {@code ZEGO_APP_SIGN} is deliberately not bound — it never leaves the console, and never reaches a client.
 *
 * @param appId          the project's AppID (a number, not a secret)
 * @param serverSecret   32 characters; signs token04 (AES key), so a token is minted only here
 * @param callbackSecret checks the signature of ZegoCloud's server callbacks
 */
@ConfigurationProperties(prefix = "zego")
public record ZegoProperties(Long appId, String serverSecret, String callbackSecret) {

    public boolean configured() {
        return appId != null && appId > 0 && serverSecret != null && serverSecret.length() == 32;
    }

    public boolean callbackConfigured() {
        return callbackSecret != null && !callbackSecret.isBlank();
    }
}
