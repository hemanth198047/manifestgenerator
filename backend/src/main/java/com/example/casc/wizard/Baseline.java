package com.example.casc.wizard;

import com.example.casc.domain.CasCManifest;
import com.example.casc.domain.CasCManifest.Column;
import com.example.casc.domain.CasCManifest.Database;
import com.example.casc.domain.CasCManifest.Interface;
import com.example.casc.domain.CasCManifest.InterfaceDataElement;
import com.example.casc.domain.CasCManifest.PiiElement;
import com.example.casc.domain.CasCManifest.Schema;
import com.example.casc.domain.CasCManifest.Table;
import com.example.casc.domain.Enums.DataSubjectCategory;
import com.example.casc.ingest.RawMetadataBundle;
import com.example.casc.ingest.RawMetadataBundle.RawColumn;
import com.example.casc.ingest.RawMetadataBundle.RawField;
import com.example.casc.ingest.RawMetadataBundle.RawInterface;
import com.example.casc.ingest.RawMetadataBundle.RawTable;
import com.example.casc.json.Json;
import com.example.casc.json.JsonException;
import com.example.casc.json.LenientJson;
import com.example.casc.manifest.ManifestMapper;
import com.example.casc.validation.Finding;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * An earlier manifest used as the starting point for a new one. Two uses, decided by whether new sources exist:
 * with new sources the structure comes from them and the old manifest only supplies the decisions made before (matched by table
 * and column name, by interface name and field path); without sources the old manifest is itself the structure.
 * Decisions are filled in only where the wizard has none, once per table or interface, so nothing you changed is overwritten.
 * What no longer exists or is new is listed, never guessed.
 */
public final class Baseline {
    private Baseline() {}

    public record Parsed(CasCManifest manifest, List<Finding> findings) {}

