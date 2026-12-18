package dev.ruve.media;

import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Process;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.Data;

/** Verified one-row Android ACTION_PICK adapter; no address-book runtime permission. */
final class LocalContactPicker {
    static Intent picker(Context context) {
        Intent base = new Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE);
        for (ResolveInfo info : context.getPackageManager().queryIntentActivities(base,
                PackageManager.MATCH_DEFAULT_ONLY | PackageManager.MATCH_SYSTEM_ONLY)) {
            if (info.activityInfo != null && info.activityInfo.exported && system(info.activityInfo.applicationInfo)) {
                return base.setComponent(new ComponentName(info.activityInfo.packageName, info.activityInfo.name));
            }
        }
        return null;
    }

    static Uri selectedUri(Intent result) {
        if (result == null || result.getData() == null) return null;
        Uri uri = result.getData();
        ClipData clip = result.getClipData();
        if (clip != null && (clip.getItemCount() != 1 || !uri.equals(clip.getItemAt(0).getUri()))) return null;
        return uri;
    }

    static boolean hasGrant(Context context, Uri uri, CancellationSignal cancel) {
        cancel.throwIfCanceled();
        ProviderInfo provider = context.getPackageManager().resolveContentProvider(LocalContacts.AUTHORITY,
                PackageManager.MATCH_SYSTEM_ONLY);
        return provider != null && system(provider.applicationInfo)
                && context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    static LocalContacts.Row read(Context context, Intent result, CancellationSignal cancel) {
        Uri uri = selectedUri(result);
        if (uri == null) return null;
        try {
            return LocalContacts.readSelection(uri.toString(), new LocalContacts.PhoneSource() {
                @Override public boolean hasExactReadGrant(String ignored) {
                    return hasGrant(context, uri, cancel);
                }

                @Override public LocalContacts.ProviderRow readSingleRow(String ignored) {
                    String[] columns = {Data.MIMETYPE, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER};
                    try (Cursor row = context.getContentResolver().query(uri, columns, null, null, null, cancel)) {
                        if (row == null || row.getCount() != 1 || !row.moveToFirst()) return null;
                        String mime = row.getString(row.getColumnIndexOrThrow(Data.MIMETYPE));
                        if (!LocalContacts.MIME_PHONE.equals(mime)) return null;
                        return new LocalContacts.ProviderRow(mime,
                                row.getString(row.getColumnIndexOrThrow(Phone.DISPLAY_NAME_PRIMARY)),
                                row.getString(row.getColumnIndexOrThrow(Phone.NUMBER)));
                    }
                }
            });
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static boolean system(ApplicationInfo info) {
        return info != null && (info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
    }

    private LocalContactPicker() {}
}
