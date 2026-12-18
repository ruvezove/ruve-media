package dev.ruve.media;

public final class PhoneNoticePolicyTest {
    static int checks;
    static void check(boolean v){checks++;if(!v)throw new AssertionError("check "+checks);}
    public static void main(String[] args){
        check(PhoneNoticePolicy.eligibleApp("sample.owned.fixture",false,false));
        check(!PhoneNoticePolicy.eligibleApp("sample.owned.fixture",true,false));
        check(!PhoneNoticePolicy.eligibleApp("sample.owned.fixture",false,true));
        check(!PhoneNoticePolicy.eligibleApp("com.android.settings",false,false));
        check(!PhoneNoticePolicy.eligibleApp("sample.otp.fixture",false,false));
        check(!PhoneNoticePolicy.eligibleApp("sample.bank.fixture",false,false));
        check(PhoneNoticePolicy.alias("Руве 🌱\nCalendar").equals("Руве Calendar"));
        check(PhoneNoticePolicy.alias("x".repeat(90)).length()==64);
        check(PhoneNoticePolicy.eligibleEvent(true,true,true,true,true,true,false,false,"msg"));
        check(!PhoneNoticePolicy.eligibleEvent(false,true,true,true,true,true,false,false,"msg"));
        check(!PhoneNoticePolicy.eligibleEvent(true,false,true,true,true,true,false,false,"msg"));
        check(!PhoneNoticePolicy.eligibleEvent(true,true,false,true,true,true,false,false,"msg"));
        check(!PhoneNoticePolicy.eligibleEvent(true,true,true,false,true,true,false,false,"msg"));
        check(!PhoneNoticePolicy.eligibleEvent(true,true,true,true,false,true,false,false,"msg"));
        check(!PhoneNoticePolicy.eligibleEvent(true,true,true,true,true,false,false,false,"msg"));
        check(!PhoneNoticePolicy.eligibleEvent(true,true,true,true,true,true,true,false,"msg"));
        check(!PhoneNoticePolicy.eligibleEvent(true,true,true,true,true,true,false,true,"msg"));
        check(!PhoneNoticePolicy.eligibleEvent(true,true,true,true,true,true,false,false,"otp"));
        check(!PhoneNoticePolicy.eligibleEvent(true,true,true,true,true,true,false,false,null));
        System.out.println(checks+" notification policy checks passed");
    }
}
