package dev.tokenpulse.api;

import dev.tokenpulse.store.AggregateRepository;
import dev.tokenpulse.store.AggregateRepository.RequestDetail;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class RequestController {

    private final AggregateRepository aggregateRepository;
    private final RawLineReader rawLineReader;

    public RequestController(AggregateRepository aggregateRepository, RawLineReader rawLineReader) {
        this.aggregateRepository = aggregateRepository;
        this.rawLineReader = rawLineReader;
    }

    @GetMapping("/requests")
    public Map<String, Object> listRequests(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) List<String> modules,
            @RequestParam(required = false) List<String> models,
            @RequestParam(required = false) List<String> projects,
            @RequestParam(required = false) String subagent,
            @RequestParam(defaultValue = "ts") String sort,
            @RequestParam(defaultValue = "desc") String order,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false) String q) throws SQLException {

        QueryFilter filter = QueryFilter.parse(from, to, modules, models, projects, subagent);
        return aggregateRepository.fetchRequests(filter, sort, order, cursor, limit, sessionId, q);
    }

    @GetMapping("/requests/{eventId}")
    public Map<String, Object> getRequest(@PathVariable String eventId) throws SQLException {
        return aggregateRepository.fetchRequestDetail(eventId)
                .map(RequestDetail::body)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Request not found: " + eventId));
    }

    @GetMapping("/requests/{eventId}/raw")
    public Map<String, Object> getRequestRaw(
            @PathVariable String eventId,
            @RequestParam(defaultValue = "false") boolean reveal) throws SQLException, IOException {

        RequestDetail detail = aggregateRepository.fetchRequestDetail(eventId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Request not found: " + eventId));

        String raw = rawLineReader.readLine(
                detail.filePath(),
                detail.fileKind(),
                detail.byteOffset(),
                detail.lineLen(),
                reveal);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("eventId", eventId);
        res.put("file", detail.filePath());
        res.put("lineNo", detail.lineNo());
        res.put("revealed", reveal);
        res.put("raw", raw);
        return res;
    }

    @GetMapping("/sessions")
    public Map<String, Object> listSessions(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) List<String> modules,
            @RequestParam(required = false) List<String> models,
            @RequestParam(required = false) List<String> projects,
            @RequestParam(required = false) String subagent,
            @RequestParam(defaultValue = "lastTs") String sort,
            @RequestParam(defaultValue = "desc") String order,
            @RequestParam(defaultValue = "50") int limit) throws SQLException {

        QueryFilter filter = QueryFilter.parse(from, to, modules, models, projects, subagent);
        List<Map<String, Object>> items = aggregateRepository.fetchSessions(filter, sort, order, limit);
        return Map.of("items", items);
    }

    @GetMapping("/sessions/{module}/{sessionId}")
    public Map<String, Object> getSessionTimeline(
            @PathVariable String module,
            @PathVariable String sessionId) throws SQLException {
        List<Map<String, Object>> items = aggregateRepository.fetchSessionTimeline(module, sessionId);
        return Map.of("module", module, "sessionId", sessionId, "items", items);
    }
}
