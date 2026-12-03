package com.fonmap.api.exception;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(
            Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneId.of("Europe/Istanbul")));

    @Test
    @DisplayName("Bozuk JSON gövdesi HTTP 400 Bad Request dönmeli")
    void handleUnreadableMessage_Returns400() {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/admin/funds");
        ResponseEntity<GlobalExceptionHandler.ApiErrorResponse> res = handler.handleUnreadableMessage(
                new HttpMessageNotReadableException("bad json", mock(HttpInputMessage.class)), req);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().status()).isEqualTo(400);
        assertThat(res.getBody().path()).isEqualTo("/api/v1/admin/funds");
    }

    @Test
    @DisplayName("Eksik multipart file parçası HTTP 400 Bad Request dönmeli")
    void handleMissingPart_Returns400() {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/admin/funds/TTE/upload-report");
        ResponseEntity<GlobalExceptionHandler.ApiErrorResponse> res = handler.handleMissingPart(
                new MissingServletRequestPartException("file"), req);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().message()).contains("file");
    }

    @Test
    @DisplayName("Eksik zorunlu sorgu parametresi HTTP 400 Bad Request dönmeli")
    void handleMissingParam_Returns400() {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/admin/funds/TTE/load-disk-file");
        ResponseEntity<GlobalExceptionHandler.ApiErrorResponse> res = handler.handleMissingParam(
                new MissingServletRequestParameterException("fileName", "String"), req);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().message()).contains("fileName");
    }
}
