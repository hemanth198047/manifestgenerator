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
 * Tables that stored procedures read or write but that no source defines. The names come from scanning code, so this is a list to review:
 * the user is asked for the definitions (CREATE TABLE statements or a data dictionary) and the normal process continues from there.
 */
public final class ProcedureTables {
    private ProcedureTables() {}

    private static final Set<String> SYSTEM_SCHEMAS = Set.of("information_schema", "sys", "pg_catalog", "mysql", "performance_schema", "sysibm", "syscat", "sysstat");
    private static final Set<String> PSEUDO = Set.of("dual", "inserted", "deleted", "new", "old");

    /** One table that is used but not defined, and the procedures that use it. */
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

    /** Tables used by procedures and not defined by any table or view of the bundle, in the order they were found. */
    public static List<Missing> find(RawMetadataBundle b) {
        Set<String> qualified = new HashSet<>();
        Set<String> bare = new HashSet<>();
        for (RawTable t : b.tables()) {
            String n = t.name().toLowerCase(Locale.ROOT);
            bare.add(n);
            if (t.schema() != null) {
                qualified.add(t.schema().toLowerCase(Locale.ROOT) + "." + n);
            }
        }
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
                List<String> parts = parts(ref);
                if (parts.isEmpty()) {
                    continue;
                }
                String name = parts.get(parts.size() - 1).toLowerCase(Locale.ROOT);
                String schema = parts.size() >= 2 ? parts.get(parts.size() - 2).toLowerCase(Locale.ROOT) : null;
                if (name.startsWith("#") || name.startsWith("@") || PSEUDO.contains(name) || (schema != null && SYSTEM_SCHEMAS.contains(schema))
                        || procNames.contains(String.join(".", parts).toLowerCase(Locale.ROOT)) || name.startsWith("##")) {
                    continue;
                }
                boolean defined = schema == null ? bare.contains(name) : qualified.contains(schema + "." + name)
                        || b.tables().stream().anyMatch(t -> t.schema() == null && t.name().equalsIgnoreCase(name));
                if (defined) {
                    continue;
                }
                String label = String.join(".", parts.subList(Math.max(0, parts.size() - 2), parts.size()));
                String key = label.toLowerCase(Locale.ROOT);
                users.computeIfAbsent(key, k -> new ArrayList<>());
                if (!users.get(key).contains(pname)) {
                    users.get(key).add(pname);
                }
                where.putIfAbsent(key, new String[] {label, p.source(), p.location()});
            }
        }
        List<Missing> out = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : users.entrySet()) {
            String[] w = where.get(e.getKey());
            out.add(new Missing(w[0], e.getValue(), w[1], w[2]));
        }
        return out;
    }
}
