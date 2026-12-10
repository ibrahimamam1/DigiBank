package com.digibank.common.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed security configuration bound from {@code app.security.*} properties.
 */
@ConfigurationProperties(prefix = "app.security")
public record SecurityProperties(
        Jwt jwt,
        Cookie cookie,
        Cors cors,
        RateLimit rateLimit
) {
    public record Jwt(
            String secret,
            long accessTokenTtlSeconds,
            long refreshTokenTtlSeconds
    ) {
    }

    public record Cookie(
            boolean crossOrigin,
            boolean secure
    ) {
    }

    public record Cors(
            List<String> allowedOrigins
    ) {
    }

    public record RateLimit(
            int loginMaxPerMinute,
            int registerMaxPerMinute,
            int refreshMaxPerMinute,
            int transfersMaxPerMinute
    ) {
    }
}
