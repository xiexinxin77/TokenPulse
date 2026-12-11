package dev.tokenpulse.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.tokenpulse.web.LocalOnlyFilter;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "tokenpulse.open-browser=true",
        "tokenpulse.app.enabled=true",
        "tokenpulse.duckdb.memory-limit=128MB",
        "tokenpulse.duckdb.threads=2",
        "ingest.enabled=false"
})
@AutoConfigureMockMvc
class AppModeIntegrationTest {

    @TempDir
    static Path tempDataDir;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("tokenpulse.data-dir", () -> tempDataDir.toAbsolutePath().toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AppSession session;

    @Test
    void handshakeFileIsWrittenWithTheLaunchToken() throws Exception {
        Path file = tempDataDir.resolve(AppHandshakeFile.FILE_NAME);
        assertThat(file).exists();
        JsonNode json = new ObjectMapper().readTree(Files.readString(file));
        assertThat(json.get("token").asText()).isEqualTo(session.token());
        assertThat(json.get("port").asInt()).isPositive();
        assertThat(json.get("pid").asLong()).isEqualTo(ProcessHandle.current().pid());
    }

    @Test
    void everyRequestNeedsTheToken() throws Exception {
        mockMvc.perform(get("/api/v1/health").header("Host", "127.0.0.1"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("MISSING_APP_TOKEN"));

        mockMvc.perform(get("/api/v1/health").header("Host", "127.0.0.1")
                        .header(AppSession.TOKEN_HEADER, session.token()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/health").header("Host", "127.0.0.1")
                        .cookie(new Cookie(AppSession.TOKEN_COOKIE, session.token())))
                .andExpect(status().isOk());
    }

    @Test
    void foregroundStateCanBeSwitched() throws Exception {
        mockMvc.perform(post("/api/v1/app/state").header("Host", "127.0.0.1")
                        .header(AppSession.TOKEN_HEADER, session.token())
                        .header(LocalOnlyFilter.CSRF_HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"foreground\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appMode").value(true))
                .andExpect(jsonPath("$.foreground").value(false));
        assertThat(session.isForeground()).isFalse();

        mockMvc.perform(post("/api/v1/app/state").header("Host", "127.0.0.1")
                        .header(AppSession.TOKEN_HEADER, session.token())
                        .header(LocalOnlyFilter.CSRF_HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"foreground\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.foreground").value(true));
    }
}
