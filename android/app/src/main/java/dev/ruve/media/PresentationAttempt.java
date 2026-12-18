package dev.ruve.media;

final class PresentationAttempt {
    private PresentationAttempt() {}
    static final String SEND="send", BUSY="busy", NO_LINK="no-link", NO_SHOW="no-show", UNAVAILABLE="unavailable";
    static String decide(boolean pairedPeer, boolean pending, boolean permitted,
                         String status, String key, String expected, long sampled, long now) {
        if (pending) return BUSY;
        if ("offline".equals(status) || "unpaired".equals(status)) return NO_LINK;
        if ("unavailable".equals(status)) return NO_SHOW;
        if (!pairedPeer || !permitted || key.isEmpty() || !key.equals(expected) ||
            sampled < 0 || now < sampled || now - sampled > 4500) return UNAVAILABLE;
        return SEND;
    }
}
