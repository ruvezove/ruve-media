package dev.ruve.media;

import org.json.JSONArray;
import org.json.JSONObject;

public final class PhoneSourceWireTest {
    private static int count;
    private static void yes(boolean ok){count++;if(!ok)throw new AssertionError("phone source check "+count);}
    public static void main(String[] args)throws Exception{
        final String id="db839fcec79a420985b41518cd8a1a33";
        final String other="9e90b331f62b4abfa3a23ab3807182f7";
        yes(PhoneMediaShare.isSourceId(id));
        yes(!PhoneMediaShare.isSourceId(null));
        yes(!PhoneMediaShare.isSourceId(id.substring(1)));
        yes(!PhoneMediaShare.isSourceId(id.toUpperCase(java.util.Locale.ROOT)));
        yes(!PhoneMediaShare.isSourceId("app.package.name"));
        yes(!PhoneMediaShare.isSourceId("file:///example"));
        JSONArray list=new JSONArray().put(new JSONObject().put("id",id).put("label","Медиаплеер"));
        JSONObject state=new JSONObject().put("session","c4da3090-f607-4451-8304-5d90cd38f55e")
            .put("sourceId",id).put("title","track").put("playback","Playing").put("actions",9);
        JSONObject auto=new PhoneMediaShare.Snapshot(state,list,null).body();
        yes(auto.getBoolean("sharing"));
        yes(auto.getString("sourceMode").equals("auto")&&auto.has("selectedSourceId")&&auto.isNull("selectedSourceId"));
        yes(auto.getJSONObject("state").getString("sourceId").equals(id));
        yes(auto.getJSONObject("state").getString("session").length()==36);
        yes(auto.getJSONArray("sources").getJSONObject(0).getString("label").equals("Медиаплеер"));
        JSONObject unavailable=new PhoneMediaShare.Snapshot(null,list,other).body();
        yes(unavailable.getString("sourceMode").equals("manual"));
        yes(unavailable.getString("selectedSourceId").equals(other)&&unavailable.getJSONArray("sources").length()==1);
        yes(unavailable.has("state")&&unavailable.isNull("state"));
        yes(!unavailable.toString().contains("package"));
        yes(new PhoneMediaShare.Snapshot(null,new JSONArray(),null).body().getJSONArray("sources").length()==0);
        String longTitle=new String(new char[170]).replace('\0','z');
        yes(!PhoneMediaShare.identity(42,longTitle+"1").equals(PhoneMediaShare.identity(42,longTitle+"2")));
        yes(!PhoneMediaShare.identity(42,"ab","c").equals(PhoneMediaShare.identity(42,"a","bc")));
        yes(!PhoneMediaShare.identity(42,(String)null).equals(PhoneMediaShare.identity(42,"")));
        yes(!PhoneMediaShare.identity(42,"a").equals(PhoneMediaShare.identity(43,"a")));
        yes(PhoneMediaShare.identity(42,"😀").equals(PhoneMediaShare.identity(42,"😀")));
        System.out.println(count+" Android phone source wire/opaque-ID fixture checks passed (not Android binder)");
    }
}
