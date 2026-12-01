package com.example.casc;

import static com.example.casc.TestKit.*;

import com.example.casc.web.WebServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

final class WebLayoutTests {
    private WebLayoutTests() {}

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static HttpResponse<String> get(String url) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> post(String url, String body) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(), BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    static void register() {
        test("web: the layout fits any window width and stays readable in dark mode (stylesheet rules)", () -> {
            try (WebServer server = new WebServer(new WebServer.Config("127.0.0.1", 0, 5_000_000))) {
                server.start();
                String base = "http://127.0.0.1:" + server.port();
                var res = get(base + "/static/css/app.css");
                eq(200, res.statusCode());
                contains(res.headers().firstValue("Content-Type").orElse(""), "text/css");
                String css = res.body();
                // long unbreakable text (rule paths such as databases[0].schemas[0]...) must wrap, not widen the page
                yes(Pattern.compile("th, td \\{[^}]*overflow-wrap: anywhere").matcher(css).find(), "table cells wrap long paths");
                // very narrow windows and high zoom: a wide table scrolls inside itself
                contains(css, "@media (max-width: 720px)");
                contains(css, "table { display: block; overflow-x: auto; }");
                // text on the accent colour must be readable in BOTH themes: the dark theme has a pale accent
                contains(css, "--on-accent: #ffffff");
                contains(css, "--on-accent: #0b1220");
                yes(!Pattern.compile("(background: var\\(--accent\\);[^}]*color: #fff)").matcher(css).find(), "no white text on the accent colour");
                contains(css, "td.rule { white-space: nowrap;");
                // the findings tables mark their rule-code cells
                var v = post(base + "/validate", "manifest=%7B%22datasets%22%3A%5B%5D%7D&format=json");
                eq(200, v.statusCode());
                contains(v.body(), "<td class=\"rule\"><code>");
                // the browser wizard is gone
                eq(404, get(base + "/wizard").statusCode());
                yes(!get(base + "/").body().contains("/wizard"), "no wizard links on the home page");
            }
        });
    }
}
