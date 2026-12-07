package com.example.casc.wizard;

import com.example.casc.domain.Enums.DataSubjectCategory;
import com.example.casc.ingest.RawMetadataBundle;
import com.example.casc.ingest.RawMetadataBundle.RawColumn;
import com.example.casc.ingest.RawMetadataBundle.RawField;
import com.example.casc.ingest.RawMetadataBundle.RawInterface;
import com.example.casc.ingest.RawMetadataBundle.RawTable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Explains where every value in the manifest comes from: read from a source file, decided by the user in the wizard,
 * or not set. The walk mirrors {@link ManifestAssembler} (same inclusion rules, same order), so each path points at the
 * place in the exported manifest. Nothing here changes the manifest; it is a read-only view for review.
 */
public final class Provenance {
    private Provenance() {}

    public enum Origin { SOURCE, BASELINE, YOU, NOT_SET }

    /** One value of the manifest. {@code overrides} is true when the user's text replaced a description read from a source. */
    public record Cell(String field, Origin origin, String value, String detail, boolean overrides, boolean optional) {}

    /** A column or an interface field, with the path of its object in the exported manifest. */
    public record Row(String name, String path, List<Cell> cells) {}

    /** A table or an interface: its own values plus its rows. */
    public record Group(String name, String path, String source, String location, List<Cell> own, List<Row> rows) {
        public int count(Origin o) {
            int n = 0;
            for (Cell c : own) {
                n += !c.optional() && c.origin() == o ? 1 : 0;
            }
            for (Row r : rows) {
                for (Cell c : r.cells()) {
                    n += !c.optional() && c.origin() == o ? 1 : 0;
                }
            }
            return n;
        }
    }

    public record Left(String what, String why) {}

    /** Counts for the flow picture. */
    public record Flow(int sources, int sourcesFailed, int tablesRead, int columnsRead, int interfacesRead, int fieldsRead, int terms, int notes,
                       int tablesWritten, int columnsWritten, int interfacesWritten, int fieldsWritten,
                       int fromSource, int fromBaseline, int fromYou, int notSet, int overrides) {}

    public record Report(Flow flow, List<Group> tables, List<Group> interfaces, List<Left> left, List<String> notes, Baseline.Report baseline) {}

    private static final int SHOW = 70;

