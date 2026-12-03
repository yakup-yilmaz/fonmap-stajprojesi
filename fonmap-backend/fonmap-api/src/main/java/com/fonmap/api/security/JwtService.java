package com.fonmap.api.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;

/**
 * HMAC-SHA256 tabanlı stateless JWT üretim ve tek geçişli doğrulama servisi.
 */
@Service
@Slf4j
public class JwtService {

    @Value("${fonmap.jwt.secret:}")
    private String jwtSecret;

    @Value("${fonmap.jwt.expiration-ms:86400000}")
    private long jwtExpirationMs = 86400000L;

    private final Environment environment;

    public JwtService(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    void ensureSecret() {
        if (jwtSecret != null && !jwtSecret.isBlank()
                && jwtSecret.trim().getBytes(StandardCharsets.UTF_8).length >= 32) {
            return;
        }
        if (Arrays.asList(environment.getActiveProfiles()).contains("prod")) {
            throw new IllegalStateException(
                    "fonmap.jwt.secret (FONMAP_JWT_SECRET) en az 32 karakter olarak tanımlanmalıdır (prod profili).");
        }
        byte[] random = new byte[48];
        new SecureRandom().nextBytes(random);
        jwtSecret = Base64.getEncoder().encodeToString(random);
        log.warn("[JwtService] fonmap.jwt.secret tanımlı değil/kısa: bu çalışma için GEÇİCİ rastgele anahtar üretildi.");
    }

    public long getExpirationSeconds() {
        return Math.max(1L, jwtExpirationMs / 1000L);
    }

    public String generateToken(String username, String role) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + jwtExpirationMs);

        String token = Jwts.builder()
                .subject(username)
                .claim("role", role)
                .issuedAt(now)
                .expiration(expiryDate)
                .signWith(getSigningKey())
                .compact();

        log.info("[JwtService] Kullanıcı '{}' (Rol: {}) için yeni JWT token üretildi.", username, role);
        return token;
    }

    /**
     * Token imzasını ve süresini tek seferde doğrular; geçerliyse Claims yükünü döner.
     */
    public Optional<Claims> parseValidClaims(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(getSigningKey())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            return Optional.ofNullable(claims);
        } catch (JwtException | IllegalArgumentException e) {
            log.warn("[JwtService] Geçersiz veya süresi dolmuş JWT token: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public boolean validateToken(String token) {
        return parseValidClaims(token).isPresent();
    }

    public String extractUsername(String token) {
        return extractAllClaims(token).getSubject();
    }

    public String extractRole(String token) {
        Object role = extractAllClaims(token).get("role");
        return role != null ? role.toString() : "ROLE_USER";
    }

    private SecretKey getSigningKey() {
        byte[] keyBytes = jwtSecret.getBytes(StandardCharsets.UTF_8);
        return Keys.hmacShaKeyFor(keyBytes);
    }

    private Claims extractAllClaims(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
