package com.fonmap.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fonmap.api.dto.admin.AdminFundDtos.CreateFundRequest;
import com.fonmap.api.dto.admin.AdminFundDtos.UpdateFundRequest;
import com.fonmap.api.exception.GlobalExceptionHandler;
import com.fonmap.application.service.fund.FundManagementService;
import com.fonmap.application.service.pdf.PdfImportService;
import com.fonmap.domain.entity.Fund;
import com.fonmap.infrastructure.client.kap.KapClient;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class AdminFundControllerTest {

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @Mock
    private FundRepository fundRepository;
    @Mock
    private FundSnapshotRepository fundSnapshotRepository;
    @Mock
    private TefasClient tefasClient;
    @Mock
    private KapClient kapClient;
    @Mock
    private PdfImportService pdfImportService;
    @Mock
    private FundManagementService fundManagementService;
    @Spy
    private Clock clock = Clock.system(ZoneId.of("Europe/Istanbul"));

    @InjectMocks
    private AdminFundController adminFundController;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        mockMvc = MockMvcBuilders.standaloneSetup(adminFundController)
                .setControllerAdvice(new GlobalExceptionHandler(clock))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();
    }

    @Test
    @DisplayName("PUT /funds/{code} - Geçerli güncelleme 200 OK dönmeli")
    void testUpdateFund_Success() throws Exception {
        Fund existing = Fund.builder()
                .id(UUID.randomUUID())
                .code("THF")
                .title("Eski Başlık")
                .manager("Eski Yönetici")
                .annualFeeRatio(new BigDecimal("0.0200"))
                .isActive(true)
                .displayOrder(1)
                .build();

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(existing));
        when(fundRepository.save(any(Fund.class))).thenAnswer(inv -> inv.getArgument(0));

        UpdateFundRequest request = new UpdateFundRequest("Yeni Başlık", "Yeni Yönetici A.Ş.",
                new BigDecimal("0.0250"), true, 5);

        mockMvc.perform(put("/api/v1/admin/funds/THF")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("THF"))
                .andExpect(jsonPath("$.title").value("Yeni Başlık"))
                .andExpect(jsonPath("$.annualFeeRatio").value(0.0250));

        verify(fundRepository).save(existing);
    }

    @Test
    @DisplayName("PUT /funds/{code} - 1'den büyük gider oranı @Valid ile HTTP 400 dönmeli")
    void testUpdateFund_InvalidFeeRatio_Returns400() throws Exception {
        UpdateFundRequest invalid = new UpdateFundRequest(null, null, new BigDecimal("1.5000"), null, null);

        mockMvc.perform(put("/api/v1/admin/funds/THF")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        verify(fundRepository, never()).save(any());
    }

    @Test
    @DisplayName("POST /funds - Boş fon kodu @Valid ile HTTP 400 dönmeli")
    void testCreateFund_BlankCode_Returns400() throws Exception {
        CreateFundRequest invalid = new CreateFundRequest("", "Test", "Test", new BigDecimal("0.02"), 1, false);

        mockMvc.perform(post("/api/v1/admin/funds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    @DisplayName("DELETE /funds/{code} - Varsayılan mode=soft ile softDelete çağrılmalı")
    void testDeleteFund_SoftDelete() throws Exception {
        LocalDateTime deletedAt = LocalDateTime.of(2026, 11, 26, 18, 30);
        when(fundManagementService.softDelete(eq("TTE"), eq("admin"), any()))
                .thenReturn(new FundManagementService.FundActionResult("TTE", "soft", false, deletedAt, "Arşivlendi."));

        mockMvc.perform(delete("/api/v1/admin/funds/TTE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.mode").value("soft"));

        verify(fundManagementService).softDelete(eq("TTE"), eq("admin"), any());
    }

    @Test
    @DisplayName("DELETE /funds/{code}?mode=hard - hardDelete çağrılmalı")
    void testDeleteFund_HardDelete() throws Exception {
        when(fundManagementService.hardDelete(eq("TTE"), eq("admin"), any()))
                .thenReturn(new FundManagementService.FundActionResult("TTE", "hard", false, LocalDateTime.now(), "Silindi."));

        mockMvc.perform(delete("/api/v1/admin/funds/TTE?mode=hard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("hard"));

        verify(fundManagementService).hardDelete(eq("TTE"), eq("admin"), any());
    }

    @Test
    @DisplayName("DELETE /funds/{code}?mode=invalid - HTTP 400 dönmeli")
    void testDeleteFund_InvalidMode_Returns400() throws Exception {
        mockMvc.perform(delete("/api/v1/admin/funds/TTE?mode=invalid"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(fundManagementService);
    }

    @Test
    @DisplayName("POST /funds/{code}/restore - Arşivlenmiş fonu geri yüklemeli")
    void testRestoreFund_Success() throws Exception {
        when(fundManagementService.restore(eq("TTE"), eq("admin"), any()))
                .thenReturn(new FundManagementService.FundActionResult("TTE", "restore", false, null, "Geri yüklendi."));

        mockMvc.perform(post("/api/v1/admin/funds/TTE/restore"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.fundCode").value("TTE"));
    }

    @Test
    @DisplayName("GET /funds?includeDeleted=true - N+1 olmadan tek toplu snapshot sorgusu kullanmalı")
    void testGetAdminFunds_UsesBatchSnapshotQuery() throws Exception {
        Fund active = Fund.builder().id(UUID.randomUUID()).code("TTE").title("Aktif Fon").manager("İş Portföy")
                .annualFeeRatio(new BigDecimal("0.02")).isActive(true).displayOrder(1).build();
        Fund archived = Fund.builder().id(UUID.randomUUID()).code("KHA").title("Arşiv Fon").manager("Pardus")
                .annualFeeRatio(new BigDecimal("0.02")).isActive(false).displayOrder(2)
                .deletedAt(LocalDateTime.of(2026, 11, 25, 10, 0)).deletedBy("admin").build();

        when(fundRepository.findAllOrderedIncludingDeleted()).thenReturn(List.of(active, archived));
        when(fundSnapshotRepository.findLatestSnapshotsForAllFundsIncludingDeleted()).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/admin/funds?includeDeleted=true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].code").value("TTE"))
                .andExpect(jsonPath("$[1].deletedBy").value("admin"));

        verify(fundSnapshotRepository, times(1)).findLatestSnapshotsForAllFundsIncludingDeleted();
        verify(fundSnapshotRepository, never()).findLatestByFundCodeIncludingDeleted(anyString(), any());
    }

    @Test
    @DisplayName("POST /funds - Arşivlenmiş kod tekrar eklenmeye çalışılırsa 409 Conflict dönmeli")
    void testCreateFund_WhenArchivedCodeExists_Returns409() throws Exception {
        Fund archived = Fund.builder().id(UUID.randomUUID()).code("TTE").isActive(false)
                .deletedAt(LocalDateTime.of(2026, 11, 25, 10, 0)).build();
        when(fundRepository.findByCodeIncludingDeleted("TTE")).thenReturn(Optional.of(archived));

        CreateFundRequest req = new CreateFundRequest("TTE", "Teknoloji Fonu", "İş Portföy",
                new BigDecimal("0.02"), 1, false);

        mockMvc.perform(post("/api/v1/admin/funds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isConflict());
    }
}
