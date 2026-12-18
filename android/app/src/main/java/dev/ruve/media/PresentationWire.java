package dev.ruve.media;

import org.json.JSONObject;
import java.util.regex.Pattern;

final class PresentationWire {
    private static final Pattern TOKEN=Pattern.compile("[a-f0-9]{64}");
    final String status, provider, token;
    final boolean previous,next;
    final int position,count;
    private PresentationWire(String status,String provider,String token,boolean previous,boolean next,int position,int count){
        this.status=status;this.provider=provider;this.token=token;this.previous=previous;this.next=next;
        this.position=position;this.count=count;
    }
    static boolean token(String value){return value!=null&&TOKEN.matcher(value).matches();}
    static boolean action(String value){return "previous".equals(value)||"next".equals(value);}
    boolean permits(String action){return token(token)&&("previous".equals(action)&&previous||"next".equals(action)&&next);}
    static PresentationWire parse(JSONObject s){
        if(s==null)return state("unavailable");
        String status=s.optString("status",""),kind=s.optString("provider","");
        String provider="powerpoint".equals(kind)||"libreoffice".equals(kind)?kind:"";
        if(!"ready".equals(status)){
            String mode="unsupported".equals(status)||"disabled".equals(status)?status:"unavailable";
            return new PresentationWire(mode,provider,null,false,false,-1,-1);
        }
        String token=s.optString("token",null);
        if(provider.isEmpty()||!token(token))return state("unavailable");
        int position=s.optInt("position",-1),count=s.optInt("count",-1);
        if(count<1||count>20000||position<1||position>count){position=-1;count=-1;}
        return new PresentationWire("ready",provider,token,
            s.optBoolean("canPrevious")&&(position<0||position>1),
            s.optBoolean("canNext")&&(position<0||position<count),position,count);
    }
    static PresentationWire state(String status){return new PresentationWire(status,"",null,false,false,-1,-1);}
}
