package com.example.casc.wizard;

/** The five lists of permitted values that proposals are taken from, with the labels used on the page. */
public enum ValueKind {
    LOB("lob", "Line of business boundary"),
    PRODUCT("product", "Product boundary"),
    REGION("region", "Geography boundary"),
    PROCESS("process", "Process boundary"),
    DOMAIN("domain", "Domain / concept");

    private final String key;
    private final String label;

    ValueKind(String key, String label) {
        this.key = key;
        this.label = label;
    }

    public String key() {
        return key;
    }

    public String label() {
        return label;
    }

    public static ValueKind of(String key) {
        for (ValueKind k : values()) {
            if (k.key.equals(key)) {
                return k;
            }
        }
        return null;
    }
}
