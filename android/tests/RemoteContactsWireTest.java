package dev.ruve.media;
import java.util.*;

public class RemoteContactsWireTest {
    static int n;
    static void check(boolean condition) { n++; if(!condition)throw new AssertionError("check "+n); }
    public static void main(String[] args) throws Exception{
        check(ContactsWire.personal(true,false,false,false));
        check(!ContactsWire.personal(false,false,false,false));
        check(!ContactsWire.personal(true,true,false,false));
        check(!ContactsWire.personal(true,false,true,false));
        check(!ContactsWire.personal(true,false,false,true));
        check(ContactsWire.personalId(123,false,false));
        check(!ContactsWire.personalId(0,false,false));
        check(!ContactsWire.personalId(123,true,false));
        check(!ContactsWire.personalId(123,false,true));
        String nonce="abcdef0123456789abcdef0123456789";
        check(ContactsWire.id(nonce) && !ContactsWire.id(nonce.toUpperCase(Locale.ROOT)));
        check(ContactsWire.query("Ali Тес")!=null);
        for (String bad:Arrays.asList(null,"Al"," Alice","Alice  Bob","Alice\u0000","ali@example.com","+12025550142","A".repeat(65)))check(ContactsWire.query(bad)==null);
        var alice=new LocalContacts.Row("Alice Tester","••42");
        var bob=new LocalContacts.Row("Bob Example","••23");
        check(ContactsWire.row(alice));
        check(!ContactsWire.row(new LocalContacts.Row("Alice","12025550142")));
        check(!ContactsWire.row(new LocalContacts.Row("Alice","••42\n")));
        check(!ContactsWire.row(new LocalContacts.Row("Alice \u202e","••42")));
        check(ContactsWire.match("tes ali",List.of(bob,alice,alice)).equals(List.of(alice)));
        check(ContactsWire.match("lic",List.of(alice)).isEmpty());
        check(ContactsWire.match("Alice",null).isEmpty());
        List<LocalContacts.Row> selected=new ArrayList<>();
        for(int i=0;i<32;i++)selected.add(new LocalContacts.Row("Alice "+(char)('A'+i%26),String.format("••%02d",i)));
        check(ContactsWire.match("ali",selected).size()==10);
        selected.add(alice);
        check(ContactsWire.match("ali",selected).isEmpty());
        check(ContactsWire.fresh(1000,8999,8000,8000));
        check(!ContactsWire.fresh(1000,9000,8000,8000));
        check(!ContactsWire.fresh(1000,1000,8001,8000));
        check(!ContactsWire.fresh(1000,999,8000,8000));
        String mode=args.length==0?"":args[0];
        if(mode.equals("emit")) {
            // Exercise the exact Android projection/match with a fake personal selection.
            var shelf=List.of(new LocalContacts.Row(LocalContacts.label("Мария Тестова"),
                           LocalContacts.mask("+1 202 555 0142")),bob);
            var rows=ContactsWire.match("мар",shelf);
            check(rows.size()==1);
            java.nio.file.Files.writeString(java.nio.file.Path.of(args[1]), "[{\"name\":\""+rows.get(0).alias()+"\",\"mask\":\""+rows.get(0).mask()+"\"}]", java.nio.charset.StandardCharsets.UTF_8);
        } else System.out.println("Remote contacts synthetic wire checks: "+n);
    }
}
