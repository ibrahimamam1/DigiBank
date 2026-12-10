package com.digibank.identity.web;

import com.digibank.common.config.SecurityProperties;
import com.digibank.common.ratelimit.RedisRateLimitService;
import com.digibank.identity.security.AuthenticatedUser;
import com.digibank.identity.security.CookieService;
import com.digibank.identity.service.AuthService;
import com.digibank.identity.service.AuthService.IssuedSession;
import com.digibank.identity.web.AuthDtos.AuthResponse;
import com.digibank.identity.web.AuthDtos.LoginRequest;
import com.digibank.identity.web.AuthDtos.RegisterRequest;
import com.digibank.identity.web.AuthDtos.UserProfileResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * REST endpoints for registration, login, rotating cookie refresh, logout, and active user profile.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final CookieService cookieService;
    private final RedisRateLimitService rateLimitService;
    private final SecurityProperties securityProperties;

    public AuthController(
            AuthService authService,
            CookieService cookieService,
            RedisRateLimitService rateLimitService,
            SecurityProperties securityProperties
    ) {
        this.authService = authService;
        this.cookieService = cookieService;
        this.rateLimitService = rateLimitService;
        this.securityProperties = securityProperties;
    }

    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest httpRequest
    ) {
        String ip = extractClientIp(httpRequest);
        rateLimitService.checkLimit(
                "auth:register:" + ip,
                securityProperties.rateLimit().registerMaxPerMinute(),
                60
        );
        IssuedSession session = authService.register(request, ip);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(HttpHeaders.SET_COOKIE, cookieService.buildRefreshCookie(session.rawRefreshToken()).toString())
                .body(session.response());
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest
    ) {
        String ip = extractClientIp(httpRequest);
        rateLimitService.checkLimit(
                "auth:login:" + ip + ":" + request.email().trim().toLowerCase(),
                securityProperties.rateLimit().loginMaxPerMinute(),
                60
        );
        IssuedSession session = authService.login(request, ip);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookieService.buildRefreshCookie(session.rawRefreshToken()).toString())
                .body(session.response());
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refresh(HttpServletRequest httpRequest) {
        String ip = extractClientIp(httpRequest);
        rateLimitService.checkLimit(
                "auth:refresh:" + ip,
                securityProperties.rateLimit().refreshMaxPerMinute(),
                60
        );
        String rawRefresh = cookieService.extractRefreshCookie(httpRequest)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Missing refresh cookie"));
        IssuedSession session = authService.refresh(rawRefresh, ip);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookieService.buildRefreshCookie(session.rawRefreshToken()).toString())
                .body(session.response());
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest httpRequest) {
        String ip = extractClientIp(httpRequest);
        cookieService.extractRefreshCookie(httpRequest)
                .ifPresent(token -> authService.logout(token, ip));
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookieService.clearRefreshCookie().toString())
                .build();
    }

    @GetMapping("/me")
    public ResponseEntity<UserProfileResponse> me(@AuthenticationPrincipal AuthenticatedUser principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Not authenticated");
        }
        return ResponseEntity.ok(authService.getProfile(principal));
    }

    private static String extractClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
