package com.example.casc.suggest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Proposes values from a fixed list for something described by free text (table name, column names, descriptions, system data elements).
 * Everything is plain word matching with partial credit, so the same input always gives the same proposals and nothing leaves the machine.
 * A word of the value counts fully when the evidence has the same word, a little less for a plural or other ending, a prefix, an abbreviation
 * ("acct" for account) or a close spelling. Words that appear in most values of the list count little, and code-like words (ABCD, 1234) count half,
 * because the evidence rarely contains them. The result is a proposal to review, never a fact.
 */
public final class Suggester {
    private Suggester() {}

    /** Text that describes the thing to classify, each piece with a weight (how much a match in it is worth) and a label for the explanation. */
    public static final class Evidence {
        private final List<String> labels = new ArrayList<>();
        private final List<Double> weights = new ArrayList<>();
        private final List<Set<String>> tokens = new ArrayList<>();

        public Evidence add(String label, double weight, String text) {
            Set<String> t = tokens(text);
            if (!t.isEmpty()) {
                labels.add(label);
                weights.add(weight);
                tokens.add(t);
            }
            return this;
        }

        public boolean isEmpty() {
            return tokens.isEmpty();
        }
    }

    public static final double HIGH = 0.75;
    public static final double MEDIUM = 0.5;
    public static final double LOW = 0.25;
    public static final int MAX_PROPOSALS = 3;
    private static final double TIE = 0.05;
    private static final Set<String> FILLER = Set.of("the", "and", "for", "of", "to", "in", "on", "an", "is", "by", "or", "as", "at", "with");
    private static final Set<String> GENERAL = Set.of("all", "undefined", "unknown", "default", "other", "others");

