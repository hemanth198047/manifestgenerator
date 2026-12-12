package com.example.casc.web;

import com.example.casc.app.Capability;
import com.example.casc.app.CapabilityService;
import com.example.casc.app.CapabilityUnavailableException;
import com.example.casc.app.DraftPipeline;
import com.example.casc.app.ExportResult;
import com.example.casc.domain.Enums;
import com.example.casc.suggest.Confidence;
import com.example.casc.suggest.Suggestion;
import com.example.casc.suggest.ValueList;
import com.example.casc.wizard.TableSuggestions;
import com.example.casc.wizard.ValueKind;
import com.example.casc.domain.Enums.Attestation;
import com.example.casc.domain.Enums.DataSubjectCategory;
import com.example.casc.domain.Enums.DatabaseType;
import com.example.casc.domain.Enums.InterfaceType;
import com.example.casc.domain.Enums.TargetTableType;
import com.example.casc.ingest.IngestOptions;
import com.example.casc.ingest.RawMetadataBundle;
import com.example.casc.ingest.RawMetadataBundle.RawColumn;
import com.example.casc.ingest.RawMetadataBundle.RawField;
import com.example.casc.ingest.RawMetadataBundle.RawInterface;
import com.example.casc.ingest.RawMetadataBundle.RawTable;
import com.example.casc.ingest.SourceInput;
import com.example.casc.json.Json;
import com.example.casc.json.JsonException;
import com.example.casc.validation.Finding;
import com.example.casc.validation.ValidationReport;
import com.example.casc.wizard.AssetKeys;
import com.example.casc.wizard.ManifestAssembler;
import com.example.casc.wizard.NameSuggester;
import com.example.casc.wizard.PiiHints;
import com.example.casc.wizard.ProjectFile;
import com.example.casc.wizard.DatasetService;
import com.example.casc.wizard.GovDefaults;
import com.example.casc.wizard.Reconciler;
import com.example.casc.wizard.Provenance;
import com.example.casc.wizard.SessionStore;
import com.example.casc.wizard.SessionStore.Session;
import com.example.casc.wizard.WizardService;
import com.example.casc.wizard.WizardState;
import com.example.casc.wizard.WizardState.Asset;
import com.example.casc.wizard.WizardState.Gov;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The six-step wizard. State lives in memory per browser session (cookie with a random id: HttpOnly, SameSite=Strict,
 * not readable by scripts) and every POST must carry the session's CSRF token. Sessions are isolated from each other.
 * All values are HTML-escaped. Nothing is written to disk by the server; the user saves a project file explicitly.
 */
final class Wizard {
    static final String COOKIE = "casc_session";
    private static final int ROWS_PER_PAGE = 50;
    private static final int MAX_SOURCE_CHARS = 20_000_000;
    static final int PREVIEW_LIMIT = 200_000;

    private final WebSupport web;
    private final SessionStore store;
    private final WizardService svc;
    private final DraftPipeline pipeline;
    private final boolean clipboard;

    Wizard(WebSupport web, SessionStore store, WizardService svc, DraftPipeline pipeline, boolean clipboard) {
        this.web = web;
        this.store = store;
        this.svc = svc;
        this.pipeline = pipeline;
        this.clipboard = clipboard;
    }

    // ------------------------------------------------------------------ plumbing

    private static String h(String s) {
        return Html.esc(s == null ? "" : s);
    }

    private static String first(Map<String, List<String>> f, String k) {
        List<String> v = f.get(k);
        return v == null || v.isEmpty() ? "" : v.get(0);
    }

    private static List<String> csv(String s) {
        List<String> out = new ArrayList<>();
        for (String p : s.split(",")) {
            if (!p.isBlank()) {
                out.add(p.trim());
            }
        }
        return out;
    }

    private static String join(List<String> l) {
        return String.join(", ", l);
    }

    private static String txt(String name, String value, int size) {
        return "<input type=\"text\" name=\"" + name + "\" value=\"" + h(value) + "\" size=\"" + size + "\">";
    }

    private static String box(String name, String value, boolean on) {
        return "<input type=\"checkbox\" name=\"" + name + "\" value=\"" + h(value) + "\"" + (on ? " checked" : "") + ">";
    }

    /** A checkbox that belongs to a "select all" group (the script in app.js links them; without JavaScript they work one by one). */
    private static String boxG(String name, String value, boolean on, String group) {
        return "<input type=\"checkbox\" name=\"" + name + "\" value=\"" + h(value) + "\" data-group=\"" + group + "\"" + (on ? " checked" : "") + ">";
    }

    private static String selectAll(String name, String group, String label) {
        return "<label><input type=\"checkbox\" name=\"" + name + "\" value=\"on\" data-all=\"" + group + "\"> <strong>" + h(label) + "</strong></label>";
    }

    private static String sel(String name, List<String> values, String selected) {
        StringBuilder b = new StringBuilder("<select name=\"" + name + "\">");
        for (String v : values) {
            b.append("<option value=\"").append(h(v)).append('"').append(v.equals(selected) ? " selected" : "").append('>')
                    .append(h(v)).append("</option>");
        }
        return b.append("</select>").toString();
    }

    private static List<String> labels(Class<? extends Enum<?>> type, boolean blankFirst) {
        List<String> out = new ArrayList<>();
        if (blankFirst) {
            out.add("");
        }
        for (Enum<?> e : type.getEnumConstants()) {
            out.add(((Enums.Labeled) e).label());
        }
        return out;
    }

    private static String label(Enums.Labeled l) {
        return l == null ? "" : l.label();
    }

    private String csrf(Session s) {
        return "<input type=\"hidden\" name=\"csrf\" value=\"" + h(s.state.csrf) + "\">";
    }

    private static boolean csrfOk(Session s, Map<String, List<String>> form) {
        return MessageDigest.isEqual(first(form, "csrf").getBytes(StandardCharsets.UTF_8), s.state.csrf.getBytes(StandardCharsets.UTF_8));
    }

