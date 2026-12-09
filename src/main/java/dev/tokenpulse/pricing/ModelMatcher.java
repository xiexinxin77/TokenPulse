package dev.tokenpulse.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Matches model names against pricing rules:
 * 1. Exact match (case-insensitive)
 * 2. Longest prefix wildcard ending with '*'
 * 3. Unpriced (null)
 */
public final class ModelMatcher {

    private static final BigDecimal ONE_MILLION = new BigDecimal("1000000");

    private final Map<String, PricingRule> exactRules;
    private final List<PrefixRule> prefixRules;

    public ModelMatcher(List<PricingRule> rules) {
        Map<String, PricingRule> exact = new HashMap<>();
        List<PrefixRule> prefixes = new ArrayList<>();
        if (rules != null) {
            for (PricingRule rule : rules) {
                if (rule == null || rule.match() == null || rule.match().isBlank()) {
                    continue;
                }
                String key = rule.match().trim().toLowerCase(Locale.ROOT);
                if (key.endsWith("*")) {
                    String prefix = key.substring(0, key.length() - 1);
                    prefixes.add(new PrefixRule(prefix, rule));
                } else {
                    exact.put(key, rule);
                }
            }
        }
        prefixes.sort(Comparator.comparingInt((PrefixRule p) -> p.prefix().length()).reversed());
        this.exactRules = exact;
        this.prefixRules = prefixes;
    }

    public PricingRule match(String model) {
        if (model == null || model.isBlank()) {
            return null;
        }
        String normalized = model.trim().toLowerCase(Locale.ROOT);
        PricingRule exact = exactRules.get(normalized);
        if (exact != null) {
            return exact;
        }
        for (PrefixRule prefixRule : prefixRules) {
            if (normalized.startsWith(prefixRule.prefix())) {
                return prefixRule.rule();
            }
        }
        return null;
    }

    /**
     * Computes USD cost using Section 8 formula:
     * (u * p_in + r * p_cr + w5m * p_cw5m + w1h * p_cw1h + o * p_out) / 1e6.
     * Falls back to cacheWrite5m price when cacheWrite1h price is null.
     */
    public static BigDecimal computeCostUsd(
            PricingRule rule,
            long inputUncached,
            long cacheRead,
            long cacheWrite,
            Long cacheWrite1h,
            long output) {
        BigDecimal pIn = nonNull(rule.input());
        BigDecimal pOut = nonNull(rule.output());
        BigDecimal pCr = nonNull(rule.cacheRead());
        BigDecimal pCw5m = nonNull(rule.cacheWrite5m());
        BigDecimal pCw1h = rule.cacheWrite1h() != null ? rule.cacheWrite1h() : pCw5m;

        long w1h = cacheWrite1h != null && cacheWrite1h > 0L ? Math.min(cacheWrite, cacheWrite1h) : 0L;
        long w5m = Math.max(0L, cacheWrite - w1h);

        BigDecimal totalMicroUsd = BigDecimal.valueOf(inputUncached).multiply(pIn)
                .add(BigDecimal.valueOf(cacheRead).multiply(pCr))
                .add(BigDecimal.valueOf(w5m).multiply(pCw5m))
                .add(BigDecimal.valueOf(w1h).multiply(pCw1h))
                .add(BigDecimal.valueOf(output).multiply(pOut));

        return totalMicroUsd.divide(ONE_MILLION, 8, RoundingMode.HALF_UP);
    }

    private static BigDecimal nonNull(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private record PrefixRule(String prefix, PricingRule rule) {
    }
}
