package dev.ruve.media;
import java.util.List;
import java.util.Objects;
final class ModuleNavTest {
 public static void main(String[] args) {
  var routes=List.of("modules","pcs","now","settings","history","present","clipboard","files");
  var expected=List.of("modules pcs","modules now","modules present","pcs modules","now modules","now history","now settings","settings modules","settings now","history now","history settings","present modules","modules clipboard","modules files","clipboard modules","files modules");
  int count=0;
  for(String from:routes) for(String to:routes){
   boolean want=from.equals(to)||expected.contains(from+" "+to);
   if(ModuleNav.accepts(from,to)!=want)throw new AssertionError(from+" "+to);count++;
  }
  String[] back={null,"modules","modules","modules","now","modules","modules","modules"};
  for(int i=0;i<routes.size();i++){
   String route=routes.get(i);
   if(!Objects.equals(back[i],ModuleNav.back(route)))throw new AssertionError(route);
   if(ModuleNav.main(route)!=(i<=1)||ModuleNav.media(route)!=(i>=2&&i<=4))throw new AssertionError("Scope: "+route);
   count+=3;
  }
  System.out.println("PASS module route and Back matrix: "+count+" cases");
 }
}
