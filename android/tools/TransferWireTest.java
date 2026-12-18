package dev.ruve.media;
import org.json.JSONObject;
import java.security.MessageDigest;
import java.util.List;
import java.util.Arrays;
final class TransferWireTest {
    static int count;
    static void pass(boolean result){if(!result)throw new AssertionError("Test "+(count+1));count++;}
    public static void main(String[] args)throws Exception{
        String id="123456789abcdef0".repeat(2);
        String sha=TransferWire.hex(MessageDigest.getInstance("SHA-256").digest(new byte[]{1,2,3}));
        pass(TransferWire.id(id));pass(!TransferWire.id(id+"0"));pass(!TransferWire.id(id.toUpperCase()));
        pass(TransferWire.sha(sha));pass(!TransferWire.sha("g".repeat(64)));
        pass(Arrays.equals(TransferWire.digest(sha),MessageDigest.getInstance("SHA-256").digest(new byte[]{1,2,3})));
        pass(TransferWire.text("hello\nПривет"));
        pass(!TransferWire.text(""));
        pass(!TransferWire.text("B\0x"));
        pass(!TransferWire.text("a".repeat(32769)));
        pass(TransferWire.text("Я".repeat(16384)));pass(!TransferWire.text("Я".repeat(16385)));
        pass(!TransferWire.text("\ud800"));
        pass(TransferWire.name("Учебный файл.txt"));
        for(String bad:List.of("","..","../file","root\\name","a.txt:stream"," name","name ","NUL.txt","COM1.exe","LPT².dat","a\u202eb.exe","note."))pass(!TransferWire.name(bad));
        for(String file:List.of("file.txt","data.tar.gz","My file (2).txt","CONcept.txt"))pass(TransferWire.name(file));
        pass(TransferWire.cap(100_000_000,false)==64L*1024*1024);
        pass(TransferWire.cap(100_000_000,true)==4L*1024*1024);
        pass(TransferWire.cap(0,false)==0);pass(TransferWire.cap(-1,false)==0);
        JSONObject offer=new JSONObject().put("id",id).put("name","file.txt").put("sha256",sha).put("size",3).put("status","accepted");
        pass(TransferWire.Offer.parse(offer,100,true)!=null);
        pass(TransferWire.Offer.parse(offer.put("status","transferring"),100,true)!=null);
        pass(TransferWire.Offer.parse(offer.put("size","3"),100,true)==null);
        pass(TransferWire.Offer.parse(offer.put("size",3.0),100,true)==null);
        pass(TransferWire.Offer.parse(offer.put("size",101),100,true)==null);
        pass(TransferWire.Offer.parse(offer.put("size",-1),100,true)==null);
        pass(TransferWire.Offer.parse(offer.put("size",3).put("status","run-shell"),100,true)==null);
        pass(TransferWire.Offer.parse(offer.put("status","waiting").put("name","C:\\file.txt"),100,true)==null);
        try{TransferWire.decode(new byte[]{(byte)0xC3,0x28});throw new AssertionError("Invalid UTF-8 accepted");}
        catch(java.io.IOException expected){count++;}
        System.out.println("PASS transfer wire: "+count+" checks");
    }
}
