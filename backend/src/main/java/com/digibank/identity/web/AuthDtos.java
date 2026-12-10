package com.digibank.identity.web;

import com.digibank.identity.domain.UserRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * Request and response DTOs for identity and authentication endpoints.
 */
public final class AuthDtos {

    private AuthDtos() {
    }

    public record RegisterRequest(
            @NotBlank(message = "Email is required")
            @Email(message = "Must be a valid email address")
            String email,

            @NotBlank(message = "Password is required")
            @Size(min = 8, max = 100, message = "Password must be 8 to 100 characters")
            String password,

            @NotBlank(message = "Full name is required")
            @Size(min = 2, max = 150, message = "Full name must be 2 to 150 characters")
            String fullName
    ) {
    }

    public record LoginRequest(
            @NotBlank(message = "Email is required")
            @Email(message = "Must be a valid email address")
            String email,

            @NotBlank(message = "Password is required")
            String password
    ) {
    }

    public record UserProfileResponse(
            UUID id,
            String email,
            String fullName,
            UserRole role
    ) {
    }

    public record AuthResponse(
            String accessToken,
            long expiresInSeconds,
            UserProfileResponse user
    ) {
    }
}
