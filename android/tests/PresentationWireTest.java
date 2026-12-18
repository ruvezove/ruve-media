package dev.ruve.media;

import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class PresentationWireTest {
    private static int count;
    private static void yes(boolean test){count++;if(!test)throw new AssertionError("Presentation check "+count);}
    private static JSONObject ready(String token,int position,int count)throws Exception{
        return new JSONObject().put("status","ready").put("provider","powerpoint").put("token",token)
            .put("canPrevious",true).put("canNext",true).put("position",position).put("count",count);
    }
    public static void main(String[] args)throws Exception{
        String token="123456789abcdef0".repeat(4);
        PresentationWire first=PresentationWire.parse(ready(token,1,3));
        yes(first.permits("next"));yes(!first.permits("previous"));yes(first.position==1&&first.count==3);
        PresentationWire last=PresentationWire.parse(ready(token,3,3));
        yes(last.permits("previous"));yes(!last.permits("next"));yes(!last.permits("next-slide"));
        PresentationWire unknown=PresentationWire.parse(ready(token,-1,99999999));
        yes(unknown.count==-1&&unknown.position==-1);
        yes(!PresentationWire.parse(ready(token.substring(1),2,3)).permits("next"));
        yes(!PresentationWire.parse(ready(token,2,3).put("provider","arbitrary-process")).permits("next"));
        yes(!PresentationWire.parse(ready(token,2,3).put("status","disabled")).permits("next"));
        yes(!PresentationWire.parse(ready(token,2,3).put("status","unsupported")).permits("previous"));
        yes(!PresentationWire.parse(ready(token,2,3).put("status","unavailable")).permits("next"));
        yes(PresentationWire.parse(ready(token,2,3).put("provider","libreoffice")).permits("next"));
        yes(!PresentationWire.action("jump")&&!PresentationWire.action("start")&&!PresentationWire.action("launch"));
        yes(!PresentationWire.token("file:///example/.pptx")&&!PresentationWire.token("0".repeat(65)));
        yes(!PresentationWire.parse(null).permits("next"));
        String java=new String(Files.readAllBytes(Paths.get(args[0],"PresentationRemote.java")),StandardCharsets.UTF_8);
        yes(java.contains("if(peer==c&&epoch==ticket)c.presentationAction(action,show)"));
        yes(java.contains("PresentationAttempt.decide(") && java.contains("pending=true;key="));
        yes(java.contains("if(peer!=c||epoch!=ticket)return;"));
        String kt=new String(Files.readAllBytes(Paths.get(args[0],"RuveCompose.kt")),StandardCharsets.UTF_8);
        yes(kt.contains("ModuleTile(") && kt.contains("MODULES -> Modules(::navigate)"));
        yes(kt.contains("PRESENT -> PresentationPage") && !kt.contains("SlideButton(label:String, icon:String, enabled:Boolean"));
        yes(kt.contains("send(\"presentation-previous\", key)")&&kt.contains("send(\"presentation-next\", key)"));
        System.out.println(count+" dedicated presentation wire, range, stale, UI and allowlist fixture checks passed");
    }
}


