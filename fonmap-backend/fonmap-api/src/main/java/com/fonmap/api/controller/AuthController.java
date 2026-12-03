package com.fonmap.api.controller;

import com.fonmap.api.security.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;

/**
 * Admin girişi ve oturum profili REST controller'ı.
 */
@RestController
@RequestMapping("/api/v1/auth")
@Slf4j
@Tag(name = "0. Kimlik Doğrulama (Auth Controller)", description = "Admin girişi ve JWT token temin uç noktaları")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @PostMapping("/login")
    @Operation(summary = "Admin Girişi ve JWT Token Alma")
    public ResponseEntity<AuthService.LoginResponse> login(@Valid @RequestBody AuthService.LoginRequest request) {
        log.info("[AuthController] POST /api/v1/auth/login (Kullanıcı: '{}')",
                request != null ? request.username() : "boş");
        return ResponseEntity.ok(authService.login(request));
    }

    @GetMapping("/me")
    @Operation(
            summary = "Mevcut Kullanıcı Profil Bilgisi",
            security = @SecurityRequirement(name = "BearerAuth"))
    public ResponseEntity<AuthService.UserProfileResponse> getCurrentUser(Principal principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Oturum açılmamış!");
        }
        return ResponseEntity.ok(authService.getCurrentUserProfile(principal.getName()));
    }
}