    /** Splits camelCase, snake_case and punctuation; lower case; drops one-letter words and filler. */
    public static Set<String> tokens(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) {
            return out;
        }
        String s = text.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replaceAll("([A-Z]+)([A-Z][a-z])", "$1 $2").toLowerCase(Locale.ROOT);
        for (String w : s.split("[^\\p{L}\\p{N}]+")) {
            if (w.length() >= 2 && !FILLER.contains(w)) {
                out.add(w);
            }
        }
        return out;
    }

    /** For domains and concepts, "Party (Operations Glossary)" is matched on "Party"; the glossary name says nothing about the data. */
    private static String matchText(String value, boolean stripGlossary) {
        if (stripGlossary) {
            int open = value.lastIndexOf('(');
            if (open > 0 && value.trim().endsWith(")")) {
                return value.substring(0, open);
            }
        }
        return value;
    }

    /** Proposals for one list, best first (at most three); when nothing matches and the list has a general value, that value as DEFAULT. */
    public static List<Suggestion> suggest(List<String> values, Evidence ev, boolean stripGlossary, boolean allowDefault) {
        List<Suggestion> out = new ArrayList<>();
        if (values.isEmpty()) {
            return out;
        }
        List<Set<String>> vt = new ArrayList<>();
        Map<String, Integer> df = new HashMap<>();
        for (String v : values) {
            Set<String> t = tokens(matchText(v, stripGlossary));
            vt.add(t);
            for (String w : t) {
                df.merge(w, 1, Integer::sum);
            }
        }
        int n = values.size();
        if (!ev.isEmpty()) {
            List<double[]> scored = new ArrayList<>();
            List<String> whys = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Set<String> words = vt.get(i);
                if (words.isEmpty()) {
                    scored.add(new double[] {0});
                    whys.add("");
                    continue;
                }
                double total = 0;
                Map<String, Double> weight = new LinkedHashMap<>();
                for (String w : words) {
                    double wt = n == 1 ? 1.0 : Math.max(0.05, Math.log((double) n / df.get(w)));
                    if (codeLike(w)) {
                        wt *= 0.5;
                    }
                    weight.put(w, wt);
                    total += wt;
                }
                double best = 0;
                String bestWhy = "";
                int supporting = 0;
                for (int s = 0; s < ev.tokens.size(); s++) {
                    double got = 0;
                    boolean any = false;
                    List<String> hits = new ArrayList<>();
                    for (Map.Entry<String, Double> e : weight.entrySet()) {
                        double q = 0;
                        String with = "";
                        for (String et : ev.tokens.get(s)) {
                            double x = quality(e.getKey(), et);
                            if (x > q) {
                                q = x;
                                with = et;
                            }
                        }
                        if (q >= 0.5) {
                            got += e.getValue() * q;
                            any = true;
                            hits.add(e.getKey().equals(with) ? "'" + with + "'" : "'" + e.getKey() + "' ~ '" + with + "'");
                        }
                    }
                    double cover = any ? got / total : 0;
                    if (cover >= 0.5) {
                        supporting++;
                    }
                    double sc = cover * ev.weights.get(s);
                    if (sc > best) {
                        best = sc;
                        bestWhy = "matched " + String.join(", ", hits) + " in the " + ev.labels.get(s);
                    }
                }
                if (best > 0 && supporting > 1) {
                    best = Math.min(1.0, best + 0.1 * Math.min(2, supporting - 1));
                    bestWhy += " (and " + (supporting - 1) + " other place" + (supporting > 2 ? "s" : "") + ")";
                }
                scored.add(new double[] {best});
                whys.add(bestWhy);
            }
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                if (scored.get(i)[0] >= LOW) {
                    order.add(i);
                }
            }
            order.sort(Comparator.<Integer>comparingDouble(i -> -scored.get(i)[0]).thenComparingInt(i -> i));
            for (int k = 0; k < order.size() && k < MAX_PROPOSALS; k++) {
                int i = order.get(k);
                double sc = scored.get(i)[0];
                String why = whys.get(i);
                if (k == 0 && order.size() > 1 && sc - scored.get(order.get(1))[0] <= TIE) {
                    why += "; '" + values.get(order.get(1)) + "' is just as close, so check both";
                }
                out.add(new Suggestion(values.get(i), level(sc), Math.round(sc * 100) / 100.0, why));
            }
        }
        if (out.isEmpty() && allowDefault) {
            for (int i = 0; i < n; i++) {
                if (vt.get(i).stream().anyMatch(GENERAL::contains)) {
                    out.add(new Suggestion(values.get(i), Confidence.DEFAULT, 0, "nothing in the description matched; this is the general value of the list"));
                    break;
                }
            }
        }
        return out;
    }

    public static Confidence level(double score) {
        return score >= HIGH ? Confidence.HIGH : score >= MEDIUM ? Confidence.MEDIUM : Confidence.LOW;
    }

    private static boolean codeLike(String w) {
        return w.length() <= 4 || w.chars().anyMatch(Character::isDigit);
    }

    /** How well an evidence word stands for a value word: 1 equal, 0.9 same stem, 0.8 prefix, 0.65 abbreviation, otherwise a spelling similarity. */
    public static double quality(String a, String b) {
        if (a.equals(b)) {
            return 1.0;
        }
        String sa = stem(a);
        String sb = stem(b);
        if (sa.equals(sb)) {
            return 0.9;
        }
        int min = Math.min(a.length(), b.length());
        if (min >= 3 && (a.startsWith(b) || b.startsWith(a))) {
            return 0.8;
        }
        String shortW = a.length() <= b.length() ? a : b;
        String longW = shortW == a ? b : a;
        if (shortW.length() >= 3 && longW.length() >= shortW.length() + 2 && shortW.charAt(0) == longW.charAt(0) && subsequence(shortW, longW)
                && !shortW.chars().allMatch(Character::isDigit)) {
            return 0.65;
        }
        if (min >= 5) {
            int d = distance(a, b);
            double sim = 1.0 - (double) d / Math.max(a.length(), b.length());
            if (sim >= 0.7) {
                return sim * 0.85;
            }
        }
        return 0;
    }

    private static String stem(String w) {
        if (w.length() > 4 && w.endsWith("ies")) {
            return w.substring(0, w.length() - 3) + "y";
        }
        if (w.length() > 4 && w.endsWith("es")) {
            return w.substring(0, w.length() - 2);
        }
        if (w.length() > 3 && w.endsWith("s") && !w.endsWith("ss")) {
            return w.substring(0, w.length() - 1);
        }
        if (w.length() > 5 && w.endsWith("ing")) {
            return w.substring(0, w.length() - 3);
        }
        return w;
    }

    private static boolean subsequence(String s, String in) {
        int k = 0;
        for (int i = 0; i < in.length() && k < s.length(); i++) {
            if (in.charAt(i) == s.charAt(k)) {
                k++;
            }
        }
        return k == s.length();
    }

    /** Edit distance counting a swap of two neighbouring letters as one change (a common typing slip). */
    public static int distance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[a.length()][b.length()];
    }
}
