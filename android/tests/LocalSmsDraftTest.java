package dev.ruve.media;
public final class LocalSmsDraftTest {
    static int checks;
    static void check(boolean b){if(!b)throw new AssertionError("case "+checks); checks++;}
    public static void main(String[] args){
        var d=LocalSmsDraft.create("+7 (000) 000-00-00","????\n??????");
        check(d!=null&&d.phone().equals("+70000000000")&&d.text().contains("\n"));
        check(LocalSmsDraft.create("70000000000","")!=null);
        check(LocalSmsDraft.create("123","") == null);
        check(LocalSmsDraft.create("70000000000;other","") == null);
        check(LocalSmsDraft.create("70000000000/+","") == null);
        check(LocalSmsDraft.create("7000+0000000","") == null);
        check(LocalSmsDraft.create("70000000000","bad\rvalue") == null);
        check(LocalSmsDraft.create("70000000000","bad\u202Evalue") == null);
        check(LocalSmsDraft.create("70000000000","a".repeat(481)) == null);
        check(LocalSmsDraft.create("70000000000","??") != null);
        System.out.println("PASS "+checks+" synthetic local SMS draft checks; no Android intent sent");
    }
}

