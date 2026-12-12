package com.example.casc.suggest;

import static com.example.casc.TestKit.*;

import java.util.List;

/** Proposals of boundaries and domains from fixed lists of values: partial matches, confidence levels and defaults. */
public final class SuggestTests {
    private SuggestTests() {}

    private static final String LOB = "Line of Business Boundary\nABCD Secrutieis\nDEFG Securities\n1234 ABCD\n3456 JKLO\n";
    private static final String PRODUCT = "Product Boundary\nABCD - *All Products\nDEFG - *Few Products\n";
    private static final String REGION = "Geography Boundary\nRegion: *All Regions\nRegion1 : *Few Regions\n";
    private static final String PROCESS = "Process Boundary\nBoundary Process | Undefined\nBoundary process 1 | Undefined\n";
    private static final String DOMAIN = "Domain/Concept Name\nParty (Op ABC Glossary)\nAccount (Op BCD Glossary)\n";

    private static List<Suggestion> go(String list, boolean glossary, boolean dflt, String... labelText) {
        Suggester.Evidence ev = new Suggester.Evidence();
        for (int i = 0; i < labelText.length; i += 3) {
            ev.add(labelText[i], Double.parseDouble(labelText[i + 1]), labelText[i + 2]);
        }
        return Suggester.suggest(ValueList.parse(list).values(), ev, glossary, dflt);
    }

    public static void register() {
        test("suggest: a value list is a header and one value per line; blanks and repeats are dropped, quotes are read, an empty list says so", () -> {
            ValueList l = ValueList.parse("Name\n\"A, B\"\nC\n\nC\n");
            eq("Name", l.header());
            eq(List.of("A, B", "C"), l.values());
            yes(l.problem() == null, "no problem");
            ValueList only = ValueList.parse("Header only\n");
            yes(only.isEmpty(), "empty");
            contains(only.problem(), "no values");
            yes(ValueList.parse("").isEmpty() && ValueList.parse(null).isEmpty(), "blank text is an empty list");
            eq("Line of Business Boundary", ValueList.parse(LOB).header());
            eq(4, ValueList.parse(LOB).values().size());
        });

        test("suggest: words match fully, by ending, prefix, abbreviation and close spelling, never by chance", () -> {
            eq(1.0, Suggester.quality("account", "account"));
            eq(0.9, Suggester.quality("securities", "security"));
            eq(0.8, Suggester.quality("customer", "cust"));
            eq(0.65, Suggester.quality("account", "acct"));
            yes(Suggester.quality("securities", "secrutieis") >= 0.5, "a misspelling still counts");
            eq(0.0, Suggester.quality("party", "orders"));
            eq(0.0, Suggester.quality("fx", "fix"));
            eq(1, Suggester.distance("ru", "ur"));
            eq(List.of("cust", "acct", "no"), List.copyOf(Suggester.tokens("CustAcct_no")));
            yes(Suggester.tokens("TradeOrderID").containsAll(List.of("trade", "order", "id")), "camel case is split");
        });

        test("suggest: the line of business of a securities table is proposed with a confidence, close values are both shown", () -> {
            List<Suggestion> s = go(LOB, false, false, "table description", "1.0", "Equity securities settlement", "table name", "0.9", "settle");
            yes(!s.isEmpty(), "a proposal");
            eq("DEFG Securities", s.get(0).value());
            yes(s.get(0).confidence().atLeast(Confidence.MEDIUM), "medium or better: " + s.get(0));
            yes(s.stream().anyMatch(x -> x.value().equals("ABCD Secrutieis")), "the misspelt value is offered too");
            contains(s.get(0).why(), "table description");
            // the confidence is higher when the code word is also present
            List<Suggestion> withCode = go(LOB, false, false, "table description", "1.0", "DEFG securities");
            eq(Confidence.HIGH, withCode.get(0).confidence());
            yes(withCode.get(0).score() > s.get(0).score(), "more evidence, higher score");
            // nothing matches: no proposal and no default for line of business
            eq(0, go(LOB, false, false, "table name", "0.9", "weather").size());
        });

        test("suggest: with nothing matching, product, geography and process get the general value of the list as a labelled default", () -> {
            List<Suggestion> p = go(PRODUCT, false, true, "table name", "0.9", "weather");
            eq("ABCD - *All Products", p.get(0).value());
            eq(Confidence.DEFAULT, p.get(0).confidence());
            eq("Region: *All Regions", go(REGION, false, true, "table name", "0.9", "weather").get(0).value());
            eq("Boundary Process | Undefined", go(PROCESS, false, true, "table name", "0.9", "weather").get(0).value());
            // an empty evidence still gives the default
            eq(Confidence.DEFAULT, Suggester.suggest(ValueList.parse(REGION).values(), new Suggester.Evidence(), false, true).get(0).confidence());
            // and no default where the caller does not want one
            eq(0, go(DOMAIN, true, false, "table name", "0.9", "weather").size());
        });

        test("suggest: domain and concept are matched on the name, not on the glossary in brackets, and abbreviations count less than whole words", () -> {
            List<Suggestion> s = go(DOMAIN, true, false, "column names", "0.7", "party_id acct_no customer_name");
            eq("Party (Op ABC Glossary)", s.get(0).value());
            eq(Confidence.MEDIUM, s.get(0).confidence());
            yes(s.stream().anyMatch(x -> x.value().startsWith("Account") && x.confidence() == Confidence.LOW), "acct gives a low proposal for Account: " + s);
            // the glossary name alone proposes nothing
            eq(0, go(DOMAIN, true, false, "table name", "0.9", "glossary abc op").size());
            // a description match is stronger than a column name match
            eq(Confidence.HIGH, go(DOMAIN, true, false, "table description", "1.0", "The account of a client", "column names", "0.7", "account_no").get(0).confidence());
        });

        test("suggest: the same input always gives the same proposals, at most three, best first", () -> {
            String many = "H\nTrade Desk\nTrade Ops\nTrade Risk\nTrade Legal\n";
            List<Suggestion> a = go(many, false, false, "table name", "0.9", "trade");
            List<Suggestion> b = go(many, false, false, "table name", "0.9", "trade");
            eq(a, b);
            yes(a.size() <= 3, "at most three");
            for (int i = 1; i < a.size(); i++) {
                yes(a.get(i - 1).score() >= a.get(i).score(), "ordered");
            }
            eq(Confidence.HIGH, Confidence.parse("HIGH"));
            eq(null, Confidence.parse("none"));
            yes(Confidence.HIGH.atLeast(Confidence.MEDIUM) && !Confidence.LOW.atLeast(Confidence.MEDIUM) && !Confidence.DEFAULT.atLeast(Confidence.LOW), "order of levels");
        });
    }
}
