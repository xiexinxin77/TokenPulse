package dev.tokenpulse.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class SpaForwardController {

    @GetMapping({
            "/",
            "/overview",
            "/requests",
            "/sessions",
            "/sessions/{module}/{sessionId}",
            "/sources",
            "/pricing"
    })
    public String forwardToIndex() {
        return "forward:/index.html";
    }
}
