package dev.ruve.media;

import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class DeviceActionLayoutTest {
    private static int checks;
    static void yes(boolean ok){checks++;if(!ok)throw new AssertionError("Action layout fixture "+checks);}
    public static void main(String[] args)throws Exception{
        String[] labels={"Погасить дисплей ПК","Управлять телефоном с ПК · выключено","Управлять телефоном с ПК · включено",
            "Выбрать файл с QR","Ввести адрес и код","Открыть настройки Android","Фон из обоев ПК · выключен"};
        Graphics2D canvas=new BufferedImage(700,450,BufferedImage.TYPE_INT_ARGB).createGraphics();
        try{
            for(int width:new int[]{320,390,640})for(float scale:new float[]{1f,2f}){
                int dpiInset=width>=640?36:0;
                int textWidth=width-dpiInset-36-28-28;
                canvas.setFont(new Font("Dialog",Font.PLAIN,Math.round(15*scale)));
                FontMetrics metrics=canvas.getFontMetrics();
                for(String label:labels){
                    String line="";int lines=1;
                    for(String word:label.split(" ")){
                        String candidate=line.isEmpty()?word:line+" "+word;
                        yes(metrics.stringWidth(word)<textWidth);
                        if(metrics.stringWidth(candidate)>textWidth){lines++;line=word;}else line=candidate;
                    }
                    int buttonHeight=Math.max(48,metrics.getHeight()*lines+20);
                    yes(buttonHeight>=48&&buttonHeight>=metrics.getHeight()*lines+20);
                }
                yes(scale<2||ViewportRules.stack(width,scale));
                yes(ViewportRules.ACTION_GAP>=12&&ViewportRules.DEVICE_SECTION_GAP>=20);
            }
        }finally{canvas.dispose();}
        yes(DisplayAction.state(false,false,true,false)==DisplayAction.State.CHECKING);
        yes(DisplayAction.state(false,true,true,false)==DisplayAction.State.OFFLINE);
        yes(DisplayAction.state(true,false,false,false)==DisplayAction.State.UNAVAILABLE);
        yes(DisplayAction.state(true,false,true,true)==DisplayAction.State.PENDING);
        yes(DisplayAction.state(true,false,true,false)==DisplayAction.State.READY);

        String activity=new String(Files.readAllBytes(Paths.get(args[0],"MainActivity.java")),StandardCharsets.UTF_8);
        String compose=new String(Files.readAllBytes(Paths.get(args[0],"RuveCompose.kt")),StandardCharsets.UTF_8);
        yes(compose.contains("Choice(\"Погасить дисплей ПК\", m.bool(\"displayEnabled\")"));
        yes(compose.contains("dispatch(\"display\", route)"));
        yes(compose.contains("heightIn(min = 48.dp)"));
        yes(compose.contains("verticalArrangement = Arrangement.spacedBy(12.dp)"));
        yes(activity.contains("routeStamp().equals(value)&&display.isEnabled()"));
        yes(activity.contains("seekKey().equals(value.substring(0,sep))"));
        yes(activity.contains("sourceBusy")&&activity.contains("c.selectSource(id)"));
        yes(!compose.contains("WebView")&&!compose.contains("AndroidView("));
        yes(compose.contains("NavigationBarItem("));
        yes(compose.indexOf("Triple(PCS, \"Компьютеры\"")<compose.indexOf("Triple(NOW, \"Пульт\""));
        yes(compose.indexOf("Triple(NOW, \"Пульт\"")<compose.indexOf("Triple(SETTINGS, \"Настройки\""));
        yes(compose.contains("SaveableStateProvider(destination)")&&compose.contains("if (motion) 210 else 0"));
        yes(!compose.contains("RUVE MEDIA  /"));
        String settings=compose.substring(compose.indexOf("private fun Settings("),compose.indexOf("private fun History("));
        yes(!settings.contains("items(\"pcs\"")&&!settings.contains("Choice(\"Компьютеры\""));
        yes(compose.contains("withContext(Dispatchers.Default) { runCatching { WallpaperLayer.softBitmap(source)"));
        yes(activity.contains("!reported.has(\"wallpaperAvailable\")")&&activity.contains("case \"missing\""));
        String sourceDialog=compose.substring(compose.indexOf("\"source\" ->"),compose.indexOf("\"repeat\" ->"));
        yes(!sourceDialog.contains("\"Авто")&&!sourceDialog.contains("Choice(\"Закрыть\""));
        yes(sourceDialog.contains("Закреплённый плеер недоступен"));
        yes(compose.contains("dismissOnClickOutside = true")&&compose.contains("dismissOnBackPress = true")&&compose.contains("dismissAction"));
        yes(compose.contains("if (group.isEmpty()) continue")&&compose.contains("pcs.filter { it.mode == mode }"));
        yes(compose.contains("Забыть \" + pc.label")&&compose.contains("dispatch(\"forget-pc\", \"$route|$pcId\")"));
        yes(activity.contains("if(activeRemoved)activateProfile()")&&compose.contains("IP не используется"));
        yes(compose.contains("position.intValue = nextPosition")&&compose.contains("volume.intValue = nextVolume"));
        yes(compose.contains("if (nextKey != staticKey")&&activity.contains("if(writingVolume||commandPending)"));
        yes(SliderStateRules.visible(.3f,.71f,null)==.71f); // remote poll cannot override drag
        yes(SliderStateRules.visible(.3f,null,.71f)==.71f); // no rebound on release
        yes(SliderStateRules.visible(.54f,null,null)==.54f); // after timeout/ack restore actual
        yes(SliderStateRules.visible(.3f,.2f,.71f)==.2f); // second drag supersedes hold
        yes(!SliderStateRules.confirmed(.3f,.71f,.009f)&&SliderStateRules.confirmed(.71f,.71f,.009f));
        System.out.println(checks+" UTF-8 text/geometry and display-action fixture checks passed; not Android rendering");
    }
}

