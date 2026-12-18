package dev.ruve.media;

final class ModuleNav {
    static final String PCS="pcs", MODULES="modules", NOW="now", SETTINGS="settings", HISTORY="history", PRESENT="present", CLIP="clipboard", FILES="files", YASB="yasb", MONITOR="monitor", SMS="sms";
    static final String FINDPHONE="findPhone", CONTACTS="contacts", NOTICES="phoneNotices";
    private ModuleNav() {}
    static boolean main(String page) {
        return PCS.equals(page) || MODULES.equals(page);
    }
    static boolean media(String page) {
        return NOW.equals(page) || SETTINGS.equals(page) || HISTORY.equals(page);
    }
    static String back(String page) {
        return switch(page) {
            case HISTORY -> NOW;
            case PCS, NOW, SETTINGS, PRESENT, CLIP, FILES, YASB, MONITOR, SMS, FINDPHONE, CONTACTS, NOTICES -> MODULES;
            default -> null;
        };
    }
    static boolean accepts(String current, String next) {
        if (current.equals(next) || next.equals(back(current))) return true;
        return switch(current) {
            case PCS -> MODULES.equals(next);
            case MODULES -> PCS.equals(next) || NOW.equals(next) || PRESENT.equals(next) || CLIP.equals(next) || FILES.equals(next) || YASB.equals(next) || MONITOR.equals(next) || SMS.equals(next) || FINDPHONE.equals(next) || CONTACTS.equals(next) || NOTICES.equals(next);
            case NOW -> HISTORY.equals(next) || SETTINGS.equals(next);
            case SETTINGS -> NOW.equals(next);
            case HISTORY -> SETTINGS.equals(next);
            default -> false;
        };
    }
}
