package com.acme.ledger.util;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/** Verifies "X-Signature: sha256=<hex HMAC-SHA256 of the raw body>". */
@Component
public class SignatureVerifier {

    private final String secret;

    public SignatureVerifier(@Value("${webhook.secret}") String secret) {
        this.secret = secret;
    }

    public boolean isValid(byte[] rawBody, String headerValue) {
        if (headerValue == null || !headerValue.startsWith("sha256=")) {
            return false;
        }
        String provided = headerValue.substring("sha256=".length()).trim().toLowerCase(Locale.ROOT);
        String expected = hmacHex(secret, rawBody);
        // Constant-time comparison: does not leak how many leading characters matched.
        return MessageDigest.isEqual(provided.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
    }

    public static String hmacHex(String secret, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
