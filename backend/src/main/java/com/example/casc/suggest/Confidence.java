package com.example.casc.suggest;

/** How far a proposal can be trusted. DEFAULT means no evidence matched and the value is the general one of the list. */
public enum Confidence {
    HIGH("High"), MEDIUM("Medium"), LOW("Low"), DEFAULT("Default");

    private final String label;

    Confidence(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** True when this level is at least as strong as the other (HIGH is the strongest, DEFAULT the weakest). */
    public boolean atLeast(Confidence other) {
        return ordinal() <= other.ordinal();
    }

    /** "high", "medium", "low", "default"; anything else (including "none") gives null, meaning nothing is preselected. */
    public static Confidence parse(String s) {
        if (s == null) {
            return null;
        }
        for (Confidence c : values()) {
            if (c.name().equalsIgnoreCase(s.trim())) {
                return c;
            }
        }
        return null;
    }
}
