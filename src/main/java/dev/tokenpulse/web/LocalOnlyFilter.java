package dev.tokenpulse.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LocalOnlyFilter extends OncePerRequestFilter {

    public static final String CSRF_HEADER = "X-TokenPulse";

    private static final Set<String> ALLOWED_HOSTS = Set.of("127.0.0.1", "localhost");
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final ObjectMapper objectMapper;

    public LocalOnlyFilter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        int localPort = request.getLocalPort();
        String host = request.getHeader("Host");
        if (!isValidLocalHost(host, localPort)) {
            writeForbidden(response, "FORBIDDEN_HOST", "Host header is not an allowed local address");
            return;
        }

        String origin = request.getHeader("Origin");
        if (origin != null && !isValidLocalOrigin(origin, localPort)) {
            writeForbidden(response, "FORBIDDEN_ORIGIN", "Cross-origin requests are not allowed");
            return;
        }

        String method = request.getMethod();
        if (method != null && WRITE_METHODS.contains(method.toUpperCase(Locale.ROOT))) {
            String csrfHeader = request.getHeader(CSRF_HEADER);
            if (csrfHeader == null || csrfHeader.isBlank()) {
                writeForbidden(response, "MISSING_CSRF_HEADER", "Write requests require the X-TokenPulse header");
                return;
            }
        }

        filterChain.doFilter(request, response);
    }

    static boolean isValidLocalHost(String hostHeader, int expectedPort) {
        if (hostHeader == null || hostHeader.isBlank()) {
            return false;
        }
        String normalized = hostHeader.trim().toLowerCase(Locale.ROOT);
        if (normalized.indexOf('/') >= 0 || normalized.indexOf('@') >= 0 || normalized.indexOf(' ') >= 0) {
            return false;
        }

        int colonIdx = normalized.indexOf(':');
        if (colonIdx < 0) {
            return ALLOWED_HOSTS.contains(normalized) && (expectedPort <= 0 || expectedPort == 80);
        }
        if (normalized.indexOf(':', colonIdx + 1) >= 0) {
            return false;
        }
        String hostPart = normalized.substring(0, colonIdx);
        String portPart = normalized.substring(colonIdx + 1);
        if (!ALLOWED_HOSTS.contains(hostPart)) {
            return false;
        }
        try {
            int port = Integer.parseInt(portPart);
            if (port < 1 || port > 65535) {
                return false;
            }
            return expectedPort <= 0 || port == expectedPort;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    static boolean isValidLocalOrigin(String originHeader, int expectedPort) {
        if (originHeader == null || originHeader.isBlank()) {
            return false;
        }
        String normalized = originHeader.trim().toLowerCase(Locale.ROOT);
        if (!normalized.startsWith("http://")) {
            return false;
        }
        String authority = normalized.substring("http://".length());
        return isValidLocalHost(authority, expectedPort);
    }

    private void writeForbidden(HttpServletResponse response, String code, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        Map<String, Object> body = Map.of("error", Map.of("code", code, "message", message));
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
