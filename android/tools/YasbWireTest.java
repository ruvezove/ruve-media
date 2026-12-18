package dev.ruve.media;
import org.json.JSONObject;
final class YasbWireTest {
  static int n;
  static void pass(boolean b){if(!b)throw new AssertionError(n+1);n++;}
  public static void main(String[] args)throws Exception{
    String id="ab".repeat(16);
    var o=new JSONObject().put("supported",true).put("available",true).put("powerCarouselEnabled",false).put("revision",id);
    pass(YasbWire.parse(o).available());pass(!YasbWire.parse(o).power());pass(YasbWire.parse(o).revision().equals(id));
    pass(YasbWire.parse(o.put("powerCarouselEnabled",true)).power());
    pass(!YasbWire.parse(o.put("powerCarouselEnabled","true")).available());
    pass(!YasbWire.parse(o.put("powerCarouselEnabled",true).put("available",false)).available());
    pass(!YasbWire.parse(o.put("available","true")).available());
    pass(!YasbWire.parse(o.put("available",true).put("revision",id+"x")).available());
    pass(!YasbWire.parse(o.put("revision",id.toUpperCase())).available());
    pass(!YasbWire.parse(o.put("revision",id).put("supported",false)).available());
    pass(!YasbWire.parse(null).available());
    System.out.println("PASS scoped YASB response: "+n+" assertions");
  }
}
