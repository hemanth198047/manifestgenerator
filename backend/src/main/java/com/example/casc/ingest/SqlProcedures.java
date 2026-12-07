package com.example.casc.ingest;

import com.example.casc.ingest.RawMetadataBundle.RawProcedure;
import com.example.casc.ingest.SqlTokenizer.SqlException;
import com.example.casc.ingest.SqlTokenizer.Token;
import com.example.casc.ingest.SqlTokenizer.Type;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Finds stored procedures, functions, triggers and packages in SQL and lists the tables each one reads and writes.
 * The code is never run and never fully parsed: the body is scanned for FROM, JOIN, INSERT, UPDATE, DELETE, MERGE, TRUNCATE,
 * CALL and EXEC. That finds the common cases at table level; it cannot follow dynamic SQL (reported), views, synonyms or
 * calls into other procedures (the callee is listed in "calls"). The result is a hint for review, never a fact.
 */
final class SqlProcedures {
    private SqlProcedures() {}

    /** A terminator that the preprocessor writes for GO, "/" and a custom DELIMITER; it always ends a statement. */
    static final char HARD = '\u0001';

    private static final Set<String> KINDS = Set.of("PROCEDURE", "PROC", "FUNCTION", "TRIGGER", "PACKAGE");
    private static final Set<String> NOT_PROC = Set.of("TABLE", "VIEW", "INDEX", "SEQUENCE", "TYPE", "SCHEMA", "DATABASE", "SYNONYM", "ROLE", "USER", "DOMAIN", "STAGE");
    private static final Set<String> NEXT_DDL = Set.of("CREATE", "ALTER", "DROP", "COMMENT", "GRANT", "REVOKE");
    /** Words that start a new statement; a procedure that ends with END and no ';' or GO stops before one of them. */
    private static final Set<String> NEW_STATEMENT = Set.of("CREATE", "ALTER", "DROP", "COMMENT", "GRANT", "REVOKE", "INSERT", "UPDATE", "DELETE", "SELECT",
            "MERGE", "TRUNCATE", "EXEC", "EXECUTE", "USE", "SET", "DECLARE");
    private static final Set<String> END_QUALIFIERS = Set.of("IF", "LOOP", "WHILE", "REPEAT", "FOR");
    private static final Set<String> RESERVED_AFTER_NAME = Set.of("WHERE", "JOIN", "INNER", "LEFT", "RIGHT", "FULL", "CROSS", "ON", "GROUP", "ORDER", "HAVING",
            "UNION", "LIMIT", "SET", "USING", "SELECT", "WITH", "NATURAL", "OUTER", "FETCH", "WINDOW", "QUALIFY", "FOR", "INTERSECT", "EXCEPT", "MINUS", "VALUES",
            "INTO", "WHEN", "THEN", "ELSE", "END", "AND", "OR", "LATERAL", "PARTITION", "TABLESAMPLE", "OPTION", "OFFSET", "RETURNING", "BEGIN", "IF", "LOOP");
    private static final Set<String> NOT_TABLES = Set.of("DUAL", "SELECT", "VALUES", "LATERAL", "TABLE", "UNNEST", "INSERTED", "DELETED", "NEW", "OLD");
    private static final Set<String> TEXT_FUNCTIONS = Set.of("EXTRACT", "TRIM", "SUBSTRING", "OVERLAY", "POSITION");

    private static String up(Token t) {
        return t.text().toUpperCase(Locale.ROOT);
    }

    private static boolean sentinel(Token t) {
        return t.type() == Type.SYMBOL && t.text().length() == 1 && t.text().charAt(0) == HARD;
    }

    /** True when the statement that starts at i (a CREATE) defines a procedure, function, trigger or package. */
    static boolean starts(List<Token> toks, int i) {
        if (!toks.get(i).isWord("CREATE")) {
            return false;
        }
        for (int j = i + 1; j < toks.size() && j < i + 14; j++) {
            Token t = toks.get(j);
            if (t.type() != Type.WORD) {
                continue;
            }
            String w = up(t);
            if (KINDS.contains(w)) {
                return true;
            }
            if (NOT_PROC.contains(w)) {
                return false;
            }
        }
        return false;
    }

