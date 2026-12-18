package dev.ruve.media;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Keeps at most ten provider row IDs in one lookup. Raw phone numbers are never held here. */
final class ContactsBook {
    static final int MAX_SYNC = 5_000;
    static final int CHUNK = 100;
    static final class Overflow extends RuntimeException {}
    record Hit(long id, String name) {}
    interface Cursor {
        boolean next();
        long personalId();
        String name();
    }

    static List<Hit> search(String query, Cursor rows, BooleanSupplier valid) {
        if (ContactsWire.query(query) == null) return List.of();
        String[] parts = query.toLowerCase(Locale.ROOT).split("[ .'’-]+");
        var hits = new ArrayList<Hit>();
        var seen = new HashSet<Long>();
        while (hits.size() < ContactsWire.MAX_RESULTS && valid.getAsBoolean() && rows.next()) {
            long id = rows.personalId();
            if (id <= 0 || seen.contains(id)) continue;
            String name = LocalContacts.label(rows.name());
            if (name == null) continue;
            String[] words = name.toLowerCase(Locale.ROOT).split("[ .'’-]+");
            boolean match = true;
            for (String part : parts) {
                if (part.isEmpty()) continue;
                boolean found = false;
                for (String word : words) {
                    if (word.startsWith(part)) { found = true; break; }
                }
                if (!found) { match = false; break; }
            }
            if (match) { seen.add(id); hits.add(new Hit(id, name)); }
        }
        return valid.getAsBoolean() ? List.copyOf(hits) : List.of();
    }

    static List<Hit> snapshot(Cursor rows, BooleanSupplier valid) {
        var hits = new ArrayList<Hit>();
        var seen = new HashSet<Long>();
        while (valid.getAsBoolean() && rows.next()) {
            long id = rows.personalId();
            if (id <= 0 || !seen.add(id)) continue;
            if (hits.size() == MAX_SYNC) throw new Overflow();
            String name = LocalContacts.label(rows.name());
            hits.add(new Hit(id, name != null ? name : "Без имени"));
        }
        return valid.getAsBoolean() ? List.copyOf(hits) : List.of();
    }

    private ContactsBook() {}
}
