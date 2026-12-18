package dev.ruve.media;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class LocalContactsPolicyTest {
    static int checks;
    static final String GOOD = "content://com.android.contacts/data/123";
    static final String PHONE_URI = "content://com.android.contacts/data/phones/456";

    static final class Fake implements LocalContacts.PhoneSource {
        boolean grant = true;
        int grantChecks;
        int reads;
        String last;
        LocalContacts.ProviderRow value = new LocalContacts.ProviderRow(LocalContacts.MIME_PHONE, "Алиса", "+1 202 555 0142");
        @Override public boolean hasExactReadGrant(String uri) { grantChecks++; return grant; }
        @Override public LocalContacts.ProviderRow readSingleRow(String uri) { reads++; last = uri; return value; }
    }

    public static void main(String[] args) {
        Fake fake = new Fake();
        eq(LocalContacts.readSelection(GOOD, fake), new LocalContacts.Row("Алиса", "••42"));
        eq(fake.last, GOOD);
        eq(fake.reads, 1);
        eq(LocalContacts.readSelection(PHONE_URI, fake), new LocalContacts.Row("Алиса", "••42"));
        eq(fake.last, PHONE_URI);
        eq(fake.reads, 2);

        fake.grant=false;
        eq(LocalContacts.readSelection(GOOD, fake), null);
        eq(fake.reads, 2);
        fake.grant=true;
        for (String malformed : Arrays.asList(null, "file:///foo", "content://com.example.contacts/data/123",
                "content://10@com.android.contacts/data/123", "content://com.android.contacts/contacts/123",
                "content://com.android.contacts/data", "content://com.android.contacts/data/phones",
                GOOD + "?directory=100", GOOD + "#tail", GOOD + "%2f2", GOOD + "/",
                "content://com.android.contacts/data/-1", "content://com.android.contacts/data/001")) {
            int gate = fake.grantChecks;
            eq(LocalContacts.readSelection(malformed, fake), null);
            eq(fake.grantChecks, gate);
        }
        fake.value = new LocalContacts.ProviderRow("vnd.android.cursor.item/email_v2", "Alice", "+1 202 555 0142");
        eq(LocalContacts.readSelection(GOOD, fake), null);
        fake.value = null;
        eq(LocalContacts.readSelection(GOOD, fake), null);
        eq(LocalContacts.label("  Ａlice　Doe "), "Alice Doe");
        eq(LocalContacts.label("Bob\u202E"), null);
        eq(LocalContacts.label("Bob\u2028Doe"), null);
        eq(LocalContacts.label("Bob +12025550123"), null);
        eq(LocalContacts.mask("+１ (２０２) ５５５-０１４２"), "••42");
        eq(LocalContacts.mask("12"), null);
        eq(LocalContacts.mask("12025550142 x13"), null);

        LocalContacts.Row alice=new LocalContacts.Row("Алиса", "••42");
        List<LocalContacts.Row> shelf=LocalContacts.add(List.of(),alice);
        eq(shelf, List.of(alice));
        eq(LocalContacts.add(shelf,alice), shelf);
        eq(LocalContacts.filter(shelf,"АЛИ"), shelf);
        eq(LocalContacts.filter(shelf,"42"), List.of());
        eq(LocalContacts.filter(shelf,"Alice"), List.of());
        ArrayList<LocalContacts.Row> full=new ArrayList<>();
        for (int i=0;i<LocalContacts.LIMIT;i++) full.add(new LocalContacts.Row("Алиса", "••"+i));
        eq(LocalContacts.add(full,alice),full);
        eq(ModuleNav.accepts(ModuleNav.MODULES, ModuleNav.CONTACTS), true);
        eq(ModuleNav.back(ModuleNav.CONTACTS), ModuleNav.MODULES);
        eq(ModuleNav.accepts(ModuleNav.NOW, ModuleNav.CONTACTS), false);
        System.out.println("Local Contacts synthetic-provider checks passed: "+checks);
    }

    static void eq(Object actual, Object expected) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) throw new AssertionError("check "+checks);
    }
}
