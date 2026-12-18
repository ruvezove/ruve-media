package dev.ruve.media;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Phone-only projection. Nothing here serializes a contact or persists picker grants. */
final class LocalContacts {
    static final int LIMIT = 32;
    private static final int WIRE_NAME_UTF16 = 96;
    static final String AUTHORITY = "com.android.contacts";
    static final String MIME_PHONE = "vnd.android.cursor.item/phone_v2";
    private static final Pattern URI = Pattern.compile("content://com\\.android\\.contacts/data/(?:phones/)?[1-9][0-9]{0,18}");
    private static final Pattern PHONE = Pattern.compile("[+() .0-9-]{1,32}");

    record Row(String alias, String mask) {}
    record ProviderRow(String mime, String alias, String phone) {}
    interface PhoneSource {
        boolean hasExactReadGrant(String uri);
        ProviderRow readSingleRow(String uri);
    }

    static Row readSelection(String uri, PhoneSource source) {
        if (uri == null || uri.length() > 100 || !URI.matcher(uri).matches() || !source.hasExactReadGrant(uri)) return null;
        ProviderRow selection = source.readSingleRow(uri);
        if (selection == null || !MIME_PHONE.equals(selection.mime())) return null;
        String alias = label(selection.alias());
        String digits = mask(selection.phone());
        return alias == null || digits == null ? null : new Row(alias, digits);
    }

    static String label(String raw) {
        if (raw == null || raw.length() > 192 || raw.codePoints().anyMatch(LocalContacts::hiddenFormat)) return null;
        String name = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                .replaceAll("[\\p{Zs}]+", " ").trim();
        if (name.isEmpty() || name.length() > WIRE_NAME_UTF16
                || name.codePointCount(0, name.length()) > 64) return null;
        if (name.codePoints().noneMatch(Character::isLetter)) return null;
        if (name.codePoints().anyMatch(cp -> !Character.isLetter(cp) && !isMark(cp)
                && " -.'’‐‑".indexOf(cp) < 0)) return null;
        return name;
    }

    static String mask(String raw) {
        if (raw == null || raw.length() > 32) return null;
        String normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        if (!PHONE.matcher(normalized).matches()) return null;
        String digits = normalized.replaceAll("[^0-9]", "");
        if (digits.length() < 7 || digits.length() > 15) return null;
        return "••" + digits.substring(digits.length() - 2);
    }

    private static boolean isMark(int cp) {
        int type = Character.getType(cp);
        return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK;
    }

    private static boolean hiddenFormat(int cp) {
        int type = Character.getType(cp);
        return type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }

    static List<Row> add(List<Row> current, Row picked) {
        if (picked == null || current.contains(picked) || current.size() >= LIMIT) return current;
        ArrayList<Row> result = new ArrayList<>(current);
        result.add(picked);
        return Collections.unmodifiableList(result);
    }

    static List<Row> filter(List<Row> rows, String query) {
        if (query == null || query.trim().isEmpty()) return rows;
        String normalized = label(query);
        if (normalized == null) return Collections.emptyList();
        String needle = normalized.toLowerCase(Locale.ROOT);
        ArrayList<Row> found = new ArrayList<>();
        for (Row row : rows) if (row.alias().toLowerCase(Locale.ROOT).contains(needle)) found.add(row);
        return found;
    }

    private LocalContacts() {}
}
