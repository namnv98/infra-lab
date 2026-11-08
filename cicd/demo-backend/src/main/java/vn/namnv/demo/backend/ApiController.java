package vn.namnv.demo.backend;

import java.net.InetAddress;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import vn.namnv.demo.lib.Greeting;

@RestController
@RequestMapping("/api")
public class ApiController {
    private final String version;
    private final String env;

    public ApiController(@Value("${app.version:dev}") String version, @Value("${app.env:local}") String env) {
        this.version = version;
        this.env = env;
    }

    /** Lời chào sinh bằng demo-lib. */
    @GetMapping("/hello")
    public Map<String, String> hello(@RequestParam(defaultValue = "") String name) {
        return Map.of("message", Greeting.of(name), "service", "demo-backend", "version", version);
    }

    @GetMapping("/info")
    public Map<String, String> info() {
        return Map.of("app", "demo-backend", "version", version, "env", env, "hostname", hostname());
    }

    private static String hostname() {
        try { return InetAddress.getLocalHost().getHostName(); } catch (Exception e) { return "unknown"; }
    }
}
