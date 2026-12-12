package com.example.casc.wizard;

import com.example.casc.ingest.ManifestTables;
import com.example.casc.suggest.Suggester;
import com.example.casc.suggest.Suggestion;
import com.example.casc.suggest.ValueList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Proposals of line of business, product, region, process and domain for a table, from its name, description, columns and system data elements. */
public final class TableSuggestions {
    private TableSuggestions() {}

    public static Suggester.Evidence evidence(ManifestTables.Table t) {
        Suggester.Evidence ev = new Suggester.Evidence();
        ev.add("table description", 1.0, t.description());
        ev.add("table name", 0.9, t.name());
        StringBuilder colDesc = new StringBuilder();
        StringBuilder sde = new StringBuilder();
        StringBuilder colNames = new StringBuilder();
        for (ManifestTables.Column c : t.columns()) {
            colNames.append(c.physicalName()).append(' ');
            if (c.description() != null) {
                colDesc.append(c.description()).append(' ');
            }
            if (c.systemDataElement() != null) {
                sde.append(c.systemDataElement()).append(' ');
            }
        }
        ev.add("column descriptions", 0.9, colDesc.toString());
        ev.add("system data elements", 0.8, sde.toString());
        ev.add("column names", 0.7, colNames.toString());
        return ev;
    }

    /** Proposals per kind for one table; a kind without a list has no entry. */
    public static Map<ValueKind, List<Suggestion>> forTable(WizardState st, ManifestTables.Table t) {
        Suggester.Evidence ev = evidence(t);
        Map<ValueKind, List<Suggestion>> out = new EnumMap<>(ValueKind.class);
        for (ValueKind k : ValueKind.values()) {
            ValueList list = ValueList.parse(st.valueLists.getOrDefault(k.key(), ""));
            if (!list.isEmpty()) {
                out.put(k, Suggester.suggest(list.values(), ev, k == ValueKind.DOMAIN, k != ValueKind.DOMAIN && k != ValueKind.LOB));
            }
        }
        return out;
    }

    /** Proposals of a domain or concept for a logical data element, from its name and description. */
    public static List<Suggestion> forElement(WizardState st, String name, String description) {
        ValueList list = ValueList.parse(st.valueLists.getOrDefault(ValueKind.DOMAIN.key(), ""));
        if (list.isEmpty()) {
            return List.of();
        }
        Suggester.Evidence ev = new Suggester.Evidence().add("description", 1.0, description).add("name", 0.8, name);
        return Suggester.suggest(list.values(), ev, true, false);
    }
}
