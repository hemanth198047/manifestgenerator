package com.example.casc.suggest;

import com.example.casc.ingest.Csv;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The permitted values of one kind (line of business, product, region, process, domain/concept), read from a one-column
 * CSV whose first line is a header. Blank lines and repeated values are dropped; the order of the file is kept.
 */
public final class ValueList {
    public static final int MAX_VALUES = 5000;

    private final String header;
    private final List<String> values;
    private final String problem;

    private ValueList(String header, List<String> values, String problem) {
        this.header = header;
        this.values = List.copyOf(values);
        this.problem = problem;
    }

    public static ValueList empty() {
        return new ValueList("", List.of(), null);
    }

    public String header() {
        return header;
    }

    public List<String> values() {
        return values;
    }

    public boolean isEmpty() {
        return values.isEmpty();
    }

    /** A sentence for the person when the text could not be read as a list, otherwise null. */
    public String problem() {
        return problem;
    }

    public static ValueList parse(String text) {
        if (text == null || text.isBlank()) {
            return empty();
        }
        try {
            Csv.Result r = Csv.parse(text, ',', MAX_VALUES + 2);
            List<List<String>> recs = r.records();
            if (recs.isEmpty()) {
                return empty();
            }
            String head = recs.get(0).isEmpty() ? "" : recs.get(0).get(0).trim();
            Set<String> seen = new LinkedHashSet<>();
            for (int i = 1; i < recs.size(); i++) {
                List<String> rec = recs.get(i);
                String v = rec.isEmpty() ? "" : rec.get(0).trim();
                if (!v.isEmpty()) {
                    seen.add(v);
                }
            }
            String problem = null;
            if (seen.isEmpty()) {
                problem = "The file has a header line (" + head + ") but no values below it.";
            } else if (r.truncated() || seen.size() > MAX_VALUES) {
                problem = "Only the first " + MAX_VALUES + " values were read.";
            }
            return new ValueList(head, new ArrayList<>(seen), problem);
        } catch (Csv.CsvException e) {
            return new ValueList("", List.of(), "The file could not be read as CSV: " + e.getMessage());
        }
    }
}
