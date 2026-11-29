package com.financialtransaction.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Credentials required to authenticate a registered user")
public record LoginRequest(

        @NotBlank(message = "Email is required")
        @Email(message = "Please provide a valid email address")
        @Size(max = 255, message = "Email cannot exceed 255 characters")
        @Schema(
                description = "Registered user's email address",
                example = "user@example.com",
                format = "email",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        String email,

        @NotBlank(message = "Password is required")
        @Schema(
                description = "User's account password",
                example = "your-password",
                format = "password",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        String password
) {
}