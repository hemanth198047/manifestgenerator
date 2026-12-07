package com.example.casc.ingest;

import com.example.casc.ingest.RawMetadataBundle.RawProcedure;
import com.example.casc.ingest.RawMetadataBundle.RawTable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tables and views that stored procedures read or write but that no source defines. A view that is defined is looked through: the tables and views
 * its SELECT reads count as used by the procedure too (through that view). The names come from scanning code, so this is a list to review:
 * the user is asked for the definitions (CREATE TABLE statements or a data dictionary) and the normal process continues from there.
 */
public final class ProcedureTables {
    private ProcedureTables() {}

    private static final Set<String> SYSTEM_SCHEMAS = Set.of("information_schema", "sys", "pg_catalog", "mysql", "performance_schema", "sysibm", "syscat", "sysstat");
    private static final Set<String> PSEUDO = Set.of("dual", "inserted", "deleted", "new", "old");

    /** One table or view that is used but not defined, and the procedures that use it (with "(through view X)" when a view leads to it). */
    public record Missing(String table, List<String> procedures, String source, String location) {}

    private static String clean(String part) {
        return part.replace("[", "").replace("]", "").replace("\"", "").replace("`", "").trim();
    }

    /** The reference as written, without quoting characters, split in parts. */
    static List<String> parts(String ref) {
        List<String> out = new ArrayList<>();
        for (String p : clean(ref).split("\\.")) {
            if (!p.isBlank()) {
                out.add(p);
            }
        }
        return out;
    }

    private static boolean ignored(List<String> parts) {
        String name = parts.get(parts.size() - 1).toLowerCase(Locale.ROOT);
        String schema = parts.size() >= 2 ? parts.get(parts.size() - 2).toLowerCase(Locale.ROOT) : null;
        return name.startsWith("#") || name.startsWith("@") || PSEUDO.contains(name) || (schema != null && SYSTEM_SCHEMAS.contains(schema));
    }

    /** The table or view that a name used in code refers to, or null when no source defines it. An unqualified name matches any schema. */
    public static RawTable resolve(RawMetadataBundle b, String ref) {
        List<String> parts = parts(ref);
        if (parts.isEmpty()) {
            return null;
        }
        String name = parts.get(parts.size() - 1);
        String schema = parts.size() >= 2 ? parts.get(parts.size() - 2) : null;
        RawTable loose = null;
        for (RawTable t : b.tables()) {
            if (!t.name().equalsIgnoreCase(name)) {
                continue;
            }
            if (schema == null || (t.schema() != null && t.schema().equalsIgnoreCase(schema))) {
                return t;
            }
            if (t.schema() == null && loose == null) {
                loose = t;
            }
        }
        return loose;
    }

    /** "table", "view" or "not defined" for a name used in code. */
    public static String kindOf(RawMetadataBundle b, String ref) {
        RawTable t = resolve(b, ref);
        return t == null ? "not defined" : t.kind().equals("TABLE") ? "table" : "view";
    }

    /** The name as written, followed by what it is: a table, a view over other tables, or not defined. */
    public static String describe(RawMetadataBundle b, String ref) {
        RawTable t = resolve(b, ref);
        if (t == null) {
            return ref + " (not defined)";
        }
        if (t.kind().equals("TABLE")) {
            return ref + " (table)";
        }
        return ref + " (view" + (t.uses().isEmpty() ? "" : " over " + String.join(", ", t.uses())) + ")";
    }

    /** Tables and views used by procedures and not defined by any source, in the order they were found. */
    public static List<Missing> find(RawMetadataBundle b) {
        Set<String> procNames = new HashSet<>();
        for (RawProcedure p : b.procedures()) {
            procNames.add(clean((p.schema() == null ? "" : p.schema() + ".") + p.name()).toLowerCase(Locale.ROOT));
            procNames.add(clean(p.name()).toLowerCase(Locale.ROOT));
        }
        Map<String, List<String>> users = new LinkedHashMap<>();
        Map<String, String[]> where = new LinkedHashMap<>();
        for (RawProcedure p : b.procedures()) {
            Set<String> refs = new LinkedHashSet<>(p.reads());
            refs.addAll(p.writes());
            String pname = (p.schema() == null ? "" : p.schema() + ".") + p.name();
            for (String ref : refs) {
                visit(b, ref, pname, p, procNames, users, where, new HashSet<>(), 0);
            }
        }
        List<Missing> out = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : users.entrySet()) {
            String[] w = where.get(e.getKey());
            out.add(new Missing(w[0], e.getValue(), w[1], w[2]));
        }
        return out;
    }

    private static void visit(RawMetadataBundle b, String ref, String user, RawProcedure p, Set<String> procNames, Map<String, List<String>> users,
                              Map<String, String[]> where, Set<String> seen, int depth) {
        List<String> parts = parts(ref);
        if (parts.isEmpty() || ignored(parts) || procNames.contains(String.join(".", parts).toLowerCase(Locale.ROOT))) {
            return;
        }
        RawTable t = resolve(b, ref);
        if (t != null) {
            if (!t.kind().equals("TABLE") && depth < 6 && seen.add(String.join(".", parts).toLowerCase(Locale.ROOT))) {
                String via = user.contains(" (through view ") ? user : user + " (through view " + (t.schema() == null ? "" : t.schema() + ".") + t.name() + ")";
                for (String inner : t.uses()) {
                    visit(b, inner, via, p, procNames, users, where, seen, depth + 1);
                }
            }
            return;
        }
        String label = String.join(".", parts.subList(Math.max(0, parts.size() - 2), parts.size()));
        String key = label.toLowerCase(Locale.ROOT);
        List<String> list = users.computeIfAbsent(key, k -> new ArrayList<>());
        if (!list.contains(user)) {
            list.add(user);
        }
        where.putIfAbsent(key, new String[] {label, p.source(), p.location()});
    }
}
