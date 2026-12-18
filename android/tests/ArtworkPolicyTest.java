package dev.ruve.media;
public final class ArtworkPolicyTest {
    private static int n;
    private static void check(String shown,String current,boolean valid,ArtworkPolicy.Update expected){
        if(ArtworkPolicy.update(shown,current,valid)!=expected)throw new AssertionError("case "+n);
        n++;
    }
    public static void main(String[] args){
        check(null,"first",true,ArtworkPolicy.Update.SHOW);
        check("first","first",false,ArtworkPolicy.Update.KEEP);
        check("first","second",true,ArtworkPolicy.Update.SHOW);
        check("first","second",false,ArtworkPolicy.Update.CLEAR);
        check("second",null,false,ArtworkPolicy.Update.CLEAR);
        check(null,"third",false,ArtworkPolicy.Update.CLEAR);
        check(null,"third",true,ArtworkPolicy.Update.SHOW);
        System.out.println(n+" Android artwork state checks passed.");
    }
}
