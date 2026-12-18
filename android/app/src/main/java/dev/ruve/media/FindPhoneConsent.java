package dev.ruve.media;

import java.util.regex.Pattern;

/** Only explicit refusals are saved; absence enables an authenticated, selected PC. */
final class FindPhoneConsent {
    private static final Pattern PROFILE=Pattern.compile("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    interface Choices {
        boolean declined(String profile);
        void setDeclined(String profile,boolean declined);
    }
    private final Choices choices;
    FindPhoneConsent(Choices choices){this.choices=choices;}
    static boolean validProfile(String id){return id!=null&&PROFILE.matcher(id).matches();}
    boolean enabled(String id,boolean paired){return paired&&validProfile(id)&&!choices.declined(id);}
    void setEnabled(String id,boolean value){if(validProfile(id))choices.setDeclined(id,!value);}
    void forget(String id){setEnabled(id,true);}
}
