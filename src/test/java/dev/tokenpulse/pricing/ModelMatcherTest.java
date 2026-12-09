package dev.tokenpulse.pricing;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ModelMatcherTest {

    @Test
    void matchesExactThenLongestPrefixWildcardCaseInsensitively() {
        PricingRule generic = new PricingRule("claude-*", bd("1"), bd("2"), bd("0.1"), bd("1.2"), null, "manual");
        PricingRule sonnetPrefix = new PricingRule("claude-sonnet-4-6*", bd("3"), bd("15"), bd("0.3"), bd("3.75"), null, "manual");
        PricingRule exact = new PricingRule("claude-sonnet-4-6-20260217", bd("2.5"), bd("12"), bd("0.25"), bd("3.0"), bd("6.0"), "manual");

        ModelMatcher matcher = new ModelMatcher(List.of(generic, sonnetPrefix, exact));

        assertThat(matcher.match("CLAUDE-SONNET-4-6-20260217")).isEqualTo(exact);
        assertThat(matcher.match("claude-sonnet-4-6-latest")).isEqualTo(sonnetPrefix);
        assertThat(matcher.match("claude-haiku-4-5")).isEqualTo(generic);
        assertThat(matcher.match("unknown-model")).isNull();
    }

    @Test
    void computesCostWithSeparate5mAnd1hCacheWritePricesAndFallback() {
        PricingRule with1h = new PricingRule("m1", bd("5"), bd("25"), bd("0.5"), bd("6.25"), bd("10"), "manual");
        // u=1_000_000 ($5) + cr=2_000_000 ($1) + w5m=400_000 ($2.5) + w1h=600_000 ($6) + out=200_000 ($5) = $19.50
        BigDecimal cost = ModelMatcher.computeCostUsd(with1h, 1_000_000, 2_000_000, 1_000_000, 600_000L, 200_000);
        assertThat(cost).isEqualByComparingTo(new BigDecimal("19.50000000"));

        // When cacheWrite1h price is null, 1h writes fall back to cacheWrite5m price ($6.25/M -> $6.25)
        PricingRule fallback = new PricingRule("m2", bd("5"), bd("25"), bd("0.5"), bd("6.25"), null, "manual");
        BigDecimal costFallback = ModelMatcher.computeCostUsd(fallback, 1_000_000, 2_000_000, 1_000_000, 600_000L, 200_000);
        assertThat(costFallback).isEqualByComparingTo(new BigDecimal("17.25000000"));
    }

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }
}