    private Session session(HttpExchange x) {
        String cookies = String.join(";", x.getRequestHeaders().getOrDefault("Cookie", List.of()));
        for (String part : cookies.split(";")) {
            String p = part.trim();
            if (p.startsWith(COOKIE + "=")) {
                String value = p.substring(COOKIE.length() + 1);
                if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length() - 1);   // RFC 6265 allows a quoted cookie value
                }
                var found = store.get(value);
                if (found.isPresent()) {
                    return found.get();
                }
            }
        }
        Session created = store.create();
        x.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + created.id + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=7200");
        return created;
    }

    /** The page requested with "Save and continue" for the request being handled (exchange attributes are shared by all requests, so not used). */
    private static final ThreadLocal<String> NEXT = new ThreadLocal<>();

    /** After a successful save: go to the page the user asked for with "Continue" or a step link, else stay on the saved page. */
    private void saved(HttpExchange x, WizardState st, String stay) throws IOException {
        String next = NEXT.get();
        redirect(x, next != null && !st.flash.startsWith("!") ? next : stay);
    }

    private void redirect(HttpExchange x, String location) throws IOException {
        x.getResponseHeaders().set("Location", location);
        web.send(x, 303, "text/plain; charset=UTF-8", new byte[0]);
    }

    private static void flash(WizardState st, String message, boolean error) {
        st.flash = (error ? "!" : "") + message;
    }

    private void render(HttpExchange x, int status, Session s, int step, String content) throws IOException {
        WizardState st = s.state;
        String f = st.flash;
        st.flash = "";
        StringBuilder nav = new StringBuilder("<ol>");
        String[] names = {"Sources", "System", "Classify", "Governance", "Validate & export", "Dataset manifests"};
        for (int i = 1; i <= 6; i++) {
            nav.append("<li").append(i == step ? " class=\"current\"" : "").append("><a href=\"/wizard/").append(i).append("\">")
                    .append(i).append(". ").append(h(names[i - 1])).append("</a></li>");
        }
        nav.append("</ol><div class=\"wizard-tools\"><a href=\"/wizard/trace\">How the manifest was built</a><a href=\"/wizard/project\">Save project file</a>"
                + "<form method=\"post\" action=\"/wizard/reset\">" + csrf(s) + "<button type=\"submit\">Start over</button></form></div>");
        Map<String, String> v = new LinkedHashMap<>();
        v.put("stepNav", nav.toString());
        v.put("banner", f.isEmpty() ? "" : "<p class=\"" + (f.startsWith("!") ? "banner-error" : "banner-ok") + "\">"
                + h(f.startsWith("!") ? f.substring(1) : f) + "</p>");
        v.put("content", content);
        web.page(x, status, "Wizard step " + step, "wizard", v);
    }

    // ------------------------------------------------------------------ routing

    void handle(HttpExchange x, String path) throws Exception {
        Session s = session(x);
        String method = x.getRequestMethod();
        Map<String, List<String>> form = null;
        if (method.equals("POST")) {
            form = WebServer.formMulti(web.readBody(x));
            if (!csrfOk(s, form)) {
                web.text(x, 403, "Invalid or missing CSRF token. Open the wizard page again and resubmit.");
                return;
            }
        } else if (!method.equals("GET")) {
            x.getResponseHeaders().set("Allow", "GET, POST");
            web.text(x, 405, "Method not allowed.");
            return;
        }
        String next = form == null ? "" : first(form, "next");
        NEXT.set(next.matches("/wizard/[1-6]|/wizard/trace") ? next : null);
        try {
            synchronized (s.state) {
                dispatch(x, path, method, form, s);
            }
        } finally {
            NEXT.remove();
        }
    }

    private void dispatch(HttpExchange x, String path, String method, Map<String, List<String>> f, Session s) throws Exception {
        boolean post = method.equals("POST");
        switch (path) {
            case "/wizard" -> redirect(x, "/wizard/1");
            case "/wizard/1" -> { if (post) step1Post(x, f, s); else step1(x, s); }
            case "/wizard/1/definitions" -> { if (post) definitionsPost(x, f, s); else web.text(x, 405, "Method not allowed."); }
            case "/wizard/2" -> { if (post) step2Post(x, f, s); else step2(x, s); }
            case "/wizard/3" -> { if (post) step3Post(x, f, s); else step3(x, s); }
            case "/wizard/4" -> { if (post) step4Post(x, f, s); else step4(x, s); }
            case "/wizard/4/defaults" -> { if (post) defaultsAll(x, s); else web.text(x, 405, "Method not allowed."); }
            case "/wizard/4/asset" -> { if (post) assetPost(x, f, s); else asset(x, s); }
            case "/wizard/5" -> { if (!post) step5(x, s); else web.text(x, 405, "Method not allowed."); }
            case "/wizard/5/ack" -> { if (post) ack(x, f, s); else web.text(x, 405, "Method not allowed."); }
            case "/wizard/trace" -> { if (post) web.text(x, 405, "Method not allowed."); else trace(x, s); }
            case "/wizard/5/keys" -> { if (post) keys(x, s); else web.text(x, 405, "Method not allowed."); }
            case "/wizard/6" -> { if (post) datasetsPost(x, f, s); else datasets(x, s); }
            case "/wizard/6/values" -> { if (post) valuesPost(x, f, s); else web.text(x, 405, "Method not allowed."); }
            case "/wizard/6/download" -> { if (post) datasetsDownload(x, f, s); else web.text(x, 405, "Method not allowed."); }
            case "/wizard/5/download" -> { if (post) download(x, f, s); else web.text(x, 405, "Method not allowed."); }
            case "/wizard/project" -> { if (post) projectLoad(x, f, s); else projectSave(x, s); }
            case "/wizard/reset" -> {
                if (post) {
                    s.state.copyFrom(new WizardState());
                    flash(s.state, "The wizard was reset. Nothing is kept on the server.", false);
                    redirect(x, "/wizard/1");
                } else {
                    web.text(x, 405, "Method not allowed.");
                }
            }
            default -> web.text(x, 404, "Not found.");
        }
    }

    // ------------------------------------------------------------------ step 1: sources

    private static final List<String> MAP_FIELDS = IngestOptions.MAP_FIELDS;

    private void step1(HttpExchange x, Session s) throws IOException {
        WizardState st = s.state;
        StringBuilder b = new StringBuilder("<h1>Step 1: Sources</h1>");
        b.append("<p>Add SQL, CSV, TSV, TXT, Markdown or OpenAPI JSON sources (pasted, loaded from files, or fetched from allowlisted URLs). "
                + "Saving re-reads every source; decisions for tables that no longer exist are dropped and counted.</p>");
        b.append("<form method=\"post\" action=\"/wizard/1\" data-save=\"1\">").append(csrf(s)).append("<div id=\"sources\">");
        if (st.sources.isEmpty()) {
            b.append(WebServer.sourceBlock("", ""));
        }
        for (SourceInput in : st.sources) {
            b.append(WebServer.sourceBlock(in));
        }
        b.append("</div>");
        if (pipeline.fetcher().enabled()) {
            b.append("<p><label for=\"urls\">URLs to fetch, one per line (https; JSON, text, Markdown, CSV or SQL)</label><br>"
                    + "<textarea id=\"urls\" name=\"urls\" rows=\"3\" spellcheck=\"false\"></textarea></p>");
        } else {
            b.append("<p class=\"notice\">URL sources are disabled: no allowed hosts are configured on this server.</p>");
        }
        b.append("<p><input type=\"file\" id=\"sourceFiles\" multiple accept=\".sql,.ddl,.csv,.tsv,.txt,.md,.markdown,.json,.xlsx,.xlsm,.xls,.docx,.pdf,.html,.htm\">"
                + " <button type=\"button\" id=\"loadSampleSources\">Load samples</button></p>");
        b.append("<fieldset><legend>Start from an existing manifest (optional)</legend><p class=\"muted\">Load an earlier manifest to update it. "
                + "With new sources above, their structure is used and the old decisions (classification, elements, sensitivity, services, entities) are filled in where names match; "
                + "what is new or gone is listed. With no sources above, the old manifest itself is edited. Your old file is never changed. Details: docs/UPDATING.md.</p>");
        if (!st.baselineText.isBlank()) {
            b.append("<p><strong>Loaded:</strong> ").append(h(st.baselineName)).append(" &middot; <label>").append(box("baselineClear", "on", false)).append(" Remove it</label></p>");
        }
        b.append("<p><input type=\"file\" id=\"baselineFile\" accept=\".json\"> <label>Name <input type=\"text\" name=\"baselineName\" id=\"baselineName\" value=\"\" size=\"24\" placeholder=\"previous-manifest.json\"></label></p>"
                + "<p><textarea id=\"baselineText\" name=\"baselineText\" rows=\"4\" spellcheck=\"false\" placeholder=\"Paste the old manifest JSON here\"></textarea></p></fieldset>");
        b.append("<fieldset><legend>Options</legend>").append(WebServer.optionControls(st.options)).append("<br>");
        for (String field : MAP_FIELDS) {
            b.append("<label>Dictionary header for ").append(field).append(" <input type=\"text\" name=\"map.").append(field)
                    .append("\" value=\"").append(h(st.options.getOrDefault("map." + field, ""))).append("\" size=\"14\"></label> ");
        }
        b.append("</fieldset><p><button type=\"submit\">Save and inspect</button> <button type=\"submit\" name=\"next\" value=\"/wizard/2\">Save and continue to step 2</button></p></form>");
        if (st.bundle != null) {
            b.append(TracePage.baselineHtml(st.baselineReport));
            b.append(WebServer.bundleHtml(st.bundle, List.of(), st.options, false));
            List<com.example.casc.ingest.ProcedureTables.Missing> missing = com.example.casc.ingest.ProcedureTables.find(st.bundle);
            if (!missing.isEmpty()) {
                b.append("<h2>Add the missing table and view definitions</h2><form method=\"post\" action=\"/wizard/1/definitions\">").append(csrf(s))
                        .append("<p class=\"muted\">Give the definition of each table or view separately: a CREATE TABLE or CREATE VIEW statement, or just its columns (one per line, as <code>name type</code>). "
                                + "Leave a table empty to add it later. Each one is added as its own source, then everything is read again and the tables go through steps 3 and 4 like any other.</p>");
                for (int i = 0; i < missing.size(); i++) {
                    com.example.casc.ingest.ProcedureTables.Missing m = missing.get(i);
                    b.append("<fieldset class=\"missing\"><legend><code>").append(h(m.table())).append("</code></legend><p class=\"muted\">Used by ")
                            .append(h(String.join(", ", m.procedures()))).append("</p><input type=\"hidden\" name=\"defTable.").append(i).append("\" value=\"").append(h(m.table())).append("\">")
                            .append("<p><input type=\"file\" data-fill=\"def.").append(i).append("\" accept=\".sql,.csv,.tsv,.txt,.md\"></p>")
                            .append("<p><textarea id=\"def.").append(i).append("\" name=\"def.").append(i).append("\" rows=\"4\" spellcheck=\"false\" placeholder=\"id INT\nname VARCHAR(50)\"></textarea></p></fieldset>");
                }
                b.append("<details><summary>Or add several definitions at once (a whole SQL file or a data dictionary)</summary>"
                        + "<p><input type=\"file\" id=\"defFile\" accept=\".sql,.csv,.tsv,.txt,.md\"> <label>Name <input type=\"text\" name=\"defName\" id=\"defName\" value=\"\" size=\"24\" placeholder=\"table-definitions.sql\"></label></p>"
                        + "<p><textarea id=\"defText\" name=\"defText\" rows=\"6\" spellcheck=\"false\" placeholder=\"CREATE TABLE trade.orders (id INT, qty INT);\"></textarea></p></details>"
                        + "<p><button type=\"submit\">Add definitions</button></p></form>");
            }
            b.append("<p><a class=\"button\" href=\"/wizard/2\">Continue to step 2</a></p>");
        }
        b.append("<h2>Restore a saved project</h2><form method=\"post\" action=\"/wizard/project\">").append(csrf(s))
                .append("<p><input type=\"file\" id=\"projectFile\" accept=\".json\"></p>"
                        + "<p><textarea id=\"projectText\" name=\"project\" rows=\"4\" spellcheck=\"false\" placeholder=\"Paste the project file here\"></textarea></p>"
                        + "<p><button type=\"submit\">Load project</button></p></form>");
        render(x, 200, s, 1, b.toString());
    }

    private void step1Post(HttpExchange x, Map<String, List<String>> f, Session s) throws Exception {
        WizardState st = s.state;
        Map<String, String> first = WebServer.firstValues(f);
        List<SourceInput> pasted;
        Map<String, String> opts;
        try {
            pasted = WebServer.sourcesFromForm(f);
            opts = WebServer.optionsFromForm(first);
            IngestOptions.fromMap(opts);
        } catch (IllegalArgumentException e) {
            flash(st, e.getMessage(), true);
            redirect(x, "/wizard/1");
            return;
        }
        List<SourceInput> fetched = pipeline.fetch(WebServer.urlsFromForm(first.get("urls")));
        long chars = 0;
        List<SourceInput> keep = new ArrayList<>(pasted);
        List<SourceInput> failed = new ArrayList<>();
        for (SourceInput in : fetched) {
            (in.readError() == null ? keep : failed).add(in);
        }
        for (SourceInput in : keep) {
            chars += in.size();
        }
        if (chars > MAX_SOURCE_CHARS) {
            flash(st, "The sources are larger than " + MAX_SOURCE_CHARS + " characters in total.", true);
            redirect(x, "/wizard/1");
            return;
        }
        st.sources.clear();
        st.sources.addAll(keep);
        st.failedSources.clear();
        st.failedSources.addAll(failed);
        st.options.clear();
        st.options.putAll(opts);
        String oldText = first.getOrDefault("baselineText", "");
        if (f.containsKey("baselineClear")) {
            st.baselineText = "";
            st.baselineName = "";
            st.carried.clear();
        } else if (!oldText.isBlank()) {
            st.baselineText = oldText;
            st.baselineName = first.getOrDefault("baselineName", "").isBlank() ? "previous-manifest.json" : first.get("baselineName").trim();
            st.carried.clear();
        }
        int dropped = svc.ingest(st);
        flash(st, "Sources saved and inspected." + (dropped > 0 ? " " + dropped + " decision(s) were dropped because their source changed." : ""), false);
        saved(x, st, "/wizard/1");
    }

    /** Adds pasted or loaded table definitions as one more source, then reads all sources again. */
    private void definitionsPost(HttpExchange x, Map<String, List<String>> f, Session s) throws Exception {
        WizardState st = s.state;
        List<com.example.casc.ingest.ProcedureTables.Missing> missing = st.bundle == null ? List.of() : com.example.casc.ingest.ProcedureTables.find(st.bundle);
        List<String[]> adds = new ArrayList<>();      // {source name, text}
        List<String> unreadable = new ArrayList<>();
        for (int i = 0; i < missing.size() && i < 500; i++) {
            String text = first(f, "def." + i);
            if (text.isBlank()) {
                continue;
            }
            String table = first(f, "defTable." + i);
            com.example.casc.ingest.ProcedureTables.Missing m = missing.stream().filter(k -> k.table().equals(table)).findFirst().orElse(null);
            if (m == null) {
                continue;      // the list changed since the page was drawn; the table is no longer missing
            }
            String sql = com.example.casc.wizard.TableDefinitions.toSql(m.table(), text);
            if (sql == null) {
                unreadable.add(m.table());
                continue;
            }
            adds.add(new String[] {m.table() + ".sql", sql});
        }
        String bulk = first(f, "defText");
        if (!bulk.isBlank()) {
            String name = first(f, "defName").trim();
            adds.add(new String[] {name.isEmpty() ? "table-definitions.sql" : name, bulk});
        }
        if (adds.isEmpty()) {
            flash(st, unreadable.isEmpty() ? "Give the definition of at least one table first." : "No columns were found for " + String.join(", ", unreadable) + ".", true);
            redirect(x, "/wizard/1");
            return;
        }
        long chars = 0;
        for (String[] a : adds) {
            if (a[0].length() > 200 || a[0].contains("/") || a[0].contains("\\") || a[0].chars().anyMatch(Character::isISOControl)) {
                flash(st, "The source name must be a plain label of at most 200 characters.", true);
                redirect(x, "/wizard/1");
                return;
            }
            chars += a[1].length();
        }
        for (SourceInput in : st.sources) {
            chars += in.size();
        }
        if (chars > MAX_SOURCE_CHARS) {
            flash(st, "The sources are larger than " + MAX_SOURCE_CHARS + " characters in total.", true);
            redirect(x, "/wizard/1");
            return;
        }
        int before = missing.size();
        List<String> names = new ArrayList<>();
        for (String[] a : adds) {
            String label = a[0];
            String base = a[0];
            int n = 2;
            while (true) {
                final String candidate = label;
                if (st.sources.stream().noneMatch(in -> in.name().equals(candidate))) {
                    break;
                }
                int dot = base.lastIndexOf('.');
                label = dot > 0 ? base.substring(0, dot) + " (" + n++ + ")" + base.substring(dot) : base + " (" + n++ + ")";
            }
            st.sources.add(SourceInput.of(label, a[1]));
            names.add(label);
        }
        svc.ingest(st);
        List<com.example.casc.ingest.ProcedureTables.Missing> now = com.example.casc.ingest.ProcedureTables.find(st.bundle);
        int after = now.size();
        List<String> empty = new ArrayList<>();
        for (String n : names) {
            if (st.bundle.tables().stream().noneMatch(t -> t.source().equals(n))) {
                String detail = st.bundle.sources().stream().filter(i -> i.name().equals(n)).map(i -> i.status() + ", " + i.detail()).findFirst().orElse("not read");
                String why = st.bundle.findings().stream().filter(fi -> fi.path().startsWith(n + ":") || fi.path().equals(n))
                        .filter(fi -> fi.severity() != com.example.casc.validation.Severity.INFO).map(fi -> fi.code() + ": " + fi.message()).findFirst().orElse("");
                empty.add(n + " (" + detail + (why.isEmpty() ? "" : "; " + why) + ")");
            }
        }
        boolean problem = !empty.isEmpty();
        List<String> good = new ArrayList<>(names);
        good.removeIf(n -> st.bundle.tables().stream().noneMatch(t -> t.source().equals(n)));
        flash(st, (good.isEmpty() ? "" : "Definitions read: " + String.join(", ", good) + ". ")
                + (problem ? "No table or view could be read from " + String.join("; ", empty) + ". Check the statements, or give the columns as name and type, one per line. " : "")
                + (after == 0 ? "Every table and view used by the procedures is now defined."
                        : after + " table(s) or view(s) used by procedures are still not defined: " + now.stream().map(com.example.casc.ingest.ProcedureTables.Missing::table).collect(java.util.stream.Collectors.joining(", ")) + ".")
                + (!problem && after >= before ? " Check that the names match (schema and table)." : "")
                + (unreadable.isEmpty() ? "" : " No columns were found for " + String.join(", ", unreadable) + "."), problem);
        saved(x, st, "/wizard/1");
    }

    // ------------------------------------------------------------------ step 2: system

    private void step2(HttpExchange x, Session s) throws IOException {
        WizardState st = s.state;
        WizardState.SystemConfig c = st.system;
        StringBuilder b = new StringBuilder("<h1>Step 2: System configuration</h1>");
        b.append("<p>The EON ID and system name are kept with the project only. They are <strong>not</strong> written into the manifest "
                + "until their official placement is confirmed.</p>");
        b.append("<form method=\"post\" action=\"/wizard/2\" data-save=\"1\">").append(csrf(s));
        b.append("<table><tbody>");
        b.append("<tr><th>System EON ID</th><td>").append(txt("eonId", c.eonId, 30)).append("</td></tr>");
        b.append("<tr><th>System name</th><td>").append(txt("systemName", c.name, 40)).append("</td></tr>");
        b.append("<tr><th>TAI logical database name</th><td>").append(txt("dbName", c.databaseLogicalName, 40)).append("</td></tr>");
        b.append("<tr><th>Database type</th><td>").append(sel("dbType", labels(DatabaseType.class, true), label(c.databaseType))).append("</td></tr>");
        b.append("<tr><th>Default schema (for tables without one)</th><td>").append(txt("defaultSchema", c.defaultSchema, 30)).append("</td></tr>");
        b.append("</tbody></table><h2>Logical services</h2><table><thead><tr><th>Name</th><th>Deployed on premises</th>"
                + "<th>Cloud provider (required when not on premises)</th><th>System key (optional)</th></tr></thead><tbody>");
        int rows = st.services.size() + 3;
        for (int i = 0; i < rows; i++) {
            WizardState.Service sv = i < st.services.size() ? st.services.get(i) : new WizardState.Service();
            String prem = sv.onPrem == null ? "" : sv.onPrem ? "true" : "false";
            b.append("<tr><td>").append(txt("svcName" + i, sv.name, 28)).append("</td><td>")
                    .append(sel("svcPrem" + i, List.of("", "true", "false"), prem)).append("</td><td>")
                    .append(txt("svcCloud" + i, sv.cloudProvider, 24)).append("</td><td>").append(txt("svcKey" + i, sv.systemKey, 20)).append("</td></tr>");
        }
        b.append("</tbody></table><input type=\"hidden\" name=\"svcRows\" value=\"").append(rows)
                .append("\"><p class=\"muted\">Leave a name blank to remove a service. An empty 'deployed on premises' is reported by validation; it is never treated as false.</p>");
        b.append("<p><button type=\"submit\">Save</button> <button type=\"submit\" name=\"next\" value=\"/wizard/3\">Save and continue to step 3</button></p></form>");
        render(x, 200, s, 2, b.toString());
    }

    private void step2Post(HttpExchange x, Map<String, List<String>> f, Session s) throws IOException {
        WizardState st = s.state;
        DatabaseType type;
        try {
            String t = first(f, "dbType");
            type = t.isBlank() ? null : Enums.parse(DatabaseType.class, t).orElseThrow(() -> new IllegalArgumentException("Unknown database type"));
        } catch (IllegalArgumentException e) {
            flash(st, e.getMessage(), true);
            redirect(x, "/wizard/2");
            return;
        }
        st.system.eonId = first(f, "eonId").trim();
        st.system.name = first(f, "systemName").trim();
        st.system.databaseLogicalName = first(f, "dbName").trim();
        st.system.databaseType = type;
        st.system.defaultSchema = first(f, "defaultSchema").trim();
        List<WizardState.Service> list = new ArrayList<>();
        int rows = intOf(first(f, "svcRows"), 0, 500);
        for (int i = 0; i < rows; i++) {
            String name = first(f, "svcName" + i).trim();
            if (name.isEmpty()) {
                continue;
            }
            WizardState.Service sv = new WizardState.Service();
            sv.name = name;
            String prem = first(f, "svcPrem" + i);
            sv.onPrem = prem.equals("true") ? Boolean.TRUE : prem.equals("false") ? Boolean.FALSE : null;
            sv.cloudProvider = first(f, "svcCloud" + i).trim();
            sv.systemKey = first(f, "svcKey" + i).trim();
            list.add(sv);
        }
        st.services.clear();
        st.services.addAll(list);
        flash(st, "System configuration saved.", false);
        saved(x, st, "/wizard/2");
    }

    private static int intOf(String s, int min, int max) {
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(s.trim())));
        } catch (NumberFormatException e) {
            return min;
        }
    }

    // ------------------------------------------------------------------ step 3: classification

    private record AssetRow(String key, RawTable table, RawInterface iface) {}

    private List<AssetRow> assetRows(WizardState st) {
        List<AssetRow> rows = new ArrayList<>();
        if (st.bundle != null) {
            for (RawTable t : st.bundle.tables()) {
                if (t.kind().equals("TABLE")) {
                    rows.add(new AssetRow(AssetKeys.table(t), t, null));
                }
            }
            for (RawInterface i : st.bundle.interfaces()) {
                rows.add(new AssetRow(AssetKeys.iface(i), null, i));
            }
        }
        return rows;
    }

    /** Says why step 3 has nothing to classify, from what the sources actually contained, instead of only asking for sources. */
    private static String emptyStep3(WizardState st) {
        if (st.bundle == null || (st.bundle.sources().isEmpty() && st.bundle.tables().isEmpty())) {
            return "<p class=\"notice\">No sources have been read yet. Add sources in <a href=\"/wizard/1\">step 1</a>.</p>";
        }
        StringBuilder b = new StringBuilder("<p class=\"notice\">The sources were read, but they contain no tables or interfaces to classify. What was found:</p><ul>");
        for (com.example.casc.ingest.RawMetadataBundle.SourceInfo si : st.bundle.sources()) {
            b.append("<li><code>").append(h(si.name())).append("</code>: ").append(h(si.status())).append(" &ndash; ").append(h(si.detail())).append("</li>");
        }
        b.append("</ul>");
        long views = st.bundle.tables().stream().filter(t -> !t.kind().equals("TABLE")).count();
        if (views > 0) {
            b.append("<p>").append(views).append(" view(s) were found. Views are not included in the manifest in this release, so only the tables they read can be classified; "
                    + "those tables must be defined by a source.</p>");
        }
        List<com.example.casc.ingest.ProcedureTables.Missing> missing = com.example.casc.ingest.ProcedureTables.find(st.bundle);
        if (!missing.isEmpty()) {
            b.append("<p>These tables or views are used by procedures but are not defined by any source, so there is nothing to classify yet: ");
            for (int i = 0; i < missing.size(); i++) {
                b.append(i == 0 ? "" : ", ").append("<code>").append(h(missing.get(i).table())).append("</code>");
            }
            b.append(". Give their definitions in <a href=\"/wizard/1\">step 1</a> (a separate box for each).</p>");
        } else {
            long errors = st.bundle.findings().stream().filter(f -> f.severity() == com.example.casc.validation.Severity.ERROR).count();
            b.append("<p>").append(errors > 0 ? errors + " error(s) were reported while reading, see the findings in <a href=\"/wizard/1\">step 1</a>. " : "")
                    .append("Add sources that define tables (CREATE TABLE, a CSV or a data dictionary) or interfaces (OpenAPI) in <a href=\"/wizard/1\">step 1</a>.</p>");
        }
        return b.toString();
    }

    private void step3(HttpExchange x, Session s) throws IOException {
        WizardState st = s.state;
        StringBuilder b = new StringBuilder("<h1>Step 3: Classification and mapping</h1>");
        if (st.bundle == null || assetRows(st).isEmpty()) {
            b.append(emptyStep3(st));
            render(x, 200, s, 3, b.toString());
            return;
        }
        b.append("<p>Choose what goes into the manifest. Set each table's type, give every interface a direction "
                + "(<em>SOURCING</em>: the system consumes data, <em>DISTRIBUTION</em>: the system provides it) and the logical services it belongs to. "
                + "Interfaces without a direction are left out. Views are listed but not included in this release.</p>");
        Map<String, Integer> counts = new TreeMap<>();
        List<AssetRow> rows = assetRows(st);
        for (AssetRow r : rows) {
            if (r.table() != null && st.asset(r.key()).included) {
                counts.merge(AssetKeys.qualified(r.table()), 1, Integer::sum);
            }
        }
        b.append("<form method=\"post\" action=\"/wizard/3\" data-save=\"1\">").append(csrf(s)).append("<h2>Tables</h2><table><thead><tr><th>Include</th><th>Table</th>"
                + "<th>Source</th><th>Columns</th><th>Table type</th></tr></thead><tbody>");
        int idx = 0;
        List<String> dup = new ArrayList<>();
        for (AssetRow r : rows) {
            int i = idx++;
            if (r.table() == null) {
                continue;
            }
            Asset a = st.asset(r.key());
            boolean conflict = a.included && counts.getOrDefault(AssetKeys.qualified(r.table()), 0) > 1;
            if (conflict) {
                dup.add(AssetKeys.qualified(r.table()));
            }
            b.append("<tr").append(conflict ? " class=\"conflict\"" : "").append("><td><input type=\"hidden\" name=\"k").append(i).append("\" value=\"")
                    .append(h(r.key())).append("\">").append(box("inc" + i, "on", a.included)).append("</td><td>")
                    .append(h((r.table().schema() == null ? "" : r.table().schema() + ".") + r.table().name())).append("</td><td>")
                    .append(h(r.table().source() + ", " + r.table().location())).append("</td><td>").append(r.table().columns().size())
                    .append("</td><td>").append(sel("tt" + i, labels(TargetTableType.class, true), label(a.tableType))).append("</td></tr>");
        }
        b.append("</tbody></table>");
        if (!dup.isEmpty()) {
            b.append("<p class=\"banner-error\">Conflict: ").append(h(String.join(", ", new java.util.LinkedHashSet<>(dup))))
                    .append(" is defined by more than one included source. Exclude all but one.</p>");
        }
        long views = st.bundle.tables().stream().filter(t -> !t.kind().equals("TABLE")).count();
        if (views > 0) {
            b.append("<h2>Views (not included in this release)</h2><table><thead><tr><th>View</th><th>Reads</th></tr></thead><tbody>");
            for (RawTable t : st.bundle.tables()) {
                if (!t.kind().equals("TABLE")) {
                    b.append("<tr><td>").append(h(AssetKeys.qualified(t))).append("</td><td>")
                            .append(h(com.example.casc.wizard.Procedures.refs(t.uses(), st.bundle))).append("</td></tr>");
                }
            }
            b.append("</tbody></table>");
        }
        boolean anyIface = rows.stream().anyMatch(r -> r.iface() != null);
        if (anyIface) {
            b.append("<h2>Interfaces</h2><table><thead><tr><th>Include</th><th>Interface</th><th>Direction</th><th>Logical services (comma separated)</th></tr></thead><tbody>");
        }
        idx = 0;
        for (AssetRow r : rows) {
            int i = idx++;
            if (r.iface() == null) {
                continue;
            }
            Asset a = st.asset(r.key());
            RawInterface ri = r.iface();
            b.append("<tr><td><input type=\"hidden\" name=\"k").append(i).append("\" value=\"").append(h(r.key())).append("\">")
                    .append(box("inc" + i, "on", a.included)).append("</td><td>").append(h(ri.name())).append("<br><span class=\"muted\">")
                    .append(h(ri.method() + " " + ri.path())).append("</span>");
            b.append("<details><summary>Payload paths (").append(ri.fields().size()).append(")</summary><p class=\"muted\">")
                    .append(a.direction == null ? "Tick a path to exclude it. Choose a direction to see which paths are used."
                            : "Only " + ManifestAssembler.wantedRole(a.direction) + " paths are used. Tick a path to exclude it.").append("</p>");
            for (RawField fl : ri.fields()) {
                if (a.direction == null || ManifestAssembler.wantedRole(a.direction).equals(fl.role())) {
                    b.append("<div>").append(box("ex" + i, fl.path(), a.excludedFields.contains(fl.path()))).append(" <code>")
                            .append(h(fl.path())).append("</code> <span class=\"muted\">").append(h(fl.role() + (fl.dataType() == null ? "" : ", " + fl.dataType())))
                            .append("</span></div>");
                }
            }
            b.append("</details></td><td>").append(sel("dir" + i, labels(InterfaceType.class, true), label(a.direction))).append("</td><td>")
                    .append(txt("svc" + i, join(a.services), 30)).append("</td></tr>");
        }
        if (anyIface) {
            b.append("</tbody></table>");
        }
        b.append("<input type=\"hidden\" name=\"rows\" value=\"").append(rows.size()).append("\"><p class=\"muted\">Defined services: ")
                .append(h(st.serviceNames().isEmpty() ? "none (add them in step 2)" : join(st.serviceNames())))
                .append("</p><p><button type=\"submit\">Save</button> <button type=\"submit\" name=\"next\" value=\"/wizard/4\">Save and continue to step 4</button></p></form>");
        render(x, 200, s, 3, b.toString());
    }

    private void step3Post(HttpExchange x, Map<String, List<String>> f, Session s) throws IOException {
        WizardState st = s.state;
        Set<String> live = new HashSet<>();
        for (AssetRow r : assetRows(st)) {
            live.add(r.key());
        }
        int rows = intOf(first(f, "rows"), 0, 100_000);
        for (int i = 0; i < rows; i++) {
            String key = first(f, "k" + i);
            if (!live.contains(key)) {
                continue;
            }
            Asset a = st.asset(key);
            a.included = f.containsKey("inc" + i);
            if (f.containsKey("tt" + i)) {
                a.tableType = Enums.parse(TargetTableType.class, first(f, "tt" + i)).orElse(null);
            }
            if (f.containsKey("dir" + i)) {
                a.direction = Enums.parse(InterfaceType.class, first(f, "dir" + i)).orElse(null);
                a.services = csv(first(f, "svc" + i));
                a.excludedFields = new java.util.LinkedHashSet<>(f.getOrDefault("ex" + i, List.of()));
            }
        }
        flash(s.state, "Classification saved.", false);
        saved(x, s.state, "/wizard/3");
    }

    // ------------------------------------------------------------------ step 4: governance

    private void step4(HttpExchange x, Session s) throws IOException {
        WizardState st = s.state;
        StringBuilder b = new StringBuilder("<h1>Step 4: Governance</h1>");
        b.append("<p>Define logical elements, data entities and transformations, then open each table or interface to map fields, edit descriptions "
                + "and make sensitivity decisions. Suggestions are never applied for you.</p>");
        b.append("<form method=\"post\" action=\"/wizard/4\" data-save=\"1\">").append(csrf(s));
        b.append("<p class=\"notice\"><strong>Do not want to enter details?</strong> <button type=\"submit\" name=\"bulk\" value=\"defaults\">Fill defaults for every column of every included table and interface</button> "
                + "<span class=\"muted\">Saves this page first. Only empty entries are filled (source description, matching element, sensitive data = No unless the name resembles sensitive data). "
                + "You can still edit each column, or apply defaults one by one on its page. The result is listed under each table below.</span></p>");
        int listAt = b.length();

        b.append("<h2>Logical data elements</h2><table><thead><tr><th>Name</th><th>Description</th><th>DGC concept</th><th>DGC domain</th>"
                + "<th>Logical services</th><th>System key</th><th>Delete</th></tr></thead><tbody>");
        int ne = st.elements.size() + 3;
        for (int i = 0; i < ne; i++) {
            WizardState.Element e = i < st.elements.size() ? st.elements.get(i) : new WizardState.Element();
            b.append("<tr><td>").append(txt("en" + i, e.name, 22)).append("</td><td>").append(txt("ed" + i, e.description, 28)).append("</td><td>")
                    .append(txt("ec" + i, e.concept, 14)).append("</td><td>").append(txt("eo" + i, e.domain, 14)).append("</td><td>")
                    .append(txt("es" + i, join(e.services), 18)).append("</td><td>").append(txt("ek" + i, e.systemKey, 14)).append("</td><td>")
                    .append(i < st.elements.size() ? box("ex" + i, "on", false) : "").append("</td></tr>");
        }
        b.append("</tbody></table><input type=\"hidden\" name=\"ne\" value=\"").append(ne).append("\">");

        List<String[]> suggestions = suggestions(st);
        if (!suggestions.isEmpty()) {
            b.append("<h3>Suggested elements (not confirmed)</h3><p class=\"muted\">Tick the ones you want to add, or tick Select all, and correct the proposed names. "
                    + "A suggestion never maps a column to an element by itself.</p><p>").append(selectAll("sgAll", "sg", "Select all suggested elements"))
                    .append("</p><table><thead><tr><th>Add</th><th>Proposed name</th><th>Derived from</th></tr></thead><tbody>");
            for (int i = 0; i < suggestions.size(); i++) {
                String[] sg = suggestions.get(i);
                b.append("<tr><td>").append(boxG("sg" + i, "on", false, "sg")).append("</td><td>").append(txt("sn" + i, sg[0], 30))
                        .append("<input type=\"hidden\" name=\"sd").append(i).append("\" value=\"").append(h(sg[2])).append("\"></td><td>")
                        .append(h(sg[1])).append("</td></tr>");
            }
            b.append("</tbody></table><input type=\"hidden\" name=\"nsg\" value=\"").append(suggestions.size()).append("\">");
        }

        b.append("<h2>Data entities</h2><table><thead><tr><th>Name</th><th>Description</th><th>Logical services</th><th>Elements</th><th>System key</th><th>Delete</th></tr></thead><tbody>");
        int nent = st.entities.size() + 2;
        for (int i = 0; i < nent; i++) {
            WizardState.Entity e = i < st.entities.size() ? st.entities.get(i) : new WizardState.Entity();
            b.append("<tr><td>").append(txt("tn" + i, e.name, 22)).append("</td><td>").append(txt("td" + i, e.description, 26)).append("</td><td>")
                    .append(txt("ts" + i, join(e.services), 16)).append("</td><td>").append(txt("te" + i, join(e.elements), 22)).append("</td><td>")
                    .append(txt("tk" + i, e.systemKey, 12)).append("</td><td>").append(i < st.entities.size() ? box("tx" + i, "on", false) : "").append("</td></tr>");
        }
        b.append("</tbody></table><input type=\"hidden\" name=\"nent\" value=\"").append(nent).append("\">");
        if (st.bundle != null) {
            Set<String> have = new HashSet<>();
            st.entities.forEach(e -> have.add(e.name.toLowerCase(Locale.ROOT)));
            List<RawMetadataBundle.RawStructure> cands = st.bundle.structures().stream().filter(c -> !have.contains(c.name().toLowerCase(Locale.ROOT))).toList();
            if (!cands.isEmpty()) {
                b.append("<h3>Structure candidates from the sources</h3><p class=\"muted\">Tick a structure to add it as a data entity (name and description only).</p><p>")
                        .append(selectAll("csAll", "cs", "Select all structures")).append("</p><ul>");
                for (int i = 0; i < cands.size(); i++) {
                    b.append("<li>").append(boxG("cs" + i, cands.get(i).name(), false, "cs")).append(" ").append(h(cands.get(i).name())).append(" <span class=\"muted\">(")
                            .append(cands.get(i).fields().size()).append(" fields)</span><input type=\"hidden\" name=\"cn").append(i).append("\" value=\"").append(h(cands.get(i).name()))
                            .append("\"><input type=\"hidden\" name=\"cd").append(i).append("\" value=\"")
                            .append(h(cands.get(i).description())).append("\"></li>");
                }
                b.append("</ul><input type=\"hidden\" name=\"ncs\" value=\"").append(cands.size()).append("\">");
            }
        }

        List<com.example.casc.ingest.RawMetadataBundle.RawProcedure> procs = com.example.casc.wizard.Procedures.open(st);
        b.append("<h2>Transformations</h2>");
        if (!procs.isEmpty()) {
            b.append("<details open><summary><strong>").append(procs.size()).append(" stored procedure(s), function(s) or trigger(s) found in your SQL</strong></summary>"
                    + "<p class=\"muted\">They were scanned, never run. The tables they read and write are hints found in the code. Tick the ones that belong in the manifest as a transformation "
                    + "(the hints go into its description; you add source and target <em>elements</em> below yourself, because they are data elements, not tables).</p><ul>");
            for (int i = 0; i < procs.size(); i++) {
                var p = procs.get(i);
                b.append("<li><label>").append(box("pr" + i, "on", false)).append(" <code>").append(h(com.example.casc.wizard.Procedures.name(p))).append("</code></label> ")
                        .append("<span class=\"muted\">").append(h(p.kind().toLowerCase(java.util.Locale.ROOT))).append(", ").append(h(p.source())).append(", ").append(h(p.location()))
                        .append("</span><br>Reads: ").append(h(p.reads().isEmpty() ? "(none found)" : String.join(", ", p.reads())))
                        .append(" &middot; Writes: ").append(h(p.writes().isEmpty() ? "(none found)" : String.join(", ", p.writes())))
                        .append(p.calls().isEmpty() ? "" : " &middot; Calls: " + h(String.join(", ", p.calls())))
                        .append(p.dynamicSql() ? " <span class=\"hint\">builds SQL at run time: the lists may be incomplete</span>" : "")
                        .append("<input type=\"hidden\" name=\"prn").append(i).append("\" value=\"").append(h(com.example.casc.wizard.Procedures.name(p))).append("\"></li>");
            }
            b.append("</ul><input type=\"hidden\" name=\"npr\" value=\"").append(procs.size()).append("\"></details>");
        }
        b.append("<table><thead><tr><th>Name</th><th>Description</th><th>Source elements</th><th>Target elements</th><th>System key</th><th>Delete</th></tr></thead><tbody>");
        int nx = st.transformations.size() + 2;
        for (int i = 0; i < nx; i++) {
            WizardState.Transform t = i < st.transformations.size() ? st.transformations.get(i) : new WizardState.Transform();
            b.append("<tr><td>").append(txt("xn" + i, t.name, 20)).append("</td><td>").append(txt("xd" + i, t.description, 26)).append("</td><td>")
                    .append(txt("xs" + i, join(t.sources), 20)).append("</td><td>").append(txt("xt" + i, join(t.targets), 20)).append("</td><td>")
                    .append(txt("xk" + i, t.systemKey, 12)).append("</td><td>").append(i < st.transformations.size() ? box("xx" + i, "on", false) : "").append("</td></tr>");
        }
        b.append("</tbody></table><input type=\"hidden\" name=\"nx\" value=\"").append(nx).append("\">");
        b.append("<p class=\"muted\">Lists are comma separated names. References are checked by validation in step 5.</p><p><button type=\"submit\">Save</button> <button type=\"submit\" name=\"next\" value=\"/wizard/5\">Save and continue to step 5</button></p></form>");

        int listFrom = b.length();
        b.append("<h2>Map fields, descriptions and sensitivity</h2>");
        List<AssetRow> rows = assetRows(st);
        boolean any = false;
        b.append("<ul>");
        for (AssetRow r : rows) {
            Asset a = st.asset(r.key());
            if (!a.included || (r.iface() != null && a.direction == null)) {
                continue;
            }
            any = true;
            String name = r.table() != null ? (r.table().schema() == null ? "" : r.table().schema() + ".") + r.table().name() : r.iface().name();
            List<String[]> items = governedItems(st, r);
            Map<String, Gov> govs = r.table() != null ? st.columns : st.fields;
            int withDesc = 0;
            int withElement = 0;
            int withAttestation = 0;
            for (String[] it : items) {
                Gov g = govs.get(AssetKeys.column(r.key(), it[0]));
                if (g != null) {
                    withDesc += g.description.isBlank() ? 0 : 1;
                    withElement += g.element.isBlank() ? 0 : 1;
                    withAttestation += g.attestation == null ? 0 : 1;
                }
            }
            b.append("<li><a href=\"/wizard/4/asset?k=").append(URLEncoder.encode(r.key(), StandardCharsets.UTF_8)).append("\">").append(h(name))
                    .append("</a> <span class=\"muted\">(").append(r.table() != null ? "table" : "interface").append(", ").append(items.size())
                    .append(r.table() != null ? " columns" : " paths").append(")</span><br><span class=\"muted\">Filled in: descriptions ").append(withDesc).append(" of ")
                    .append(items.size()).append(" &middot; logical elements ").append(withElement).append(" of ").append(items.size())
                    .append(" &middot; sensitive-data decisions ").append(withAttestation).append(" of ").append(items.size()).append("</span></li>");
        }
        b.append("</ul>");
        if (!any) {
            b.append("<p class=\"muted\">No included tables or interfaces with a direction. Finish <a href=\"/wizard/3\">step 3</a> first.</p>");
        }
        String listHtml = b.substring(listFrom);
        b.setLength(listFrom);
        b.insert(listAt, listHtml);
        if (st.bundle != null && (!st.bundle.lineage().isEmpty() || st.bundle.notes().stream().anyMatch(n -> n.kind().equals("LINEAGE_TEXT")))) {
            b.append("<h2>Lineage review</h2><p class=\"muted\">These were found in the sources. They are not written to the manifest because the official "
                    + "sourcedFromColumns shape is unconfirmed. If you know the right structure, enter it as JSON on a column's page.</p><ul>");
            for (RawMetadataBundle.LineageHint l : st.bundle.lineage()) {
                b.append("<li>").append(h(l.target() + " \u2190 " + l.source() + " (" + l.origin() + ", " + l.location() + ")")).append("</li>");
            }
            for (RawMetadataBundle.RawNote n : st.bundle.notes()) {
                if (n.kind().equals("LINEAGE_TEXT")) {
                    b.append("<li>").append(h(n.text() + " (" + n.source() + ", " + n.location() + ")")).append("</li>");
                }
            }
            b.append("</ul>");
        }
        b.append("<p><a class=\"button\" href=\"/wizard/5\">Continue to step 5</a></p>");
        render(x, 200, s, 4, b.toString());
    }

    /** {proposed name, derived from, description}. Candidate terms first, then repeated column names. */
    private List<String[]> suggestions(WizardState st) {
        List<String[]> out = new ArrayList<>();
        if (st.bundle == null) {
            return out;
        }
        Set<String> have = new HashSet<>();
        st.elementNames().forEach(n -> have.add(n.toLowerCase(Locale.ROOT)));
        Set<String> seen = new HashSet<>();
        for (RawMetadataBundle.RawTerm t : st.bundle.terms()) {
            String name = NameSuggester.suggest(t.name()).isBlank() ? t.name() : (t.name().contains(" ") ? t.name() : NameSuggester.suggest(t.name()));
            if (!have.contains(name.toLowerCase(Locale.ROOT)) && seen.add(name.toLowerCase(Locale.ROOT))) {
                out.add(new String[] {name, "term " + t.name() + " (" + t.source() + ", " + t.location() + ")", t.description() == null ? "" : t.description()});
            }
        }
        Map<String, Integer> cols = new TreeMap<>();
        for (RawTable t : st.bundle.tables()) {
            if (t.kind().equals("TABLE") && st.asset(AssetKeys.table(t)).included) {
                for (RawColumn c : t.columns()) {
                    cols.merge(c.name(), 1, Integer::sum);
                }
            }
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(cols.entrySet());
        sorted.sort((a, b) -> b.getValue() != a.getValue().intValue() ? b.getValue() - a.getValue() : a.getKey().compareTo(b.getKey()));
        int added = 0;
        for (Map.Entry<String, Integer> e : sorted) {
            String name = NameSuggester.suggest(e.getKey());
            if (!name.isBlank() && !have.contains(name.toLowerCase(Locale.ROOT)) && seen.add(name.toLowerCase(Locale.ROOT)) && added++ < 40) {
                out.add(new String[] {name, "column " + e.getKey() + (e.getValue() > 1 ? " in " + e.getValue() + " tables" : ""), ""});
            }
        }
        return out;
    }

    private void step4Post(HttpExchange x, Map<String, List<String>> f, Session s) throws IOException {
        WizardState st = s.state;
        List<WizardState.Element> els = new ArrayList<>();
        int ne = intOf(first(f, "ne"), 0, 5000);
        for (int i = 0; i < ne; i++) {
            if (f.containsKey("ex" + i) || first(f, "en" + i).isBlank()) {
                continue;
            }
            WizardState.Element e = new WizardState.Element();
            e.name = first(f, "en" + i).trim();
            e.description = first(f, "ed" + i).trim();
            e.concept = first(f, "ec" + i).trim();
            e.domain = first(f, "eo" + i).trim();
            e.services = csv(first(f, "es" + i));
            e.systemKey = first(f, "ek" + i).trim();
            els.add(e);
        }
        Set<String> have = new HashSet<>();
        els.forEach(e -> have.add(e.name.toLowerCase(Locale.ROOT)));
        int nsg = intOf(first(f, "nsg"), 0, 5000);
        for (int i = 0; i < nsg; i++) {
            String name = first(f, "sn" + i).trim();
            if ((f.containsKey("sgAll") || f.containsKey("sg" + i)) && !name.isBlank() && have.add(name.toLowerCase(Locale.ROOT))) {
                WizardState.Element e = new WizardState.Element();
                e.name = name;
                e.description = first(f, "sd" + i).trim();
                els.add(e);
            }
        }
        List<WizardState.Entity> ents = new ArrayList<>();
        int nent = intOf(first(f, "nent"), 0, 5000);
        for (int i = 0; i < nent; i++) {
            if (f.containsKey("tx" + i) || first(f, "tn" + i).isBlank()) {
                continue;
            }
            WizardState.Entity e = new WizardState.Entity();
            e.name = first(f, "tn" + i).trim();
            e.description = first(f, "td" + i).trim();
            e.services = csv(first(f, "ts" + i));
            e.elements = csv(first(f, "te" + i));
            e.systemKey = first(f, "tk" + i).trim();
            ents.add(e);
        }
        Set<String> haveEnt = new HashSet<>();
        ents.forEach(e -> haveEnt.add(e.name.toLowerCase(Locale.ROOT)));
        int ncs = intOf(first(f, "ncs"), 0, 5000);
        for (int i = 0; i < ncs; i++) {
            String name = f.containsKey("csAll") ? first(f, "cn" + i).trim() : first(f, "cs" + i).trim();
            if (!name.isEmpty() && haveEnt.add(name.toLowerCase(Locale.ROOT))) {
                WizardState.Entity e = new WizardState.Entity();
                e.name = name;
                e.description = first(f, "cd" + i).trim();
                ents.add(e);
            }
        }
        List<WizardState.Transform> xs = new ArrayList<>();
        int nx = intOf(first(f, "nx"), 0, 5000);
        for (int i = 0; i < nx; i++) {
            if (f.containsKey("xx" + i) || first(f, "xn" + i).isBlank()) {
                continue;
            }
            WizardState.Transform t = new WizardState.Transform();
            t.name = first(f, "xn" + i).trim();
            t.description = first(f, "xd" + i).trim();
            t.sources = csv(first(f, "xs" + i));
            t.targets = csv(first(f, "xt" + i));
            t.systemKey = first(f, "xk" + i).trim();
            xs.add(t);
        }
        st.elements.clear();
        st.elements.addAll(els);
        st.entities.clear();
        st.entities.addAll(ents);
        int npr = intOf(first(f, "npr"), 0, 5000);
        if (npr > 0 && st.bundle != null) {
            List<com.example.casc.ingest.RawMetadataBundle.RawProcedure> offered = new ArrayList<>(st.bundle.procedures());
            for (int i = 0; i < npr; i++) {
                String pname = first(f, "prn" + i);
                if (!f.containsKey("pr" + i) || pname.isBlank()) {
                    continue;
                }
                for (var p : offered) {
                    if (com.example.casc.wizard.Procedures.name(p).equals(pname) && xs.stream().noneMatch(t -> t.name.equalsIgnoreCase(pname))) {
                        WizardState.Transform t = new WizardState.Transform();
                        t.name = pname;
                        t.description = com.example.casc.wizard.Procedures.description(p, st.bundle);
                        xs.add(t);
                    }
                }
            }
        }
        st.transformations.clear();
        st.transformations.addAll(xs);
        if (first(f, "bulk").equals("defaults")) {
            flash(st, "Governance definitions saved. " + fillAll(st), false);
        } else {
            flash(st, "Governance definitions saved.", false);
        }
        saved(x, st, "/wizard/4");
    }

    // ------------------------------------------------------------------ step 4: one table or interface

    private AssetRow findAsset(WizardState st, String key) {
        for (AssetRow r : assetRows(st)) {
            if (r.key().equals(key)) {
                return r;
            }
        }
        return null;
    }

    /** {name, type, existing description} for the columns or fields of the asset, in source order. */
    private List<String[]> governedItems(WizardState st, AssetRow r) {
        List<String[]> out = new ArrayList<>();
        if (r.table() != null) {
            for (RawColumn c : r.table().columns()) {
                out.add(new String[] {c.name(), c.dataType() == null ? "" : c.dataType(), c.description() == null ? "" : c.description()});
            }
        } else {
            Asset a = st.asset(r.key());
            for (RawField fl : r.iface().fields()) {
                if (a.direction != null && ManifestAssembler.wantedRole(a.direction).equals(fl.role()) && !a.excludedFields.contains(fl.path())) {
                    out.add(new String[] {fl.path(), fl.dataType() == null ? "" : fl.dataType(), fl.description() == null ? "" : fl.description()});
                }
            }
        }
        return out;
    }

    private void asset(HttpExchange x, Session s) throws IOException {
        WizardState st = s.state;
        String key = WebServer.query(x, "k", "");
        AssetRow r = findAsset(st, key);
        if (r == null) {
            web.text(x, 404, "Unknown table or interface. Open it from step 4.");
            return;
        }
        int page = intOf(WebServer.query(x, "p", "0"), 0, 100_000);
        List<String[]> items = governedItems(st, r);
        int from = Math.min(page * ROWS_PER_PAGE, items.size());
        int to = Math.min(from + ROWS_PER_PAGE, items.size());
        boolean isTable = r.table() != null;
        String title = isTable ? (r.table().schema() == null ? "" : r.table().schema() + ".") + r.table().name() : r.iface().name();
        StringBuilder b = new StringBuilder("<h1>Step 4: ").append(h(title)).append("</h1><p><a href=\"/wizard/4\">Back to step 4</a></p>");
        b.append("<p class=\"muted\">Hints flag names that resemble sensitive data. They only prompt a review: nothing is set or cleared for you. "
                + "A sensitive-data attestation of Yes needs at least one PII element and one data subject category.</p>");
        List<String> elementNames = new ArrayList<>(List.of(""));
        elementNames.addAll(st.elementNames());
        b.append("<form method=\"post\" action=\"/wizard/4/asset\" data-save=\"1\">").append(csrf(s)).append("<input type=\"hidden\" name=\"k\" value=\"").append(h(key))
                .append("\"><input type=\"hidden\" name=\"p\" value=\"").append(page).append("\"><input type=\"hidden\" name=\"from\" value=\"").append(from)
                .append("\"><p class=\"notice\"><button type=\"submit\" name=\"bulk\" value=\"all\">Fill defaults for every " + (isTable ? "column" : "path") + " of this " + (isTable ? "table" : "interface")
                + "</button> <span class=\"muted\">Only empty entries are filled. What you typed on this page is saved first.</span></p><table><thead><tr><th>").append(isTable ? "Column" : "Payload path").append("</th><th>Source description</th><th>Description to use</th>"
                        + "<th>Logical element</th><th>Sensitive data</th><th>PII elements (comma separated)</th><th>Data subject categories</th>")
                .append(isTable ? "<th>Lineage JSON (unverified)</th>" : "").append("<th>Use defaults<br>").append(selectAll("dfAll", "df", "All on this page")).append("</th></tr></thead><tbody>");
        for (int i = from; i < to; i++) {
            String[] it = items.get(i);
            Gov g = (isTable ? st.columns : st.fields).getOrDefault(AssetKeys.column(key, it[0]), new Gov());
            List<String> opts = new ArrayList<>(elementNames);
            if (!g.element.isBlank() && !opts.contains(g.element)) {
                opts.add(g.element);
            }
            String hint = PiiHints.hint(it[0]);
            b.append("<tr><td><input type=\"hidden\" name=\"c").append(i).append("\" value=\"").append(h(it[0])).append("\"><code>").append(h(it[0])).append("</code>")
                    .append(it[1].isEmpty() ? "" : "<br><span class=\"muted\">" + h(it[1]) + "</span>")
                    .append(hint == null ? "" : "<br><span class=\"hint\">review: " + h(hint) + "</span>").append("</td><td>").append(h(it[2])).append("</td><td>")
                    .append(txt("d" + i, g.description, 24)).append("</td><td>").append(sel("l" + i, opts, g.element)).append("</td><td>")
                    .append(sel("a" + i, labels(Attestation.class, true), label(g.attestation))).append("</td><td>").append(txt("p" + i, join(g.pii), 18)).append("</td><td>");
            for (DataSubjectCategory c : DataSubjectCategory.values()) {
                b.append("<label>").append(box("t" + i, c.label(), g.categories.contains(c))).append(" ").append(h(c.label())).append("</label><br>");
            }
            b.append("</td>");
            if (isTable) {
                b.append("<td>").append(txt("n" + i, g.lineageJson, 18)).append("</td>");
            }
            b.append("<td>").append(boxG("df" + i, "on", false, "df")).append("</td></tr>");
        }
        b.append("</tbody></table>");
        if (items.isEmpty()) {
            b.append("<p class=\"muted\">There are no ").append(isTable ? "columns" : "paths").append(" to review.</p>");
        }
        int pages = (items.size() + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE;
        if (pages > 1) {
            b.append("<p>Page ").append(page + 1).append(" of ").append(pages).append(": ");
            for (int p = 0; p < pages; p++) {
                b.append(p == page ? "<strong>" + (p + 1) + "</strong> " : "<a href=\"/wizard/4/asset?k=" + URLEncoder.encode(key, StandardCharsets.UTF_8)
                        + "&p=" + p + "\">" + (p + 1) + "</a> ");
            }
            b.append("</p>");
        }
        b.append("<p><button type=\"submit\">Save this page</button> <button type=\"submit\" name=\"next\" value=\"/wizard/4\">Save and back to step 4</button> "
                + "<button type=\"submit\" name=\"bulk\" value=\"all\">Save and fill defaults for every " + (isTable ? "column" : "path") + " of this " + (isTable ? "table" : "interface") + "</button></p>"
                + "<p class=\"muted\">Defaults fill only empty entries and never change what you typed or chose: the description from the source, the logical element whose name equals "
                + "the suggested name for the column (if you defined it), and sensitive data = No for names that do not resemble sensitive data. Columns flagged for review are left open.</p></form>");
        render(x, 200, s, 4, b.toString());
    }

    private void assetPost(HttpExchange x, Map<String, List<String>> f, Session s) throws IOException {
        WizardState st = s.state;
        String key = first(f, "k");
        AssetRow r = findAsset(st, key);
        if (r == null) {
            web.text(x, 404, "Unknown table or interface.");
            return;
        }
        boolean isTable = r.table() != null;
        Set<String> valid = new HashSet<>();
        for (String[] it : governedItems(st, r)) {
            valid.add(it[0]);
        }
        Map<String, Gov> target = isTable ? st.columns : st.fields;
        Map<String, String> sourceDesc = new HashMap<>();
        for (String[] it : governedItems(st, r)) {
            sourceDesc.put(it[0], it[2]);
        }
        int from = intOf(first(f, "from"), 0, 1_000_000);
        for (int i = from; i < from + ROWS_PER_PAGE; i++) {
            String name = first(f, "c" + i);
            if (name.isEmpty() || !valid.contains(name)) {
                continue;
            }
            Gov g = new Gov();
            g.description = first(f, "d" + i).trim();
            g.element = first(f, "l" + i).trim();
            g.attestation = Enums.parse(Attestation.class, first(f, "a" + i)).orElse(null);
            g.pii = csv(first(f, "p" + i));
            for (String c : f.getOrDefault("t" + i, List.of())) {
                Enums.parse(DataSubjectCategory.class, c).ifPresent(g.categories::add);
            }
            g.lineageJson = isTable ? first(f, "n" + i).trim() : "";
            if (f.containsKey("dfAll") || f.containsKey("df" + i)) {
                GovDefaults.fill(st, g, name, sourceDesc.get(name));
            }
            String k = AssetKeys.column(key, name);
            if (g.isEmpty()) {
                target.remove(k);
            } else {
                target.put(k, g);
            }
        }
        if (first(f, "bulk").equals("all")) {
            int n = applyDefaults(st, r);
            flash(st, "Saved. Defaults were filled in for " + n + " " + (isTable ? "column(s)" : "path(s)") + " of this " + (isTable ? "table" : "interface") + ".", false);
        } else {
            flash(st, "Saved.", false);
        }
        saved(x, st, "/wizard/4/asset?k=" + URLEncoder.encode(key, StandardCharsets.UTF_8) + "&p=" + intOf(first(f, "p"), 0, 100_000));
    }

    /** Fills empty entries of every column or path of one asset with the defaults. Returns how many columns changed. */
    private int applyDefaults(WizardState st, AssetRow r) {
        boolean isTable = r.table() != null;
        Map<String, Gov> target = isTable ? st.columns : st.fields;
        int n = 0;
        for (String[] it : governedItems(st, r)) {
            String k = AssetKeys.column(r.key(), it[0]);
            Gov g = target.getOrDefault(k, new Gov());
            if (GovDefaults.fill(st, g, it[0], it[2])) {
                target.put(k, g);
                n++;
            }
        }
        return n;
    }

    /** Fills empty entries of every included table and interface; returns a message that says what changed. */
    private String fillAll(WizardState st) {
        int n = 0;
        int assets = 0;
        for (AssetRow r : assetRows(st)) {
            Asset a = st.asset(r.key());
            if (!a.included || (r.iface() != null && a.direction == null)) {
                continue;
            }
            assets++;
            n += applyDefaults(st, r);
        }
        return "Defaults were filled in for " + n + " column(s) or path(s) in " + assets + " table(s) and interface(s). Anything you had already entered was kept.";
    }

    private void defaultsAll(HttpExchange x, Session s) throws IOException {
        flash(s.state, fillAll(s.state), false);
        redirect(x, "/wizard/4");
    }

    // ------------------------------------------------------------------ step 5: validate and export

    private void step5(HttpExchange x, Session s) throws Exception {
        WizardState st = s.state;
        String format = WebServer.query(x, "f", "json");
        WizardService.Review rv;
        try {
            rv = svc.review(st, format);
        } catch (CapabilityUnavailableException e) {
            flash(st, e.getMessage(), true);
            redirect(x, "/wizard/5");
            return;
        }
        ExportResult r = rv.result();
        ValidationReport rep = r.report();
        List<Finding> unresolved = rep.warnings().stream().filter(w -> w.code().equals("UNRESOLVED_DECISION")).toList();
        List<Finding> warnings = rep.warnings().stream().filter(w -> !w.code().equals("UNRESOLVED_DECISION")).toList();
        StringBuilder b = new StringBuilder("<h1>Step 5: Validation and export</h1>");
        b.append("<p>Errors: ").append(rep.errors().size()).append(" &middot; Warnings: ").append(warnings.size()).append(" &middot; Unresolved decisions: ")
                .append(unresolved.size()).append(" &middot; Info: ").append(rep.infos().size()).append(" &middot; Validation level: ").append(h(r.validationLevel()))
                .append(" &middot; Profile: ").append(h(r.profile().name())).append(" (provisional, not confirmed against the official specification)</p>");
        b.append("<p class=\"").append(r.exportable() ? "banner-ok" : "banner-error").append("\">")
                .append(r.exportable() ? "No errors found by the local checks. This is not proof of acceptance by the FDC service."
                        : rep.errors().size() + " error(s) must be fixed before export.").append("</p>");
        b.append("<details><summary>System context (kept outside the manifest) and enabled capabilities</summary><ul><li>EON ID: ").append(h(st.system.eonId.isBlank() ? "(not set)" : st.system.eonId))
                .append("</li><li>System name: ").append(h(st.system.name.isBlank() ? "(not set)" : st.system.name)).append("</li></ul><p>Available: ");
        List<String> avail = new ArrayList<>();
        List<String> unavail = new ArrayList<>();
        for (Capability c : new CapabilityService().all()) {
            (c.status() == Capability.Status.AVAILABLE ? avail : unavail).add(c.name());
        }
        b.append(h(String.join("; ", avail))).append("</p><p>Unavailable or planned: ").append(h(String.join("; ", unavail))).append("</p></details>");
        WebServer.section(b, "Errors", rep.errors(), true);
        WebServer.section(b, "Warnings", warnings, true);
        b.append("<h3>Unresolved decisions (").append(rv.decisions().stream().filter(d -> !d.acknowledgeable() || !st.acknowledged.contains(d.id())).count()).append(" open)</h3>");
        b.append("<form method=\"post\" action=\"/wizard/5/ack\">").append(csrf(s)).append("<ul>");
        for (Reconciler.Decision d : rv.decisions()) {
            b.append("<li>");
            if (d.acknowledgeable()) {
                b.append(box("ack", d.id(), st.acknowledged.contains(d.id()))).append(" ");
            }
            b.append(h(d.message())).append(d.acknowledgeable() ? "" : " <strong>(must be resolved, not acknowledged)</strong>").append("</li>");
        }
        b.append("</ul><p><button type=\"submit\">Save acknowledgements</button></p></form>");
        WebServer.section(b, "Info", rep.infos(), false);
        b.append("<h2>Preview</h2><form method=\"get\" action=\"/wizard/5\"><label>Format ").append(sel("f", svc.export().formats(), r.format()))
                .append("</label> <button type=\"submit\">Refresh</button></form>");
        boolean cut = r.content().length() > PREVIEW_LIMIT;
        if (cut) {
            b.append("<p class=\"muted\">The preview shows the first ").append(PREVIEW_LIMIT).append(" of ").append(r.content().length())
                    .append(" characters. The download contains the complete manifest.</p>");
        }
        b.append("<pre id=\"previewText\">").append(h(cut ? r.content().substring(0, PREVIEW_LIMIT) : r.content())).append("</pre>");
        b.append("<form method=\"post\" action=\"/wizard/5/download\">").append(csrf(s)).append("<input type=\"hidden\" name=\"f\" value=\"").append(h(r.format())).append("\">");
        if (!r.exportable()) {
            b.append("<label>").append(box("allowInvalid", "on", false)).append(" Download anyway (output is incomplete or invalid)</label> ");
        }
        b.append("<button type=\"submit\">Download ").append(h(r.format())).append("</button>");
        if (clipboard && !cut) {
            b.append(" <button type=\"button\" id=\"copyBtn\">Copy to clipboard</button>");
        }
        b.append("</form>");
        b.append("<form method=\"post\" action=\"/wizard/5/keys\">").append(csrf(s))
                .append("<p class=\"muted\">System keys are optional. This fills in only the missing ones for services, elements, interfaces, entities and transformations, "
                        + "as lower-case slugs with a kind prefix and a number on collision. Keys you typed are never changed.</p><button type=\"submit\">Generate missing system keys</button></form>");
        b.append("<p><a class=\"button\" href=\"/wizard/trace\">See how this manifest was built</a> "
                + "<span class=\"muted\">Where every value comes from: your sources or your decisions.</span></p>");
        b.append("<p><a class=\"button\" href=\"/wizard/6\">Continue to step 6: Dataset manifests</a> "
                + "<span class=\"muted\">Optional: one manifest per table with a <code>datasets</code> section.</span></p>");
        render(x, 200, s, 5, b.toString());
    }

    private void trace(HttpExchange x, Session s) throws Exception {
        WizardState st = s.state;
        WizardService.Review rv;
        try {
            rv = svc.review(st, "json");
        } catch (CapabilityUnavailableException e) {
            flash(st, e.getMessage(), true);
            redirect(x, "/wizard/5");
            return;
        }
        var rep = rv.result().report();
        long open = rv.decisions().stream().filter(d -> !d.acknowledgeable() || !st.acknowledged.contains(d.id())).count();
        boolean gaps = WebServer.query(x, "gaps", "").equals("1");
        String body = TracePage.render(Provenance.build(st), gaps, String.valueOf(rep.errors().size()), String.valueOf(rep.warnings().stream()
                .filter(w -> !w.code().equals("UNRESOLVED_DECISION")).count()), String.valueOf(open));
        String toggle = gaps ? "<p><a class=\"button\" href=\"/wizard/trace\">Show all columns</a></p>"
                : "<p><a class=\"button\" href=\"/wizard/trace?gaps=1\">Show only columns with gaps</a></p>";
        render(x, 200, s, 5, body.replace("<h2>Tables</h2>", "<h2>Tables</h2>" + toggle));
    }

    private void ack(HttpExchange x, Map<String, List<String>> f, Session s) throws Exception {
        WizardState st = s.state;
        WizardService.Review rv = svc.review(st, "json");
        Set<String> allowed = new HashSet<>();
        for (Reconciler.Decision d : rv.decisions()) {
            if (d.acknowledgeable()) {
                allowed.add(d.id());
            }
        }
        st.acknowledged.clear();
        for (String id : f.getOrDefault("ack", List.of())) {
            if (allowed.contains(id)) {
                st.acknowledged.add(id);
            }
        }
        flash(st, "Acknowledgements saved.", false);
        redirect(x, "/wizard/5");
    }

    private void keys(HttpExchange x, Session s) throws IOException {
        int n = svc.generateKeys(s.state);
        flash(s.state, n + " system key(s) generated.", false);
        redirect(x, "/wizard/5");
    }

    private void download(HttpExchange x, Map<String, List<String>> f, Session s) throws Exception {
        WizardState st = s.state;
        WizardService.Review rv;
        try {
            rv = svc.review(st, first(f, "f").isBlank() ? "json" : first(f, "f"));
        } catch (CapabilityUnavailableException e) {
            flash(st, e.getMessage(), true);
            redirect(x, "/wizard/5");
            return;
        }
        if (!rv.result().exportable() && !f.containsKey("allowInvalid")) {
            flash(st, "Download blocked: " + rv.result().report().errors().size() + " error(s) remain. Fix them, or tick 'Download anyway'.", true);
            redirect(x, "/wizard/5");
            return;
        }
        x.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"manifest." + rv.result().fileExtension() + "\"");
        web.send(x, 200, rv.result().contentType(), rv.result().content().getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ dataset manifests

    private static final int DATASET_PREVIEW = 4000;

    private void datasets(HttpExchange x, Session s) throws Exception {
        WizardState st = s.state;
        WizardState.Datasets d = st.datasets;
        var manifest = svc.assemble(st).manifest();
        List<com.example.casc.ingest.ManifestTables.Table> tables = DatasetService.tables(manifest);
        StringBuilder b = new StringBuilder("<h1>Step 6: Dataset manifests</h1>");
        b.append("<p>Each included table gets its own manifest with a <code>datasets</code> section (format ResultSet), named <em>database.schema.table</em>. "
                + "Leave database and schema empty to use <code>a2</code> and <code>dbo</code>. A domain can be written as <code>Account (Operations DGC Glossary)</code>. "
                + "Values typed for a table replace the defaults. Nothing here changes the CasC manifest of step 5.</p>");
        if (tables.isEmpty()) {
            b.append("<p class=\"banner-error\">The manifest has no tables yet. Include at least one table or interface in steps 3 and 4.</p>")
                    .append("<p><a class=\"button\" href=\"/wizard/5\">Back to step 5</a></p>");
            render(x, 200, s, 6, b.toString());
            return;
        }
        b.append(valueListsForm(s)).append(suggestionLegend(st));
        Map<ValueKind, ValueList> lists = new EnumMap<>(ValueKind.class);
        for (ValueKind k : ValueKind.values()) {
            lists.put(k, ValueList.parse(st.valueLists.getOrDefault(k.key(), "")));
        }
        Confidence pre = Confidence.parse(d.preselect);
        b.append("<form method=\"post\" action=\"/wizard/6\" data-save=\"1\">").append(csrf(s)).append("<fieldset><legend>Defaults</legend>")
                .append("<label>Database ").append(txt("database", d.database, 14)).append("</label> <label>Schema ").append(txt("schema", d.schema, 10)).append("</label> ")
                .append("<label>Domain ").append(valueField("domain", d.domain, lists.get(ValueKind.DOMAIN), List.of(), null, 34)).append("</label> ")
                .append("<label>Product boundary ").append(valueField("boundary", d.boundary, lists.get(ValueKind.PRODUCT), List.of(), null, 18)).append("</label> ")
                .append("<label>Line of business ").append(valueField("lob", d.lob, lists.get(ValueKind.LOB), List.of(), null, 18)).append("</label> ")
                .append("<label>Geography ").append(valueField("region", d.region, lists.get(ValueKind.REGION), List.of(), null, 18)).append("</label> ")
                .append("<label>Process ").append(valueField("process", d.process, lists.get(ValueKind.PROCESS), List.of(), null, 18)).append("</label> ")
                .append("<label><input type=\"checkbox\" name=\"includeUpstream\" value=\"on\"").append(d.includeUpstream ? " checked" : "")
                .append("> Write upstream datasets</label> ")
                .append("<label>Preselect proposals from ").append(preselectSelect(d.preselect)).append("</label></fieldset>");
        b.append("<table><thead><tr><th>Table</th><th>Domain</th><th>Product boundary</th><th>Line of business</th><th>Geography</th><th>Process</th>"
                + "<th>Upstream dataset</th><th>Producer EON ID</th></tr></thead><tbody>");
        int i = 0;
        StringBuilder why = new StringBuilder();
        for (var t : tables) {
            WizardState.Datasets.Table row = d.tables.getOrDefault(t.name(), new WizardState.Datasets.Table());
            Map<ValueKind, List<Suggestion>> sug = TableSuggestions.forTable(st, t);
            b.append("<tr><td>").append(h(t.name())).append("<input type=\"hidden\" name=\"tn").append(i).append("\" value=\"").append(h(t.name())).append("\"></td><td>")
                    .append(valueField("td" + i, row.domain, lists.get(ValueKind.DOMAIN), sug.getOrDefault(ValueKind.DOMAIN, List.of()), pre, 26)).append("</td><td>")
                    .append(valueField("tb" + i, row.boundary, lists.get(ValueKind.PRODUCT), sug.getOrDefault(ValueKind.PRODUCT, List.of()), pre, 14)).append("</td><td>")
                    .append(valueField("tl" + i, row.lob, lists.get(ValueKind.LOB), sug.getOrDefault(ValueKind.LOB, List.of()), pre, 14)).append("</td><td>")
                    .append(valueField("tg" + i, row.region, lists.get(ValueKind.REGION), sug.getOrDefault(ValueKind.REGION, List.of()), pre, 14)).append("</td><td>")
                    .append(valueField("tp" + i, row.process, lists.get(ValueKind.PROCESS), sug.getOrDefault(ValueKind.PROCESS, List.of()), pre, 14)).append("</td><td>")
                    .append(txt("tu" + i, row.upstream, 26)).append("</td><td>").append(txt("te" + i, row.eon, 10)).append("</td></tr>");
            if (!sug.isEmpty()) {
                why.append("<details><summary>").append(h(t.name())).append("</summary><ul>");
                for (var e : sug.entrySet()) {
                    why.append("<li><strong>").append(h(e.getKey().label())).append(":</strong> ");
                    if (e.getValue().isEmpty()) {
                        why.append("no proposal (nothing in the table matched a value of the list)");
                    } else {
                        why.append("<ul>");
                        for (Suggestion g : e.getValue()) {
                            why.append("<li>").append(h(g.value())).append(" &mdash; <strong>").append(g.confidence().label()).append("</strong>");
                            if (g.confidence() != Confidence.DEFAULT) {
                                why.append(" (score ").append(g.score()).append(")");
                            }
                            why.append(": ").append(h(g.why())).append("</li>");
                        }
                        why.append("</ul>");
                    }
                    why.append("</li>");
                }
                why.append("</ul></details>");
            }
            i++;
        }
        b.append("</tbody></table><input type=\"hidden\" name=\"rows\" value=\"").append(i).append("\">")
                .append("<p><button type=\"submit\">Save and generate</button> <button type=\"submit\" name=\"next\" value=\"/wizard/5\">Save and back to step 5</button></p></form>");
        if (why.length() > 0) {
            b.append("<h2>Why these proposals</h2><p class=\"muted\">Proposals come from the table name, its description, its column names and descriptions and their system data elements. "
                    + "They are hints to review, not facts.</p>").append(why);
        }

        var result = DatasetService.generate(st, manifest);
        List<Finding> errs = result.findings().stream().filter(f -> f.severity() == com.example.casc.validation.Severity.ERROR).toList();
        List<Finding> warns = result.findings().stream().filter(f -> f.severity() == com.example.casc.validation.Severity.WARNING).toList();
        b.append("<h2>Result</h2><p>").append(result.manifests().size()).append(" of ").append(tables.size()).append(" dataset manifest(s) generated. Errors: ")
                .append(errs.size()).append(" &middot; Warnings: ").append(warns.size()).append("</p>");
        WebServer.section(b, "Errors", errs, true);
        WebServer.section(b, "Warnings", warns, true);
        if (!result.manifests().isEmpty()) {
            b.append("<form method=\"post\" action=\"/wizard/6/download\">").append(csrf(s))
                    .append("<button type=\"submit\" name=\"kind\" value=\"zip\">Download all (ZIP, one file per table)</button> ")
                    .append("<button type=\"submit\" name=\"kind\" value=\"combined\">Download one combined manifest</button></form>");
            int n = 0;
            for (var g : result.manifests()) {
                String c = g.content();
                boolean cut = c.length() > DATASET_PREVIEW;
                b.append("<details><summary>").append(h(g.fileName())).append("</summary><pre>").append(h(cut ? c.substring(0, DATASET_PREVIEW) + "\n..." : c))
                        .append("</pre><form method=\"post\" action=\"/wizard/6/download\">").append(csrf(s))
                        .append("<input type=\"hidden\" name=\"kind\" value=\"file\"><input type=\"hidden\" name=\"i\" value=\"").append(n++)
                        .append("\"><button type=\"submit\">Download ").append(h(g.fileName())).append("</button></form></details>");
            }
        }
        render(x, 200, s, 6, b.toString());
    }

    private static String preselectSelect(String current) {
        String[][] opts = {{"high", "High only"}, {"medium", "Medium and above"}, {"low", "Low and above"}, {"default", "Everything, including defaults"}, {"none", "Nothing (I choose)"}};
        StringBuilder b = new StringBuilder("<select name=\"preselect\">");
        for (String[] o : opts) {
            b.append("<option value=\"").append(o[0]).append("\"").append(o[0].equals(current) ? " selected" : "").append(">").append(o[1]).append("</option>");
        }
        return b.append("</select>").toString();
    }

    private static String suggestionLegend(WizardState st) {
        boolean any = st.valueLists.values().stream().anyMatch(v -> !v.isBlank());
        if (!any) {
            return "<p class=\"muted\">Load the lists of permitted values above to get proposals and dropdowns. Without them the fields below are plain text.</p>";
        }
        return "<p>Each dropdown lists the proposals first, best first, with their confidence, and then every value of the file. "
                + "<strong>High</strong> means most words of the value were found in the table's description or name; <strong>Medium</strong> means about half or a match in only one place; "
                + "<strong>Low</strong> means a weak or partial match; <strong>Default</strong> means nothing matched and the value is the general one of the list. "
                + "A proposal is filled in only for a field that is empty, and only down to the confidence chosen under Defaults. Choose the right value yourself where the proposal is wrong; nothing is final until you save.</p>";
    }

    private String valueListsForm(Session s) {
        WizardState st = s.state;
        StringBuilder b = new StringBuilder("<details").append(st.valueLists.values().stream().allMatch(String::isBlank) ? " open" : "").append("><summary>Lists of permitted values (line of business, product, geography, process, domain/concept)</summary>");
        b.append("<p>Each list is a CSV with one column: a header line, then one value per line. Choose a file or paste the text. "
                + "The values fill the dropdowns below and are what proposals are taken from. The lists are kept in the project file.</p>");
        b.append("<form method=\"post\" action=\"/wizard/6/values\">").append(csrf(s));
        for (ValueKind k : ValueKind.values()) {
            ValueList l = ValueList.parse(st.valueLists.getOrDefault(k.key(), ""));
            b.append("<fieldset><legend>").append(h(k.label())).append("</legend><p>")
                    .append(l.isEmpty() ? "No values loaded." : l.values().size() + " value(s) loaded" + (l.header().isEmpty() ? "" : " (header: " + h(l.header()) + ")") + ".");
            if (l.problem() != null) {
                b.append(" <span class=\"banner-error\">").append(h(l.problem())).append("</span>");
            }
            b.append("</p><p><input type=\"file\" data-fill=\"vl.").append(k.key()).append("\" accept=\".csv,.txt\"></p><p><textarea id=\"vl.").append(k.key())
                    .append("\" name=\"vl.").append(k.key()).append("\" rows=\"4\" spellcheck=\"false\">").append(h(st.valueLists.getOrDefault(k.key(), ""))).append("</textarea></p></fieldset>");
        }
        return b.append("<p><button type=\"submit\">Save the lists</button></p></form></details>").toString();
    }

    /** A dropdown of the proposals and then every value of the list; a plain text box when no list is loaded. */
    private static String valueField(String name, String current, ValueList list, List<Suggestion> proposals, Confidence preselect, int size) {
        if (list == null || list.isEmpty()) {
            return txt(name, current, size);
        }
        String chosen = current;
        if (chosen.isBlank() && preselect != null && !proposals.isEmpty() && proposals.get(0).confidence().atLeast(preselect)) {
            chosen = proposals.get(0).value();
        }
        StringBuilder b = new StringBuilder("<select name=\"").append(name).append("\"><option value=\"\">(none)</option>");
        boolean done = chosen.isBlank();
        if (!proposals.isEmpty()) {
            b.append("<optgroup label=\"Proposed\">");
            for (Suggestion g : proposals) {
                boolean on = !done && g.value().equals(chosen);
                done |= on;
                b.append("<option value=\"").append(h(g.value())).append("\"").append(on ? " selected" : "").append(">").append(h(g.value())).append(" &mdash; ")
                        .append(g.confidence().label()).append("</option>");
            }
            b.append("</optgroup>");
        }
        b.append("<optgroup label=\"All values\">");
        for (String v : list.values()) {
            boolean on = !done && v.equals(chosen);
            done |= on;
            b.append("<option value=\"").append(h(v)).append("\"").append(on ? " selected" : "").append(">").append(h(v)).append("</option>");
        }
        b.append("</optgroup>");
        if (!done) {
            b.append("<option value=\"").append(h(chosen)).append("\" selected>").append(h(chosen)).append(" (not in the list)</option>");
        }
        return b.append("</select>").toString();
    }

    private void valuesPost(HttpExchange x, Map<String, List<String>> f, Session s) throws IOException {
        WizardState st = s.state;
        List<String> problems = new ArrayList<>();
        int loaded = 0;
        for (ValueKind k : ValueKind.values()) {
            String text = first(f, "vl." + k.key());
            if (text.isBlank()) {
                st.valueLists.remove(k.key());
                continue;
            }
            ValueList l = ValueList.parse(text);
            st.valueLists.put(k.key(), text);
            if (l.isEmpty() || l.problem() != null) {
                problems.add(k.label() + ": " + (l.problem() == null ? "no values found" : l.problem()));
            }
            if (!l.isEmpty()) {
                loaded++;
            }
        }
        flash(st, problems.isEmpty() ? loaded + " list(s) of values saved." : loaded + " list(s) saved. " + String.join(" ", problems), !problems.isEmpty());
        saved(x, st, "/wizard/6");
    }

    private void datasetsPost(HttpExchange x, Map<String, List<String>> f, Session s) throws IOException {
        WizardState.Datasets d = s.state.datasets;
        d.database = first(f, "database").trim();
        d.schema = first(f, "schema").trim();
        d.domain = first(f, "domain").trim();
        d.boundary = first(f, "boundary").trim();
        d.lob = first(f, "lob").trim();
        d.region = first(f, "region").trim();
        d.process = first(f, "process").trim();
        String pre = first(f, "preselect").trim().toLowerCase(java.util.Locale.ROOT);
        d.preselect = pre.matches("high|medium|low|default|none") ? pre : "medium";
        d.includeUpstream = f.containsKey("includeUpstream");
        int rows = intOf(first(f, "rows"), 0, 5000);
        for (int i = 0; i < rows; i++) {
            String name = first(f, "tn" + i);
            if (name.isBlank()) {
                continue;
            }
            WizardState.Datasets.Table t = d.table(name);
            t.domain = first(f, "td" + i).trim();
            t.boundary = first(f, "tb" + i).trim();
            t.lob = first(f, "tl" + i).trim();
            t.region = first(f, "tg" + i).trim();
            t.process = first(f, "tp" + i).trim();
            t.upstream = first(f, "tu" + i).trim();
            t.eon = first(f, "te" + i).trim();
        }
        d.tables.values().removeIf(WizardState.Datasets.Table::isEmpty);
        flash(s.state, "Dataset settings saved.", false);
        saved(x, s.state, "/wizard/6");
    }

    private void datasetsDownload(HttpExchange x, Map<String, List<String>> f, Session s) throws Exception {
        WizardState st = s.state;
        var result = DatasetService.generate(st, svc.assemble(st).manifest());
        if (result.manifests().isEmpty()) {
            flash(st, "No dataset manifests were generated. Fix the errors shown on the page first.", true);
            redirect(x, "/wizard/6");
            return;
        }
        String kind = first(f, "kind");
        if (kind.equals("zip")) {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
                java.util.Set<String> used = new HashSet<>();
                for (var g : result.manifests()) {
                    String n = g.fileName().replaceAll("[\\\\/:*?\"<>|]", "_");
                    while (!used.add(n)) {
                        n = "dup_" + n;
                    }
                    zip.putNextEntry(new java.util.zip.ZipEntry(n));
                    zip.write(g.content().getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
            x.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"dataset-manifests.zip\"");
            web.send(x, 200, "application/zip", bytes.toByteArray());
        } else if (kind.equals("combined")) {
            var c = DatasetService.combine(result);
            x.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"datasets-combined.json\"");
            web.send(x, 200, "application/json; charset=UTF-8", c.content().getBytes(StandardCharsets.UTF_8));
        } else {
            int i = intOf(first(f, "i"), 0, result.manifests().size() - 1);
            var g = result.manifests().get(i);
            x.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + g.fileName().replaceAll("[^A-Za-z0-9._-]", "_") + "\"");
            web.send(x, 200, "application/json; charset=UTF-8", g.content().getBytes(StandardCharsets.UTF_8));
        }
    }

    // ------------------------------------------------------------------ project file

    private void projectSave(HttpExchange x, Session s) throws IOException {
        s.state.compact();
        x.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"casc-project.json\"");
        web.send(x, 200, "application/json; charset=UTF-8", (Json.write(ProjectFile.toTree(s.state)) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private void projectLoad(HttpExchange x, Map<String, List<String>> f, Session s) throws IOException {
        WizardState st = s.state;
        try {
            WizardState loaded = ProjectFile.fromTree(Json.parse(first(f, "project")));
            st.copyFrom(loaded);
            int dropped = svc.ingest(st);
            flash(st, "Project loaded." + (dropped > 0 ? " " + dropped + " decision(s) did not match the sources and were dropped." : ""), false);
        } catch (JsonException | IllegalArgumentException e) {
            flash(st, "The project file could not be loaded: " + e.getMessage(), true);
        }
        redirect(x, "/wizard/1");
    }
}
