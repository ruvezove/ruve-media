package dev.ruve.media;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.UserManager;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.Contacts;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.function.BooleanSupplier;

final class PersonalContacts {
    static boolean supported(Context context) {
        try {
            UserManager users = context.getSystemService(UserManager.class);
            KeyguardManager keys = context.getSystemService(KeyguardManager.class);
            return users != null && keys != null && ContactsWire.personal(users.isSystemUser(), users.isManagedProfile(),
                    Build.VERSION.SDK_INT >= 31 && UserManager.isHeadlessSystemUserMode(), keys.isDeviceLocked());
        } catch (RuntimeException unsupported) {
            return false;
        }
    }

    static boolean allowed(Context context) {
        return supported(context) && context.checkSelfPermission(Manifest.permission.READ_CONTACTS)
                == PackageManager.PERMISSION_GRANTED;
    }

    static List<LocalContacts.Row> search(Context context, String query, CancellationSignal signal,
                                          BooleanSupplier valid) {
        if (ContactsWire.query(query) == null) return List.of();
        return read(context, query, signal, valid);
    }

    static List<LocalContacts.Row> snapshot(Context context, CancellationSignal signal, BooleanSupplier valid) {
        return read(context, null, signal, valid);
    }

    private static List<LocalContacts.Row> read(Context context, String query, CancellationSignal signal,
                                                BooleanSupplier valid) {
        boolean snapshot = query == null;
        // Only the non-enterprise Contacts Provider in the calling personal profile.
        // The cursor is scoped to one request (not collected, cached or exported).
        BooleanSupplier permitted = () -> !signal.isCanceled() && valid.getAsBoolean() && allowed(context);
        if (!permitted.getAsBoolean()) throw new OperationCanceledException();
        BooleanSupplier live = () -> !signal.isCanceled() && valid.getAsBoolean();
        List<ContactsBook.Hit> hits;
        String[] columns = { Contacts._ID, Contacts.DISPLAY_NAME_PRIMARY };
        try (Cursor cursor = context.getContentResolver().query(Contacts.CONTENT_URI, columns, null, null, null, signal)) {
            if (cursor == null) return List.of();
            int id = cursor.getColumnIndexOrThrow(Contacts._ID);
            int label = cursor.getColumnIndexOrThrow(Contacts.DISPLAY_NAME_PRIMARY);
            ContactsBook.Cursor rows = new ContactsBook.Cursor() {
                public boolean next() { return cursor.moveToNext(); }
                public long personalId() {
                    long value = cursor.getLong(id);
                    return PersonalContacts.personalId(value) ? value : -1;
                }
                public String name() { return cursor.getString(label); }
            };
            hits = snapshot ? ContactsBook.snapshot(rows, live) : ContactsBook.search(query, rows, live);
        }
        if (!permitted.getAsBoolean()) throw new OperationCanceledException();
        if (hits.isEmpty()) return List.of();
        var masks = new HashMap<Long, String>();
        var permittedIds = new HashSet<Long>();
        String[] args = new String[hits.size()];
        for (int i = 0; i < hits.size(); i++) {
            long id = hits.get(i).id();
            permittedIds.add(id);
            args[i] = Long.toString(id);
        }
        // Fetch phone rows only for this request's bounded result IDs; a name without a phone is valid.
        String filter = Phone.CONTACT_ID + " IN (" + String.join(",", Collections.nCopies(args.length, "?")) + ")";
        String[] numbers = { Phone._ID, Phone.CONTACT_ID, Phone.NUMBER };
        try (Cursor cursor = context.getContentResolver().query(Phone.CONTENT_URI, numbers, snapshot ? null : filter, snapshot ? null : args,
                Phone._ID + " ASC", signal)) {
            if (cursor != null) {
                int id = cursor.getColumnIndexOrThrow(Phone._ID);
                int contactId = cursor.getColumnIndexOrThrow(Phone.CONTACT_ID);
                int phone = cursor.getColumnIndexOrThrow(Phone.NUMBER);
                while (masks.size() < permittedIds.size() && live.getAsBoolean() && cursor.moveToNext()) {
                    long owner = cursor.getLong(contactId);
                    if (!permittedIds.contains(owner) || !personalId(cursor.getLong(id)) || masks.containsKey(owner)) continue;
                    String mask = LocalContacts.mask(cursor.getString(phone));
                    if (mask != null) masks.put(owner, mask);
                }
            }
        }
        if (!permitted.getAsBoolean()) throw new OperationCanceledException();
        var results = new ArrayList<LocalContacts.Row>(hits.size());
        for (var match : hits) results.add(new LocalContacts.Row(match.name(), masks.get(match.id())));
        return List.copyOf(results);
    }

    private static boolean personalId(long id) {
        return ContactsWire.personalId(id, Contacts.isEnterpriseContactId(id), ContactsContract.isProfileId(id));
    }

    private PersonalContacts() {}
}
