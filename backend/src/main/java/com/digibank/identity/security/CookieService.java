package com.digibank.identity.security;

import com.digibank.common.config.SecurityProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

/**
 * Builds and reads HttpOnly refresh-token cookies supporting both local strict mode and cross-origin HTTPS hosting.
 */
@Service
public class CookieService {

    public static final String REFRESH_COOKIE_NAME = "digibank_refresh";

    private final SecurityProperties properties;

    public CookieService(SecurityProperties properties) {
        this.properties = properties;
    }

    public ResponseCookie buildRefreshCookie(String rawToken) {
        boolean crossOrigin = properties.cookie().crossOrigin();
        boolean secure = crossOrigin || properties.cookie().secure();
        String sameSite = crossOrigin ? "None" : "Strict";
        return ResponseCookie.from(REFRESH_COOKIE_NAME, rawToken)
                .httpOnly(true)
                .secure(secure)
                .sameSite(sameSite)
                .path("/api/v1/auth")
                .maxAge(Duration.ofSeconds(properties.jwt().refreshTokenTtlSeconds()))
                .build();
    }

    public ResponseCookie clearRefreshCookie() {
        boolean crossOrigin = properties.cookie().crossOrigin();
        boolean secure = crossOrigin || properties.cookie().secure();
        String sameSite = crossOrigin ? "None" : "Strict";
        return ResponseCookie.from(REFRESH_COOKIE_NAME, "")
                .httpOnly(true)
                .secure(secure)
                .sameSite(sameSite)
                .path("/api/v1/auth")
                .maxAge(Duration.ZERO)
                .build();
    }

    public Optional<String> extractRefreshCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        return Arrays.stream(cookies)
                .filter(cookie -> REFRESH_COOKIE_NAME.equals(cookie.getName()))
                .map(Cookie::getValue)
                .filter(value -> value != null && !value.isBlank())
                .findFirst();
    }
}