    private static String cut(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > SHOW ? t.substring(0, SHOW - 1) + "…" : t;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static Cell decided(String field, String value, String detail, boolean optional) {
        return new Cell(field, blank(value) ? Origin.NOT_SET : Origin.YOU, cut(value), blank(value) ? "" : detail, false, optional);
    }

    private static Cell fromSource(String field, String value, String source, String location, boolean optional) {
        return new Cell(field, blank(value) ? Origin.NOT_SET : Origin.SOURCE, cut(value),
                blank(value) ? "" : "read from " + source + (blank(location) ? "" : ", " + location), false, optional);
    }

    /** A description: the user's text wins over the source's, as in the assembler. */
    private static Cell description(WizardState.Gov g, String sourceText, String source, String location) {
        if (g != null && !g.description.isBlank()) {
            return new Cell("description", Origin.YOU, cut(g.description), "typed in step 4"
                    + (blank(sourceText) ? "" : " (replaces the text read from " + source + ")"), !blank(sourceText), false);
        }
        return fromSource("description", sourceText, source, location, false);
    }

    private static String elementDetail(RawMetadataBundle b, String element) {
        for (RawMetadataBundle.RawTerm t : b.terms()) {
            if (t.name().equalsIgnoreCase(element)) {
                return "chosen in step 4; the name matches the term '" + t.name() + "' read from " + t.source();
            }
        }
        return "chosen in step 4";
    }

    private static List<Cell> governance(WizardState.Gov g, RawMetadataBundle b) {
        List<Cell> out = new ArrayList<>();
        String element = g == null ? "" : g.element;
        out.add(decided("systemDataElement", element, blank(element) ? "" : elementDetail(b, element), false));
        out.add(new Cell("sensitiveDataAttestation", g == null || g.attestation == null ? Origin.NOT_SET : Origin.YOU,
                g == null || g.attestation == null ? "" : g.attestation.label(), g == null || g.attestation == null ? "" : "chosen in step 4", false, false));
        List<String> pii = new ArrayList<>();
        if (g != null) {
            g.pii.stream().filter(n -> !n.isBlank()).forEach(pii::add);
        }
        out.add(decided("piiElements", String.join(", ", pii), "typed in step 4", true));
        List<String> cats = new ArrayList<>();
        if (g != null) {
            for (DataSubjectCategory c : g.categories) {
                cats.add(c.label());
            }
        }
        out.add(decided("dataSubjectCategories", String.join(", ", cats), "chosen in step 4", true));
        return out;
    }

    /** Marks the cells whose value is exactly what the old manifest had as coming from it, not from a fresh decision. */
    private static List<Cell> fromOld(List<Cell> cells, WizardState.Gov now, WizardState.Gov old, String name) {
        if (old == null) {
            return cells;
        }
        List<Cell> out = new ArrayList<>();
        for (Cell c : cells) {
            out.add(c.origin() == Origin.YOU && Baseline.sameDecision(now, old, c.field())
                    ? new Cell(c.field(), Origin.BASELINE, c.value(), "carried from your previous manifest " + name + " and unchanged", c.overrides(), c.optional()) : c);
        }
        return out;
    }

    public static Report build(WizardState st) {
        Baseline.Parsed bp = st.baselineText.isBlank() ? null : Baseline.parse(st.baselineText, st.baselineName);
        RawMetadataBundle b = st.bundle;
        List<Left> left = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (var f : st.failedSources) {
            left.add(new Left("Source " + f.name(), "could not be read, so nothing from it is in the manifest"));
        }
        if (b == null) {
            return new Report(new Flow(st.sources.size(), st.failedSources.size(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), List.of(), List.of(), left, notes, st.baselineReport);
        }
        int tablesRead = 0;
        int columnsRead = 0;
        Map<String, List<RawTable>> bySchema = new LinkedHashMap<>();
        for (RawTable t : b.tables()) {
            if (!t.kind().equals("TABLE")) {
                left.add(new Left((t.schema() == null ? "" : t.schema() + ".") + t.name(), "is a " + t.kind().toLowerCase(Locale.ROOT)
                        + ", not a table; only tables are written (from " + t.source() + ", " + t.location() + ")"));
                continue;
            }
            tablesRead++;
            columnsRead += t.columns().size();
            WizardState.Asset a = st.assets.get(AssetKeys.table(t));
            if (a != null && !a.included) {
                left.add(new Left((t.schema() == null ? "" : t.schema() + ".") + t.name(), "excluded by you in step 3 (from " + t.source() + ", " + t.location() + ")"));
                continue;
            }
            String schema = t.schema() != null ? t.schema() : st.system.defaultSchema;
            bySchema.computeIfAbsent(schema, k -> new ArrayList<>()).add(t);
        }
        List<Group> tables = new ArrayList<>();
        int columnsWritten = 0;
        int si = 0;
        for (Map.Entry<String, List<RawTable>> e : bySchema.entrySet()) {
            int ti = 0;
            for (RawTable t : e.getValue()) {
                String key = AssetKeys.table(t);
                WizardState.Asset a = st.assets.get(key);
                String tp = "databases[0].schemas[" + si + "].tables[" + ti + "]";
                List<Cell> own = new ArrayList<>();
                own.add(new Cell("physicalName", Origin.SOURCE, t.name(), "read from " + t.source() + ", " + t.location(), false, false));
                own.add(fromSource("description", t.description(), t.source(), t.location(), true));
                boolean typeSet = a != null && a.tableType != null;
                boolean typeOld = typeSet && a.tableType == Baseline.oldTableType(bp, t.schema(), t.name());
                own.add(new Cell("targetTableType", !typeSet ? Origin.NOT_SET : typeOld ? Origin.BASELINE : Origin.YOU,
                        !typeSet ? "" : a.tableType.label(), !typeSet ? "" : typeOld ? "carried from your previous manifest " + st.baselineName + " and unchanged" : "chosen in step 3", false, false));
                List<Row> rows = new ArrayList<>();
                int ci = 0;
                for (RawColumn c : t.columns()) {
                    WizardState.Gov g = st.columns.get(AssetKeys.column(key, c.name()));
                    List<Cell> cells = new ArrayList<>();
                    cells.add(new Cell("physicalName", Origin.SOURCE, c.name(), "read from " + t.source() + ", " + c.location(), false, false));
                    List<Cell> gov = new ArrayList<>();
                    gov.add(description(g, c.description(), t.source(), c.location()));
                    gov.addAll(governance(g, b));
                    gov.add(decided("sourcedFromColumns", g == null ? "" : g.lineageJson, "entered in step 4 (passed through unverified)", true));
                    cells.addAll(fromOld(gov, g, Baseline.oldColumnDecisions(bp, t.schema(), t.name(), c.name(), c.description()), st.baselineName));
                    rows.add(new Row(c.name(), tp + ".columns[" + ci + "]", cells));
                    ci++;
                    columnsWritten++;
                }
                tables.add(new Group((e.getKey() == null || e.getKey().isBlank() ? "" : e.getKey() + ".") + t.name(), tp, t.source(), t.location(), own, rows));
                ti++;
            }
            si++;
        }
        List<Group> interfaces = new ArrayList<>();
        int interfacesRead = 0;
        int fieldsRead = 0;
        int fieldsWritten = 0;
        int ii = 0;
        for (RawInterface ri : b.interfaces()) {
            interfacesRead++;
            fieldsRead += ri.fields().size();
            String key = AssetKeys.iface(ri);
            WizardState.Asset a = st.assets.get(key);
            if (a != null && !a.included) {
                left.add(new Left("Interface " + ri.name(), "excluded by you in step 3 (from " + ri.source() + ", " + ri.location() + ")"));
                continue;
            }
            if (a == null || a.direction == null) {
                left.add(new Left("Interface " + ri.name(), "has no direction (sourcing or distribution) yet, so it is not written; choose one in step 3"));
                continue;
            }
            String role = ManifestAssembler.wantedRole(a.direction);
            String ip = "interfaces[" + ii + "]";
            List<Cell> own = new ArrayList<>();
            own.add(new Cell("name", Origin.SOURCE, ri.name(), "read from " + ri.source() + ", " + ri.location(), false, false));
            boolean dirOld = a.direction == Baseline.oldDirection(bp, ri.name());
            own.add(new Cell("type", dirOld ? Origin.BASELINE : Origin.YOU, a.direction.label(),
                    dirOld ? "carried from your previous manifest " + st.baselineName + " and unchanged" : "chosen in step 3", false, false));
            List<Row> rows = new ArrayList<>();
            int ei = 0;
            for (RawField f : ri.fields()) {
                if (!role.equals(f.role())) {
                    left.add(new Left(ri.name() + " / " + f.path(), "is a " + f.role() + " field; a " + a.direction.label() + " interface writes " + role + " fields only"));
                    continue;
                }
                if (a.excludedFields.contains(f.path())) {
                    left.add(new Left(ri.name() + " / " + f.path(), "excluded by you in step 4"));
                    continue;
                }
                WizardState.Gov g = st.fields.get(AssetKeys.column(key, f.path()));
                List<Cell> cells = new ArrayList<>();
                cells.add(new Cell("physicalName", Origin.SOURCE, f.path(), "read from " + ri.source() + ", " + ri.location(), false, false));
                List<Cell> gov = new ArrayList<>();
                gov.add(description(g, f.description(), ri.source(), ri.location()));
                gov.addAll(governance(g, b));
                cells.addAll(fromOld(gov, g, Baseline.oldFieldDecisions(bp, ri.name(), f.path(), f.description()), st.baselineName));
                rows.add(new Row(f.path(), ip + ".interfaceDataElements[" + ei + "]", cells));
                ei++;
                fieldsWritten++;
            }
            interfaces.add(new Group(ri.name(), ip, ri.source(), ri.location(), own, rows));
            ii++;
        }
        if (!b.terms().isEmpty()) {
            notes.add(b.terms().size() + " glossary term(s) were read. They only feed the name suggestions in step 4; a term reaches the manifest only when you choose it.");
        }
        if (!b.notes().isEmpty()) {
            notes.add(b.notes().size() + " note(s) were read from the sources. They are shown for reference and are never copied into the manifest.");
        }
        if (!b.lineage().isEmpty()) {
            notes.add(b.lineage().size() + " lineage hint(s) were found in the sources. Hints are never written; sourcedFromColumns holds only what you enter yourself.");
        }
        notes.add("System EON ID and system name are kept for your reference and are never written into the manifest.");
        notes.add("Dataset manifests (step 6) are separate files and are not part of this manifest.");
        int fs = 0;
        int fb = 0;
        int fy = 0;
        int fn = 0;
        int ov = 0;
        List<Group> all = new ArrayList<>(tables);
        all.addAll(interfaces);
        for (Group g : all) {
            fs += g.count(Origin.SOURCE);
            fb += g.count(Origin.BASELINE);
            fy += g.count(Origin.YOU);
            fn += g.count(Origin.NOT_SET);
            for (Row r : g.rows()) {
                for (Cell c : r.cells()) {
                    ov += c.overrides() ? 1 : 0;
                }
            }
        }
        Flow flow = new Flow(st.sources.size(), st.failedSources.size(), tablesRead, columnsRead, interfacesRead, fieldsRead, b.terms().size(), b.notes().size(),
                tables.size(), columnsWritten, interfaces.size(), fieldsWritten, fs, fb, fy, fn, ov);
        return new Report(flow, tables, interfaces, left, notes, st.baselineReport);
    }
}