    /** Index of the token that ends the statement: a ';' or terminator (skipped by the caller), the first token of the next statement when none was written, or the size of the list. */
    static int end(List<Token> toks, int start) {
        boolean pack = false;
        for (int j = start + 1; j < toks.size() && j < start + 14; j++) {
            if (toks.get(j).isWord("PACKAGE")) {
                pack = true;
                break;
            }
            if (toks.get(j).type() == Type.WORD && KINDS.contains(up(toks.get(j)))) {
                break;
            }
        }
        int depth = 0;
        boolean sawBegin = false;
        boolean sawBody = false;
        for (int k = start; k < toks.size(); k++) {
            Token t = toks.get(k);
            if (sentinel(t)) {
                return k;
            }
            if (t.type() == Type.STRING && k > 0 && toks.get(k - 1).isWord("AS")) {
                sawBody = true;
            }
            if (t.type() == Type.WORD) {
                String w = up(t);
                Token nx = k + 1 < toks.size() ? toks.get(k + 1) : null;
                String n = nx != null && nx.type() == Type.WORD ? up(nx) : "";
                if (w.equals("BEGIN") && !(n.equals("TRAN") || n.equals("TRANSACTION") || n.equals("WORK") || n.equals("DISTRIBUTED"))) {
                    depth++;
                    sawBegin = true;
                } else if (w.equals("CASE")) {
                    depth++;
                } else if (w.equals("END") && !END_QUALIFIERS.contains(n)) {
                    depth--;
                    if (depth <= 0 && sawBegin && !pack) {
                        int e = k + 1;
                        while (e < toks.size() && !toks.get(e).isSymbol(';') && !sentinel(toks.get(e))
                                && !(toks.get(e).type() == Type.WORD && NEW_STATEMENT.contains(up(toks.get(e))))) {
                            e++;
                        }
                        return e;
                    }
                }
            } else if (t.isSymbol(';') && depth <= 0) {
                if (sawBody) {
                    return k;
                }
                Token nx = k + 1 < toks.size() ? toks.get(k + 1) : null;
                if (nx == null || sentinel(nx) || (nx.type() == Type.WORD && NEXT_DDL.contains(up(nx)))) {
                    return k;
                }
            }
        }
        return toks.size();
    }

    /** The tables and views a SELECT reads (FROM, JOIN), as written. Used to look through a view; the SELECT is scanned like a procedure body. */
    public static List<String> readsOf(List<Token> select, String source, String location) {
        try {
            List<Token> t = new ArrayList<>(SqlTokenizer.tokenize("CREATE PROCEDURE casc_view_scan AS BEGIN", "auto"));
            t.addAll(select);
            RawProcedure p = analyze(t, source, location);
            return p == null ? List.of() : p.reads();
        } catch (SqlException e) {
            return List.of();
        }
    }

    private static String join(List<String> parts) {
        return String.join(".", parts);
    }

    /** Reads a qualified name at i. Returns the parts (empty when there is no name); the end index is stored in next[0]. */
    private static List<String> name(List<Token> t, int i, int[] next) {
        List<String> parts = new ArrayList<>();
        int k = i;
        if (k < t.size() && t.get(k).isName()) {
            parts.add(t.get(k).text());
            k++;
            while (k + 1 < t.size() && t.get(k).isSymbol('.') && t.get(k + 1).isName()) {
                parts.add(t.get(k + 1).text());
                k += 2;
            }
        }
        next[0] = k;
        return parts;
    }

    private static boolean temp(List<String> parts) {
        String n = parts.get(parts.size() - 1);
        return n.startsWith("#") || n.startsWith("@") || NOT_TABLES.contains(n.toUpperCase(Locale.ROOT));
    }

