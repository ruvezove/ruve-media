package dev.ruve.media;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.UserManager;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.Contacts;
import android.provider.ContactsContract.Data;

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

    static LocalContacts.Row selected(Context context, Intent result, CancellationSignal signal) {
        if (!allowed(context)) return null;
        Uri original = LocalContactPicker.selectedUri(result);
        if (original == null) return null;
        try {
            return LocalContacts.readSelection(original.toString(), new LocalContacts.PhoneSource() {
                @Override public boolean hasExactReadGrant(String ignored) {
                    return allowed(context) && LocalContactPicker.hasGrant(context, original, signal);
                }

                @Override public LocalContacts.ProviderRow readSingleRow(String ignored) {
                    long selected = ContentUris.parseId(original);
                    if (!personalId(selected)) return null;
                    // Canonical one-item URI in the current user's default provider, never enterprise/directory.
                    Uri local = ContentUris.withAppendedId(Phone.CONTENT_URI, selected);
                    String[] columns = { Phone._ID, Phone.CONTACT_ID, Data.MIMETYPE, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER };
                    try (Cursor row = context.getContentResolver().query(local, columns, null, null, null, signal)) {
                        if (row == null || row.getCount() != 1 || !row.moveToFirst()
                                || row.getLong(row.getColumnIndexOrThrow(Phone._ID)) != selected
                                || !personalId(row.getLong(row.getColumnIndexOrThrow(Phone.CONTACT_ID)))
                                || !LocalContacts.MIME_PHONE.equals(row.getString(row.getColumnIndexOrThrow(Data.MIMETYPE)))
                                || !allowed(context)) return null;
                        return new LocalContacts.ProviderRow(LocalContacts.MIME_PHONE,
                                row.getString(row.getColumnIndexOrThrow(Phone.DISPLAY_NAME_PRIMARY)),
                                row.getString(row.getColumnIndexOrThrow(Phone.NUMBER)));
                    }
                }
            });
        } catch (RuntimeException rejected) {
            return null;
        }
    }

    private static boolean personalId(long id) {
        return ContactsWire.personalId(id,Contacts.isEnterpriseContactId(id),ContactsContract.isProfileId(id));
    }

    private PersonalContacts() {}
}
