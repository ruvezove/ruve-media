package dev.ruve.media;

import java.util.HashSet;

final class FindPhoneConsentTest {
    private static final String PC1="ac51bcf2-34a5-432c-812d-0a98cb852a44";
    private static final String PC2="01234567-0000-abcd-1234-000000000000";
    private static final String PC3="b5c0efd1-bb11-4da2-9f02-3db6a15f5bc1";
    private static int checks;
    private static void check(boolean actual){if(!actual)throw new AssertionError("check "+checks);checks++;}
    private static final class Store implements FindPhoneConsent.Choices {
        final HashSet<String> declined=new HashSet<>();
        public boolean declined(String id){return declined.contains(id);}
        public void setDeclined(String id,boolean decline){if(decline)declined.add(id);else declined.remove(id);}
    }
    public static void main(String[] args){
        Store saved=new Store();
        FindPhoneConsent consent=new FindPhoneConsent(saved);
        check(consent.enabled(PC1,true));
        check(!consent.enabled(PC1,false));
        check(!consent.enabled(null,true));
        check(!consent.enabled("not-a-stored-pc",true));
        consent.setEnabled(PC1,false);
        check(!consent.enabled(PC1,true));
        check(consent.enabled(PC2,true));
        check(!new FindPhoneConsent(saved).enabled(PC1,true));
        consent.setEnabled(PC1,true);
        check(new FindPhoneConsent(saved).enabled(PC1,true));
        consent.setEnabled(PC1,false);
        consent.forget(PC1);
        check(!consent.enabled(PC1,false));
        check(consent.enabled(PC3,true));
        consent.setEnabled("../arbitrary",false);
        check(saved.declined.isEmpty());

        FindPhonePolicy ring=new FindPhonePolicy();
        String run1="a".repeat(32),run2="b".repeat(32),req="c".repeat(32),req2="d".repeat(32);
        check(ring.receive(run1,req,"find-phone",100,100,true)==FindPhonePolicy.Action.NONE);
        check(ring.activate(PC1,run1)==FindPhonePolicy.Action.NONE);
        check(ring.receive(run1,req,"find-phone",100,100,false)==FindPhonePolicy.Action.NONE);
        check(ring.receive(run1,req,"find-phone",100,101,true)==FindPhonePolicy.Action.NONE);
        check(ring.receive(run1,req2,"find-phone",100,101,true)==FindPhonePolicy.Action.START);
        check(ring.activate(PC2,run2)==FindPhonePolicy.Action.STOP);
        check(ring.receive(run1,"e".repeat(32),"find-phone",104,105,true)==FindPhonePolicy.Action.NONE);
        check(ring.receive(run2,"e".repeat(32),"find-phone",104,105,true)==FindPhonePolicy.Action.NONE);
        check(ring.receive(run2,"f".repeat(32),"find-phone",65000,65001,true)==FindPhonePolicy.Action.START);
        check(ring.receive(run2,"0".repeat(32),"find-phone-stop",65000,65001,true)==FindPhonePolicy.Action.STOP);
        check(ring.receive(run2,"1".repeat(32),"find-phone",0,200000,true)==FindPhonePolicy.Action.NONE);
        System.out.println(checks+" find-phone consent/lifecycle guard checks passed");
    }
}
