package com.example.casc;

import static com.example.casc.TestKit.*;

import com.example.casc.json.Json;
import com.example.casc.web.WebServer;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class WizardWebTests {
    private WizardWebTests() {}

    /** A browser stand-in: its own cookie jar, follows redirects. */
    private static final class Browser {
        final String base;
        final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager()).followRedirects(HttpClient.Redirect.NORMAL).build();

        Browser(String base) {
            this.base = base;
        }

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(), BodyHandlers.ofString(StandardCharsets.UTF_8));
        }

        HttpResponse<String> post(String path, String csrf, String... kv) throws Exception {
            return postRaw(path, form(csrf, kv));
        }

        HttpResponse<String> postRaw(String path, String body) throws Exception {
            return http.send(HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(), BodyHandlers.ofString(StandardCharsets.UTF_8));
        }

        String csrf(String path) throws Exception {
            Matcher m = Pattern.compile("name=\"csrf\" value=\"([^\"]+)\"").matcher(get(path).body());
            if (!m.find()) {
                throw new AssertionError("no csrf token on " + path);
            }
            return m.group(1);
        }
    }

    static String form(String csrf, String... kv) {
        StringBuilder b = new StringBuilder();
        if (csrf != null) {
            b.append("csrf=").append(URLEncoder.encode(csrf, StandardCharsets.UTF_8));
        }
        for (int i = 0; i < kv.length; i += 2) {
            if (b.length() > 0) {
                b.append('&');
            }
            b.append(URLEncoder.encode(kv[i], StandardCharsets.UTF_8)).append('=').append(URLEncoder.encode(kv[i + 1], StandardCharsets.UTF_8));
        }
        return b.toString();
    }

    private static String unescape(String s) {
        return s.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    private static Map<Integer, String> keys(String html) {
        Map<Integer, String> out = new LinkedHashMap<>();
        Matcher m = Pattern.compile("name=\"k(\\d+)\" value=\"([^\"]*)\"").matcher(html);
        while (m.find()) {
            out.put(Integer.parseInt(m.group(1)), unescape(m.group(2)));
        }
        return out;
    }

    private static String preview(String html) {
        Matcher m = Pattern.compile("<pre id=\"previewText\">(.*?)</pre>", Pattern.DOTALL).matcher(html);
        if (!m.find()) {
            throw new AssertionError("no preview");
        }
        return unescape(m.group(1));
    }

    private static String sample(String n) throws Exception {
        return resource("/static/samples/" + n);
    }

    private static WebServer server() throws Exception {
        WebServer s = new WebServer(new WebServer.Config("127.0.0.1", 0, 5_000_000));
        s.start();
        return s;
    }

    private static void sources(Browser b, String csrf) throws Exception {
        HttpResponse<String> r = b.post("/wizard/1", csrf, "name", "schema.sql", "text", sample("sample-schema.sql"),
                "name", "notes.md", "text", sample("sample-notes.md"), "name", "api.json", "text", sample("sample-openapi.json"),
                "hasHeader", "true", "dialect", "auto", "delimiter", "auto", "mode", "auto");
        eq(200, r.statusCode());
        contains(r.body(), "Sources saved and inspected");
        contains(r.body(), "trade.orders");
    }

    static void register() {
        test("web: when the first port is taken the server takes the next free one; a port of 0 is not scanned", () -> {
            try (java.net.ServerSocket busy = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
                int taken = busy.getLocalPort();
                try (WebServer s = WebServer.bindFrom(new WebServer.Config("127.0.0.1", taken, 5_000_000), 50)) {
                    s.start();
                    yes(s.port() > taken && s.port() <= taken + 50, "moved on from " + taken + " to " + s.port());
                    eq(200, new Browser("http://127.0.0.1:" + s.port()).get("/health").statusCode());
                }
                try (WebServer any = WebServer.bindFrom(new WebServer.Config("127.0.0.1", 0, 5_000_000), 50)) {
                    yes(any.port() > 0, "the system chose a port");
                }
                boolean refused = false;
                try (WebServer none = WebServer.bindFrom(new WebServer.Config("127.0.0.1", taken, 5_000_000), 1)) {
                    none.start();
                } catch (java.net.BindException e) {
                    refused = true;
                }
                yes(refused, "with one attempt a taken port is an error");
            }
        });

        test("wizard: tables used by procedures but not defined are listed, definitions can be added in step 1, and the tables then go on like any other", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                String proc = "CREATE PROCEDURE trade.load_summary() BEGIN INSERT INTO trade.summary SELECT id FROM trade.orders; END;\n";
                String page = b.post("/wizard/1", csrf, "name", "p.sql", "text", proc, "hasHeader", "true", "dialect", "auto", "delimiter", "auto", "mode", "auto").body();
                contains(page, "Tables and views used by procedures but not defined (2)");
                contains(page, "Add the missing table and view definitions");
                yes(!b.get("/wizard/3").body().contains("<td>trade.orders"), "an undefined table is not a row of step 3");
                contains(page, "name=\"def.0\"");
                contains(page, "name=\"def.1\"");
                contains(b.postRaw("/wizard/1/definitions", form(csrf, "defText", "")).body(), "Give the definition of at least one table");
                // one table at a time, as a plain list of columns
                String after = b.post("/wizard/1/definitions", csrf, "defTable.0", "trade.orders", "def.0", "id INT\nqty DECIMAL(10,2)\n").body();
                contains(after, "Definitions read: trade.orders.sql");
                contains(after, "1 table(s) or view(s) used by procedures are still not defined: trade.summary");
                contains(after, "Tables and views used by procedures but not defined (1)");
                contains(b.get("/wizard/3").body(), "trade.orders");
                // the second one as a CREATE statement; a name that is no longer missing is ignored
                String done = b.post("/wizard/1/definitions", csrf, "defTable.0", "trade.summary", "def.0", "CREATE TABLE trade.summary (id INT)").body();
                contains(done, "Every table and view used by the procedures is now defined");
                yes(!done.contains("Add the missing table and view definitions"), "the form goes away once nothing is missing");
                contains(b.get("/wizard/3").body(), "trade.summary");
                eq(405, b.get("/wizard/1/definitions").statusCode());
                eq(403, new Browser("http://127.0.0.1:" + server.port()).postRaw("/wizard/1/definitions", form("bad", "defText", "x")).statusCode());
            }
        });

        test("wizard: step 3 with only views and procedures says what was found and what to add instead of asking for sources", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                String ddl = "CREATE VIEW dbo.v_open AS SELECT id FROM dbo.orders;\n"
                        + "CREATE PROCEDURE dbo.report() AS BEGIN SELECT id FROM dbo.v_open; END;\n";
                b.post("/wizard/1", csrf, "name", "p.sql", "text", ddl, "hasHeader", "true", "dialect", "auto", "delimiter", "auto", "mode", "auto");
                String p3 = b.get("/wizard/3").body();
                contains(p3, "The sources were read, but they contain no tables or interfaces to classify");
                contains(p3, "1 view(s) were found");
                contains(p3, "<code>dbo.orders</code>");
                yes(!p3.contains("Add sources in"), "not just a request for sources");
                String scripted = "/****** Object:  Table [dbo].[Orders] ******/\nSET ANSI_NULLS ON\nGO\n-- the orders\nCREATE TABLE [dbo].[Orders](\n [Id] [int] IDENTITY(1,1) NOT NULL,\n [Qty] [int] NULL,\n CONSTRAINT [PK_Orders] PRIMARY KEY CLUSTERED ([Id] ASC)\n) ON [PRIMARY]\nGO";
                String ok = b.post("/wizard/1/definitions", csrf, "defTable.0", "dbo.orders", "def.0", scripted).body();
                yes(!ok.contains("could be read from"), "a scripted definition is read");
                contains(ok, "Every table and view used by the procedures is now defined");
                String after = b.get("/wizard/3").body();
                contains(after, "dbo.Orders");
                contains(after, "Views (not included in this release)");
                contains(after, "dbo.v_open");
                contains(after, "dbo.orders (table)");
                String bad = b.post("/wizard/1/definitions", csrf, "defText", "CREATE TABLE ((( broken", "defName", "bad.sql").body();
                contains(bad, "No table or view could be read from bad.sql");
                String none = new Browser("http://127.0.0.1:" + server.port()).get("/wizard/3").body();
                contains(none, "No sources have been read yet");
            }
        });

        test("wizard: stored procedures are offered in step 4, become transformations only when ticked, and an old manifest is carried from step 1", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                String ddl = "CREATE TABLE trade.orders (id INT, qty INT);\nCREATE TABLE trade.summary (id INT);\n"
                        + "CREATE PROCEDURE trade.load_summary() BEGIN INSERT INTO trade.summary SELECT id FROM trade.orders; END;\n";
                contains(b.post("/wizard/1", csrf, "name", "s.sql", "text", ddl, "hasHeader", "true", "dialect", "auto", "delimiter", "auto", "mode", "auto").body(),
                        "Sources saved and inspected");
                String p4 = b.get("/wizard/4").body();
                contains(p4, "1 stored procedure(s), function(s) or trigger(s) found");
                contains(p4, "Reads: trade.orders");
                contains(p4, "Writes: trade.summary");
                yes(!p4.contains("name=\"xn0\" value=\"trade.load_summary\""), "not a transformation before it is ticked");
                HttpResponse<String> r = b.post("/wizard/4", csrf, "ne", "0", "npr", "1", "pr0", "on", "prn0", "trade.load_summary");
                contains(r.body(), "Governance definitions saved");
                contains(b.get("/wizard/4").body(), "trade.load_summary");
                yes(!b.get("/wizard/4").body().contains("found in your SQL"), "a ticked procedure is no longer offered");
                // an old manifest: pasted in step 1, shown on the trace page
                String old = "{\"logicalServices\":[{\"name\":\"TradeService\",\"isDeployedOnPrem\":true}],\"databases\":[]}";
                HttpResponse<String> s1 = b.post("/wizard/1", csrf, "name", "s.sql", "text", ddl, "hasHeader", "true", "dialect", "auto", "delimiter", "auto",
                        "mode", "auto", "baselineName", "old.json", "baselineText", old);
                contains(s1.body(), "old.json");
                contains(b.get("/wizard/2").body(), "TradeService");
                String trace = b.get("/wizard/trace").body();
                contains(trace, "old.json");
                yes(!trace.contains(" style=\""), "no inline styles");
                contains(b.post("/wizard/1", csrf, "name", "s.sql", "text", ddl, "hasHeader", "true", "baselineClear", "on").body(), "Sources saved and inspected");
                yes(!b.get("/wizard/trace").body().contains("Earlier manifest"), "removed again");
            }
        });

        test("wizard: Save and continue saves first and then moves on; an invalid target is ignored; errors keep you on the page", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                sources(b, csrf);
                String s2 = b.get("/wizard/2").body();
                contains(s2, "name=\"next\" value=\"/wizard/3\"");
                contains(s2, "data-save=\"1\"");
                HttpResponse<String> r = b.post("/wizard/2", csrf, "eonId", "EON-1", "systemName", "Sys", "dbName", "DB1", "dbType", "Oracle",
                        "defaultSchema", "trade", "svcRows", "1", "svcName0", "SvcA", "svcPrem0", "true", "next", "/wizard/3");
                contains(r.body(), "Step 3");
                contains(r.body(), "System configuration saved");
                contains(b.get("/wizard/2").body(), "SvcA");
                HttpResponse<String> bad = b.post("/wizard/2", csrf, "eonId", "EON-1", "svcRows", "1", "svcName0", "SvcA", "next", "https://evil.example/");
                contains(bad.body(), "Step 2");
                HttpResponse<String> bad2 = b.post("/wizard/2", csrf, "eonId", "EON-1", "svcRows", "1", "svcName0", "SvcA", "next", "/wizard/99");
                contains(bad2.body(), "Step 2");
                String js = b.get("/static/js/app.js").body();
                contains(js, "form[data-save]");
                contains(js, ".wizard-steps a");
            }
        });

        test("wizard: step 4 has the fill-defaults button at the top, saves first, and shows the result under every table", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                sources(b, csrf);
                String page = b.get("/wizard/4").body();
                int button = page.indexOf("Fill defaults for every column of every included");
                yes(button > 0, "button present");
                yes(button < page.indexOf("Logical data elements"), "button comes before the definitions");
                yes(page.indexOf("Filled in: descriptions") > 0 && page.indexOf("Filled in: descriptions") < page.indexOf("Logical data elements"),
                        "the tables with their progress come before the definitions");
                contains(page, "descriptions 0 of");
                HttpResponse<String> r = b.post("/wizard/4", csrf, "bulk", "defaults", "ne", "1", "en0", "My Element", "ed0", "kept");
                contains(r.body(), "Governance definitions saved. Defaults were filled in for");
                contains(r.body(), "My Element");
                yes(!r.body().contains("sensitive-data decisions 0 of 3"), "sensitive-data decisions were filled in");
                yes(r.body().indexOf("sensitive-data decisions") < r.body().indexOf("Logical data elements"), "progress is above the definitions");
                String asset = r.body().replaceAll("(?s).*href=\"(/wizard/4/asset\\?k=[^\"]+)\".*", "$1").replace("&amp;", "&");
                String ap = b.get(asset).body();
                yes(ap.indexOf("Fill defaults for every") < ap.indexOf("<table"), "the per-table button is above the table too");
                contains(ap, "Save and back to step 4");
            }
        });

        test("wizard: the trace page draws the flow, marks every value by origin and is linked from step 5", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                sources(b, csrf);
                var res = b.get("/wizard/trace");
                eq(200, res.statusCode());
                String html = res.body();
                contains(html, "How your manifest was built");
                contains(html, "class=\"trace-flow\"");
                contains(html, "chip o-source");
                contains(html, "chip o-none");
                contains(html, "Left out of the manifest");
                contains(html, "databases[0].schemas[0].tables[0].columns[0]");
                yes(!html.contains(" style=\""), "no inline styles (the page policy forbids them)");
                eq("default-src 'self'", res.headers().firstValue("Content-Security-Policy").orElse(""));
                contains(b.get("/wizard/5").body(), "href=\"/wizard/trace\"");
                contains(b.get("/wizard/trace?gaps=1").body(), "How your manifest was built");
                eq(405, b.postRaw("/wizard/trace", form(csrf)).statusCode());
            }
        });

        test("wizard: the layout fits any window width and stays readable in dark mode (stylesheet rules)", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                var res = b.get("/static/css/app.css");
                eq(200, res.statusCode());
                contains(res.headers().firstValue("Content-Type").orElse(""), "text/css");
                String css = res.body();
                // long unbreakable text (rule paths such as databases[0].schemas[0]...) must wrap, not widen the page
                yes(Pattern.compile("th, td \\{[^}]*overflow-wrap: anywhere").matcher(css).find(), "table cells wrap long paths");
                // very narrow windows and high zoom: a wide table scrolls inside itself
                yes(Pattern.compile("@media \\(max-width: 7\\d\\d px\\)|@media \\(max-width: 720px\\)").matcher(css).find(), "narrow-window rule");
                contains(css, "table { display: block; overflow-x: auto; }");
                // text on the accent colour must be readable in BOTH themes: the dark theme has a pale accent
                contains(css, "--on-accent: #ffffff");
                contains(css, "--on-accent: #0b1220");
                yes(!Pattern.compile("(background: var\\(--accent\\);[^}]*color: #fff)").matcher(css).find(), "no white text on the accent colour");
                contains(css, ".wizard-steps li.current a { background: var(--accent); color: var(--on-accent); }");
                contains(css, "td.rule { white-space: nowrap;");
                // the findings tables mark their rule-code cells
                Browser w = new Browser("http://127.0.0.1:" + server.port());
                String csrf = w.csrf("/wizard/1");
                w.post("/wizard/1", csrf, "name", "t.sql", "text", "CREATE TABLE s.t (a INT);");
                contains(w.get("/wizard/5").body(), "<td class=\"rule\"><code>");
            }
        });

        test("wizard: a full run through the five steps", () -> {
            try (WebServer server = server()) {
                String base = "http://127.0.0.1:" + server.port();
                // cookie attributes on the first visit
                HttpClient plain = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
                HttpResponse<String> first = plain.send(HttpRequest.newBuilder(URI.create(base + "/wizard")).GET().build(), BodyHandlers.ofString());
                eq(303, first.statusCode());
                eq("/wizard/1", first.headers().firstValue("Location").orElse(""));
                String cookie = first.headers().firstValue("Set-Cookie").orElse("");
                contains(cookie, "casc_session=");
                contains(cookie, "HttpOnly");
                contains(cookie, "SameSite=Strict");

                Browser b = new Browser(base);
                String csrf = b.csrf("/wizard/1");
                sources(b, csrf);

                HttpResponse<String> s2 = b.post("/wizard/2", csrf, "eonId", "EON-1234", "systemName", "Trade System", "dbName", "TRADE_DB",
                        "dbType", "Oracle", "defaultSchema", "trade", "svcRows", "3", "svcName0", "TradeService", "svcPrem0", "true",
                        "svcName1", "ReportingService", "svcPrem1", "false", "svcCloud1", "ExampleCloud");
                contains(s2.body(), "System configuration saved");
                contains(s2.body(), "TradeService");

                String p3 = b.get("/wizard/3").body();
                contains(p3, "listTrades");
                Map<Integer, String> keys = keys(p3);
                List<String> kv = new ArrayList<>(List.of("rows", String.valueOf(keys.size())));
                for (Map.Entry<Integer, String> e : keys.entrySet()) {
                    int i = e.getKey();
                    String k = e.getValue();
                    kv.addAll(List.of("k" + i, k));
                    if (k.contains("|orders|")) {
                        kv.addAll(List.of("inc" + i, "on", "tt" + i, "Transaction"));
                    } else if (k.contains("|listTrades|")) {
                        kv.addAll(List.of("inc" + i, "on", "dir" + i, "DISTRIBUTION", "svc" + i, "TradeService", "ex" + i, "tags[]"));
                    }
                }
                contains(b.post("/wizard/3", csrf, kv.toArray(new String[0])).body(), "Classification saved");

                String p4 = b.get("/wizard/4").body();
                contains(p4, "Suggested elements (not confirmed)");
                contains(p4, "Trade Quantity");
                contains(b.post("/wizard/4", csrf, "ne", "3", "en0", "Trade Quantity", "ed0", "Number of units", "es0", "TradeService",
                        "en1", "Client Identifier", "nsg", "0", "nent", "0", "nx", "0", "ncs", "0").body(), "Governance definitions saved");

                String ordersKey = keys.values().stream().filter(k -> k.contains("|orders|")).findFirst().orElseThrow();
                String assetPath = "/wizard/4/asset?k=" + URLEncoder.encode(ordersKey, StandardCharsets.UTF_8);
                String page = b.get(assetPath).body();
                contains(page, "trade_qty");
                Matcher cm = Pattern.compile("name=\"c(\\d+)\" value=\"([^\"]*)\"").matcher(page);
                Map<String, Integer> idx = new LinkedHashMap<>();
                while (cm.find()) {
                    idx.put(cm.group(2), Integer.parseInt(cm.group(1)));
                }
                int q = idx.get("trade_qty");
                int c = idx.get("client_id");
                HttpResponse<String> saved = b.post("/wizard/4/asset", csrf, "k", ordersKey, "p", "0", "from", "0",
                        "c" + q, "trade_qty", "d" + q, "Units traded", "l" + q, "Trade Quantity", "a" + q, "No",
                        "c" + c, "client_id", "a" + c, "Yes", "p" + c, "Email", "t" + c, "Client");
                contains(saved.body(), "Saved.");
                contains(saved.body(), "Units traded");

                HttpResponse<String> v5 = b.get("/wizard/5");
                contains(v5.body(), "Step 5: Validation and export");
                contains(v5.body(), "Unresolved decisions");
                String pre = preview(v5.body());
                contains(pre, "TRADE_DB");
                contains(pre, "\"Trade Quantity\"");
                contains(pre, "listTrades");
                contains(pre, "client.clientId");
                excludes(pre, "tags[]");
                excludes(pre, "positions");
                excludes(pre, "EON-1234");
                excludes(pre, "Trade System");
                contains(v5.body(), "EON-1234");
                eq(false, v5.body().contains("id=\"copyBtn\""));

                contains(b.post("/wizard/5/ack", csrf, "ack", "unreviewed-draft", "ack", "no-table-type", "ack", "not-a-decision").body(), "Acknowledgements saved");
                String again = b.get("/wizard/5").body();
                contains(again, "value=\"unreviewed-draft\" checked");
                excludes(again, "value=\"not-a-decision\"");
                contains(b.post("/wizard/5/keys", csrf).body(), "system key(s) generated");
                contains(preview(b.get("/wizard/5").body()), "svc-tradeservice");
                contains(preview(b.get("/wizard/5?f=yaml").body()), "logicalName: \"TRADE_DB\"");

                HttpResponse<String> dl = b.post("/wizard/5/download", csrf, "f", "json");
                eq(200, dl.statusCode());
                contains(dl.headers().firstValue("Content-Disposition").orElse(""), "manifest.json");
                Map<?, ?> manifest = (Map<?, ?>) Json.parse(dl.body());
                eq(2, ((List<?>) manifest.get("logicalServices")).size());
                eq(1, ((List<?>) manifest.get("interfaces")).size());
            }
        });

        test("wizard: dataset manifests are generated per table, downloadable and kept in project files", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                sources(b, csrf);
                String p3 = b.get("/wizard/3").body();
                Map<Integer, String> keys = keys(p3);
                List<String> kv = new ArrayList<>(List.of("rows", String.valueOf(keys.size())));
                for (Map.Entry<Integer, String> e : keys.entrySet()) {
                    kv.addAll(List.of("k" + e.getKey(), e.getValue()));
                    if (e.getValue().contains("|orders|")) {
                        kv.addAll(List.of("inc" + e.getKey(), "on", "tt" + e.getKey(), "Transaction"));
                    }
                }
                b.post("/wizard/3", csrf, kv.toArray(new String[0]));
                HttpResponse<String> page = b.get("/wizard/6");
                eq(200, page.statusCode());
                contains(page.body(), "Step 6: Dataset manifests");
                contains(page.body(), "6. Dataset manifests");
                contains(b.get("/wizard/5").body(), "Continue to step 6");
                eq(404, b.get("/wizard/5/datasets").statusCode());
                contains(page.body(), "orders");
                // without domain and boundary the generator reports what is missing instead of writing guesses
                contains(page.body(), "no domain");
                contains(page.body(), "Fill in the value in the table above");
                yes(!page.body().contains("--overwrite") && !page.body().contains("dataset-settings.csv"), "no command-line wording");
                HttpResponse<String> saved = b.post("/wizard/6", csrf, "database", "", "schema", "", "domain", "Account (Operations DGC Glossary)",
                        "boundary", "Operations", "includeUpstream", "on", "rows", "1", "tn0", "orders", "td0", "", "tb0", "", "tu0", "a2.dbo.sourceOrders", "te0", "12345");
                contains(saved.body(), "Dataset settings saved");
                contains(saved.body(), "1 of ");
                contains(saved.body(), "a2.dbo.");
                contains(saved.body(), "Download one combined manifest");
                yes(!saved.body().contains("no domain"), "domain default applied");
                HttpResponse<String> combined = b.post("/wizard/6/download", csrf, "kind", "combined");
                eq(200, combined.statusCode());
                contains(combined.body(), "\"datasets\"");
                contains(combined.body(), "\"datasetElements\"");
                contains(combined.body(), "12345");
                eq(200, b.post("/wizard/6/download", csrf, "kind", "zip").statusCode());
                contains(b.post("/wizard/6/download", csrf, "kind", "file", "i", "0").body(), "\"upstreamDatasets\"");
                // the settings survive a project file save and load
                String project = b.get("/wizard/project").body();
                contains(project, "\"datasets\"");
                contains(project, "sourceOrders");
                Browser other = new Browser("http://127.0.0.1:" + server.port());
                String c2 = other.csrf("/wizard/1");
                other.post("/wizard/project", c2, "project", project);
                String again = other.get("/wizard/6").body();
                contains(again, "Account (Operations DGC Glossary)");
                contains(again, "12345");
            }
        });

        test("wizard: step 6 loads lists of permitted values, proposes with a confidence, offers dropdowns and writes all boundaries", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                sources(b, csrf);
                Map<Integer, String> keys = keys(b.get("/wizard/3").body());
                List<String> kv = new ArrayList<>(List.of("rows", String.valueOf(keys.size())));
                for (Map.Entry<Integer, String> e : keys.entrySet()) {
                    kv.addAll(List.of("k" + e.getKey(), e.getValue()));
                    if (e.getValue().contains("|orders|")) {
                        kv.addAll(List.of("inc" + e.getKey(), "on", "tt" + e.getKey(), "Transaction"));
                    }
                }
                b.post("/wizard/3", csrf, kv.toArray(new String[0]));
                String plain = b.get("/wizard/6").body();
                contains(plain, "Lists of permitted values");
                contains(plain, "No values loaded");
                contains(plain, "plain text");
                HttpResponse<String> loaded = b.post("/wizard/6/values", csrf,
                        "vl.lob", "Line of Business Boundary\nOrders\nPayments\n", "vl.product", "Product Boundary\nABCD - *All Products\nDEFG - *Few Products\n",
                        "vl.region", "Geography Boundary\nRegion: *All Regions\nRegion1 : *Few Regions\n", "vl.process", "Process Boundary\nBoundary Process | Undefined\n",
                        "vl.domain", "Domain/Concept Name\nParty (Op ABC Glossary)\nAccount (Op BCD Glossary)\n");
                contains(loaded.body(), "5 list(s) of values saved");
                String page = b.get("/wizard/6").body();
                contains(page, "<optgroup label=\"Proposed\">");
                contains(page, "Orders &mdash; High");
                contains(page, "<option value=\"Orders\" selected>");
                // nothing in an orders table matches a product, so the general value is offered, labelled as a default, and not preselected
                contains(page, "ABCD - *All Products &mdash; Default");
                yes(!page.contains("<option value=\"ABCD - *All Products\" selected>"), "defaults are not preselected at the medium level");
                contains(page, "Why these proposals");
                contains(page, "matched &#39;orders&#39; in the");
                // choosing the right values from the dropdowns writes every boundary
                b.post("/wizard/6", csrf, "database", "", "schema", "", "domain", "", "boundary", "", "lob", "", "region", "", "process", "", "preselect", "medium",
                        "includeUpstream", "on", "rows", "1", "tn0", "orders", "td0", "Account (Op BCD Glossary)", "tb0", "DEFG - *Few Products", "tl0", "Orders",
                        "tg0", "Region: *All Regions", "tp0", "Boundary Process | Undefined", "tu0", "a2.dbo.sourceOrders", "te0", "12345");
                String file = b.post("/wizard/6/download", csrf, "kind", "file", "i", "0").body();
                contains(file, "\"frontToBack\"");
                contains(file, "\"Orders\"");
                contains(file, "\"product\"");
                contains(file, "DEFG - *Few Products");
                contains(file, "\"geography\"");
                contains(file, "Region: *All Regions");
                contains(file, "\"process\"");
                contains(file, "Boundary Process | Undefined");
                // a saved choice is kept as it is, and a value that is not in the list stays selectable
                String again = b.get("/wizard/6").body();
                contains(again, "<option value=\"DEFG - *Few Products\" selected>");
                // the lists and choices survive a project file save and load
                String project = b.get("/wizard/project").body();
                contains(project, "\"values\"");
                Browser other = new Browser("http://127.0.0.1:" + server.port());
                String c2 = other.csrf("/wizard/1");
                other.post("/wizard/project", c2, "project", project);
                String restored = other.get("/wizard/6").body();
                contains(restored, "5 value(s) loaded".replace("5", "2"));
                contains(restored, "<option value=\"Orders\" selected>");
                // an empty list is explained and does not remove the others
                HttpResponse<String> bad = b.post("/wizard/6/values", csrf, "vl.lob", "Header only\n", "vl.product", "Product Boundary\nA\n");
                contains(bad.body(), "no values");
            }
        });

        test("wizard: select all suggestions, and optional defaults per column, per table and for everything", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                sources(b, csrf);
                Map<Integer, String> keys = keys(b.get("/wizard/3").body());
                List<String> kv = new ArrayList<>(List.of("rows", String.valueOf(keys.size())));
                for (Map.Entry<Integer, String> e : keys.entrySet()) {
                    kv.addAll(List.of("k" + e.getKey(), e.getValue()));
                    if (e.getValue().contains("|orders|")) {
                        kv.addAll(List.of("inc" + e.getKey(), "on", "tt" + e.getKey(), "Transaction"));
                    }
                }
                b.post("/wizard/3", csrf, kv.toArray(new String[0]));

                // select all: no suggestion is ticked one by one, yet all of them are added
                String p4 = b.get("/wizard/4").body();
                contains(p4, "name=\"sgAll\"");
                contains(p4, "data-all=\"sg\"");
                contains(p4, "data-group=\"sg\"");
                Matcher nm = Pattern.compile("name=\"sn(\\d+)\" value=\"([^\"]*)\"").matcher(p4);
                List<String> post = new ArrayList<>(List.of("ne", "0", "nent", "0", "nx", "0", "ncs", "0", "sgAll", "on"));
                int n = 0;
                List<String> names = new ArrayList<>();
                while (nm.find()) {
                    post.addAll(List.of("sn" + nm.group(1), nm.group(2)));
                    names.add(nm.group(2));
                    n++;
                }
                yes(n >= 2, "the sample sources produce several suggestions");
                post.addAll(List.of("nsg", String.valueOf(n)));
                contains(b.post("/wizard/4", csrf, post.toArray(new String[0])).body(), "Governance definitions saved");
                String after = b.get("/wizard/4").body();
                for (String name : names) {
                    contains(after, "value=\"" + name + "\"");
                }

                // defaults: one by one (ticked row), then every column of the table
                String ordersKey = keys.values().stream().filter(k -> k.contains("|orders|")).findFirst().orElseThrow();
                String path = "/wizard/4/asset?k=" + URLEncoder.encode(ordersKey, StandardCharsets.UTF_8);
                String page = b.get(path).body();
                contains(page, "name=\"dfAll\"");
                Matcher cm = Pattern.compile("name=\"c(\\d+)\" value=\"([^\"]*)\"").matcher(page);
                Map<String, Integer> idx = new LinkedHashMap<>();
                while (cm.find()) {
                    idx.put(cm.group(2), Integer.parseInt(cm.group(1)));
                }
                int q = idx.get("trade_qty");
                int c = idx.get("client_id");
                // typed values win: the description typed for trade_qty is kept, the ticked client_id row gets defaults only where it is allowed
                HttpResponse<String> one = b.post("/wizard/4/asset", csrf, "k", ordersKey, "p", "0", "from", "0",
                        "c" + q, "trade_qty", "d" + q, "My own text", "df" + q, "on", "c" + c, "client_id");
                contains(one.body(), "My own text");
                contains(one.body(), "<option value=\"Trade Quantity\" selected>");
                contains(one.body(), "<option value=\"No\" selected>");
                // bulk for the table: still keeps what was typed
                HttpResponse<String> all = b.post("/wizard/4/asset", csrf, "k", ordersKey, "p", "0", "from", "0", "c" + q, "trade_qty", "d" + q, "My own text",
                        "bulk", "all");
                contains(all.body(), "Defaults were filled in for");
                contains(all.body(), "My own text");
                // names that resemble sensitive data stay open for review
                if (com.example.casc.wizard.PiiHints.hint("client_id") != null) {
                    Matcher row = Pattern.compile("name=\"c" + c + "\" value=\"client_id\">.*?</tr>", Pattern.DOTALL).matcher(all.body());
                    yes(row.find(), "client_id row");
                    yes(!row.group().contains("<option value=\"No\" selected>"), "a flagged column is not set to No by the defaults");
                }
                // everything at once
                contains(b.post("/wizard/4/defaults", csrf).body(), "Defaults were filled in for");
            }
        });

        test("wizard: POSTs need the session's CSRF token; sessions are isolated", () -> {
            try (WebServer server = server()) {
                String base = "http://127.0.0.1:" + server.port();
                Browser a = new Browser(base);
                Browser other = new Browser(base);
                String csrfA = a.csrf("/wizard/1");
                sources(a, csrfA);
                eq(403, a.postRaw("/wizard/2", form(null, "systemName", "x")).statusCode());
                eq(403, a.post("/wizard/2", "wrong-token", "systemName", "x").statusCode());
                String csrfB = other.csrf("/wizard/1");
                yes(!csrfA.equals(csrfB), "tokens differ per session");
                String pageB = other.get("/wizard/1").body();
                excludes(pageB, "CREATE TABLE trade.orders");
                eq(403, other.post("/wizard/2", csrfA, "systemName", "stolen").statusCode());
                eq(200, other.post("/wizard/2", csrfB, "systemName", "B system", "svcRows", "0").statusCode());
                contains(a.get("/wizard/1").body(), "CREATE TABLE trade.orders");
                excludes(a.get("/wizard/2").body(), "B system");
                Browser stranger = new Browser(base);
                eq(403, stranger.post("/wizard/1", csrfA, "name", "a.sql", "text", "x").statusCode());
                eq(404, a.get("/wizard/9").statusCode());
                HttpResponse<String> badKey = a.get("/wizard/4/asset?k=nonsense");
                eq(404, badKey.statusCode());
                eq(404, a.post("/wizard/4/asset", csrfA, "k", "nonsense").statusCode());
            }
        });

        test("wizard: input is escaped everywhere and bad input is reported", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                String evil = "<script>alert(1)</script>";
                b.post("/wizard/2", csrf, "eonId", evil, "systemName", evil, "dbName", evil, "defaultSchema", "x", "svcRows", "1", "svcName0", evil);
                for (String path : List.of("/wizard/2", "/wizard/5", "/wizard/4")) {
                    String body = b.get(path).body();
                    excludes(body, "<script>alert(1)");
                }
                contains(b.get("/wizard/2").body(), "&lt;script&gt;alert(1)");
                contains(b.post("/wizard/2", csrf, "dbType", "Mongo").body(), "Unknown database type");
                contains(b.post("/wizard/1", csrf, "name", "a.sql", "text", "x", "dialect", "mysql").body(), "dialect must be one of");
                contains(b.post("/wizard/1", csrf, "name", "", "text", "CREATE TABLE t (a INT);").body(), "file name");
                String xssSource = "CREATE TABLE s.<b>t</b> (a INT);";
                b.post("/wizard/1", csrf, "name", "<i>x</i>.sql", "text", xssSource, "hasHeader", "true");
                for (String path : List.of("/wizard/1", "/wizard/3")) {
                    String body = b.get(path).body();
                    excludes(body, "<i>x</i>");
                    excludes(body, "<b>t</b>");
                }
            }
        });

        test("wizard: conflicts and bad lineage block export; download needs an explicit override", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                b.post("/wizard/1", csrf, "name", "one.sql", "text", "CREATE TABLE s.t (id INT);", "name", "two.sql", "text",
                        "CREATE TABLE s.t (id INT, x INT);", "hasHeader", "true");
                String p3 = b.get("/wizard/3").body();
                contains(p3, "Conflict:");
                String v5 = b.get("/wizard/5").body();
                contains(v5, "DUP_NAME");
                contains(v5, "must be resolved, not acknowledged");
                HttpResponse<String> blocked = b.post("/wizard/5/download", csrf, "f", "json");
                contains(blocked.body(), "Download blocked");
                eq(200, b.post("/wizard/5/download", csrf, "f", "json", "allowInvalid", "on").statusCode());
                // resolve the conflict by excluding the second definition
                Map<Integer, String> keys = keys(p3);
                List<String> kv = new ArrayList<>(List.of("rows", String.valueOf(keys.size())));
                int n = 0;
                for (Map.Entry<Integer, String> e : keys.entrySet()) {
                    kv.addAll(List.of("k" + e.getKey(), e.getValue()));
                    if (n++ == 0) {
                        kv.addAll(List.of("inc" + e.getKey(), "on"));
                    }
                }
                b.post("/wizard/3", csrf, kv.toArray(new String[0]));
                excludes(b.get("/wizard/5").body(), "DUP_NAME");
                // malformed lineage JSON on a column is an error, never silently dropped
                String t = keys(b.get("/wizard/3").body()).values().iterator().next();
                String page = b.get("/wizard/4/asset?k=" + URLEncoder.encode(t, StandardCharsets.UTF_8)).body();
                contains(page, "Lineage JSON (unverified)");
                b.post("/wizard/4/asset", csrf, "k", t, "p", "0", "from", "0", "c0", "id", "n0", "{not json");
                String after = b.get("/wizard/5").body();
                contains(after, "LINEAGE_JSON_INVALID");
                contains(b.post("/wizard/5/download", csrf, "f", "json").body(), "Download blocked");
            }
        });

        test("wizard: project files save, reset and restore a session; bad files are rejected", () -> {
            try (WebServer server = server()) {
                Browser b = new Browser("http://127.0.0.1:" + server.port());
                String csrf = b.csrf("/wizard/1");
                sources(b, csrf);
                b.post("/wizard/2", csrf, "eonId", "EON-77", "systemName", "Kept", "dbName", "DB", "defaultSchema", "s", "svcRows", "1", "svcName0", "Svc", "svcPrem0", "true");
                HttpResponse<String> save = b.get("/wizard/project");
                eq(200, save.statusCode());
                contains(save.headers().firstValue("Content-Disposition").orElse(""), "casc-project.json");
                Map<?, ?> project = (Map<?, ?>) Json.parse(save.body());
                eq(1L, project.get("projectVersion"));
                eq(3, ((List<?>) project.get("sources")).size());
                contains(b.post("/wizard/reset", csrf).body(), "The wizard was reset");
                excludes(b.get("/wizard/1").body(), "CREATE TABLE trade.orders");
                excludes(b.get("/wizard/2").body(), "EON-77");
                HttpResponse<String> loaded = b.post("/wizard/project", csrf, "project", save.body());
                contains(loaded.body(), "Project loaded");
                contains(loaded.body(), "trade.orders");
                contains(b.get("/wizard/2").body(), "EON-77");
                contains(b.post("/wizard/project", csrf, "project", "{\"projectVersion\":9}").body(), "could not be loaded");
                contains(b.post("/wizard/project", csrf, "project", "not json").body(), "could not be loaded");
                contains(b.get("/wizard/2").body(), "EON-77");
            }
        });

        test("wizard: a very large manifest is previewed in part and downloaded in full", () -> {
            StringBuilder sql = new StringBuilder();
            for (int i = 0; i < 1500; i++) {
                sql.append("CREATE TABLE s.t").append(i).append(" (id INT, a VARCHAR(20), b DATE, c INT);\n");
            }
            try (WebServer s = new WebServer(new WebServer.Config("127.0.0.1", 0, 5_000_000, null, true))) {
                s.start();
                Browser b = new Browser("http://127.0.0.1:" + s.port());
                String csrf = b.csrf("/wizard/1");
                b.post("/wizard/1", csrf, "name", "big.sql", "text", sql.toString(), "hasHeader", "true");
                String page = b.get("/wizard/5").body();
                contains(page, "The preview shows the first 200000 of");
                excludes(page, "id=\"copyBtn\"");
                yes(preview(page).length() == 200_000, "preview length " + preview(page).length());
                HttpResponse<String> dl = b.post("/wizard/5/download", csrf, "f", "json", "allowInvalid", "on");
                eq(200, dl.statusCode());
                yes(dl.body().length() > 200_000, "download is complete");
                Map<?, ?> m = (Map<?, ?>) Json.parse(dl.body());
                eq(1500, ((List<?>) ((Map<?, ?>) ((List<?>) ((Map<?, ?>) ((List<?>) m.get("databases")).get(0)).get("schemas")).get(0)).get("tables")).size());
            }
        });

        test("wizard: the clipboard button appears only when the server allows it", () -> {
            try (WebServer s = new WebServer(new WebServer.Config("127.0.0.1", 0, 5_000_000, null, true))) {
                s.start();
                Browser b = new Browser("http://127.0.0.1:" + s.port());
                contains(b.get("/wizard/5").body(), "id=\"copyBtn\"");
            }
        });
    }
}
