package dev.ruve.media;

public final class OptionalUtilitiesTest {
    public static void main(String[] args) {
        String[] modules={ModuleNav.CONTACTS,ModuleNav.NOTICES,ModuleNav.SMS,ModuleNav.FINDPHONE};
        int passed=0;
        for(String route:modules) {
            if (!ModuleNav.accepts(ModuleNav.MODULES,route) || !ModuleNav.MODULES.equals(ModuleNav.back(route))
                    || ModuleNav.accepts(ModuleNav.NOW,route) || ModuleNav.media(route)) throw new AssertionError(route);
            passed+=4;
        }
        FindPhonePolicy policy=new FindPhonePolicy();
        policy.activate("test-profile","test-run");
        String id="deadbeefdeadbeefdeadbeefdeadbeef";
        if(policy.receive("stale",id,"find-phone",1,2,true)!=FindPhonePolicy.Action.NONE)throw new AssertionError("stale");
        if(policy.receive("test-run",id,"find-phone",1,2,false)!=FindPhonePolicy.Action.NONE)throw new AssertionError("silent");
        if(policy.receive("test-run","00000000000000000000000000000001","find-phone",1,2,true)!=FindPhonePolicy.Action.START)throw new AssertionError("ring");
        if(policy.receive("test-run","00000000000000000000000000000002","find-phone-stop",2,3,true)!=FindPhonePolicy.Action.STOP)throw new AssertionError("stop");
        System.out.println((passed+4)+" independent optional utility checks passed");
    }
}
