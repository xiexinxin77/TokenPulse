package dev.tokenpulse.app;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Endpoints for the native shell: report and switch foreground / background state.
 */
@RestController
@RequestMapping("/api/v1/app")
public class AppController {

    private final AppSession session;

    public AppController(AppSession session) {
        this.session = session;
    }

    @GetMapping("/state")
    public Map<String, Object> state() {
        Runtime rt = Runtime.getRuntime();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appMode", session.isEnabled());
        body.put("foreground", session.isForeground());
        body.put("pid", ProcessHandle.current().pid());
        body.put("heapUsedBytes", rt.totalMemory() - rt.freeMemory());
        body.put("heapCommittedBytes", rt.totalMemory());
        body.put("heapMaxBytes", rt.maxMemory());
        return body;
    }

    @PostMapping("/state")
    public Map<String, Object> update(@RequestBody StateRequest request) {
        if (request != null && request.foreground() != null) {
            session.setForeground(request.foreground());
        }
        return state();
    }

    public record StateRequest(Boolean foreground) {
    }
}
