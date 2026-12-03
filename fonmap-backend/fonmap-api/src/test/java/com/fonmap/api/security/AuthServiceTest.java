package com.fonmap.api.security;

import com.fonmap.domain.entity.AdminUser;
import com.fonmap.domain.enums.UserRole;
import com.fonmap.infrastructure.repository.AdminUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private AdminUserRepository adminUserRepository;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private JwtService jwtService;

    private AuthService authService;

    @BeforeEach
    void setUp() {
        authService = new AuthService(adminUserRepository, passwordEncoder, jwtService);
    }

    @Test
    @DisplayName("Kullanıcı bulunamadığında zamanlama saldırısına karşı dummy BCrypt çalıştırılıp 401 dönmeli")
    void login_UnknownUser_RunsDummyBcryptAndThrows401() {
        when(adminUserRepository.findByUsername("ghost")).thenReturn(Optional.empty());
        when(passwordEncoder.matches(eq("secret"), anyString())).thenReturn(false);

        assertThatThrownBy(() -> authService.login(new AuthService.LoginRequest("ghost", "secret")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));

        verify(passwordEncoder, times(1)).matches(eq("secret"), anyString());
        verifyNoInteractions(jwtService);
    }

    @Test
    @DisplayName("Kullanıcının rolü null ise ROLE_ADMIN vermek yerine 403 Forbidden (fail-closed) dönmeli")
    void login_NullRole_FailsClosedWith403() {
        AdminUser brokenUser = AdminUser.builder()
                .id(UUID.randomUUID())
                .username("admin")
                .passwordHash("hash")
                .role(null)
                .isActive(true)
                .build();
        when(adminUserRepository.findByUsername("admin")).thenReturn(Optional.of(brokenUser));
        when(passwordEncoder.matches("admin123", "hash")).thenReturn(true);

        assertThatThrownBy(() -> authService.login(new AuthService.LoginRequest("admin", "admin123")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        verifyNoInteractions(jwtService);
    }

    @Test
    @DisplayName("Geçerli kullanıcı adı, şifre ve rol ile 200 ve JWT token üretmeli")
    void login_ValidCredentials_ReturnsToken() {
        AdminUser admin = AdminUser.builder()
                .id(UUID.randomUUID())
                .username("admin")
                .passwordHash("hash")
                .role(UserRole.ROLE_ADMIN)
                .isActive(true)
                .build();
        when(adminUserRepository.findByUsername("admin")).thenReturn(Optional.of(admin));
        when(passwordEncoder.matches("admin123", "hash")).thenReturn(true);
        when(jwtService.generateToken("admin", "ROLE_ADMIN")).thenReturn("jwt-token");

        AuthService.LoginResponse res = authService.login(new AuthService.LoginRequest("admin", "admin123"));

        assertThat(res.accessToken()).isEqualTo("jwt-token");
        assertThat(res.role()).isEqualTo("ROLE_ADMIN");
    }

    @Test
    @DisplayName("Pasif hesapta yanlış şifre verildiğinde 403 yerine BCrypt sonrası 401 dönmeli (hesap taraması engeli)")
    void login_InactiveUserWrongPassword_Returns401AfterBcrypt() {
        AdminUser inactive = AdminUser.builder()
                .id(UUID.randomUUID())
                .username("oldadmin")
                .passwordHash("hash")
                .role(UserRole.ROLE_ADMIN)
                .isActive(false)
                .build();
        when(adminUserRepository.findByUsername("oldadmin")).thenReturn(Optional.of(inactive));
        when(passwordEncoder.matches("wrong", "hash")).thenReturn(false);

        assertThatThrownBy(() -> authService.login(new AuthService.LoginRequest("oldadmin", "wrong")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));

        verify(passwordEncoder, times(1)).matches("wrong", "hash");
    }

    @Test
    @DisplayName("GET /auth/me pasif kullanıcı profilini 403 Forbidden ile reddetmeli")
    void getCurrentUserProfile_InactiveUser_Throws403() {
        AdminUser inactive = AdminUser.builder()
                .id(UUID.randomUUID())
                .username("oldadmin")
                .role(UserRole.ROLE_ADMIN)
                .isActive(false)
                .build();
        when(adminUserRepository.findByUsername("oldadmin")).thenReturn(Optional.of(inactive));

        assertThatThrownBy(() -> authService.getCurrentUserProfile("oldadmin"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    }
}
