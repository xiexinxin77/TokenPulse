package dev.tokenpulse.pricing;

import java.math.BigDecimal;

public record PricingRule(
        String match,
        BigDecimal input,
        BigDecimal output,
        BigDecimal cacheRead,
        BigDecimal cacheWrite5m,
        BigDecimal cacheWrite1h,
        String source
) {
}
