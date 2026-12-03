package com.fonmap.api.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/**
 * Uygulama genelinde BIST/TEFAS uyumlu {@code Europe/Istanbul} saat bean'ini sağlar.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock applicationClock() {
        return Clock.system(ZoneId.of("Europe/Istanbul"));
    }
}
