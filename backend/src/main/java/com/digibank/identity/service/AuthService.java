package com.digibank.identity.service;

import com.digibank.audit.service.AuditService;
import com.digibank.common.config.SecurityProperties;
import com.digibank.identity.domain.RefreshToken;
import com.digibank.identity.domain.User;
import com.digibank.identity.domain.UserRole;
import com.digibank.identity.domain.UserStatus;
import com.digibank.identity.repository.RefreshTokenRepository;
import com.digibank.identity.repository.UserRepository;
import com.digibank.identity.security.AuthenticatedUser;
import com.digibank.identity.security.JwtService;
import com.digibank.identity.web.AuthDtos.AuthResponse;
import com.digibank.identity.web.AuthDtos.LoginRequest;
import com.digibank.identity.web.AuthDtos.RegisterRequest;
import com.digibank.identity.web.AuthDtos.UserProfileResponse;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Handles user registration, authentication, rotating refresh token families, and logout.
 */
@Service
public class AuthService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final SecurityProperties securityProperties;
    private final AuditService auditService;

    public AuthService(
            UserRepository userRepository,
            RefreshTokenRepository refreshTokenRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            SecurityProperties securityProperties,
            AuditService auditService
    ) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.securityProperties = securityProperties;
        this.auditService = auditService;
    }

    public record IssuedSession(AuthResponse response, String rawRefreshToken) {
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public IssuedSession register(RegisterRequest request, String ipAddress) {
        String normalizedEmail = request.email().trim().toLowerCase();
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email is already registered");
        }
        User user = new User(
                UUID.randomUUID(),
                normalizedEmail,
                passwordEncoder.encode(request.password()),
                request.fullName().trim(),
                UserRole.CUSTOMER
        );
        userRepository.save(user);
        auditService.record(
                user.getId(),
                user.getRole().name(),
                ipAddress,
                "USER_REGISTERED",
                "User",
                user.getId().toString(),
                null,
                Map.of("email", user.getEmail(), "role", user.getRole().name())
        );
        return issueSessionForUser(user, UUID.randomUUID());
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public IssuedSession login(LoginRequest request, String ipAddress) {
        String normalizedEmail = request.email().trim().toLowerCase();
        User user = userRepository.findByEmailIgnoreCase(normalizedEmail)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials"));
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            auditService.record(
                    user.getId(),
                    user.getRole().name(),
                    ipAddress,
                    "LOGIN_FAILED",
                    "User",
                    user.getId().toString(),
                    null,
                    Map.of("reason", "INVALID_PASSWORD")
            );
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "User account is not active");
        }
        auditService.record(
                user.getId(),
                user.getRole().name(),
                ipAddress,
                "USER_LOGGED_IN",
                "User",
                user.getId().toString(),
                null,
                Map.of("email", user.getEmail())
        );
        return issueSessionForUser(user, UUID.randomUUID());
    }

    /**
     * Rotates a refresh token and revokes the entire token family immediately if reuse is detected.
     */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public IssuedSession refresh(String rawRefreshToken, String ipAddress) {
        String tokenHash = JwtService.sha256Hex(rawRefreshToken);
        RefreshToken existing = refreshTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token"));

        Instant now = Instant.now();
        if (existing.isRevoked()) {
            refreshTokenRepository.revokeFamily(existing.getFamilyId(), now);
            auditService.record(
                    existing.getUserId(),
                    null,
                    ipAddress,
                    "REFRESH_TOKEN_REUSE_DETECTED",
                    "RefreshTokenFamily",
                    existing.getFamilyId().toString(),
                    null,
                    Map.of("revokedTokenId", existing.getId().toString())
            );
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh token reuse detected");
        }

        if (existing.isExpired(now)) {
            existing.revoke(null, now);
            refreshTokenRepository.save(existing);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh token expired");
        }

        User user = userRepository.findById(existing.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User not found"));
        if (user.getStatus() != UserStatus.ACTIVE) {
            refreshTokenRepository.revokeFamily(existing.getFamilyId(), now);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "User account is not active");
        }

        IssuedSession next = issueSessionForUser(user, existing.getFamilyId());
        RefreshToken replacement = refreshTokenRepository.findByTokenHash(JwtService.sha256Hex(next.rawRefreshToken()))
                .orElseThrow();
        existing.revoke(replacement.getId(), now);
        refreshTokenRepository.save(existing);
        return next;
    }

    @Transactional
    public void logout(String rawRefreshToken, String ipAddress) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        String tokenHash = JwtService.sha256Hex(rawRefreshToken);
        refreshTokenRepository.findByTokenHash(tokenHash).ifPresent(token -> {
            Instant now = Instant.now();
            refreshTokenRepository.revokeFamily(token.getFamilyId(), now);
            auditService.record(
                    token.getUserId(),
                    null,
                    ipAddress,
                    "USER_LOGGED_OUT",
                    "RefreshTokenFamily",
                    token.getFamilyId().toString(),
                    null,
                    Map.of("revoked", true)
            );
        });
    }

    @Transactional(readOnly = true)
    public UserProfileResponse getProfile(AuthenticatedUser principal) {
        User user = userRepository.findById(principal.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        return toProfile(user);
    }

    @Transactional
    public IssuedSession issueDemoSession(String email, String ipAddress) {
        User user = userRepository.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Demo user not seeded"));
        auditService.record(
                user.getId(),
                user.getRole().name(),
                ipAddress,
                "DEMO_ROLE_SWITCH",
                "User",
                user.getId().toString(),
                null,
                Map.of("email", user.getEmail(), "role", user.getRole().name())
        );
        return issueSessionForUser(user, UUID.randomUUID());
    }

    private IssuedSession issueSessionForUser(User user, UUID familyId) {
        String rawRefresh = generateOpaqueToken();
        Instant expiresAt = Instant.now().plusSeconds(securityProperties.jwt().refreshTokenTtlSeconds());
        RefreshToken refreshEntity = new RefreshToken(
                UUID.randomUUID(),
                user.getId(),
                familyId,
                JwtService.sha256Hex(rawRefresh),
                expiresAt
        );
        refreshTokenRepository.save(refreshEntity);

        String accessToken = jwtService.issueAccessToken(user);
        AuthResponse response = new AuthResponse(
                accessToken,
                jwtService.getAccessTokenTtlSeconds(),
                toProfile(user)
        );
        return new IssuedSession(response, rawRefresh);
    }

    private static UserProfileResponse toProfile(User user) {
        return new UserProfileResponse(user.getId(), user.getEmail(), user.getFullName(), user.getRole());
    }

    private static String generateOpaqueToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
