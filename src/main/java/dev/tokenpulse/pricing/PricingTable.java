package dev.tokenpulse.pricing;

import java.util.List;

public record PricingTable(
        int version,
        List<PricingRule> rules
) {
}
