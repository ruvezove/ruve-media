using System.Diagnostics;
using System.Net;
using System.Net.Http.Json;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Ruve.Media;

if(args is not [string path,string sha])throw new ArgumentException("Expected synthetic helper absolute temp path and known SHA.");
string helper=Path.GetFullPath(path);
if(!helper.StartsWith(Path.GetFullPath(Path.GetTempPath()),StringComparison.OrdinalIgnoreCase))throw new ArgumentException("Synthetic temp directory only");
using var pick=new TcpListener(IPAddress.Loopback,0);pick.Start();var port=((IPEndPoint)pick.LocalEndpoint).Port;pick.Stop();
using var cert=RemoteServer.CreateCertificate(IPAddress.Loopback);
string token=RemoteServer.Token(32);
var pair=new Pair("Fixture only",Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(token))));
await using var server=new RemoteServer(new(IPAddress.Loopback,8,"fixture"),port,cert,new FakeMedia(),pair,_=>Task.FromResult(false),_=>Task.CompletedTask);
await server.Start();
server.ApplyPermissions(server.PermissionSnapshot().Revision,false,false,contactsEnabled:true);
using var client=new HttpClient(new HttpClientHandler{UseProxy=false,ServerCertificateCustomValidationCallback=(_,c,_,_)=>c is not null&&RemoteServer.Pin(c)==RemoteServer.Pin(cert)})
    {BaseAddress=new Uri($"https://127.0.0.1:{port}"),Timeout=TimeSpan.FromSeconds(4)};
async Task<JsonElement> Post(string verb,object body){
    using var request=new HttpRequestMessage(HttpMethod.Post,"/contacts/"+verb){Content=JsonContent.Create(body)};
    request.Headers.Add("Authorization","Bearer "+token);request.Headers.Add("X-Ruve-Nonce",Guid.NewGuid().ToString("N"));
    request.Headers.Add("X-Ruve-Time",DateTimeOffset.UtcNow.ToUnixTimeSeconds().ToString());
    using var reply=await client.SendAsync(request);reply.EnsureSuccessStatusCode();
    return await reply.Content.ReadFromJsonAsync<JsonElement>();
}
string nonce=Guid.NewGuid().ToString("N");
if((await Post("open",new{v=1,nonce})).GetProperty("status").GetString()!="pending"||!server.Contacts.Approve(nonce,true))throw new Exception("approve");
string lease=(await Post("open",new{v=1,nonce})).GetProperty("leaseId").GetString()!;
string leaf="RuveMedia.YASBContacts.Test."+Guid.NewGuid().ToString("N");
using(var wrong=ContactsPipeHost.StartFixture(server.Contacts,helper,new string('0',64),leaf))
    if(await wrong.Ready.WaitAsync(TimeSpan.FromSeconds(5)))throw new Exception("Wrong client digest unexpectedly opens fixture pipe");
using var pipe=ContactsPipeHost.StartFixture(server.Contacts,helper,sha,leaf);
if(!await pipe.Ready.WaitAsync(TimeSpan.FromSeconds(5)))throw new Exception("Fixture pipe unavailable");
var start=new ProcessStartInfo(helper){UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,RedirectStandardError=true};
start.Environment["RUVE_CONTACTS_FIXTURE_PIPE"]=leaf;
start.Environment["RUVE_CONTACTS_FIXTURE_QUERY"]="Мария Тест";
start.Environment["RUVE_CONTACTS_FIXTURE_PID"]=Environment.ProcessId.ToString();
string hostExecutable=Environment.ProcessPath??throw new InvalidOperationException("Harness apphost unavailable");
start.Environment["RUVE_CONTACTS_FIXTURE_HOST_PATH"]=hostExecutable;
start.Environment["RUVE_CONTACTS_FIXTURE_HOST_SHA256"]=Convert.ToHexString(SHA256.HashData(File.ReadAllBytes(hostExecutable)));
using var player=Process.Start(start)??throw new Exception("Fixture helper not launched");
try{
    var output=player.StandardOutput.ReadToEndAsync();
    using var limit=new CancellationTokenSource(TimeSpan.FromSeconds(9));
    while(!limit.IsCancellationRequested&&!player.HasExited){
        var reply=(await Post("poll",new{v=1,leaseId=lease})).GetProperty("query");
        if(reply.ValueKind==JsonValueKind.Null){await Task.Delay(160,limit.Token);continue;}
        if(reply.GetProperty("query").GetString()!="Мария Тест")throw new Exception("Unexpected fixture query");
        var id=reply.GetProperty("requestId").GetString();
        var accepted=await Post("answer",new{v=1,leaseId=lease,requestId=id,rows=new[]{new{name="Мария Тестова",mask="••42"}}});
        if(!accepted.GetProperty("accepted").GetBoolean())throw new Exception("Fixture answer rejected");
        break;
    }
    await player.WaitForExitAsync(limit.Token);
    if(player.ExitCode!=0)throw new Exception($"Fixture helper exit {player.ExitCode}");
    using var result=JsonDocument.Parse(await output);
    var row=(result.RootElement.TryGetProperty("contacts",out var contacts)?contacts:result.RootElement.GetProperty("rows"))[0];
    if(result.RootElement.GetProperty("status").GetString()!="ok"||row.GetProperty("name").GetString()!="Мария Тестова"||
       row.GetProperty("maskedPhone").GetString()!="••42"||row.TryGetProperty("mask",out _))throw new Exception("Unexpected fixture contact reply");
    Console.WriteLine("PASS: verified local Win32 pipe + authenticated ephemeral TLS + exact masked result. No real contacts accessed.");
}finally{
    if(!player.HasExited)player.Kill();
}
sealed class FakeMedia:IMedia{
    public Task<MediaState> Read()=>Task.FromResult(new MediaState(null,null,null,null,"offline"));
    public Task<bool> Apply(string action,int? value)=>Task.FromResult(false);
    public Artwork? CurrentArtwork()=>null;
}

