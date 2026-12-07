package com.example.casc.wizard;

import com.example.casc.ingest.RawMetadataBundle.RawProcedure;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Turns a scanned stored procedure into the text of a suggested transformation. The user decides whether it is added. */
public final class Procedures {
    private Procedures() {}

    public static String name(RawProcedure p) {
        return (p.schema() == null ? "" : p.schema() + ".") + p.name();
    }

    /** Description for the transformation: what it is, where it was read, and the table-level hints, marked as hints. */
    public static String description(RawProcedure p) {
        StringBuilder b = new StringBuilder(p.kind().charAt(0) + p.kind().substring(1).toLowerCase(Locale.ROOT)).append(' ').append(name(p))
                .append(" (from ").append(p.source()).append(", ").append(p.location()).append(").");
        if (p.description() != null) {
            b.append(' ').append(p.description()).append('.');
        }
        if (!p.reads().isEmpty()) {
            b.append(" Reads: ").append(String.join(", ", p.reads())).append('.');
        }
        if (!p.writes().isEmpty()) {
            b.append(" Writes: ").append(String.join(", ", p.writes())).append('.');
        }
        if (!p.calls().isEmpty()) {
            b.append(" Calls: ").append(String.join(", ", p.calls())).append('.');
        }
        if (p.dynamicSql()) {
            b.append(" Builds SQL at run time, so the table lists may be incomplete.");
        }
        b.append(" Table names were found by scanning the code; review them.");
        return b.toString();
    }

    /** Names of the procedures that are not yet a transformation of the same name. */
    public static List<RawProcedure> open(WizardState st) {
        List<RawProcedure> out = new ArrayList<>();
        if (st.bundle == null) {
            return out;
        }
        for (RawProcedure p : st.bundle.procedures()) {
            boolean have = st.transformations.stream().anyMatch(t -> t.name.equalsIgnoreCase(name(p)));
            if (!have) {
                out.add(p);
            }
        }
        return out;
    }
}
