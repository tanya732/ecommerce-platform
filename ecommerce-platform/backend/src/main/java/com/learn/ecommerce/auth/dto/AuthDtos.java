package com.learn.ecommerce.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class AuthDtos {

    public record RegisterRequest(
            @NotBlank String username,
            @NotBlank @Size(min = 8, message = "password must be at least 8 characters") String password
    ) {}

    public record LoginRequest(
            @NotBlank String username,
            @NotBlank String password
    ) {}

    public record TokenResponse(
            String token,
            String tokenType,
            long expiresInSeconds,
            String username,
            String role
    ) {}
}
