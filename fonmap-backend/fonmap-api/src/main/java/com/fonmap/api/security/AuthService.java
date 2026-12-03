package com.fonmap.api.security;

import com.fonmap.domain.entity.AdminUser;
import com.fonmap.infrastructure.repository.AdminUserRepository;
import jakarta.validation.constraints.NotBlank;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Admin kimlik doğrulama ve profil servisi (sabit süreli BCrypt kontrolü ve fail-closed rol doğrulaması içerir).
 */
@Service
@Slf4j
public class AuthService {

    // Kullanıcı bulunamadığında yanıt süresi farkıyla hesap taramasını (timing attack) önlemek için sabit dummy hash
    private static final String DUMMY_BCRYPT_HASH =
            "$2a$10$dXJ3SW6G7P50lGmMkkmwe.20cQQubK3.HZWzG3YB1tlRy.fqvM/BG";

    private final AdminUserRepository adminUserRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(
            AdminUserRepository adminUserRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService) {
        this.adminUserRepository = adminUserRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Transactional(readOnly = true)
    public LoginResponse login(LoginRequest request) {
        if (request == null || request.username() == null || request.username().isBlank()
                || request.password() == null || request.password().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Kullanıcı adı ve şifre zorunludur!");
        }

        String username = request.username().trim();
        Optional<AdminUser> userOpt = adminUserRepository.findByUsername(username);
        if (userOpt.isEmpty()) {
            passwordEncoder.matches(request.password(), DUMMY_BCRYPT_HASH);
            log.warn("[AuthService] Giriş başarısız: Kullanıcı '{}' bulunamadı.", username);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Geçersiz kullanıcı adı veya şifre!");
        }

        AdminUser adminUser = userOpt.get();
        boolean passwordMatches = passwordEncoder.matches(request.password(), adminUser.getPasswordHash());
        if (!passwordMatches) {
            log.warn("[AuthService] Giriş başarısız: Hatalı şifre (username='{}')", username);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Geçersiz kullanıcı adı veya şifre!");
        }

        if (!Boolean.TRUE.equals(adminUser.getIsActive())) {
            log.warn("[AuthService] Giriş engellendi: Kullanıcı hesabı pasif (username='{}')", username);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bu kullanıcı hesabı devre dışı bırakılmıştır.");
        }

        if (adminUser.getRole() == null) {
            log.error("[AuthService] Giriş engellendi: Kullanıcının yetki rolü tanımlı değil (username='{}')", username);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Kullanıcı yetki rolü tanımlanmamıştır.");
        }

        String roleName = adminUser.getRole().name();
        String token = jwtService.generateToken(adminUser.getUsername(), roleName);
        log.info("[AuthService] Giriş başarılı: Kullanıcı='{}', Rol='{}'", adminUser.getUsername(), roleName);

        return new LoginResponse(token, "Bearer", jwtService.getExpirationSeconds(), adminUser.getUsername(), roleName);
    }

    @Transactional(readOnly = true)
    public UserProfileResponse getCurrentUserProfile(String username) {
        AdminUser adminUser = adminUserRepository.findByUsername(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanıcı profili bulunamadı!"));

        if (!Boolean.TRUE.equals(adminUser.getIsActive())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bu kullanıcı hesabı devre dışı bırakılmıştır.");
        }

        if (adminUser.getRole() == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Kullanıcı yetki rolü tanımlanmamıştır.");
        }

        return new UserProfileResponse(
                adminUser.getId(),
                adminUser.getUsername(),
                adminUser.getRole().name(),
                adminUser.getCreatedAt());
    }

    public record LoginRequest(
            @NotBlank(message = "Kullanıcı adı zorunludur.") String username,
            @NotBlank(message = "Şifre zorunludur.") String password) {
    }

    public record LoginResponse(
            String accessToken,
            String tokenType,
            long expiresInSeconds,
            String username,
            String role) {
    }

    public record UserProfileResponse(
            UUID id,
            String username,
            String role,
            LocalDateTime createdAt) {
    }
}
