package com.fonmap.api.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * OpenAPI 3 / Swagger UI yapılandırması ve Bearer JWT güvenlik şeması kaydı.
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI customOpenApi() {
        return new OpenAPI()
                .components(new Components()
                        .addSecuritySchemes("BearerAuth", new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("JWT Bearer token (/api/v1/auth/login üzerinden alınır)")))
                .info(new Info()
                        .title("FONMAP — BIST & TEFAS Fon Portföy Ayrıştırma ve Canlı Değerleme API")
                        .version("1.0.0")
                        .description("KAP portföy dağılım raporlarını ayrıştıran, dinamik ağırlık kaymasıyla canlı fon getirisi tahmin eden ve TEFAS mutabakatı/backtest sunan REST API.")
                        .contact(new Contact().name("Fonmap Geliştirme Ekibi").email("destek@fonmap.com"))
                        .license(new License().name("MIT")))
                .servers(List.of(
                        new Server().url("http://localhost:8080").description("Yerel Geliştirme Sunucusu")
                ));
    }
}
