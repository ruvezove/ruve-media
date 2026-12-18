package dev.ruve.media;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class ContactsWire {
    private static final Pattern ID = Pattern.compile("[a-f0-9]{32}");
    private static final Pattern MASK = Pattern.compile("••[0-9]{2}");
    static final long OPEN_MS = 30_000L, LEASE_MS = 60_000L, QUERY_MS = 8_000L, INTERVAL_MS = 1_000L;
    static final int MAX_RESULTS = 10;
    static boolean personal(boolean systemUser,boolean managed,boolean headless,boolean locked) {
        return systemUser && !managed && !headless && !locked;
    }
    static boolean personalId(long id,boolean enterprise,boolean ownerCard) {
        return id>0 && !enterprise && !ownerCard;
    }
    static boolean id(String s) { return s != null && ID.matcher(s).matches(); }
    static boolean row(LocalContacts.Row r) {
        return r != null && r.alias() != null && r.alias().equals(LocalContacts.label(r.alias()))
                && r.mask() != null && MASK.matcher(r.mask()).matches();
    }
    static String query(String value) {
        String q = LocalContacts.label(value);
        return q != null && q.equals(value) && q.codePoints().filter(Character::isLetter).count() >= 3 ? q : null;
    }
    static List<LocalContacts.Row> match(String q,List<LocalContacts.Row> selected) {
        if (query(q)==null || selected != null && selected.size()>LocalContacts.LIMIT) return Collections.emptyList();
        if (selected==null) return Collections.emptyList();
        String[] parts = q.toLowerCase(Locale.ROOT).split(" ");
        List<LocalContacts.Row> hits = new ArrayList<>();
        for (LocalContacts.Row r : selected) {
            if (!row(r) || hits.contains(r)) continue;
            String[] words = r.alias().toLowerCase(Locale.ROOT).split(" ");
            boolean matches = true;
            for (String part : parts) {
                boolean found = false;
                for (String name : words) if (name.startsWith(part)) { found = true; break; }
                if (!found) { matches = false; break; }
            }
            if (matches) hits.add(r);
            if (hits.size()==MAX_RESULTS) break;
        }
        return hits;
    }
    static boolean fresh(long opened, long now, long ttl, long cap) {
        return ttl>0 && ttl<=cap && now>=opened && now-opened<ttl;
    }
    private ContactsWire() {}
}
