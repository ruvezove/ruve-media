using System.Net;
using System.Net.Http.Json;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using Ruve.Media;

int checks=0;
void Check(bool ok,string name){if(!ok)throw new InvalidOperationException(name);Console.WriteLine("PASS "+name);checks++;}
int FreePort(){using var listener=new TcpListener(IPAddress.Loopback,0);listener.Start();return ((IPEndPoint)listener.LocalEndpoint).Port;}
HttpClient Client(X509Certificate2 cert,int port)=>new(new HttpClientHandler{UseProxy=false,
    ServerCertificateCustomValidationCallback=(_,seen,_,_)=>seen is not null&&RemoteServer.Pin(seen)==RemoteServer.Pin(cert)})
    {BaseAddress=new Uri("https://127.0.0.1:"+port)};
async Task<int> State(HttpClient client,string? token){
    using var request=new HttpRequestMessage(HttpMethod.Get,"/state");
    if(token is not null){request.Headers.Add("Authorization","Bearer "+token);
        request.Headers.Add("X-Ruve-Nonce",Guid.NewGuid().ToString("N"));
        request.Headers.Add("X-Ruve-Time",DateTimeOffset.UtcNow.ToUnixTimeSeconds().ToString());}
    using var response=await client.SendAsync(request);
    return (int)response.StatusCode;
}
var tokenOld=RemoteServer.Token(32);
var pairOld=new Pair("Fixture Preview",Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(tokenOld))));
var portOld=FreePort();
var portNew=FreePort();
while(portNew==portOld)portNew=FreePort();
using var certOld=RemoteServer.CreateCertificate(IPAddress.Loopback);
using var certNew=RemoteServer.CreateCertificate(IPAddress.Loopback);
Pair? savedOld=pairOld;
Pair? savedNew=null;
int oldPrompt=0,newPrompt=0;
await using var oldServer=new RemoteServer(new(IPAddress.Loopback,8,"fixture-old"),portOld,certOld,new TestMedia(),pairOld,_=>{oldPrompt++;return Task.FromResult(true);},p=>{savedOld=p;return Task.CompletedTask;});
await using var newServer=new RemoteServer(new(IPAddress.Loopback,8,"fixture-fresh"),portNew,certNew,new TestMedia(),null,_=>{newPrompt++;return Task.FromResult(true);},p=>{savedNew=p;return Task.CompletedTask;});
await oldServer.Start();await newServer.Start();
using var oldClient=Client(certOld,portOld);
using var newClient=Client(certNew,portNew);
Check(await State(oldClient,tokenOld)==200,"existing synthetic Preview route still paired");
Check(await State(oldClient,null)==401&&await State(newClient,null)==401,"fresh Android profile cannot use either bridge without token");
bool blocked=false;try{oldServer.NewPairCode();}catch(InvalidOperationException){blocked=true;}
Check(blocked,"occupied Preview route never offers a second pairing code");
using(var attempt=await oldClient.PostAsJsonAsync("/pair",new {code=RemoteServer.Token(24),label="Fixture Stable"})){
    Check(!attempt.IsSuccessStatusCode&&oldPrompt==0&&ReferenceEquals(savedOld,pairOld),"unmatched new app cannot replace existing pair");
}
string invite=newServer.NewPairCode()[4..].Replace('-','+').Replace('_','/');
using var envelope=JsonDocument.Parse(Convert.FromBase64String(invite.PadRight((invite.Length+3)/4*4,'=')));
string freshCode=envelope.RootElement.GetProperty("code").GetString()!;
using var paired=await newClient.PostAsJsonAsync("/pair",new {code=freshCode,label="Fixture Stable"});
Check(paired.IsSuccessStatusCode&&newPrompt==1&&savedNew is not null,"explicit local confirmation pairs only separate fresh bridge");
using var response=JsonDocument.Parse(await paired.Content.ReadAsStringAsync());
string tokenNew=response.RootElement.GetProperty("token").GetString()!;
Check(await State(newClient,tokenNew)==200,"fresh profile controls only its new authenticated fixture route");
Check(await State(oldClient,tokenNew)==401&&await State(newClient,tokenOld)==401,"no token accepted across route identities");
Check(await State(oldClient,tokenOld)==200&&ReferenceEquals(savedOld,pairOld),"second pair does not affect old Preview route");
Console.WriteLine($"{checks} side-by-side bridge pairing/TLS checks passed.");

sealed class TestMedia:IMedia {
    public Task<MediaState> Read()=>Task.FromResult(new MediaState(null,null,null,null,"None"));
    public Task<bool> Apply(string action,int? value)=>Task.FromResult(false);
    public Artwork? CurrentArtwork()=>null;
}
