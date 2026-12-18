package dev.ruve.media;

import java.util.ArrayList;
import java.util.List;

final class ContactsBookTest {
    record Sample(long id,String alias) {}
    static final class Fixture implements ContactsBook.Cursor {
        final List<Sample> records;
        int i=-1;
        Fixture(List<Sample> records) { this.records=records; }
        public boolean next() { return ++i<records.size(); }
        public long personalId() { return records.get(i).id(); }
        public String name() { return records.get(i).alias(); }
    }
    public static void main(String[] args) {
        String letter=new String(Character.toChars(0x10400)); // Stable supplementary-plane letter, synthetic.
        if (LocalContacts.label(letter.repeat(48))==null || LocalContacts.label(letter.repeat(49))!=null)
            throw new AssertionError("wire contact length is measured in UTF-16, including supplementary letters");
        var fallback=ContactsBook.snapshot(new Fixture(List.of(new Sample(1,letter.repeat(49)),
                new Sample(2,"Обычная строка"))),()->true);
        if(fallback.size()!=2||!fallback.get(0).name().equals("Без имени")||!fallback.get(1).name().equals("Обычная строка"))
            throw new AssertionError("one too-long label must not break the complete snapshot");

        if(ContactsBook.search("Мар",new Fixture(List.of(new Sample(1,"Анна-Мария"))),()->true).size()!=1)
            throw new AssertionError("local search partitions hyphenated names like Windows");
        var rows=new ArrayList<Sample>();
        for(int i=1;i<=55;i++) rows.add(new Sample(i,"Контакт"));
        rows.add(new Sample(75,"Алекса Имярек"));
        rows.add(new Sample(-1,"Имярек Сотрудник"));
        rows.add(new Sample(75,"Имярек Дубль"));
        rows.add(new Sample(76,"123•"));
        rows.add(new Sample(77,"Имярек Илья"));
        var match=ContactsBook.search("имя",new Fixture(rows),()->true);
        if(match.size()!=2||match.get(0).id()!=75||match.get(1).id()!=77)throw new AssertionError("whole address book, personal/dedup");
        if(ContactsBook.search("им",new Fixture(rows),()->true).size()!=0)throw new AssertionError("query scope");
        if(ContactsBook.search("кон",new Fixture(rows),()->true).size()!=10)throw new AssertionError("bounded search rows");
        var all=ContactsBook.snapshot(new Fixture(rows),()->true);
        if(all.size()!=58||!all.get(56).name().equals("Без имени"))throw new AssertionError("bulk personal, no manual list, safe fallback");
        Fixture canceled=new Fixture(rows);
        if(!ContactsBook.snapshot(canceled,()->canceled.i<12).isEmpty())throw new AssertionError("revoke cannot emit partial snapshot");
        Fixture lost=new Fixture(rows);
        if(!ContactsBook.search("имя",lost,()->lost.i<54).isEmpty())throw new AssertionError("stale route cannot emit rows");
        var huge=new ArrayList<Sample>();
        for(int i=1;i<=ContactsBook.MAX_SYNC+1;i++) huge.add(new Sample(i,"Контакт"));
        if(ContactsBook.snapshot(new Fixture(huge.subList(0,5000)),()->true).size()!=5000)throw new AssertionError("inclusive cap");
        try { ContactsBook.snapshot(new Fixture(huge),()->true);throw new AssertionError("overflow must reject entire book"); }
        catch (ContactsBook.Overflow ok) {}
        System.out.println("11 contact-book cases passed (synthetic; no Android contacts read).");
    }
}
