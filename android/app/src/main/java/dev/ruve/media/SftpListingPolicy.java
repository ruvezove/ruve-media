package dev.ruve.media;

/** The root of a paired Ruve SFTP lease is a virtual index of authorized folders, not an OS drive list. */
final class SftpListingPolicy {
    static boolean visibleKind(String parent,boolean directory,boolean regularFile){
        // Mixed/ambiguous types never represent an item. No regular files at the virtual root.
        return parent!=null && directory!=regularFile && (directory || !"/".equals(parent));
    }
    private SftpListingPolicy(){}
}
