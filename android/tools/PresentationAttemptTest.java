package dev.ruve.media;
final class PresentationAttemptTest {
    private static int tests;
    static void check(String want,boolean peer,boolean pending,boolean allowed,String status,String key,String expected,long ts,long now){
        String result=PresentationAttempt.decide(peer,pending,allowed,status,key,expected,ts,now);
        if(!want.equals(result))throw new AssertionError(want+" != "+result);
        tests++;
    }
    public static void main(String[] args) {
        var S=PresentationAttempt.SEND;var U=PresentationAttempt.UNAVAILABLE;
        check(S,true,false,true,"ready","session-a","session-a",1000,1001);
        check(S,true,false,true,"ready","session-a","session-a",1000,5500);
        check(U,true,false,true,"ready","session-a","session-a",1000,5501);
        check(U,true,false,true,"ready","session-a","session-a",1000,999);
        check(U,true,false,true,"ready","session-b","session-a",1000,1001);
        check(U,true,false,true,"ready","","",1000,1001);
        check(U,true,false,true,"ready","session-a","session-a",-1,1001);
        check(U,false,false,true,"ready","session-a","session-a",1000,1001);
        check(U,true,false,false,"ready","session-a","session-a",1000,1001);
        check(U,false,false,false,"disabled","","",-1,1001);
        check(U,false,false,false,"old","","",-1,1001);
        check(U,false,false,false,"auth","","",-1,1001);
        check(PresentationAttempt.NO_LINK,false,false,false,"offline","","",-1,1001);
        check(PresentationAttempt.NO_LINK,false,false,false,"unpaired","","",-1,1001);
        check(PresentationAttempt.NO_SHOW,true,false,false,"unavailable","","",1000,1001);
        for(int i=0;i<12;i++)check(PresentationAttempt.BUSY,true,true,true,"ready","session-a","session-a",1000,1001+i);
        System.out.println("PASS presentation send gate: "+tests+" cases");
    }
}