    /** Statement tokens of one CREATE PROCEDURE/FUNCTION/TRIGGER/PACKAGE. Returns null when the header cannot be read. */
    static RawProcedure analyze(List<Token> st, String source, String location) {
        int i = 1;
        String kind = null;
        while (i < st.size()) {
            if (st.get(i).type() == Type.WORD && KINDS.contains(up(st.get(i)))) {
                kind = up(st.get(i));
                i++;
                break;
            }
            i++;
        }
        if (kind == null) {
            return null;
        }
        if (kind.equals("PROC")) {
            kind = "PROCEDURE";
        }
        if (kind.equals("PACKAGE") && i < st.size() && st.get(i).isWord("BODY")) {
            i++;
        }
        if (i + 2 < st.size() && st.get(i).isWord("IF") && st.get(i + 1).isWord("NOT") && st.get(i + 2).isWord("EXISTS")) {
            i += 3;
        }
        int[] nx = new int[1];
        List<String> nm = name(st, i, nx);
        if (nm.isEmpty() || nm.size() > 3) {
            return null;
        }
        i = nx[0];
        // a body written as a string ("AS $$ ... $$" or "AS '...'") is scanned as SQL of its own
        List<Token> body = new ArrayList<>(st.subList(i, st.size()));
        for (int k = body.size() - 1; k > 0; k--) {
            Token t = body.get(k);
            if (t.type() == Type.STRING && body.get(k - 1).isWord("AS") && t.text().trim().length() > 10) {
                try {
                    List<Token> inner = SqlTokenizer.tokenize(t.text(), "auto");
                    body.remove(k);
                    body.addAll(k, inner);
                } catch (SqlException ignored) {
                    // an unreadable string body is left as it is
                }
            }
        }
        Set<String> reads = new LinkedHashSet<>();
        Set<String> writes = new LinkedHashSet<>();
        Set<String> calls = new LinkedHashSet<>();
        Set<String> hidden = new LinkedHashSet<>();     // CTE names and table aliases are not tables
        boolean dynamic = false;
        String firesOn = null;
        boolean insertAll = false;
        List<Boolean> parens = new ArrayList<>();
        for (int k = 0; k < body.size(); k++) {
            Token t = body.get(k);
            if (t.isSymbol('(')) {
                parens.add(k > 0 && body.get(k - 1).type() == Type.WORD && TEXT_FUNCTIONS.contains(up(body.get(k - 1))));
                continue;
            }
            if (t.isSymbol(')')) {
                if (!parens.isEmpty()) {
                    parens.remove(parens.size() - 1);
                }
                continue;
            }
            if (t.isSymbol(';')) {
                insertAll = false;
                continue;
            }
            if (t.type() != Type.WORD) {
                continue;
            }
            String w = up(t);
            String prev = k > 0 && body.get(k - 1).type() == Type.WORD ? up(body.get(k - 1)) : "";
            boolean inText = !parens.isEmpty() && parens.get(parens.size() - 1);
            if ((w.equals("WITH") || body.get(k).isWord("AS")) && false) {
                continue;
            }
            // CTE: name AS (
            if (t.isName() && k + 2 < body.size() && body.get(k + 1).isWord("AS") && body.get(k + 2).isSymbol('(')
                    && (prev.equals("WITH") || (k > 0 && body.get(k - 1).isSymbol(',')))) {
                hidden.add(t.text().toLowerCase(Locale.ROOT));
                continue;
            }
            switch (w) {
                case "FROM", "JOIN" -> {
                    if (inText) {
                        continue;
                    }
                    boolean delete = prev.equals("DELETE");
                    int p = k + 1;
                    if (p < body.size() && body.get(p).isWord("ONLY")) {
                        p++;
                    }
                    boolean list = w.equals("FROM") && !delete;
                    while (true) {
                        List<String> n = name(body, p, nx);
                        if (n.isEmpty() || (nx[0] < body.size() && body.get(nx[0]).isSymbol('(') && !delete)) {
                            break;
                        }
                        if (!temp(n)) {
                            (delete ? writes : reads).add(join(n));
                        }
                        p = nx[0];
                        if (p < body.size() && body.get(p).isWord("AS")) {
                            p++;
                        }
                        if (p < body.size() && body.get(p).type() == Type.WORD && !RESERVED_AFTER_NAME.contains(up(body.get(p)))) {
                            hidden.add(body.get(p).text().toLowerCase(Locale.ROOT));
                            p++;
                        }
                        if (list && p + 1 < body.size() && body.get(p).isSymbol(',') && body.get(p + 1).isName()) {
                            p++;
                            continue;
                        }
                        break;
                    }
                }
                case "INSERT" -> {
                    int p = k + 1;
                    if (p < body.size() && (body.get(p).isWord("ALL") || body.get(p).isWord("FIRST"))) {
                        insertAll = true;
                        break;
                    }
                    if (p < body.size() && (body.get(p).isWord("INTO") || body.get(p).isWord("OVERWRITE"))) {
                        p++;
                    }
                    if (p < body.size() && body.get(p).isWord("TABLE")) {
                        p++;
                    }
                    List<String> n = name(body, p, nx);
                    if (!n.isEmpty() && !temp(n) && !NEXT_DDL.contains(n.get(0).toUpperCase(Locale.ROOT)) && !n.get(0).equalsIgnoreCase("INTO")) {
                        writes.add(join(n));
                    }
                }
                case "INTO" -> {
                    if (insertAll) {
                        List<String> n = name(body, k + 1, nx);
                        if (!n.isEmpty() && !temp(n)) {
                            writes.add(join(n));
                        }
                    }
                }
                case "UPDATE" -> {
                    if (prev.equals("FOR") || prev.equals("ON") || prev.equals("DO") || prev.equals("OR") || prev.equals("BEFORE") || prev.equals("AFTER") || prev.equals("OF")) {
                        continue;
                    }
                    List<String> n = name(body, k + 1, nx);
                    boolean set = false;
                    for (int q = nx[0]; q < body.size() && q < nx[0] + 4; q++) {
                        set |= body.get(q).isWord("SET");
                    }
                    if (!n.isEmpty() && set && !temp(n)) {
                        writes.add(join(n));
                    }
                }
                case "DELETE" -> {
                    if (prev.equals("OR") || prev.equals("BEFORE") || prev.equals("AFTER") || prev.equals("OF")) {
                        continue;
                    }
                    if (k + 1 < body.size() && body.get(k + 1).isWord("FROM")) {
                        continue;       // handled with FROM
                    }
                    List<String> n = name(body, k + 1, nx);
                    if (!n.isEmpty() && !temp(n) && !n.get(0).equalsIgnoreCase("ON") && !(nx[0] < body.size() && body.get(nx[0]).isWord("ON"))) {
                        writes.add(join(n));
                    }
                }
                case "MERGE" -> {
                    int p = k + 1;
                    if (p < body.size() && body.get(p).isWord("INTO")) {
                        p++;
                    }
                    List<String> n = name(body, p, nx);
                    if (!n.isEmpty() && !temp(n)) {
                        writes.add(join(n));
                    }
                }
                case "USING" -> {
                    if (prev.isEmpty() || !body.get(k - 1).isName()) {
                        continue;
                    }
                    List<String> n = name(body, k + 1, nx);
                    if (!n.isEmpty() && !temp(n) && !(nx[0] < body.size() && body.get(nx[0]).isSymbol('('))) {
                        reads.add(join(n));
                    }
                }
                case "TRUNCATE" -> {
                    int p = k + 1;
                    if (p < body.size() && body.get(p).isWord("TABLE")) {
                        p++;
                    }
                    List<String> n = name(body, p, nx);
                    if (!n.isEmpty() && !temp(n)) {
                        writes.add(join(n));
                    }
                }
                case "TABLE" -> {
                    if (prev.equals("CREATE") || (k > 1 && body.get(k - 2).isWord("CREATE"))) {
                        int p = k + 1;
                        if (p + 2 < body.size() && body.get(p).isWord("IF") && body.get(p + 1).isWord("NOT")) {
                            p += 3;
                        }
                        List<String> n = name(body, p, nx);
                        boolean tmp = k > 1 && (body.get(k - 1).isWord("TEMPORARY") || body.get(k - 1).isWord("TEMP") || body.get(k - 1).isWord("VOLATILE"));
                        if (!n.isEmpty() && !temp(n) && !tmp) {
                            writes.add(join(n));
                        }
                    }
                }
                case "CALL" -> {
                    List<String> n = name(body, k + 1, nx);
                    if (!n.isEmpty()) {
                        calls.add(join(n));
                    }
                }
                case "EXEC", "EXECUTE" -> {
                    Token a = k + 1 < body.size() ? body.get(k + 1) : null;
                    if (a == null) {
                        continue;
                    }
                    if (a.isWord("IMMEDIATE") || a.isSymbol('(') || a.isWord("sp_executesql")) {
                        dynamic = true;
                        continue;
                    }
                    List<String> n = name(body, k + 1, nx);
                    if (!n.isEmpty() && !n.get(0).startsWith("@")) {
                        calls.add(join(n));
                    }
                }
                case "SP_EXECUTESQL", "PREPARE" -> dynamic = true;
                case "ON" -> {
                    if (kind.equals("TRIGGER") && firesOn == null && k < 40) {
                        List<String> n = name(body, k + 1, nx);
                        if (!n.isEmpty()) {
                            firesOn = join(n);
                        }
                    }
                }
                default -> { }
            }
        }
        reads.removeIf(r -> hidden.contains(r.toLowerCase(Locale.ROOT)));
        writes.removeIf(r -> hidden.contains(r.toLowerCase(Locale.ROOT)));
        String schema = nm.size() >= 2 ? nm.get(nm.size() - 2) : null;
        String description = firesOn == null ? null : "Trigger on " + firesOn;
        return new RawProcedure(schema, nm.get(nm.size() - 1), kind, description, List.copyOf(reads), List.copyOf(writes), List.copyOf(calls), dynamic, source, location);
    }
}
