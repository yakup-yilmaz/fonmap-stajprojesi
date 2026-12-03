package com.fonmap.infrastructure.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * TCMB politika / repo faizi oranını (fonmap.policy.rate) tek merkezden sağlar.
 */
@Component
@ConfigurationProperties(prefix = "fonmap.policy")
@Getter
@Setter
public class PolicyRateProperties {

    public static final BigDecimal DEFAULT_POLICY_RATE = new BigDecimal("0.370000");

    private BigDecimal rate = DEFAULT_POLICY_RATE;

    public PolicyRateProperties() {
    }

    public PolicyRateProperties(BigDecimal rate) {
        this.rate = (rate != null && rate.compareTo(BigDecimal.ZERO) > 0)
                ? rate
                : DEFAULT_POLICY_RATE;
    }

    public BigDecimal getEffectivePolicyRate() {
        return (rate != null && rate.compareTo(BigDecimal.ZERO) > 0)
                ? rate
                : DEFAULT_POLICY_RATE;
    }
}
