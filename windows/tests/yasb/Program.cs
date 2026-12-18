using System.Text.Json;
using Ruve.Media;

int passes=0;
void Check(bool condition,string test){if(!condition)throw new Exception(test);passes++;}
var backend=new Mock();
var integration=new YasbIntegration(backend);
Check(integration.Read() is {Supported:true,Available:false},"Default off");
Check(!new YasbIntegration(null).Enable(true),"No local transport");
Check(integration.Enable(true),"Synthetic local approval");
Check(!integration.Read().Available,"No upstream state");
backend.Set(1,true,DateTimeOffset.UtcNow.AddSeconds(-9).ToUnixTimeMilliseconds());
Check(!integration.Read().Available,"Stale state");
backend.Set(1,true);
var r=integration.Read();
Check(r.Available&&r.PowerCarouselEnabled&&YasbIntegration.Id(r.Revision),"Fresh checked state");
Check((await integration.Set(false,r.Revision!,()=>false,CancellationToken.None)).Code==409&&backend.Writes==0,"Revoked pair never writes");
Check((await integration.Set(false,"junk",()=>true,CancellationToken.None)).Code==409&&backend.Writes==0,"Unissued revision never writes");
var changed=await integration.Set(false,r.Revision!,()=>true,CancellationToken.None);
Check(changed.Code==200&&changed.Result is {PowerCarouselEnabled:false,Available:true}&&backend.Writes==1,"Verified exact ack");
Check(backend.Generation==2&&backend.LastInstance==backend.Instance,"Current instance and monotonic generation");
Check((await integration.Set(true,r.Revision!,()=>true,CancellationToken.None)).Code==409&&backend.Writes==1,"Prior revision cannot replay");
r=integration.Read();
backend.Override=false;
Check((await integration.Set(true,r.Revision!,()=>true,CancellationToken.None)).Code==409&&backend.Writes==2,"Local disabled policy preserved");
r=integration.Read();backend.Override=null;
using var stop=new CancellationTokenSource();
backend.MuteAck=true;
var pending=integration.Set(true,r.Revision!,()=>true,stop.Token);
await Task.Delay(20);
Check(integration.Enable(false),"Opt-out during request");stop.Cancel();
Check((await pending).Code==409&&!integration.Read().Available,"Late ack not used after revoke");
Check(backend.Request is null,"Pending write removed at revoke");
Console.WriteLine($"PASS {passes} isolated YASB checks; no HKCU key created.");

sealed class Mock:IYasbLocal
{
    public string Instance=new string('a',32),LastInstance="";
    public int Generation,Writes;
    public string? Request;
    public bool? Override;
    public bool MuteAck;
    string? state,ack;
    public bool Arm()=>true;
    public void Set(int g,bool value,long? ms=null){
        Generation=g;
        state=JsonSerializer.Serialize(new {v=1,instance=Instance,generation=g,effective=value,heartbeatUnixMs=ms??DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()});
    }
    public string? Read(string field)=> field switch {"powerCarouselRequest"=>Request,"powerCarouselAck"=>ack,"powerCarouselState"=>state,_=>null};
    public bool WriteRequest(string request){
        Writes++;Request=request;
        using var d=JsonDocument.Parse(request);
        var x=d.RootElement;var id=x.GetProperty("id").GetString();
        LastInstance=x.GetProperty("instance").GetString()!;
        int g=x.GetProperty("generation").GetInt32();bool b=Override??x.GetProperty("powerCarouselEnabled").GetBoolean();
        if(!MuteAck){Set(g,b);ack=JsonSerializer.Serialize(new {v=1,id,powerCarouselEnabled=b});}
        return true;
    }
    public void ClearIf(string request){if(Request==request)Request=null;}
}
