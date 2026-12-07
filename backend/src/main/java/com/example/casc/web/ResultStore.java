package com.example.casc.web;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Short-lived downloads (reports, ZIP files, results) for the web pages. A download is addressed by a random token. */
final class ResultStore {
    record Item(String name, String type, byte[] data, boolean inlineHtml, long expires) {}

    private static final int MAX_ITEMS = 100;
    private static final long TTL_MS = 30L * 60 * 1000;

    private final Map<String, Item> items = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();

    synchronized String put(String name, String type, byte[] data, boolean inlineHtml) {
        long now = System.currentTimeMillis();
        for (Iterator<Item> it = items.values().iterator(); it.hasNext();) {
            if (it.next().expires() < now) {
                it.remove();
            }
        }
        while (items.size() >= MAX_ITEMS) {
            items.remove(items.keySet().iterator().next());
        }
        byte[] raw = new byte[24];
        random.nextBytes(raw);
        String token = HexFormat.of().formatHex(raw);
        items.put(token, new Item(name, type, data, inlineHtml, now + TTL_MS));
        return token;
    }

    synchronized Item get(String token) {
        Item i = items.get(token);
        if (i == null || i.expires() < System.currentTimeMillis()) {
            items.remove(token);
            return null;
        }
        return i;
    }
}
