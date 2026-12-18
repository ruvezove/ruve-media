package dev.ruve.media;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** One atomic authenticated store; route credentials and device settings do not cross profiles. */
final class Vault {
    private static final String ALIAS="dev.ruve.media.pair.v1";
    private static final Object LOCK=new Object();
    private final Context context;
    Vault(Context c){context=c.getApplicationContext();}
    static final class Route {
        final String id;
        final Connection connection;
        Route(String id,Connection connection){this.id=id;this.connection=connection;}
        String label(){return connection.bluetooth!=null?"Bluetooth":PairCode.isTailnet(connection.host)?"Tailscale · "+connection.host:"Локальная сеть · "+connection.host;}
    }
    static final class Pc {
        final String id,label;String identity,route,lastIp;
        boolean wallpaper;
        final ArrayList<Route> routes=new ArrayList<>();
        Pc(String id,String label,String identity){this.id=id;this.label=label;this.identity=identity;}
        Route active(){for(Route r:routes)if(r.id.equals(route))return r;return routes.isEmpty()?null:routes.get(0);}
    }
    static final class State {
        final ArrayList<Pc> pcs=new ArrayList<>();
        String selected;
        Pc current(){for(Pc p:pcs)if(p.id.equals(selected))return p;return null;}
        Connection connection(){Pc p=current();Route r=p==null?null:p.active();return r==null?null:r.connection;}
    }
    private SecretKey key()throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        java.security.Key k=ks.getKey(ALIAS,null);
        if(k instanceof SecretKey)return (SecretKey)k;
        KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build());
        return gen.generateKey();
    }
    private JSONObject unpack(String raw,int limit)throws Exception{
        byte[] packet=Base64.decode(raw,Base64.NO_WRAP);
        if(packet.length<28||packet.length>limit)throw new IOException("Хранилище повреждено.");
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,packet,0,12));
        return new JSONObject(new String(c.doFinal(packet,12,packet.length-12),StandardCharsets.UTF_8));
    }
    void save(State state)throws Exception{
        synchronized(LOCK){
            JSONArray list=new JSONArray();
            for(Pc p:state.pcs){
                JSONArray routes=new JSONArray();
                for(Route r:p.routes)routes.put(new JSONObject().put("id",r.id).put("endpoint",r.connection.saved()));
                list.put(new JSONObject().put("id",p.id).put("label",p.label).put("identity",p.identity)
                    .put("route",p.route).put("lastIp",p.lastIp).put("wallpaper",p.wallpaper).put("routes",routes));
            }
            String json=new JSONObject().put("active",state.selected).put("pcs",list).toString();
            byte[] plain=json.getBytes(StandardCharsets.UTF_8);
            if(plain.length>48*1024)throw new IOException("Слишком много сохранённых компьютеров.");
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());
            byte[] iv=cipher.getIV();if(iv.length!=12)throw new IOException("Не удалось сохранить ключ.");
            byte[] body=cipher.doFinal(plain);
            byte[] all=Arrays.copyOf(iv,iv.length+body.length);System.arraycopy(body,0,all,iv.length,body.length);
            if(!context.getSharedPreferences("vault",0).edit().putString("profiles",Base64.encodeToString(all,Base64.NO_WRAP)).remove("cipher").commit())
                throw new IOException("Сопряжение не сохранено.");
        }
    }
    State list()throws Exception{
        synchronized(LOCK){
            State state=new State();
            android.content.SharedPreferences prefs=context.getSharedPreferences("vault",0);
            String raw=prefs.getString("profiles",null);
            if(raw==null){
                String legacy=prefs.getString("cipher",null);
                if(legacy!=null){
                    attach(state,Connection.fromSaved(unpack(legacy,8192)),null);
                    state.current().wallpaper=context.getSharedPreferences("MainActivity",0).getBoolean("pc_wallpaper",false);
                    save(state);
                }
                return state;
            }
            JSONObject object=unpack(raw,64*1024);JSONArray list=object.getJSONArray("pcs");
            if(list.length()>16)throw new IOException("Слишком много сохранённых компьютеров.");
            for(int i=0;i<list.length();i++){
                JSONObject p=list.getJSONObject(i);Pc pc=new Pc(p.getString("id"),p.getString("label"),p.optString("identity",null));
                pc.wallpaper=p.optBoolean("wallpaper");pc.route=p.optString("route");pc.lastIp=p.optString("lastIp",null);
                JSONArray routes=p.getJSONArray("routes");
                if(routes.length()==0||routes.length()>6)throw new IOException("Неверный список подключений.");
                for(int j=0;j<routes.length();j++){
                    JSONObject item=routes.getJSONObject(j);pc.routes.add(new Route(item.getString("id"),Connection.fromSaved(item.getJSONObject("endpoint"))));
                }
                state.pcs.add(pc);
            }
            state.selected=object.optString("active",null);
            if(state.current()==null&&!state.pcs.isEmpty())state.selected=state.pcs.get(0).id;
            return state;
        }
    }
    Connection load()throws Exception{return list().connection();}
    static boolean exact(Connection a,Connection b){
        return a.host.equals(b.host)&&a.port==b.port&&a.pin.equals(b.pin)&&Objects.equals(a.bluetooth,b.bluetooth);
    }
    static boolean hasRoute(State state,PairCode code,String address){
        for(Pc p:state.pcs)for(Route r:p.routes)if(r.connection.host.equals(code.host)&&r.connection.port==code.port&&
            r.connection.pin.equalsIgnoreCase(code.pin)&&Objects.equals(r.connection.bluetooth,address))return true;
        return false;
    }
    static String selectKnown(State state,PairCode code,String address){
        for(Pc p:state.pcs)for(Route r:p.routes)if(r.connection.host.equals(code.host)&&r.connection.port==code.port&&
            r.connection.pin.equalsIgnoreCase(code.pin)&&Objects.equals(r.connection.bluetooth,address))return r.id;
        return null;
    }
    static void attach(State state,Connection c,String proof)throws IOException{
        Pc profile=null;Route replace=null;
        for(Pc p:state.pcs)for(Route r:p.routes)if(exact(r.connection,c)){profile=p;replace=r;}
        if(profile==null&&proof!=null)for(Pc p:state.pcs)if(proof.equals(p.identity)){profile=p;break;}
        if(profile==null){
            if(state.pcs.size()>=16)throw new IOException("Можно сохранить до 16 компьютеров.");
            profile=new Pc(UUID.randomUUID().toString(),"Компьютер "+(state.pcs.size()+1),proof);
            state.pcs.add(profile);
        }
        if(replace==null&&profile.routes.size()>=6)throw new IOException("У этого ПК уже 6 способов подключения.");
        if(proof!=null&&(profile.identity==null||profile.identity.equals(proof)))profile.identity=proof;
        Route route=new Route(replace==null?UUID.randomUUID().toString():replace.id,c);
        if(replace!=null)profile.routes.remove(replace);
        profile.routes.add(route);profile.route=route.id;state.selected=profile.id;
        if(c.bluetooth==null)profile.lastIp=c.host;
    }
}

