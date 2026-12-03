package com.fonmap.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.TimeZone;

/**
 * Fonmap çok modüllü Spring Boot uygulamasının giriş noktası.
 * Tüm modüllerdeki bileşen, JPA entity ve repository taramasını etkinleştirir ve
 * BIST/TEFAS uyumu için varsayılan JVM saat dilimini {@code Europe/Istanbul} olarak sabitler.
 */
@SpringBootApplication(scanBasePackages = "com.fonmap")
@EntityScan(basePackages = "com.fonmap.domain.entity")
@EnableJpaRepositories(basePackages = "com.fonmap.infrastructure.repository")
@EnableScheduling
@EnableAsync
public class FonmapApiApplication {

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Istanbul"));
        SpringApplication.run(FonmapApiApplication.class, args);
    }
}
