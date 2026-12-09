package dev.tokenpulse.api;

import dev.tokenpulse.config.TokenPulseProperties;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public record QueryFilter(
        Instant from,
        Instant to,
        List<String> modules,
        List<String> models,
        List<String> projects,
        SubagentMode subagent
) {

    public static final String UNASSIGNED_PROJECT = "__unassigned__";

    public enum SubagentMode {
        ALL,
        MAIN,
        SUBAGENT
    }

    public static QueryFilter parse(
            String fromRaw,
            String toRaw,
            List<String> modulesRaw,
            List<String> modelsRaw,
            List<String> projectsRaw,
            String subagentRaw) {
        Instant to = toRaw == null || toRaw.isBlank() ? Instant.now() : parseInstant(toRaw, true);
        Instant from = fromRaw == null || fromRaw.isBlank()
                ? to.minus(Duration.ofDays(7))
                : parseInstant(fromRaw, false);

        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("'from' must be strictly before 'to'");
        }

        SubagentMode subagent = parseSubagent(subagentRaw);
        return new QueryFilter(
                from,
                to,
                splitValues(modulesRaw),
                splitValues(modelsRaw),
                splitValues(projectsRaw),
                subagent
        );
    }

    public QueryFilter previousPeriod() {
        Duration span = Duration.between(from, to);
        return new QueryFilter(from.minus(span), from, modules, models, projects, subagent);
    }

    public boolean canUseHourlyAggregate() {
        return subagent == SubagentMode.ALL;
    }

    public String fromIsoBeijing() {
        return OffsetDateTime.ofInstant(from, TokenPulseProperties.BEIJING_ZONE).toString();
    }

    public String toIsoBeijing() {
        return OffsetDateTime.ofInstant(to, TokenPulseProperties.BEIJING_ZONE).toString();
    }

    private static Instant parseInstant(String raw, boolean endOfDayIfDateOnly) {
        String text = raw.trim();
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException ignored) {
            // Try Instant or LocalDate below
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ignored) {
            // Try LocalDate in Beijing Time
        }
        try {
            LocalDate date = LocalDate.parse(text);
            return (endOfDayIfDateOnly ? date.plusDays(1) : date)
                    .atStartOfDay(TokenPulseProperties.BEIJING_ZONE)
                    .toInstant();
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("Invalid ISO-8601 timestamp: " + raw);
        }
    }

    private static SubagentMode parseSubagent(String raw) {
        if (raw == null || raw.isBlank()) {
            return SubagentMode.ALL;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "all" -> SubagentMode.ALL;
            case "main", "false", "primary" -> SubagentMode.MAIN;
            case "subagent", "true", "only" -> SubagentMode.SUBAGENT;
            default -> throw new IllegalArgumentException("Invalid subagent filter: " + raw);
        };
    }

    private static List<String> splitValues(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String item : raw) {
            if (item == null) {
                continue;
            }
            for (String part : item.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    out.add(trimmed);
                }
            }
        }
        return List.copyOf(out);
    }
}
