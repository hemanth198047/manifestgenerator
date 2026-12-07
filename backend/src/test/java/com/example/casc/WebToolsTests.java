package com.example.casc;

import static com.example.casc.TestKit.*;

import com.example.casc.web.WebServer;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The web pages that give every command-line feature a browser equivalent. */
final class WebToolsTests {
    private WebToolsTests() {}

    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    private static WebServer server() throws Exception {
        WebServer s = new WebServer(new WebServer.Config("127.0.0.1", 0, 5_000_000));
        s.start();
        return s;
    }

    private static HttpResponse<String> get(WebServer s, String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + s.port() + path)).GET().build(), BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> post(WebServer s, String path, String... kv) throws Exception {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < kv.length; i += 2) {
            if (b.length() > 0) {
                b.append('&');
            }
            b.append(URLEncoder.encode(kv[i], StandardCharsets.UTF_8)).append('=').append(URLEncoder.encode(kv[i + 1], StandardCharsets.UTF_8));
        }
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + s.port() + path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(BodyPublishers.ofString(b.toString(), StandardCharsets.UTF_8)).build(), BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<byte[]> getBytes(WebServer s, String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + s.port() + path)).GET().build(), BodyHandlers.ofByteArray());
    }

    private static final String SAMPLE = "{\"a\":1,\"tables\":[{\"physicalName\":\"orders\",\"n\":1},{\"physicalName\":\"items\",\"n\":2}]}";

    static void register() {
        test("web tools: every page opens and the navigation links to them", () -> {
            try (WebServer s = server()) {
                for (String p : new String[] {"/json", "/compare", "/datasets", "/explain", "/tools", "/about"}) {
                    eq(200, get(s, p).statusCode());
                }
                String home = get(s, "/").body();
                for (String p : new String[] {"/datasets", "/json", "/compare", "/explain", "/tools", "/about"}) {
                    contains(home, "href=\"" + p + "\"");
                }
                eq(303, get(s, "/datasets/combine").statusCode());
                eq(404, get(s, "/result/nothing").statusCode());
            }
        });

        test("web tools: the about page maps every CLI command to a page", () -> {
            try (WebServer s = server()) {
                String body = get(s, "/about").body();
                for (String c : new String[] {"ingest", "combine", "validate", "export", "explain", "json", "compare", "tools, tool", "capabilities, version, help", "web", "mcp"}) {
                    contains(body, c);
                }
            }
        });

        test("web tools: json runs the real command (get, stats, find, merge, csv) and offers a download", () -> {
            try (WebServer s = server()) {
                HttpResponse<String> r = post(s, "/json", "op", "get", "t1", SAMPLE, "path", "tables[?physicalName=orders]");
                eq(200, r.statusCode());
                contains(r.body(), "Done (exit code 0)");
                contains(r.body(), "orders");
                Matcher m = Pattern.compile("/result/([0-9a-f]+)\\?download=1").matcher(r.body());
                yes(m.find(), "a download link");
                HttpResponse<byte[]> d = getBytes(s, "/result/" + m.group(1) + "?download=1");
                eq(200, d.statusCode());
                contains(d.headers().firstValue("Content-Disposition").orElse(""), "attachment");
                contains(new String(d.body(), StandardCharsets.UTF_8), "orders");
                contains(post(s, "/json", "op", "stats", "t1", SAMPLE).body(), "Done (exit code 0)");
                contains(post(s, "/json", "op", "find", "t1", SAMPLE, "text", "items").body(), "items");
                contains(post(s, "/json", "op", "merge", "t1", "{\"x\":1}", "t2", "{\"y\":2}").body(), "&quot;y&quot;");
                contains(post(s, "/json", "op", "csv", "t1", SAMPLE, "path", "tables").body(), "physicalName");
            }
        });

        test("web tools: json refuses a broken or missing input and an option value that looks like another option", () -> {
            try (WebServer s = server()) {
                String broken = post(s, "/json", "op", "validate", "t1", "{\"a\":").body();
                contains(broken, "banner-error");
                contains(broken, "Messages:");
                eq(400, post(s, "/json", "op", "get", "t1", SAMPLE).statusCode());
                eq(400, post(s, "/json", "op", "get", "t1", SAMPLE, "path", "--output").statusCode());
                eq(400, post(s, "/json", "op", "find", "t1", SAMPLE, "text", "--input").statusCode());
                eq(400, post(s, "/json", "op", "merge", "t1", SAMPLE).statusCode());
                eq(400, post(s, "/json", "op", "find", "t1", SAMPLE, "text", "a", "max", "1;2").statusCode());
            }
        });

        test("web tools: compare gives the counts, an inline HTML report with its own restrictive policy, and a JSON report", () -> {
            try (WebServer s = server()) {
                HttpResponse<String> r = post(s, "/compare", "t1", SAMPLE, "n1", "base", "t2", SAMPLE.replace("\"n\":2", "\"n\":3"), "n2", "new",
                        "path", "tables", "key", "physicalName");
                eq(200, r.statusCode());
                contains(r.body(), "Done (exit code 0)");
                Matcher m = Pattern.compile("href=\"/result/([0-9a-f]+)\" target=\"_blank\"").matcher(r.body());
                yes(m.find(), "an inline report link");
                HttpResponse<String> report = get(s, "/result/" + m.group(1));
                eq(200, report.statusCode());
                contains(report.headers().firstValue("Content-Type").orElse(""), "text/html");
                contains(report.headers().firstValue("Content-Security-Policy").orElse(""), "sandbox");
                contains(report.headers().firstValue("Content-Security-Policy").orElse(""), "default-src 'none'");
                yes(report.headers().firstValue("Content-Disposition").isEmpty(), "inline");
                contains(get(s, "/result/" + m.group(1) + "?download=1").headers().firstValue("Content-Disposition").orElse(""), "attachment");
                contains(r.body(), "comparison-report.json".substring(0, 0) + "JSON report");
                // other pages keep the strict default policy
                eq("default-src 'self'", get(s, "/json").headers().firstValue("Content-Security-Policy").orElse(""));
                eq(400, post(s, "/compare", "t1", SAMPLE).statusCode());
            }
        });

        test("web tools: datasets produce one manifest per table in a ZIP and a combined file, and combine merges them", () -> {
            try (WebServer s = server()) {
                String ddl = "CREATE TABLE trade.orders (id INT, amount DECIMAL(10,2));\nCREATE TABLE trade.items (id INT, name VARCHAR(20));\n";
                HttpResponse<String> r = post(s, "/datasets", "kind", "sql", "source", ddl, "list", "orders\nitems", "domain", "Trading", "boundary", "Internal", "out", "both");
                eq(200, r.statusCode());
                contains(r.body(), "dataset manifest(s)");
                contains(r.body(), "a2.dbo.orders");
                contains(r.body(), "datasets-combined.json".substring(0, 0) + "combined manifest");
                Matcher m = Pattern.compile("/result/([0-9a-f]+)\\?download=1\">Download ZIP").matcher(r.body());
                yes(m.find(), "a ZIP link");
                HttpResponse<byte[]> zip = getBytes(s, "/result/" + m.group(1) + "?download=1");
                eq(200, zip.statusCode());
                eq('P', (char) zip.body()[0]);
                eq('K', (char) zip.body()[1]);
                eq(400, post(s, "/datasets", "kind", "sql", "source", ddl).statusCode());
                eq(400, post(s, "/datasets", "kind", "sql", "source", ddl, "list", "orders", "domain", "--x").statusCode());
                eq(400, post(s, "/datasets/combine").statusCode());
            }
        });

        test("web tools: explain lists every code and shows one; tools lists the contracts and runs one", () -> {
            try (WebServer s = server()) {
                String list = get(s, "/explain").body();
                contains(list, "href=\"/explain?code=UNKNOWN_FIELD\"");
                contains(get(s, "/explain?code=UNKNOWN_FIELD").body(), "UNKNOWN_FIELD");
                contains(get(s, "/explain?code=NO_SUCH_CODE").body(), "Unknown finding code");
                eq(400, get(s, "/explain?code=a%20b;rm").statusCode());
                String tools = get(s, "/tools").body();
                contains(tools, "validate_manifest_payload");
                HttpResponse<String> r = post(s, "/tools", "tool", "validate_manifest_payload", "request", "{\"manifest\":{}}");
                eq(200, r.statusCode());
                contains(r.body(), "exit code");
                eq(400, post(s, "/tools", "tool", "../../etc/passwd", "request", "{}").statusCode());
            }
        });

        test("web tools: cross-origin posts are rejected", () -> {
            try (WebServer s = server()) {
                HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + s.port() + "/json")).header("Origin", "http://evil.example")
                        .header("Content-Type", "application/x-www-form-urlencoded").POST(BodyPublishers.ofString("op=validate&t1=%7B%7D")).build(), BodyHandlers.ofString());
                eq(403, r.statusCode());
            }
        });
    }
}