    /** What was carried over and what differs. Lists are capped; the counts are exact. */
    public record Report(boolean present, String name, List<Finding> findings, int tablesMatched, int columnsCarried, int interfacesMatched, int fieldsCarried,
                         int topLevelCarried, List<String> newTables, List<String> removedTables, List<String> newColumns, List<String> removedColumns,
                         List<String> newInterfaces, List<String> removedInterfaces, List<String> newFields, List<String> removedFields) {
        public static Report none() {
            return new Report(false, "", List.of(), 0, 0, 0, 0, 0, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }
    }

    private static final int CAP = 200;

    /** The comparison as plain text lines (command line). */
    public static List<String> lines(Report r) {
        List<String> out = new ArrayList<>();
        if (!r.present()) {
            return out;
        }
        out.add("Earlier manifest " + r.name() + ": " + r.tablesMatched() + " table(s) matched, " + r.columnsCarried() + " column decision(s) carried, "
                + r.interfacesMatched() + " interface(s) matched, " + r.fieldsCarried() + " field decision(s) carried, " + r.topLevelCarried() + " other item(s) carried.");
        lineList(out, "New tables (no earlier decisions)", r.newTables());
        lineList(out, "Tables in the earlier manifest but not in the sources", r.removedTables());
        lineList(out, "New columns", r.newColumns());
        lineList(out, "Columns in the earlier manifest but not in the sources", r.removedColumns());
        lineList(out, "New interfaces", r.newInterfaces());
        lineList(out, "Interfaces in the earlier manifest but not in the sources", r.removedInterfaces());
        lineList(out, "New interface fields", r.newFields());
        lineList(out, "Interface fields in the earlier manifest but not in the sources", r.removedFields());
        return out;
    }

    private static void lineList(List<String> out, String title, List<String> items) {
        if (!items.isEmpty()) {
            out.add("  " + title + " (" + items.size() + (items.size() >= CAP ? "+" : "") + "): " + String.join(", ", items));
        }
    }

    // ------------------------------------------------------------------ reading

    /** Reads an old manifest. Trailing or missing commas are tolerated (with a warning); anything else unreadable is an error. */
    public static Parsed parse(String text, String name) {
        List<Finding> findings = new ArrayList<>();
        Object root;
        try {
            root = Json.parse(text);
        } catch (JsonException strict) {
            try {
                root = LenientJson.parse(text);
                findings.add(Finding.warning("BASELINE_LENIENT_READ", name, "The old manifest is not strictly valid JSON (" + strict.getMessage()
                        + "). It was read leniently, ignoring trailing and missing commas.", "Fix the syntax in the old manifest if you keep it."));
            } catch (IllegalArgumentException lenient) {
                findings.add(Finding.error("BASELINE_UNREADABLE", name, "The old manifest could not be read: " + strict.getMessage(), "Fix the JSON syntax and load it again."));
                return new Parsed(null, findings);
            }
        }
        if (!(root instanceof Map<?, ?>)) {
            findings.add(Finding.error("BASELINE_UNREADABLE", name, "The old manifest must be a JSON object.", "Check that you loaded a manifest and not a dataset list."));
            return new Parsed(null, findings);
        }
        ManifestMapper.ReadResult r = ManifestMapper.fromTree(root);
        for (Finding f : r.findings()) {
            findings.add(f.severity() == com.example.casc.validation.Severity.ERROR || f.severity() == com.example.casc.validation.Severity.WARNING
                    ? Finding.warning("BASELINE_FIELD_NOT_CARRIED", name + ": " + f.path(), f.message() + " (in the old manifest, finding " + f.code() + "; this part is not carried over)", f.suggestion()) : f);
        }
        if (r.manifest() == null) {
            findings.add(Finding.error("BASELINE_UNREADABLE", name, "The old manifest could not be mapped to the manifest model.", "Check the file."));
        }
        return new Parsed(r.manifest(), findings);
    }

    // ------------------------------------------------------------------ structure (no new sources)

    /** The old manifest as a bundle, for the case that there are no other sources. */
    public static RawMetadataBundle structure(CasCManifest m, String source) {
        RawMetadataBundle.Builder b = new RawMetadataBundle.Builder();
        int tables = 0;
        for (Database db : nz(m.databases())) {
            for (Schema sc : nz(db.schemas())) {
                for (Table t : nz(sc.tables())) {
                    List<RawColumn> cols = new ArrayList<>();
                    int ci = 0;
                    for (Column c : nz(t.columns())) {
                        cols.add(new RawColumn(c.physicalName(), null, false, null, false, c.description(), "column " + (++ci)));
                    }
                    b.table(new RawTable(db.logicalName(), sc.physicalName(), t.physicalName(), "TABLE", t.description(), cols, source, "table " + (++tables)));
                }
            }
        }
        int ii = 0;
        for (Interface i : nz(m.interfaces())) {
            String role = i.type() == null ? "response" : ManifestAssembler.wantedRole(i.type());
            List<RawField> fields = new ArrayList<>();
            for (InterfaceDataElement e : nz(i.interfaceDataElements())) {
                fields.add(new RawField(e.physicalName(), null, e.description(), role));
            }
            b.iface(new RawInterface(i.name(), null, null, null, fields, source, "interface " + (++ii)));
        }
        b.source(source, "manifest", "INGESTED", "previous manifest used as the structure: " + tables + " table(s), " + ii + " interface(s)");
        return b.build();
    }

    private static <T> List<T> nz(List<T> l) {
        return l == null ? List.of() : l;
    }

    // ------------------------------------------------------------------ decisions of the old manifest

    static WizardState.Gov toGov(Column c, String sourceDescription) {
        WizardState.Gov g = new WizardState.Gov();
        g.description = same(c.description(), sourceDescription) ? "" : s(c.description());
        g.element = s(c.systemDataElement());
        g.attestation = c.sensitiveDataAttestation();
        for (PiiElement p : nz(c.piiElements())) {
            g.pii.add(p.name());
        }
        g.categories.addAll(nz(c.dataSubjectCategories()));
        if (c.sourcedFromColumns() != null && !c.sourcedFromColumns().isEmpty()) {
            g.lineageJson = Json.write(c.sourcedFromColumns());
        }
        return g;
    }

    static WizardState.Gov toGov(InterfaceDataElement e, String sourceDescription) {
        WizardState.Gov g = new WizardState.Gov();
        g.description = same(e.description(), sourceDescription) ? "" : s(e.description());
        g.element = s(e.systemDataElement());
        g.attestation = e.sensitiveDataAttestation();
        for (PiiElement p : nz(e.piiElements())) {
            g.pii.add(p.name());
        }
        g.categories.addAll(nz(e.dataSubjectCategories()));
        return g;
    }

    private static String s(String v) {
        return v == null ? "" : v;
    }

    private static boolean same(String a, String b) {
        return s(a).trim().equals(s(b).trim());
    }

    /** True when the user's current value equals what the old manifest had. */
    public static boolean sameDecision(WizardState.Gov now, WizardState.Gov old, String field) {
        if (now == null || old == null) {
            return false;
        }
        return switch (field) {
            case "description" -> !old.description.isBlank() && now.description.equals(old.description);
            case "systemDataElement" -> !old.element.isBlank() && now.element.equals(old.element);
            case "sensitiveDataAttestation" -> old.attestation != null && now.attestation == old.attestation;
            case "piiElements" -> !old.pii.isEmpty() && now.pii.equals(old.pii);
            case "dataSubjectCategories" -> !old.categories.isEmpty() && now.categories.equals(old.categories);
            case "sourcedFromColumns" -> !old.lineageJson.isBlank() && now.lineageJson.equals(old.lineageJson);
            default -> false;
        };
    }

    // ------------------------------------------------------------------ lookup

    static String tableKey(String schema, String name) {
        return (schema == null ? "" : schema.toLowerCase(Locale.ROOT) + ".") + name.toLowerCase(Locale.ROOT);
    }

    /** Finds the old table for a source table: by schema.name, or by name alone when it is unambiguous. */
    static Table oldTable(CasCManifest m, String schema, String name) {
        Table byName = null;
        int n = 0;
        for (Database db : nz(m.databases())) {
            for (Schema sc : nz(db.schemas())) {
                for (Table t : nz(sc.tables())) {
                    if (t.physicalName() != null && t.physicalName().equalsIgnoreCase(name)) {
                        if (schema != null && sc.physicalName() != null && sc.physicalName().equalsIgnoreCase(schema)) {
                            return t;
                        }
                        byName = t;
                        n++;
                    }
                }
            }
        }
        return n == 1 && (schema == null || byName != null) ? byName : null;
    }

    static Column oldColumn(Table t, String name) {
        for (Column c : nz(t.columns())) {
            if (c.physicalName() != null && c.physicalName().equalsIgnoreCase(name)) {
                return c;
            }
        }
        return null;
    }

    static Interface oldInterface(CasCManifest m, String name) {
        for (Interface i : nz(m.interfaces())) {
            if (i.name() != null && i.name().equalsIgnoreCase(name)) {
                return i;
            }
        }
        return null;
    }

    static InterfaceDataElement oldField(Interface i, String path) {
        for (InterfaceDataElement e : nz(i.interfaceDataElements())) {
            if (e.physicalName() != null && e.physicalName().equals(path)) {
                return e;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ apply

    private static void add(List<String> l, String v) {
        if (l.size() < CAP) {
            l.add(v);
        }
    }

    /** Carries decisions of the old manifest into the state (only where there are none yet) and reports the differences. */
    public static Report apply(WizardState st) {
        if (st.baselineText.isBlank() || st.bundle == null) {
            return Report.none();
        }
        Parsed p = parse(st.baselineText, st.baselineName);
        if (p.manifest() == null) {
            return new Report(true, st.baselineName, p.findings(), 0, 0, 0, 0, 0, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }
        CasCManifest m = p.manifest();
        int top = 0;
        for (var sv : nz(m.logicalServices())) {
            if (sv.name() != null && st.services.stream().noneMatch(x -> x.name.equalsIgnoreCase(sv.name()))) {
                WizardState.Service n = new WizardState.Service();
                n.name = sv.name();
                n.onPrem = sv.isDeployedOnPrem();
                n.cloudProvider = s(sv.cloudProvider());
                n.systemKey = s(sv.systemKey());
                st.services.add(n);
                top++;
            }
        }
        for (var el : nz(m.systemDataElements())) {
            if (el.name() != null && st.elements.stream().noneMatch(x -> x.name.equalsIgnoreCase(el.name()))) {
                WizardState.Element n = new WizardState.Element();
                n.name = el.name();
                n.description = s(el.description());
                n.concept = s(el.dgcDataConcept());
                n.domain = s(el.dgcDataDomain());
                n.systemKey = s(el.systemKey());
                n.services = new ArrayList<>(nz(el.logicalServices()));
                st.elements.add(n);
                top++;
            }
        }
        for (var en : nz(m.dataEntities())) {
            if (en.name() != null && st.entities.stream().noneMatch(x -> x.name.equalsIgnoreCase(en.name()))) {
                WizardState.Entity n = new WizardState.Entity();
                n.name = en.name();
                n.description = s(en.description());
                n.systemKey = s(en.systemKey());
                n.services = new ArrayList<>(nz(en.logicalServices()));
                nz(en.systemDataElements()).forEach(r -> n.elements.add(r.name()));
                st.entities.add(n);
                top++;
            }
        }
        for (var tr : nz(m.transformations())) {
            if (tr.name() != null && st.transformations.stream().noneMatch(x -> x.name.equalsIgnoreCase(tr.name()))) {
                WizardState.Transform n = new WizardState.Transform();
                n.name = tr.name();
                n.description = s(tr.logicalDescription());
                n.systemKey = s(tr.systemKey());
                n.sources = new ArrayList<>(nz(tr.sourceDataElements()));
                n.targets = new ArrayList<>(nz(tr.targetDataElements()));
                st.transformations.add(n);
                top++;
            }
        }
        if (!nz(m.databases()).isEmpty()) {
            Database db = m.databases().get(0);
            if (st.system.databaseLogicalName.isBlank() && db.logicalName() != null) {
                st.system.databaseLogicalName = db.logicalName();
                top++;
            }
            if (st.system.databaseType == null && db.databaseType() != null) {
                st.system.databaseType = db.databaseType();
                top++;
            }
        }
        List<String> newTables = new ArrayList<>();
        List<String> removedTables = new ArrayList<>();
        List<String> newColumns = new ArrayList<>();
        List<String> removedColumns = new ArrayList<>();
        List<String> newIfaces = new ArrayList<>();
        List<String> removedIfaces = new ArrayList<>();
        List<String> newFields = new ArrayList<>();
        List<String> removedFields = new ArrayList<>();
        Set<Table> matched = new LinkedHashSet<>();
        int tablesMatched = 0;
        int columnsCarried = 0;
        for (RawTable t : st.bundle.tables()) {
            if (!t.kind().equals("TABLE")) {
                continue;
            }
            String label = tableKey(t.schema(), t.name());
            Table old = oldTable(m, t.schema(), t.name());
            if (old == null) {
                add(newTables, label);
                continue;
            }
            matched.add(old);
            tablesMatched++;
            String key = AssetKeys.table(t);
            boolean first = st.carried.add(key);
            if (first && old.targetTableType() != null && st.asset(key).tableType == null) {
                st.asset(key).tableType = old.targetTableType();
            }
            Set<String> seen = new LinkedHashSet<>();
            for (RawColumn c : t.columns()) {
                Column oc = oldColumn(old, c.name());
                if (oc == null) {
                    add(newColumns, label + "." + c.name());
                    continue;
                }
                seen.add(oc.physicalName().toLowerCase(Locale.ROOT));
                String ck = AssetKeys.column(key, c.name());
                if (first && !st.columns.containsKey(ck)) {
                    WizardState.Gov g = toGov(oc, c.description());
                    if (!g.isEmpty()) {
                        st.columns.put(ck, g);
                        columnsCarried++;
                    }
                }
            }
            for (Column oc : nz(old.columns())) {
                if (oc.physicalName() != null && !seen.contains(oc.physicalName().toLowerCase(Locale.ROOT))) {
                    add(removedColumns, label + "." + oc.physicalName());
                }
            }
        }
        for (Database db : nz(m.databases())) {
            for (Schema sc : nz(db.schemas())) {
                for (Table t : nz(sc.tables())) {
                    if (!matched.contains(t)) {
                        add(removedTables, tableKey(sc.physicalName(), t.physicalName() == null ? "?" : t.physicalName()));
                    }
                }
            }
        }
        int interfacesMatched = 0;
        int fieldsCarried = 0;
        Set<Interface> matchedIf = new LinkedHashSet<>();
        for (RawInterface ri : st.bundle.interfaces()) {
            Interface oi = oldInterface(m, ri.name());
            if (oi == null) {
                add(newIfaces, ri.name());
                continue;
            }
            matchedIf.add(oi);
            interfacesMatched++;
            String key = AssetKeys.iface(ri);
            boolean first = st.carried.add(key);
            WizardState.Asset a = st.asset(key);
            if (first) {
                if (a.direction == null && oi.type() != null) {
                    a.direction = oi.type();
                }
                if (a.services.isEmpty()) {
                    a.services = new ArrayList<>(nz(oi.logicalServices()));
                }
                if (a.systemKey.isBlank() && oi.systemKey() != null) {
                    a.systemKey = oi.systemKey();
                }
            }
            String role = oi.type() == null ? null : ManifestAssembler.wantedRole(oi.type());
            Set<String> seen = new LinkedHashSet<>();
            for (RawField f : ri.fields()) {
                if (role != null && !role.equals(f.role())) {
                    continue;
                }
                InterfaceDataElement oe = oldField(oi, f.path());
                if (oe == null) {
                    add(newFields, ri.name() + " / " + f.path());
                    if (first && role != null && !nz(oi.interfaceDataElements()).isEmpty()) {
                        a.excludedFields.add(f.path());
                    }
                    continue;
                }
                seen.add(f.path());
                String fk = AssetKeys.column(key, f.path());
                if (first && !st.fields.containsKey(fk)) {
                    WizardState.Gov g = toGov(oe, f.description());
                    if (!g.isEmpty()) {
                        st.fields.put(fk, g);
                        fieldsCarried++;
                    }
                }
            }
            for (InterfaceDataElement oe : nz(oi.interfaceDataElements())) {
                if (oe.physicalName() != null && !seen.contains(oe.physicalName())) {
                    add(removedFields, ri.name() + " / " + oe.physicalName());
                }
            }
        }
        for (Interface oi : nz(m.interfaces())) {
            if (!matchedIf.contains(oi)) {
                add(removedIfaces, oi.name() == null ? "?" : oi.name());
            }
        }
        return new Report(true, st.baselineName, p.findings(), tablesMatched, columnsCarried, interfacesMatched, fieldsCarried, top, newTables, removedTables,
                newColumns, removedColumns, newIfaces, removedIfaces, newFields, removedFields);
    }

    /** Looks up the old decisions for one source column (for the trace page). Null when there is no old manifest or no match. */
    public static WizardState.Gov oldColumnDecisions(Parsed p, String schema, String table, String column, String sourceDescription) {
        if (p == null || p.manifest() == null) {
            return null;
        }
        Table t = oldTable(p.manifest(), schema, table);
        Column c = t == null ? null : oldColumn(t, column);
        return c == null ? null : toGov(c, sourceDescription);
    }

    public static WizardState.Gov oldFieldDecisions(Parsed p, String iface, String path, String sourceDescription) {
        if (p == null || p.manifest() == null) {
            return null;
        }
        Interface i = oldInterface(p.manifest(), iface);
        InterfaceDataElement e = i == null ? null : oldField(i, path);
        return e == null ? null : toGov(e, sourceDescription);
    }

    public static com.example.casc.domain.Enums.TargetTableType oldTableType(Parsed p, String schema, String table) {
        Table t = p == null || p.manifest() == null ? null : oldTable(p.manifest(), schema, table);
        return t == null ? null : t.targetTableType();
    }

    public static com.example.casc.domain.Enums.InterfaceType oldDirection(Parsed p, String iface) {
        Interface i = p == null || p.manifest() == null ? null : oldInterface(p.manifest(), iface);
        return i == null ? null : i.type();
    }

}
