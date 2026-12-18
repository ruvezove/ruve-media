using System.Net;
using System.Net.Http.Json;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text.Json;
using Ruve.Media;
using QRCoder;

await SftpFixtures.Run();
await MonitorFixtures.Run();
FindPhoneFixtures.Run();
await ContactsFixtures.Run();
await BulkFixtures.Run();

if(args is ["--tls-fixtures",var target]){
    Directory.CreateDirectory(target);
    using var good=RemoteServer.CreateCertificate(IPAddress.Loopback);
    File.WriteAllBytes(Path.Combine(target,"good.p12"),good.Export(System.Security.Cryptography.X509Certificates.X509ContentType.Pfx,"fixture"));
    void Fixture(string name, System.Net.IPAddress? host, DateTimeOffset from, DateTimeOffset to){
        using var key=RSA.Create(2048);
        var req=new System.Security.Cryptography.X509Certificates.CertificateRequest("CN=Ruve Media Local",key,HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1);
        if(host is not null){
            var san=new System.Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder();
            san.AddIpAddress(host);req.CertificateExtensions.Add(san.Build());
        }
        using var c=req.CreateSelfSigned(from,to);
        File.WriteAllBytes(Path.Combine(target,name+".p12"),c.Export(System.Security.Cryptography.X509Certificates.X509ContentType.Pfx,"fixture"));
    }
    var now=DateTimeOffset.UtcNow;
    Fixture("legacy",null,now.AddDays(-2),now.AddDays(3));
    Fixture("wrong-ip",IPAddress.Parse("127.0.0.2"),now.AddDays(-2),now.AddDays(3));
    Fixture("expired",IPAddress.Loopback,now.AddDays(-3),now.AddDays(-1));
    Fixture("future",IPAddress.Loopback,now.AddDays(1),now.AddDays(3));
    return;
}

if(args is ["--serve-tls",var pfxFile,var portText]){
    using var exported=System.Security.Cryptography.X509Certificates.X509CertificateLoader.LoadPkcs12FromFile(pfxFile,"fixture",System.Security.Cryptography.X509Certificates.X509KeyStorageFlags.Exportable);
    var der=exported.Export(System.Security.Cryptography.X509Certificates.X509ContentType.Pfx);
    using var identity=RemoteServer.LoadServerCertificate(der);
    CryptographicOperations.ZeroMemory(der);
    await using var endpoint=new RemoteServer(new(IPAddress.Loopback,8,"test"),int.Parse(portText),identity,new Fake(),null,
        _=>Task.FromResult(false),_=>Task.CompletedTask);
    await endpoint.Start();
    Console.WriteLine("ready");
    await Console.In.ReadLineAsync();
    return;
}

if(args is ["--wallpaper"]){
    using var socket=new TcpListener(IPAddress.Loopback,0);socket.Start();
    int wpPort=((IPEndPoint)socket.LocalEndpoint).Port;socket.Stop();
    using var leaf=RemoteServer.CreateCertificate(IPAddress.Loopback);
    string bearer=RemoteServer.Token(32);
    var hash=Convert.ToHexString(SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(bearer)));
    var source=new FakeWallpaper();
    await using var ws=new RemoteServer(new(IPAddress.Loopback,8,"test"),wpPort,leaf,new Fake(),new Pair("Fixture",hash),
        _=>Task.FromResult(false),_=>Task.CompletedTask,wallpaper:source);
    await ws.Start();
    using var hc=new HttpClient(new HttpClientHandler{UseProxy=false,AllowAutoRedirect=false,
        ServerCertificateCustomValidationCallback=(_,present,_,_)=>present is not null&&RemoteServer.Pin(present)==RemoteServer.Pin(leaf)})
        {BaseAddress=new Uri($"https://127.0.0.1:{wpPort}"),Timeout=TimeSpan.FromSeconds(7)};
    async Task<HttpResponseMessage> W(string path,bool auth=true,string? etag=null,HttpMethod? method=null){
        using var req=new HttpRequestMessage(method??HttpMethod.Get,path);
        if(auth){
            req.Headers.Add("Authorization","Bearer "+bearer);
            req.Headers.Add("X-Ruve-Nonce",Guid.NewGuid().ToString("N"));
            req.Headers.Add("X-Ruve-Time",DateTimeOffset.UtcNow.ToUnixTimeSeconds().ToString());
        }
        if(etag is not null)req.Headers.TryAddWithoutValidation("If-None-Match",etag);
        if(method==HttpMethod.Post)req.Content=JsonContent.Create(new {state=(object?)null,sharing=true});
        return await hc.SendAsync(req);
    }
    async Task<bool> Advertised(string route,HttpMethod? method=null){
        using var result=await W(route,method:method);
        using var doc=JsonDocument.Parse(await result.Content.ReadAsByteArrayAsync());
        var j=doc.RootElement;
        return (route=="/phone"?j.GetProperty("state"):j).GetProperty("wallpaperAvailable").GetBoolean();
    }
    int checks=0;
    void Assert(bool condition,string name){if(!condition)throw new Exception(name);checks++;Console.WriteLine("PASS "+name);}
    Assert((int)(await W("/wallpaper",false)).StatusCode==401,"wallpaper requires pairing");
    Assert((int)(await W("/wallpaper")).StatusCode==404&&source.Reads==0&&!await Advertised("/state"),"default off does not touch source");
    Assert(ws.ShareWallpaper(true)&&await Advertised("/state")&&await Advertised("/phone",HttpMethod.Post),"consent advertised in both media states");
    using var ob=await W("/wallpaper");
    string? etag=ob.Headers.ETag?.Tag;
    Assert((int)ob.StatusCode==200&&ob.Content.Headers.ContentType?.MediaType=="image/jpeg"&&
           ob.Headers.CacheControl is {NoStore:true,Private:true}&&etag?.Length==66&&
           (await ob.Content.ReadAsByteArrayAsync()).SequenceEqual(source.Data!),"bounded JPEG with SHA ETag and no store");
    using var replay=await W("/wallpaper",etag:etag);
    Assert((int)replay.StatusCode==304&&replay.Headers.ETag?.Tag==etag&&replay.Headers.CacheControl is {NoStore:true,Private:true}&&(await replay.Content.ReadAsByteArrayAsync()).Length==0,"conditional GET returns empty 304");
    Assert((int)(await W("/wallpaper?path=C%3A%5Clocal.jpg")).StatusCode==403&&
        (int)(await W("/wallpaper/local.jpg")).StatusCode==404&&(int)(await W("/wallpaper",method:HttpMethod.Post)).StatusCode==405,"no path or upload parameter");
    source.Data=new byte[RemoteServer.WallpaperMaxBytes+1];
    Assert((int)(await W("/wallpaper")).StatusCode==404,"excess response refused");
    source.Data=null;
    Assert((int)(await W("/wallpaper")).StatusCode==404,"no wallpaper refused");
    source.Wait=new TaskCompletionSource<Artwork?>(TaskCreationOptions.RunContinuationsAsynchronously);
    var reading=W("/wallpaper");
    await source.Entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
    ws.ShareWallpaper(false);
    source.Wait.SetResult(new(new string('B',64),new byte[]{255,216,255,217}));
    Assert((int)(await reading).StatusCode==404&&!await Advertised("/state")&&source.Clears>0,"disable rejects in-flight capture and clears source");
    Assert(ws.ShareWallpaper(true),"paired re-enable");
    await ws.Forget();
    Assert(!ws.WallpaperShared&&!ws.ShareWallpaper(true)&&(int)(await W("/wallpaper")).StatusCode==401,"unpair removes consent");
    Console.WriteLine($"{checks} wallpaper HTTPS checks passed");
    return;
}

if(args is ["--sources"]){
    int checks=0;
    void Assert(bool condition,string test){if(!condition)throw new Exception(test);checks++;Console.WriteLine("PASS "+test);}
    using var socket=new TcpListener(IPAddress.Loopback,0);
    socket.Start();var localPort=((IPEndPoint)socket.LocalEndpoint).Port;socket.Stop();
    using var leaf=RemoteServer.CreateCertificate(IPAddress.Loopback);
    using var install=RSA.Create(2048);
    var proof=PcIdentityProof.Sign(install,RemoteServer.Pin(leaf));
    var publicSpki=Convert.FromBase64String(proof.Key);
    using(var owner=RSA.Create()){
        owner.ImportSubjectPublicKeyInfo(publicSpki,out var consumed);
        var correct=System.Text.Encoding.ASCII.GetBytes("Ruve Media PC Identity v1"+(char)10+RemoteServer.Pin(leaf));
        Assert(consumed==publicSpki.Length&&owner.VerifyData(correct,Convert.FromBase64String(proof.Signature),
            HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1),"exact interoperable identity challenge with a line break");
    }
    Assert(proof.Matches(RemoteServer.Pin(leaf))&&!proof.Matches(new string('A',64)),"proof tied to exact TLS leaf");
    var other=PcIdentityProof.Sign(install,new string('A',64));
    Assert(other.Key==proof.Key&&other.Signature!=proof.Signature&&other.Matches(new string('A',64)),"same key across saved routes but different leaf proof");
    var rb=new SourceFake();
    var key=RemoteServer.Token(32);
    var hash=Convert.ToHexString(SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(key)));
    await using var isolated=new RemoteServer(new(IPAddress.Loopback,8,"fixture"),localPort,leaf,rb,new Pair("Fixture",hash),
        _=>Task.FromResult(false),_=>Task.CompletedTask,identity:proof);
    await isolated.Start();
    using var app=new HttpClient(new HttpClientHandler{UseProxy=false,ServerCertificateCustomValidationCallback=(_,present,_,_)=>present is not null&&
        RemoteServer.Pin(present)==RemoteServer.Pin(leaf)}){BaseAddress=new Uri($"https://127.0.0.1:{localPort}"),Timeout=TimeSpan.FromSeconds(7)};
    async Task<HttpResponseMessage> Call(string route,object? body=null,bool authorized=true){
        using var req=new HttpRequestMessage(body is null?HttpMethod.Get:HttpMethod.Post,route);
        if(authorized){
            req.Headers.Add("Authorization","Bearer "+key);
            req.Headers.Add("X-Ruve-Nonce",Guid.NewGuid().ToString("N"));
            req.Headers.Add("X-Ruve-Time",DateTimeOffset.UtcNow.ToUnixTimeSeconds().ToString());
        }
        if(body is not null)req.Content=JsonContent.Create(body);
        return await app.SendAsync(req);
    }
    async Task<int> Status(string route,object? body=null,bool authorized=true){using var result=await Call(route,body,authorized);return (int)result.StatusCode;}
    async Task<JsonElement> Read(string route,object? body=null){using var result=await Call(route,body);result.EnsureSuccessStatusCode();
        using var doc=JsonDocument.Parse(await result.Content.ReadAsByteArrayAsync());return doc.RootElement.Clone();}
    Assert(!(await Read("/probe")).TryGetProperty("pcIdentityKey",out _)&&await Status("/state",authorized:false)==401,"no proof or identity in discovery");
    var state=await Read("/state");var selected=state.GetProperty("sourceId").GetString()!;
    var sources=state.GetProperty("sources").EnumerateArray().ToArray();
    var targetSource=sources[1].GetProperty("id").GetString()!;
    string track=state.GetProperty("track").GetString()!;
    Assert(state.GetProperty("sourceMode").GetString()=="auto"&&state.GetProperty("pcIdentityKey").GetString()==proof.Key&&
        state.GetProperty("pcIdentitySignature").GetString()==proof.Signature&&sources.Length==2,"authorized sources, current ID and identity");
    Assert(await Status("/action",new{action="source",sourceId=targetSource},false)==401,"cannot select without pairing");
    Assert(await Status("/action",new{action="source",sourceId="not-a-session"})==400,"arbitrary source rejected");
    Assert(await Status("/action",new{action="source",sourceId=targetSource})==200,"select actual source");
    Assert(await Status("/action",new{action="next",track,sourceId=selected})==409,"stale source and track blocked");
    state=await Read("/state");
    string nextTrack=state.GetProperty("track").GetString()!;
    Assert(state.GetProperty("selectedSourceId").GetString()==targetSource&&state.GetProperty("sourceId").GetString()==targetSource,
        "manual selection visible only after confirmation");
    Assert(await Status("/action",new{action="shuffle",value=1,track=nextTrack})==400&&
        await Status("/action",new{action="repeat",value=9,track=nextTrack,sourceId=targetSource})==400,"shuffle cannot omit source, repeat enum bounded");
    Assert(await Status("/action",new{action="shuffle",value=1,track=nextTrack,sourceId=targetSource})==200&&
        await Status("/action",new{action="repeat",value=2,track=nextTrack,sourceId=targetSource})==200,"capability-aware actions reach exact source");
    state=await Read("/state");
    Assert(state.GetProperty("shuffle").GetBoolean()&&state.GetProperty("repeat").GetInt32()==2,"only readback reflects change");
    rb.LoseManual();
    state=await Read("/state");
    Assert(state.GetProperty("sourceId").ValueKind==JsonValueKind.Null&&state.GetProperty("selectedSourceId").GetString()==targetSource&&
        state.GetProperty("playback").GetString()=="Unavailable","missing manual remains selected without fallback");
    Assert(await Status("/action",new{action="seek",value=100,track=nextTrack,sourceId=targetSource})==409,"missing source has no seek");
    rb.AddNew();
    state=await Read("/state");
    var reboundSource=state.GetProperty("sourceId").GetString()!;
    var reboundTrack=state.GetProperty("track").GetString()!;
    Assert(reboundSource!=targetSource&&reboundTrack!=nextTrack&&state.GetProperty("selectedSourceId").GetString()==reboundSource,
        "same-app re-register confirms new ID and track over wire");
    Assert(await Status("/action",new{action="seek",value=100,track=nextTrack,sourceId=reboundSource})==409&&
        await Status("/action",new{action="seek",value=100,track=reboundTrack,sourceId=targetSource})==409,
        "stale track and stale source each blocked after rebind");
    Assert(await Status("/action",new{action="seek",value=100,track=reboundTrack,sourceId=reboundSource})==200,
        "fresh bound seek succeeds on replacement");
    Assert(await Status("/action",new{action="next"})==409&&await Status("/action",new{action="volume",value=35})==200,
        "legacy unbound transport fails closed after rebind, device-wide volume unaffected");
    Assert(await Status("/action",new{action="source"})==200,"explicit Auto");
    Assert((await Read("/state")).GetProperty("sourceId").GetString()==selected,"Auto restores actual current player");
    Assert(await Status("/action",new{action="next"})==200,"Auto retains legacy unbound controls");
    rb.AddNew();
    var restored=(await Read("/state")).GetProperty("sources").EnumerateArray().ToArray();
    Assert(restored.All(x=>x.GetProperty("id").GetString()!=targetSource),"dead source never reuses ID");
    var a=new MediaSource(Guid.NewGuid().ToString("N"),"Phone player");
    var b=new MediaSource(Guid.NewGuid().ToString("N"),"Another");
    var list=new[]{a,b};
    var firstId=Guid.NewGuid().ToString("D");
    var secondId=Guid.NewGuid().ToString("D");
    var song=new PhoneState(firstId,"Song",null,"Playing",8,a.Id);
    Assert(await Status("/phone",new PhoneReport(song,true,[a,a],"auto"))==400,"duplicate reverse IDs rejected");
    Assert(await Status("/phone",new PhoneReport(song,true,[b],"auto"))==400,"reverse active source must be advertised");
    Assert(await Status("/phone",new PhoneReport(song,true,list,"manual",b.Id))==400,"reverse manual cannot silently use another source");
    Assert(await Status("/phone",new PhoneReport(song,true,list,"auto"))==200&&
        isolated.Phone.Snapshot().Sources?.Count==2,"reverse source list confirmed");
    Assert(isolated.Phone.QueueSource(b.Id),"selection queued for live paired source");
    var received=await Read("/phone",new PhoneReport(song,true,list,"auto"));
    Assert(received.GetProperty("command").GetProperty("action").GetString()=="source"&&
        received.GetProperty("command").GetProperty("sourceId").GetString()==b.Id,"source command wire echo");
    received=await Read("/phone",new PhoneReport(null,true,list,"manual",b.Id));
    Assert(received.GetProperty("command").ValueKind==JsonValueKind.Null&&isolated.Phone.QueueSource(null),"source command one shot; Auto allowed with no media");
    received=await Read("/phone",new PhoneReport(null,true,list,"manual",b.Id));
    Assert(received.GetProperty("command").GetProperty("sourceId").ValueKind==JsonValueKind.Null,"reverse Auto represented by null ID");
    await Read("/phone",new PhoneReport(song,true,list,"auto"));
    Assert(isolated.Phone.Queue(firstId,"next"),"reverse exact-session transport queue accepts real action");
    received=await Read("/phone",new PhoneReport(song with{Session=secondId,SourceId=b.Id},true,list,"auto"));
    Assert(received.GetProperty("command").ValueKind==JsonValueKind.Null,"reverse old track/source never sent to another");
    var wide=Enumerable.Range(0,24).Select(i=>new MediaSource(Guid.NewGuid().ToString("N"),new string('Ж',80))).ToArray();
    Assert(await Status("/phone",new PhoneReport(null,true,wide,"auto"))==200,"24 source Unicode report fits scoped body budget");
    Assert(await Status("/phone",new PhoneReport(null,false,list,"auto"))==400,"opt-out cannot carry source list");
    Assert(await Status("/phone",new PhoneReport(null,false))==200&&isolated.Phone.Snapshot().Sources is null,"opt-out clears chooser snapshot");
    await isolated.Forget();
    Assert(await Status("/state")==401,"forget revokes identity and media access");
    Console.WriteLine($"{checks} sources, identity and routing checks passed.");
    return;
}

if(args is ["--source-picker"]){
    int pickerChecks=0;
    void Cases(bool pass,string test){if(!pass)throw new Exception(test);pickerChecks++;Console.WriteLine("PASS "+test);}
    var primarySource=new MediaSource(new string('a',32),"Яндекс Музыка");
    var twin=new MediaSource(new string('b',32),"Яндекс Музыка");
    var third=new MediaSource(new string('c',32),"Яндекс Музыка");
    var fourth=new MediaSource(new string('d',32),"Яндекс Музыка");
    string aumid="Yandex.Fixture_123!App";
    var mirror=new SessionMirror("exact media identity",4,255,0,1000,150,451);
    var playing=new SourceCandidate(primarySource,aumid,true,false,Mirror:mirror);
    var alias=new SourceCandidate(twin,aumid,false,false,Mirror:mirror);
    var other=new SourceCandidate(third,"Other.Fixture_987!App",false,false,Mirror:mirror);
    var idle=new SourceCandidate(fourth,aumid,false,false,Inert:true);
    var list=SourcePicker.Rows([alias,playing,idle]);
    Cases(list.Length==1&&list[0].Id==primarySource.Id,"matching active AUMID and exact media/timeline picks Windows current session");
    list=SourcePicker.Rows([idle,playing]);
    Cases(list.Length==1&&list[0].Id==primarySource.Id,"inactive unplayable alias removed");
    list=SourcePicker.Rows([idle,playing,other]);
    Cases(list.Length==2&&list.All(x=>x.Id!=fourth.Id)&&list[0].Label!=list[1].Label,"same visible app label not sufficient to merge different AUMID");
    list=SourcePicker.Rows([playing,alias with{AppId=null}]);
    Cases(list.Length==2,"missing AUMID cannot prove duplicate");
    list=SourcePicker.Rows([playing,alias with{Mirror=mirror with{Position=151}}]);
    Cases(list.Length==2,"different timeline keeps independently usable sessions");
    list=SourcePicker.Rows([playing,alias with{Mirror=mirror with{Updated=452}}]);
    Cases(list.Length==2,"different timeline sample timestamp keeps sessions separate");
    list=SourcePicker.Rows([playing,alias with{Mirror=null}]);
    Cases(list.Length==2,"unknown metadata or untrustworthy snapshot keeps session");
    list=SourcePicker.Rows([playing,alias with{Selected=true}]);
    Cases(list.Length==1&&list[0].Id==twin.Id,"manual selection wins an exact duplicate, never retargets");
    list=SourcePicker.Rows([playing,idle with{Selected=true}]);
    Cases(list.Length==2&&list[0].Id==fourth.Id,"manually selected inert session remains visible");
    list=SourcePicker.Rows([playing,other]);
    var selected=SourcePicker.Rows([playing,other with{Selected=true}]);
    Cases(list.Single(x=>x.Id==third.Id).Label==selected.Single(x=>x.Id==third.Id).Label,"same-label distinct sessions retain numbering when selected");
    var registry=new SessionSourceRegistry<int>();
    registry.Observe([(1,"same app"),(2,"same app")]);
    string prior=registry.Find(2)!.Id;
    Cases(registry.Pick(prior),"exact manual source selected");
    registry.Observe([(1,"same app")]);
    Cases(registry.Active(1) is null&&registry.ManualId==prior,"missing manual source will not fall back even within app");
    Console.WriteLine($"{pickerChecks} source picker identity checks passed.");
    return;
}

if(args is ["--source-rebind"]){
    int rebindingChecks=0;
    void CheckRebind(bool condition,string title){
        if(!condition)throw new Exception(title);
        Console.WriteLine("PASS "+title);rebindingChecks++;
    }
    const string app="Exact.Windows.App_123!Shell";
    const string otherApp="Other.Windows.App_456!Shell";
    var policy=new SessionSourceRegistry<int>();
    string Start(string? anchor=app){
        policy.Clear();policy.Observe([(1,"Яндекс Музыка"),(2,"Яндекс Музыка")]);var old=policy.Find(1)!.Id;
        if(!policy.Pick(old,anchor))throw new Exception("fixture");
        return old;
    }
    string prior=Start();
    policy.Observe([(1,"Яндекс Музыка"),(2,"Яндекс Музыка"),(3,"Яндекс Музыка")]);
    CheckRebind(!policy.Rebind([(3,app,SourceWorkability.Workable)],true)&&policy.Active(2)?.Id==prior,
        "existing exact manual session wins even when same app offers another");
    policy.Observe([(2,"Яндекс Музыка"),(3,"Яндекс Музыка"),(4,"Яндекс Музыка")]);
    CheckRebind(!policy.Rebind([(2,otherApp,SourceWorkability.Workable),(3,app,SourceWorkability.Workable)],false)&&policy.Active(2) is null,
        "partial enumeration must not rebind");
    CheckRebind(!policy.Rebind([(2,otherApp,SourceWorkability.Workable)],true)&&policy.ManualId==prior&&policy.Active(2) is null,
        "same visible name from other app never holds the pin");
    CheckRebind(!policy.Rebind([(3,app,SourceWorkability.Workable),(4,app,SourceWorkability.Workable)],true)&&policy.ManualId==prior,
        "two workable raw candidates are ambiguous even if one picker row");
    CheckRebind(!policy.Rebind([(3,app,SourceWorkability.Workable),(4,app,SourceWorkability.Unknown)],true)&&policy.ManualId==prior,
        "unreadable or loading contender makes even one workable session ambiguous");
    CheckRebind(!policy.Rebind([(3,app,SourceWorkability.Inert),(4,app,SourceWorkability.Unknown)],true)&&policy.Active(2) is null,
        "no proven workable session stays unavailable");
    var replacement=policy.Find(3)!.Id;
    CheckRebind(policy.Rebind([(2,otherApp,SourceWorkability.Workable),(3,app,SourceWorkability.Workable),(4,app,SourceWorkability.Inert)],true)
        &&policy.ManualId==replacement&&replacement!=prior&&policy.Active(2)?.Id==replacement&&policy.ManualAppId==app&&policy.ManualRebound,
        "one proven workable exact app rebinds to a new opaque ID");
    CheckRebind(policy.Pick(null)&&policy.ManualAppId is null&&!policy.ManualRebound&&policy.Active(2)?.Id==policy.Find(2)?.Id,
        "explicit Auto clears anchor and rebind mode");
    prior=Start(null);policy.Observe([(3,"Яндекс Музыка")]);
    CheckRebind(!policy.Rebind([(3,app,SourceWorkability.Workable)],true)&&policy.ManualId==prior,
        "no prior exact app anchor means no rebind");
    Start();policy.Clear();policy.Observe([(3,"Яндекс Музыка")]);
    CheckRebind(!policy.Rebind([(3,app,SourceWorkability.Workable)],true)&&policy.ManualAppId is null&&!policy.ManualRebound,
        "bridge restart clears memory-only pin");
    Console.WriteLine($"{rebindingChecks} manual source rebind checks passed.");
    return;
}

if(args is ["--presentation"]){
    int presentationChecks=0;
    void Verify(bool pass,string message){if(!pass)throw new Exception(message);Console.WriteLine("PASS "+message);presentationChecks++;}
    using var socket=new TcpListener(IPAddress.Loopback,0);socket.Start();int portFixture=((IPEndPoint)socket.LocalEndpoint).Port;socket.Stop();
    using var leaf=RemoteServer.CreateCertificate(IPAddress.Loopback);
    string credential=RemoteServer.Token(32);
    var hashed=Convert.ToHexString(SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(credential)));
    var presentationProvider=new PresentationFixture();
    await using var isolated=new RemoteServer(new(IPAddress.Loopback,8,"presentation-test"),portFixture,leaf,new Fake(),new Pair("fixture",hashed),
        _=>Task.FromResult(false),_=>Task.CompletedTask,presentationProvider:presentationProvider);
    await isolated.Start();
    using var wire=new HttpClient(new HttpClientHandler{UseProxy=false,ServerCertificateCustomValidationCallback=(_,seen,_,_)=>seen is not null&&
        RemoteServer.Pin(seen)==RemoteServer.Pin(leaf)}){BaseAddress=new Uri($"https://127.0.0.1:{portFixture}"),Timeout=TimeSpan.FromSeconds(7)};
    async Task<HttpResponseMessage> Request(string route,object? body=null,bool authed=true,string? nonceValue=null){
        using var req=new HttpRequestMessage(body is null?HttpMethod.Get:HttpMethod.Post,route);
        if(authed){
            req.Headers.Add("Authorization","Bearer "+credential);
            req.Headers.Add("X-Ruve-Nonce",nonceValue??Guid.NewGuid().ToString("N"));
            req.Headers.Add("X-Ruve-Time",DateTimeOffset.UtcNow.ToUnixTimeSeconds().ToString());
        }
        if(body is string json)req.Content=new StringContent(json,System.Text.Encoding.UTF8,"application/json");
        else if(body is not null)req.Content=JsonContent.Create(body);
        return await wire.SendAsync(req);
    }
    async Task<int> CodeFor(string route,object? body=null,bool auth=true,string? nonceValue=null){
        using var result=await Request(route,body,auth,nonceValue);return (int)result.StatusCode;
    }
    async Task<JsonElement> Body(string route="/presentation",object? body=null){
        using var result=await Request(route,body);result.EnsureSuccessStatusCode();
        using var d=JsonDocument.Parse(await result.Content.ReadAsByteArrayAsync());return d.RootElement.Clone();
    }
    bool Phase(JsonElement doc,string phase)=>doc.GetProperty("status").GetString()==phase;
    Verify(await CodeFor("/presentation",auth:false)==401&&await CodeFor("/presentation",new {action="next",token=new string('a',64)},false)==401,
        "paired authentication required for read and mutation");
    Verify(await CodeFor("/presentation?file=local.pptx")==403&&await CodeFor("/presentation/file")==404,"no path, file or query accepted");
    var prior=await Body("/state");
    Verify(prior.GetProperty("presentationSupported").GetBoolean()&&!prior.GetProperty("presentationEnabled").GetBoolean()&&
        Phase(await Body(),"disabled")&&presentationProvider.Probes==0,"default off does not inspect provider");
    var settingsSnapshot=isolated.PermissionSnapshot();
    Verify(settingsSnapshot.Paired&&!settingsSnapshot.Presentation&&!settingsSnapshot.Wallpaper&&
        !isolated.ApplyPermissions(settingsSnapshot.Revision+1,true,false),"native settings default-off and invalid revision refusal");
    Verify(isolated.ApplyPermissions(settingsSnapshot.Revision,true,false)&&(await Body("/state")).GetProperty("presentationEnabled").GetBoolean()&&
        (await Body("/phone",new PhoneReport(null))).GetProperty("state").GetProperty("presentationEnabled").GetBoolean(),"explicit Windows opt-in advertised in both states");
    using(var response=await Request("/presentation")){
        Verify(response.Headers.CacheControl is {NoStore:true,Private:true},"snapshot private and uncacheable");
    }
    Verify(Phase(await Body(),"unavailable"),"enabled but no foreground presentation");
    presentationProvider.Now=new("unsupported","libreoffice");
    var lo=await Body();
    Verify(Phase(lo,"unsupported")&&lo.GetProperty("token").ValueKind==JsonValueKind.Null,"unsupported provider has no command token");
    presentationProvider.Now=new("ready","powerpoint","fixture-secret-internal-window",false,true);
    var p=await Body();
    string oldToken=p.GetProperty("token").GetString()!;
    Verify(Phase(p,"ready")&&oldToken.Length==64&&p.GetProperty("canNext").GetBoolean()&&!p.GetProperty("canPrevious").GetBoolean()&&
        !p.GetRawText().Contains("fixture-secret-internal-window")&&p.GetProperty("position").ValueKind==JsonValueKind.Null,
        "ready snapshot exposes opaque lease and real caps but not deck/window/guessed position");
    Verify(await CodeFor("/presentation",new {action="previous",token=oldToken})==409&&presentationProvider.Moves==0,"no first-slide wrap");
    Verify(await CodeFor("/presentation",new {action="esc",token=oldToken})==400&&
        await CodeFor("/presentation",new {action="next",token=oldToken,key="Space"})==400&&
        await CodeFor("/presentation",$@"{{""action"":""next"",""action"":""previous"",""token"":""{oldToken}""}}")==400,
        "mutation allowlist rejects arbitrary input, unknown fields and duplicate keys");
    string nonceValue=Guid.NewGuid().ToString("N");
    Verify(await CodeFor("/presentation",new {action="next",token=oldToken},nonceValue:nonceValue)==200&&presentationProvider.Moves==1&&
        await CodeFor("/presentation",new {action="next",token=oldToken},nonceValue:nonceValue)==409&&presentationProvider.Moves==1,
        "verified move succeeds once with signed nonce");
    presentationProvider.Now=new("ready","powerpoint","different-foreground-window",true,false);
    Verify(await CodeFor("/presentation",new {action="next",token=oldToken})==409&&presentationProvider.Moves==1,
        "provider denies old token after focus or window change even before another GET");
    p=await Body();
    string changeToken=p.GetProperty("token").GetString()!;
    Verify(changeToken!=oldToken&&await CodeFor("/presentation",new {action="next",token=changeToken})==409,
        "new window rotates token; last slide cannot terminate show");
    presentationProvider.Revoke=()=>isolated.EnablePresentation(false);
    Verify(await CodeFor("/presentation",new {action="previous",token=changeToken})==409&&presentationProvider.Moves==1,
        "local consent revoked just before mutation fails closed");
    Verify(Phase(await Body(),"disabled")&&isolated.EnablePresentation(true),"disabled state returns without usable token");
    presentationProvider.Revoke=null;
    string reopenedToken=(await Body()).GetProperty("token").GetString()!;
    Verify(reopenedToken!=changeToken,"re-enabling rotates token even for same fullscreen window");
    await isolated.Forget();
    Verify(!isolated.PresentationEnabled&&!isolated.EnablePresentation(true)&&!isolated.ApplyPermissions(settingsSnapshot.Revision,true,false)&&
        await CodeFor("/presentation")==401,"forget invalidates settings snapshot and immediately revokes presentation access");
    Console.WriteLine($"{presentationChecks} presentation HTTPS checks passed.");
    return;
}

if(args is ["--impress-window"]){
    int counted=0;
    void CheckImpress(bool verified,string label){if(!verified)throw new Exception(label);counted++;Console.WriteLine("PASS "+label);}
    const string exactClass="SALTMPSUBFRAME";
    bool Eligible(string title,string kind=exactClass,bool signed=true,bool root=true,bool active=true,
        bool full=true,bool captionless=true,bool clean=true)=>ImpressWindowPolicy.Slideshow(signed,root,active,full,captionless,clean,kind,title);
    CheckImpress(Eligible("Presenting: Untitled 1")&&Eligible("Демонстрируется: Без имени 1"),"upstream English/Russian fullscreen captions");
    CheckImpress(!Eligible("Console: Deck")&&!Eligible("Консоль: Доклад"),"Presenter Console is never a show target");
    CheckImpress(!Eligible("Presenting: deck — LibreOffice Impress")&&!Eligible("Презентация: Без имени 1"),"editor suffix and unverified locale fail closed");
    CheckImpress(!Eligible("Presenting: Untitled 1","SALFRAME")&&!Eligible("Presenting: Untitled 1","SysShadow"),"editor frame and companion shadow refused");
    CheckImpress(!Eligible("Presenting: Deck",signed:false)&&!Eligible("Presenting: Deck",root:false)&&!Eligible("Presenting: Deck",active:false),
        "wrong signer or non-root/non-foreground rejected");
    CheckImpress(!Eligible("Presenting: Deck",full:false)&&!Eligible("Presenting: Deck",captionless:false)&&!Eligible("Presenting: Deck",clean:false),
        "wrong monitor bounds, caption, menu/dialog/caret rejected");
    CheckImpress(!Eligible("Presenting:    ")&&!Eligible(" Presenting: Deck")&&!Eligible("Presenting: Deck"+(char)10+"Spoof"),"normal prefix with nonempty, one-line body only");
    CheckImpress(ImpressWindowPolicy.Key("previous")==0x21&&ImpressWindowPolicy.Key("next")==0x22&&ImpressWindowPolicy.Key("escape")==0&&
        ImpressWindowPolicy.Key("Ctrl+PageDown")==0,"only exact PageUp/PageDown mapping");
    var grant=new ImpressDispatchLease<(int hwnd,int pid,long born)>();
    var original=(hwnd:27,pid:10,born:1234L);
    var known=grant.Observe(original,100);
    CheckImpress(known is not null&&grant.Observe(original,200)==known,"same active show stable unconsumed lease");
    CheckImpress(!grant.Consume(known!,original with{hwnd=37},0x22,201)&&!grant.Consume(known!,original with{born=4567L},0x22,201),
        "focus/window change and recycled PID/birth cannot consume original lease");
    CheckImpress(!grant.Consume(known!,original,0xff,202)&&grant.Consume(known!,original,0x22,205)&&!grant.Consume(known!,original,0x22,206),
        "one-use lease accepts only directional input");
    var shortly=grant.Observe(original,220)!;
    CheckImpress(!grant.Consume(shortly,original,0x21,300)&&grant.Consume(shortly,original,0x21,555),
        "at most one dispatch per 350ms despite new poll");
    string fresh=grant.Observe(original,900)!;
    CheckImpress(!grant.Consume(fresh,original,0x21,4900)&&grant.Observe(original,4900)!=fresh,"expired lease cannot dispatch");
    string now=grant.Observe(original,4901)!;
    CheckImpress(grant.Observe(null,4902) is null&&!grant.Consume(now,original,0x21,4903),"an unavailable/focus-lost poll revokes token");
    Console.WriteLine($"{counted} native Impress policy checks passed without visible windows.");
    return;
}

if(args is ["--transfer"]){
    int transferChecks=0;
    void VerifyTransfer(bool pass,string label){if(!pass)throw new Exception(label);transferChecks++;Console.WriteLine("PASS "+label);}
    using var listenerTransfer=new TcpListener(IPAddress.Loopback,0);listenerTransfer.Start();
    int transferPort=((IPEndPoint)listenerTransfer.LocalEndpoint).Port;listenerTransfer.Stop();
    using var leaf=RemoteServer.CreateCertificate(IPAddress.Loopback);
    string secret=RemoteServer.Token(32);
    var digest=Convert.ToHexString(SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(secret)));
    await using var isolated=new RemoteServer(new(IPAddress.Loopback,8,"transfer-test"),transferPort,leaf,new Fake(),new Pair("fixture",digest),
        _=>Task.FromResult(false),_=>Task.CompletedTask);
    await isolated.Start();
    var hub=isolated.Transfer;
    using var wire=new HttpClient(new HttpClientHandler{UseProxy=false,ServerCertificateCustomValidationCallback=(_,seen,_,_)=>seen is not null&&
        RemoteServer.Pin(seen)==RemoteServer.Pin(leaf)}){BaseAddress=new Uri($"https://127.0.0.1:{transferPort}"),Timeout=TimeSpan.FromSeconds(7)};
    async Task<HttpResponseMessage> SendTransfer(string path,object? body=null,bool auth=true,bool post=false){
        using var req=new HttpRequestMessage(body is null&&!post?HttpMethod.Get:HttpMethod.Post,path);
        if(auth){
            req.Headers.Add("Authorization","Bearer "+secret);
            req.Headers.Add("X-Ruve-Nonce",Guid.NewGuid().ToString("N"));
            req.Headers.Add("X-Ruve-Time",DateTimeOffset.UtcNow.ToUnixTimeSeconds().ToString());
        }
        if(body is byte[] bytes){
            req.Content=new ByteArrayContent(bytes);
            req.Content.Headers.ContentType=new System.Net.Http.Headers.MediaTypeHeaderValue("application/octet-stream");
        }else if(body is HttpContent content)req.Content=content;
        else if(body is not null)req.Content=JsonContent.Create(body);
        return await wire.SendAsync(req);
    }
    async Task<int> StatusTransfer(string route,object? body=null,bool auth=true,bool post=false){using var response=await SendTransfer(route,body,auth,post);return (int)response.StatusCode;}
    async Task<JsonElement> JsonTransfer(string route,object? body=null){
        using var response=await SendTransfer(route,body);response.EnsureSuccessStatusCode();
        using var parsed=JsonDocument.Parse(await response.Content.ReadAsByteArrayAsync());return parsed.RootElement.Clone();
    }
    string SumTransfer(byte[] bytes)=>Convert.ToHexString(SHA256.HashData(bytes)).ToLowerInvariant();
    const string hello="Временный тестовый текст";
    var permissions=isolated.PermissionSnapshot();
    var defaultState=await JsonTransfer("/state");
    VerifyTransfer(!defaultState.GetProperty("clipboardEnabled").GetBoolean()&&!defaultState.GetProperty("filesEnabled").GetBoolean()&&
        defaultState.GetProperty("fileMaxBytes").GetInt64()==64*1024*1024,"both permissions default off and advertised route limit");
    VerifyTransfer(await StatusTransfer("/clipboard",auth:false)==401&&await StatusTransfer("/files",auth:false)==401&&
        await StatusTransfer("/files/offer",new{name="x.txt",size=1,sha256=new string('a',64)},false)==401,
        "unpaired transfers refused before inspection");
    VerifyTransfer(await StatusTransfer("/clipboard")==404&&await StatusTransfer("/clipboard",new{text=hello})==409&&
        await StatusTransfer("/files")==409,"disabled transfer has no side effect");
    VerifyTransfer(isolated.ApplyPermissions(permissions.Revision,false,false,true,true)&&hub.ClipboardEnabled&&hub.FilesEnabled,"independent native-local permission activation");
    var phoneStatus=await JsonTransfer("/phone",new PhoneReport(null));
    VerifyTransfer(phoneStatus.GetProperty("state").GetProperty("filesEnabled").GetBoolean(),"wrapped phone status advertises permissions");
    VerifyTransfer(await StatusTransfer("/clipboard",new{text=hello})==200&&hub.PendingText()?.Text==hello&&
        await StatusTransfer("/clipboard",new{text="cannot replace pending"})==409,"incoming text queues only; no overwrite while waiting");
    var pending=hub.PendingText()!;
    string? received=null;
    VerifyTransfer(!hub.ApplyText(Guid.NewGuid().ToString("N"),s=>received=s)&&received is null&&
        hub.ApplyText(pending.Id,s=>received=s)&&received==hello&&hub.PendingText() is null,
        "only Windows explicit Apply writes and consumes the text");
    VerifyTransfer(hub.OfferText(hub.ClipboardEpoch,hello),"Windows explicitly offers a clipboard snapshot");
    using(var sent=await SendTransfer("/clipboard")){
        var body=JsonDocument.Parse(await sent.Content.ReadAsByteArrayAsync()).RootElement;
        VerifyTransfer(sent.Headers.CacheControl is {NoStore:true,Private:true}&&body.GetProperty("text").GetString()==hello&&
            PeerTransfer.ValidId(body.GetProperty("id").GetString()),"text response is private and gives opaque one-use ID");
    }
    VerifyTransfer(await StatusTransfer("/clipboard")==404&&await StatusTransfer("/clipboard",new{text=new string('Я',17_000)})==400,
        "clipboard is read-once and bounded by real UTF-8 bytes");
    var echo=new byte[]{1,2,3,4,5};string sha=SumTransfer(echo);
    foreach(var bad in new[]{"../outside","hidden\\path","CON.txt","LPT².pdf","bad.txt:ADS","report. ",".hidden"})
        VerifyTransfer(await StatusTransfer("/files/offer",new{name=bad,size=echo.Length,sha256=sha})==400,"unsafe incoming filename rejected");
    VerifyTransfer(await StatusTransfer("/files/offer",new{name="test.txt",size=hub.FileMaxBytes+1,sha256=sha})==400&&
        await StatusTransfer("/files/offer?url=host",new{name="test.txt",size=1,sha256=sha})==403,"max size and strict path/query");
    var standard=await JsonTransfer("/files/offer",new{name="чистый тест.txt",size=echo.Length,sha256=sha});
    string item=standard.GetProperty("id").GetString()!;
    VerifyTransfer(standard.GetProperty("status").GetString()=="waiting"&&
        (await JsonTransfer("/files")).GetProperty("incoming").GetProperty("id").GetString()==item&&
        await StatusTransfer("/files/upload/"+item,echo)==409,"upload blocked before Windows destination consent");
    var brokenSink=new FakeTransferSink();
    VerifyTransfer(hub.Accept(item,brokenSink)&&(await JsonTransfer("/files")).GetProperty("incoming").GetProperty("status").GetString()=="accepted","locally accepted destination");
    VerifyTransfer(await StatusTransfer("/files/upload/"+item,new byte[]{1,2})==400&&!brokenSink.Committed,"wrong content length rejected before file writes");
    VerifyTransfer(await StatusTransfer("/files/upload/"+item,new byte[]{1,2,3,4,6})==422&&brokenSink.Disposed&&!brokenSink.Committed,
        "integrity mismatch cleans staging without publishing");
    var retry=await JsonTransfer("/files/offer",new{name="data.bin",size=echo.Length,sha256=sha});
    string fresh=retry.GetProperty("id").GetString()!;
    var matched=new FakeTransferSink();
    VerifyTransfer(hub.Accept(fresh,matched)&&await StatusTransfer("/files/upload/"+fresh,echo)==200&&matched.Committed&&
        matched.Buffer.ToArray().SequenceEqual(echo)&&(await JsonTransfer("/files")).GetProperty("incoming").GetProperty("status").GetString()=="completed",
        "verified bytes published exactly once; incoming status confirmed");
    VerifyTransfer(await StatusTransfer("/files/upload/"+fresh,echo)==409,"same upload lease cannot replay");
    VerifyTransfer(hub.OfferFile(hub.FileEpoch,"safe.bin",echo.Length,sha,new MemoryStream(echo.ToArray())),"Windows offers only an explicit staged snapshot");
    string outgoing=(await JsonTransfer("/files")).GetProperty("outgoing").GetProperty("id").GetString()!;
    using(var downloaded=await SendTransfer("/files/download/"+outgoing)){
        VerifyTransfer(downloaded.Headers.CacheControl is {NoStore:true,Private:true}&&downloaded.Content.Headers.ContentLength==echo.Length&&
            downloaded.Headers.GetValues("X-Ruve-SHA256").Single()==sha&&(await downloaded.Content.ReadAsByteArrayAsync()).SequenceEqual(echo),
            "bounded authenticated streaming with SHA-256 and length");
    }
    VerifyTransfer(await StatusTransfer("/files/download/"+outgoing)==409,"download consumes the one-use offer");
    var stop=await JsonTransfer("/files/offer",new{name="cancel.txt",size=0,sha256=SumTransfer([])});
    string stopId=stop.GetProperty("id").GetString()!;
    VerifyTransfer(await StatusTransfer("/files/cancel/"+stopId,new{path="forbidden"})==400&&
        await StatusTransfer("/files/cancel/"+stopId,new{})==200&&(await JsonTransfer("/files")).GetProperty("incoming").ValueKind==JsonValueKind.Null,
        "exact cancellable empty body and no leftover offer");
    var ownerEpoch=hub.ClipboardEpoch;
    isolated.ApplyPermissions(permissions.Revision,false,false,false,false);
    isolated.ApplyPermissions(permissions.Revision,false,false,true,true);
    VerifyTransfer(!hub.OfferText(ownerEpoch,hello),"stale local approval cannot share to a changed permission generation");
    await isolated.Forget();
    VerifyTransfer(!hub.ClipboardEnabled&&!hub.FilesEnabled&&await StatusTransfer("/files")==401,"forget revokes both shared data and future access");
    Console.WriteLine($"{transferChecks} paired transfer HTTPS checks passed.");
    return;
}

if(args is ["--transfer-cancel"]){
    static string Sha(byte[] bytes)=>Convert.ToHexString(SHA256.HashData(bytes)).ToLowerInvariant();
    static void AssertStop(bool pass,string test){if(!pass)throw new Exception(test);Console.WriteLine("PASS "+test);}
    using var route=new PeerTransfer(PeerTransfer.BluetoothFileLimit);
    route.SetPermissions(true,true);
    AssertStop(route.FileMaxBytes==4194304&&route.Incoming("valid.bin",4194305,Sha([])) is null,"Bluetooth lower cap without changing relay");
    var bytes=new byte[]{5,3,2,4};
    var f=route.Incoming("valid.bin",bytes.Length,Sha(bytes))!;
    var destination=new FakeTransferSink();
    if(!route.Accept(f.Id,destination))throw new Exception("fixture accept");
    using var pending=new BlockedTransfer();
    var push=route.Upload(f.Id,bytes.Length,pending,CancellationToken.None);
    await pending.Entered.Task.WaitAsync(TimeSpan.FromSeconds(4));
    route.SetPermissions(false,false);
    AssertStop(await push==409&&destination.Disposed&&!destination.Committed&&route.Snapshot().Incoming is null,"revocation cancels in-flight upload and clears temporary sink");
    route.SetPermissions(true,true);
    var staged=new MemoryStream(bytes);
    if(!route.OfferFile(route.FileEpoch,"valid.bin",bytes.Length,Sha(bytes),staged))throw new Exception("fixture offer");
    string id=route.Snapshot().Outgoing!.Id;
    var wait=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
    var pull=route.Download(id,async (_,_,token)=>{wait.TrySetResult();await Task.Delay(Timeout.Infinite,token);},CancellationToken.None);
    await wait.Task.WaitAsync(TimeSpan.FromSeconds(4));
    AssertStop(!await route.Download(id,(_,_,_)=>Task.CompletedTask,CancellationToken.None),"parallel download cannot acquire same source");
    if(!route.Cancel(id))throw new Exception("fixture cancel");
    bool stopped=false;try{await pull;}catch(OperationCanceledException){stopped=true;}
    AssertStop(stopped&&!staged.CanRead&&route.Snapshot().Outgoing is null,"explicit or revoked download cancels and disposes immutable snapshot");
    var fakeTime=new OffsetClock();
    using var aging=new PeerTransfer(PeerTransfer.NetworkFileLimit,fakeTime);
    aging.SetPermissions(true,true);
    aging.OfferText(aging.ClipboardEpoch,"ephemeral");
    var agingOffer=aging.Incoming("timed.bin",0,Sha([]))!;
    fakeTime.Offset=TimeSpan.FromMinutes(3);
    AssertStop(aging.TakeText() is null&&aging.Snapshot().Incoming is null&&!aging.Cancel(agingOffer.Id),"expired offer and text cannot be retrieved");
    Console.WriteLine("5 transfer revocation, route and lease fixtures passed.");
    return;
}

var listener=new TcpListener(IPAddress.Loopback,0); listener.Start();
var port=((IPEndPoint)listener.LocalEndpoint).Port;listener.Stop();
using var cert=RemoteServer.CreateCertificate(IPAddress.Loopback);
Pair? saved=null;
bool allow=false,delay=false;
var clock=new OffsetClock();
var fake=new Fake();
var monitorSource=new MonitorSourceFixture();
await using var server=new RemoteServer(new(IPAddress.Loopback,8,"test"),port,cert,fake,null,
    _=>delay?new TaskCompletionSource<bool>().Task:Task.FromResult(allow),p=>{saved=p;return Task.CompletedTask;},clock,TimeSpan.FromMilliseconds(120),monitorSource:monitorSource);
await server.Start();
using var c=Client(RemoteServer.Pin(cert));
var initialPfx=cert.Export(System.Security.Cryptography.X509Certificates.X509ContentType.Pfx);
using var reopened=RemoteServer.LoadServerCertificate(initialPfx);
CryptographicOperations.ZeroMemory(initialPfx);
int count=0;
void Check(bool x,string title){if(!x)throw new Exception(title);Console.WriteLine("PASS "+title);count++;}
HttpClient Client(string pin)=>new(new HttpClientHandler{UseProxy=false,AllowAutoRedirect=false,
    ServerCertificateCustomValidationCallback=(r,c,_,_)=>c is not null&&r.RequestUri!.Host=="127.0.0.1"&&
        RemoteServer.Pin(c)==pin&&c.NotAfter>DateTime.Now&&c.NotBefore<DateTime.Now}){BaseAddress=new Uri($"https://127.0.0.1:{port}"),Timeout=TimeSpan.FromSeconds(5)};
string PairCode(){
    string raw=server.NewPairCode()[4..].Replace('-','+').Replace('_','/');
    raw=raw.PadRight((raw.Length+3)/4*4,'=');
    return JsonDocument.Parse(Convert.FromBase64String(raw)).RootElement.GetProperty("code").GetString()!;
}
Check(RemoteServer.Pin(cert)==RemoteServer.Pin(reopened)&&reopened.HasPrivateKey&&reopened.MatchesHostname("127.0.0.1",false,false),
    "existing PFX reload preserves pin, address and private-key access");
string? token=null;
async Task<HttpResponseMessage> Auth(string path,HttpMethod method,object? body=null,string? nonce=null,string? origin=null,long? stamp=null){
    using var req=new HttpRequestMessage(method,path);
    req.Headers.Add("Authorization","Bearer "+token);
    req.Headers.Add("X-Ruve-Nonce",nonce??Guid.NewGuid().ToString("N"));
    req.Headers.Add("X-Ruve-Time",(stamp??DateTimeOffset.UtcNow.ToUnixTimeSeconds()).ToString());
    if(origin is not null)req.Headers.Add("Origin",origin);
    if(body is not null)req.Content=JsonContent.Create(body);
    return await c.SendAsync(req);
}
async Task<int> Code(Task<HttpResponseMessage> t){using var r=await t;return (int)r.StatusCode;}
using(var probe=await c.GetAsync("/probe")){
    var j=JsonDocument.Parse(await probe.Content.ReadAsByteArrayAsync()).RootElement;
    Check(probe.IsSuccessStatusCode&&j.GetProperty("protocol").GetInt32()==2&&j.GetProperty("time").GetInt64()>1_500_000_000L&&j.EnumerateObject().Count()==2,
       "pinned transport preflight, no media or pairing status");
}
Check(await Code(c.GetAsync("/state"))==401,"unauthenticated state refused");
Check(await Code(c.GetAsync("/artwork/"+fake.Image!.Id))==401,"unpaired cover art refused");
Check(await Code(c.PostAsJsonAsync("/find-phone/report",new{run=new string('a',32),battery=80,charging=false,ringing=false,audible=false}))==401,"unpaired find phone report refused");
Check(await Code(c.GetAsync("/monitor"))==401,"unpaired monitor not accessible");
Check(await Code(c.GetAsync("/sftp"))==401,"unpaired SFTP capability not disclosed");
Check(await Code(c.PostAsJsonAsync("/action",new {action="display-off"}))==401 && fake.Calls.Count==0,"unpaired action has no effect");
Check(await Code(c.PostAsJsonAsync("/pair",new{code=new string('x',32),label="Denied"}))==403,"pairing unavailable before Windows opens window");
string first=PairCode();
using(var declined=await c.PostAsJsonAsync("/pair",new{code=first,label="Denied"})){
    Check((int)declined.StatusCode==403&&(await declined.Content.ReadAsStringAsync()).Contains("declined"),"explicit rejection distinguished from unavailable code");
}
Check(await Code(c.PostAsJsonAsync("/pair",new{code=first,label="Denied"}))==403,"pair code single use");
string expired=PairCode();
clock.Offset=TimeSpan.FromMinutes(3);
using(var r=await c.PostAsJsonAsync("/pair",new{code=expired,label="Expired"})){
    Check((int)r.StatusCode==410&&(await r.Content.ReadAsStringAsync()).Contains("code_expired"),"expired code detected");
}
clock.Offset=TimeSpan.Zero;
string overdue=PairCode();
delay=true;
using(var r=await c.PostAsJsonAsync("/pair",new{code=overdue,label="No confirmation"})){
    Check((int)r.StatusCode==408&&(await r.Content.ReadAsStringAsync()).Contains("confirmation_timeout"),"confirmation timeout diagnosed");
}
delay=false;allow=true;
string second=PairCode();
using(var r=await c.PostAsJsonAsync("/pair",new{code=second,label="My Android"})){
    Check(r.IsSuccessStatusCode,"approved pairing returns credential");
    using var j=JsonDocument.Parse(await r.Content.ReadAsByteArrayAsync());
    token=j.RootElement.GetProperty("token").GetString();
}
Check(saved?.Label=="My Android" && saved.Hash!=token && saved.Hash.Length==64,"only credential digest persisted");
using(var r=await Auth("/state",HttpMethod.Get)){
    var state=await r.Content.ReadFromJsonAsync<MediaState>();
    Check(r.IsSuccessStatusCode&&state?.Title=="First"&&state.ArtworkId==fake.Image!.Id,"paired state metadata with cover id");
}
const string noticePath="/phone-notices/report";
string noticeRun=new('c',32);
var noticeBeat=new{run=noticeRun,app=(string?)null};
var noticeEvent=new{run=noticeRun,app="Synthetic Messenger"};
Check(await Code(c.PostAsJsonAsync(noticePath,noticeBeat))==401,"notice reports require the paired credential");
server.WatchPhoneNotices(true);
using(var response=await Auth(noticePath,HttpMethod.Post,noticeBeat)){
    var body=await response.Content.ReadFromJsonAsync<JsonElement>();
    Check(response.IsSuccessStatusCode&&!body.GetProperty("watch").GetBoolean()&&!server.PhoneNoticeSnapshot().Fresh,"OS source alone never opts Windows in");
}
long noticeRevision=server.PermissionSnapshot().Revision;
Check(server.ApplyPermissions(noticeRevision,false,false,phoneNoticesEnabled:true),"local Windows notice opt-in");
Check(await Code(Auth(noticePath,HttpMethod.Post,new{run=noticeRun,app="Synthetic Messenger",body="canary"}))==400,"reject content-bearing notice schema");
Check(await Code(Auth(noticePath,HttpMethod.Post,noticeEvent))==200&&!server.PhoneNoticeSnapshot().Fresh,"notice grant requires fresh empty visit first");
Check(await Code(Auth(noticePath,HttpMethod.Post,noticeBeat))==200&&server.PhoneNoticeSnapshot().Fresh,"watch requires paired live heartbeat");
Check(await Code(Auth(noticePath,HttpMethod.Post,noticeEvent))==200&&server.PhoneNoticeSnapshot().App=="Synthetic Messenger","show only current synthetic app label");
Check(await Code(Auth(noticePath,HttpMethod.Post,new{run=new string('e',32),app=(string?)null}))==200&&server.PhoneNoticeSnapshot().App=="Synthetic Messenger","other visit cannot replace fresh session");
server.WatchPhoneNotices(false);
Check(await Code(Auth(noticePath,HttpMethod.Post,noticeEvent))==200&&server.PhoneNoticeSnapshot().App is null,"background Windows pane clears retained notice and drops reports");
server.WatchPhoneNotices(true);
Check(await Code(Auth(noticePath,HttpMethod.Post,noticeBeat))==200&&server.PhoneNoticeSnapshot().Fresh,"new foreground pane can watch again");
clock.MonotonicOffset=TimeSpan.FromSeconds(5);
Check(!server.PhoneNoticeSnapshot().Fresh,"offline notice session expires");
clock.MonotonicOffset=TimeSpan.Zero;
server.WatchPhoneNotices(false);
server.ApplyPermissions(noticeRevision,false,false,phoneNoticesEnabled:false);
string findRun=new('d',32);
var findReport=new{run=findRun,battery=84,charging=true,ringing=false,audible=true};
using(var find=await Auth("/find-phone/report",HttpMethod.Post,findReport)){
    var body=await find.Content.ReadFromJsonAsync<JsonElement>();
    Check(find.IsSuccessStatusCode&&body.EnumerateObject().Count()==1&&!body.GetProperty("enabled").GetBoolean()&&server.FindPhoneSnapshot().LastSeen is null,"paired find phone is opt-out by default");
}
var findRev=server.PermissionSnapshot().Revision;
Check(server.ApplyPermissions(findRev,false,false,findPhoneEnabled:true),"local grants find phone");
Check(await Code(Auth("/find-phone/report",HttpMethod.Post,new{run=findRun,battery=84,charging=true,ringing=false,audible=false,action="find-phone"}))==400,"find phone report has no remote action field");
Check(await Code(Auth("/find-phone/report",HttpMethod.Post,new{run=findRun,battery=-1,charging=true,ringing=false,audible=false}))==400,"find phone bounds charge");
Check(await Code(Auth("/find-phone/report",HttpMethod.Post,new{run=findRun,battery=50,charging=true,ringing=false,audible="true"}))==400,"find phone rejects nonboolean audible flag");
var findNonce=Guid.NewGuid().ToString("N");
Check(await Code(Auth("/find-phone/report",HttpMethod.Post,findReport,findNonce))==200&&server.FindPhoneSnapshot().Battery==84,"fresh authenticated report exposes battery only to local panel");
Check(await Code(Auth("/find-phone/report",HttpMethod.Post,findReport,findNonce))==409,"find phone replay refused");
Check(server.QueueFindPhone(true,findRun),"local user queues exact currently shown phone run");
using(var find=await Auth("/find-phone/report",HttpMethod.Post,findReport)){
    var body=await find.Content.ReadFromJsonAsync<JsonElement>();
    var command=body.GetProperty("command");
    Check(body.GetProperty("enabled").GetBoolean()&&command.GetProperty("action").GetString()=="find-phone"&&command.GetProperty("run").GetString()==findRun&&
        MediaSource.ValidId(command.GetProperty("id").GetString())&&find.Headers.CacheControl?.NoStore==true,"exact find phone command wire and private cache policy");
}
using(var find=await Auth("/find-phone/report",HttpMethod.Post,findReport)){
    var body=await find.Content.ReadFromJsonAsync<JsonElement>();
    Check(!body.TryGetProperty("command",out _),"command sent at most once");
}
Check(await Code(Auth("/find-phone/report",HttpMethod.Get))==405,"find phone report only POST no status read route");
Check(await Code(Auth("/find-phone/report?accept=1",HttpMethod.Post,findReport))==403,"find phone rejects query");
Check(server.ApplyPermissions(findRev,false,false)&&server.FindPhoneSnapshot().LastSeen is null,"find phone off clears report");
using(var monitor=await Auth("/monitor",HttpMethod.Get)){
    var data=await monitor.Content.ReadFromJsonAsync<JsonElement>();
    Check(monitor.IsSuccessStatusCode&&data.EnumerateObject().Count()==1&&!data.GetProperty("enabled").GetBoolean()&&monitorSource.Calls==0,
        "monitor consent off, no hidden collection");
}
var monitorRev=server.PermissionSnapshot().Revision;
Check(server.ApplyPermissions(monitorRev,false,false,monitorEnabled:true),"local monitor consent");
using(var monitor=await Auth("/monitor",HttpMethod.Get)){
    var data=await monitor.Content.ReadFromJsonAsync<JsonElement>();
    Check(monitor.IsSuccessStatusCode&&data.GetProperty("ramUsedBytes").GetInt64()==600&&data.EnumerateObject().Count()==11&&
        monitor.Headers.CacheControl?.Private==true&&monitor.Headers.CacheControl?.NoStore==true&&
        !data.TryGetProperty("path",out _),"only aggregate monitor capability / exact public JSON non-cacheable");
}
Check(await Code(Auth("/monitor",HttpMethod.Post,new{enabled=false}))==405&&server.PermissionSnapshot().MonitorEnabled,
    "peer cannot change monitor permission");
Check(await Code(Auth("/monitor?scope=applications",HttpMethod.Get))==403,"monitor query rejects broader scope");
server.ApplyPermissions(monitorRev,false,false,monitorEnabled:false);
using(var monitor=await Auth("/monitor",HttpMethod.Get)){
    var data=await monitor.Content.ReadFromJsonAsync<JsonElement>();
    Check(data.EnumerateObject().Count()==1&&!data.GetProperty("enabled").GetBoolean(),"monitor revocation invalidates previously cached state");
}
using(var sftp=await Auth("/sftp",HttpMethod.Get)){
    var capability=await sftp.Content.ReadFromJsonAsync<JsonElement>();
    Check(sftp.IsSuccessStatusCode&&!capability.GetProperty("enabled").GetBoolean()&&sftp.Headers.CacheControl?.NoStore==true,
        "paired loopback SFTP capability disabled and private");
}
Check(await Code(Auth("/sftp/request",HttpMethod.Post,new{publicKey="synthetic"}))==403,"SFTP request rejects loopback transport");
Check(await Code(Auth("/sftp/lease",HttpMethod.Post,new{requestId=new string('a',32)}))==403,"SFTP lease rejects loopback transport");
Check(await Code(Auth("/sftp/revoke",HttpMethod.Post,new{}))==403,"SFTP revoke rejects loopback transport");
Check(await Code(Auth("/sftp?token=untrusted",HttpMethod.Get))==403,"SFTP never accepts query tokens");
string old=fake.Image!.Id;
using(var r=await Auth("/artwork/"+old,HttpMethod.Get)){
    Check(r.IsSuccessStatusCode&&r.Content.Headers.ContentType?.MediaType=="image/jpeg"&&
          (await r.Content.ReadAsByteArrayAsync()).SequenceEqual(fake.Image.Jpeg),"authenticated cover fetch");
}
fake.Change("Second",[255,216,0,32,255,217]);
Check(await Code(Auth("/artwork/"+old,HttpMethod.Get))==404,"old cover not disclosed after track switches");
Check(await Code(Auth("/artwork/"+fake.Image!.Id,HttpMethod.Get))==200,"new cover delivered");
fake.Change("Third",null);
using(var r=await Auth("/state",HttpMethod.Get)){
    var state=await r.Content.ReadFromJsonAsync<MediaState>();
    Check(state?.Title=="Third"&&state.ArtworkId is null,"missing artwork not replaced by stale artwork");
}
Check(await Code(Auth("/action",HttpMethod.Post,new{action="volume",value=101}))==400&&fake.Calls.Count==0,"volume bounds");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="shell",value=1}))==400&&fake.Calls.Count==0,"unknown commands rejected");
var nonce=Guid.NewGuid().ToString("N");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="volume",value=70},nonce))==200&&fake.Calls.Count==1,"valid action applied");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="volume",value=70},nonce))==409&&fake.Calls.Count==1,"replayed action rejected");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="next"},stamp:1))==401,"expired request rejected");
foreach(var a in new[]{"play-pause","next","previous","display-off"})
   Check(await Code(Auth("/action",HttpMethod.Post,new{action=a}))==200,"fake action "+a);
Check(await Code(Auth("/action",HttpMethod.Post,new{action="mute",value=1}))==200,"fake mute");
Check(await Code(Auth("/state",HttpMethod.Get,origin:"https://elsewhere.invalid"))==403,"foreign browser origin refused");
using(var bad=Client(new string('0',64))){
    bool refused=false;try{await bad.GetAsync("/state");}catch(HttpRequestException){refused=true;}
    Check(refused,"wrong certificate pin refused");
}
var current=fake.Track;
Check(await Code(Auth("/action",HttpMethod.Post,new{action="seek",value=10}))==400,"seek requires track binding");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="seek",value=-10,track=current}))==400,"negative seek rejected");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="seek",value=1000,track=current}))==200,"supported seek");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="pause",track=current}))==200,"explicit pause");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="stop"}))==400,"stop requires a track");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="stop",track=current}))==200,"explicit stop");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="pause",track=current}))==200,"pause after stop");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="previous",track=current}))==200,"bound previous");
using(var state=await Auth("/state",HttpMethod.Get)){
 var m=await state.Content.ReadFromJsonAsync<MediaState>();
 Check(m?.Playback=="Paused"&&m.PositionMs==1000,"confirmed state after seek and pause");
}
fake.Playback="Playing"; fake.Muted=true;
using(var state=await Auth("/state",HttpMethod.Get)){
 var m=await state.Content.ReadFromJsonAsync<MediaState>();
 Check(m?.Playback=="Playing"&&m.Muted==true,"external playback and mute reflected");
}
fake.Change("Fourth",null);
Check(await Code(Auth("/action",HttpMethod.Post,new{action="seek",value=1500,track=current}))==409,"stale seek rejected after track changes");
Check(await Code(Auth("/action",HttpMethod.Post,new{action="next",track=current}))==409,"stale next rejected after track changes");
fake.SeekEnabled=false;
Check(await Code(Auth("/action",HttpMethod.Post,new{action="seek",value=500,track=fake.Track}))==409,"unsupported seek refused");
var mediaSession=Guid.NewGuid().ToString("D");
var wrongSession=Guid.NewGuid().ToString("D");
var phoneState=new {session=mediaSession,title="Phone song",artist="Phone artist",playback="Playing",actions=10};
Check(await Code(c.PostAsJsonAsync("/phone",new{state=phoneState}))==401,"unpaired phone report blocked");
Check(await Code(Auth("/phone",HttpMethod.Post,new{state=new{session=mediaSession,title="Phone",playback="Playing",actions=128}}))==400,
    "unknown reverse control flag rejected");
using(var published=await Auth("/phone",HttpMethod.Post,new{state=phoneState})){
    var body=JsonDocument.Parse(await published.Content.ReadAsByteArrayAsync()).RootElement;
    Check(published.IsSuccessStatusCode&&body.TryGetProperty("state",out _)&&body.GetProperty("command").ValueKind==JsonValueKind.Null&&
          server.Phone.Get()?.Title=="Phone song","paired phone publishes metadata and also receives PC state");
}
Check(!server.Phone.Queue(mediaSession,"shell")&&!server.Phone.Queue(wrongSession,"next")&&
      server.Phone.Queue(mediaSession,"next")&&!server.Phone.Queue(mediaSession,"pause"),"reverse queue accepts only one supported action for current session");
using(var delivery=await Auth("/phone",HttpMethod.Post,new{state=phoneState})){
    var body=JsonDocument.Parse(await delivery.Content.ReadAsByteArrayAsync()).RootElement;
    Check(body.GetProperty("command").GetProperty("action").GetString()=="next","phone retrieves queued command via pinned TLS");
}
using(var repeated=await Auth("/phone",HttpMethod.Post,new{state=phoneState})){
    var body=JsonDocument.Parse(await repeated.Content.ReadAsByteArrayAsync()).RootElement;
    Check(body.GetProperty("command").ValueKind==JsonValueKind.Null,"reverse command delivered once");
}
Check(await Code(Auth("/phone",HttpMethod.Post,new{state=(object?)null}))==200&&server.Phone.Get()==null,"opt-out clears phone state");
Check(server.Phone.Snapshot().Availability==PhoneAvailability.Awaiting,"legacy null report remains neutral");
Check(await Code(c.PostAsJsonAsync("/phone",new{state=(object?)null,sharing=true}))==401&&server.Phone.Snapshot().Availability==PhoneAvailability.Awaiting,"anonymous heartbeat cannot set presence");
Check(await Code(Auth("/phone",HttpMethod.Post,new{state=(object?)null,sharing=true}))==200&&server.Phone.Snapshot().Availability==PhoneAvailability.Empty&&!server.Phone.Queue(mediaSession,"next"),"authenticated heartbeat confirms no media and disables commands");
Check(await Code(Auth("/phone",HttpMethod.Post,new{state=(object?)null,sharing="yes"}))==400&&server.Phone.Snapshot().Availability==PhoneAvailability.Empty,"nonboolean presence rejected");
Check(await Code(Auth("/phone",HttpMethod.Post,new{state=phoneState,sharing=false}))==400&&server.Phone.Snapshot().Availability==PhoneAvailability.Empty,"conflicting disabled and active report rejected");
Check(await Code(Auth("/phone",HttpMethod.Post,new{state=(object?)null,sharing=false}))==200&&server.Phone.Snapshot().Availability==PhoneAvailability.Disabled,"explicit stop is distinguishable");
Check(await Code(Auth("/phone",HttpMethod.Post,new{state=phoneState}))==200&&server.Phone.Snapshot().Availability==PhoneAvailability.Active,"legacy active report remains compatible");
var dashboardClock=new OffsetClock();
var dashboardRelay=new PhoneRelay(dashboardClock);
Check(dashboardRelay.Snapshot().Availability==PhoneAvailability.Awaiting,"new relay awaits a report");
dashboardRelay.Exchange(null,true);
Check(dashboardRelay.Snapshot().Availability==PhoneAvailability.Empty,"fresh report without session");
dashboardClock.Offset=TimeSpan.FromSeconds(4.1);
Check(dashboardRelay.Snapshot().Availability==PhoneAvailability.Expired,"no fresh report after four seconds");
dashboardRelay.Clear();
Check(dashboardRelay.Snapshot().Availability==PhoneAvailability.Awaiting,"revocation clears reported presence");
var phoneClock=new OffsetClock();
var leaseServer=new PhoneRelay(phoneClock);
var fixturePhone=new PhoneState(mediaSession,"Phone",null,"Playing",8);
leaseServer.Exchange(fixturePhone);leaseServer.Queue(mediaSession,"next");
Check(leaseServer.Exchange(fixturePhone with{Session=wrongSession})==null,"reverse action rejected after session switch");
leaseServer.Exchange(fixturePhone);leaseServer.Queue(mediaSession,"next");phoneClock.Offset=TimeSpan.FromSeconds(3.2);
Check(leaseServer.Exchange(fixturePhone)==null,"stale reverse action expires");
phoneClock.Offset=TimeSpan.FromSeconds(8);
Check(leaseServer.Get()==null&&!leaseServer.Queue(mediaSession,"next"),"offline phone session expires");
await server.Forget();
Check(saved is null&&await Code(Auth("/state",HttpMethod.Get))==401,"immediate revocation");
Check(new ListenChoice(IPAddress.Parse("192.168.1.2"),24,"test").Allows(IPAddress.Parse("192.168.1.20")) &&
     !new ListenChoice(IPAddress.Parse("192.168.1.2"),24,"test").Allows(IPAddress.Parse("192.168.2.20")),"LAN source subnet");
Check(new ListenChoice(IPAddress.Parse("100.90.1.2"),10,"Tailscale",true).Allows(IPAddress.Parse("100.100.2.20")) &&
     !new ListenChoice(IPAddress.Parse("100.90.1.2"),10,"Tailscale",true).Allows(IPAddress.Parse("192.168.2.20")),"Tailscale address scope");
if(args.Contains("--routes")){
    var tail=ListenChoice.Choices().FirstOrDefault(n=>n.Tailnet);
    if(tail is null)Console.WriteLine("SKIP local Tailscale adapter unavailable");
    else{
        using var ring=new TcpListener(tail.Address,0);ring.Start();
        var tailPort=((IPEndPoint)ring.LocalEndpoint).Port;ring.Stop();
        using var identity=RemoteServer.CreateCertificate(tail.Address);
        await using var bound=new RemoteServer(tail,tailPort,identity,new Fake(),null,_=>Task.FromResult(false),_=>Task.CompletedTask);
        await bound.Start();
        using var h=new HttpClient(new HttpClientHandler{UseProxy=false,ServerCertificateCustomValidationCallback=(_,leaf,_,_)=>leaf is not null&&
            RemoteServer.Pin(leaf)==RemoteServer.Pin(identity)&&leaf.MatchesHostname(tail.Address.ToString(),false,false)});
        Check((int)(await h.GetAsync($"https://{tail.Address}:{tailPort}/probe")).StatusCode==200,"real IPv4 Tailscale adapter accepts pinned TLS probe");
        Check((int)(await h.GetAsync($"https://{tail.Address}:{tailPort}/state")).StatusCode==401,"Tailscale still requires peer authorization");
    }
    using var ringBt=new TcpListener(IPAddress.Loopback,0);ringBt.Start();
    var btPort=((IPEndPoint)ringBt.LocalEndpoint).Port;ringBt.Stop();
    using var btCert=RemoteServer.CreateCertificate(IPAddress.Loopback);
    await using var bt=new RemoteServer(new(IPAddress.Loopback,8,"Bluetooth",false,true),btPort,btCert,new Fake(),null,_=>Task.FromResult(false),_=>Task.CompletedTask);
    await bt.Start();
    using var pinned=new HttpClient(new HttpClientHandler{UseProxy=false,ServerCertificateCustomValidationCallback=(_,leaf,_,_)=>leaf is not null&&
       RemoteServer.Pin(leaf)==RemoteServer.Pin(btCert)&&leaf.MatchesHostname("127.0.0.1",false,false)});
    using var probeBt=new HttpRequestMessage(HttpMethod.Get,$"https://127.0.0.1:{btPort}/probe");
    probeBt.Headers.Host="127.0.0.1:32109";
    Check((int)(await pinned.SendAsync(probeBt)).StatusCode==200,"Bluetooth bridge permits the client loopback port while preserving TLS");
    using var wrongHost=new HttpRequestMessage(HttpMethod.Get,$"https://127.0.0.1:{btPort}/probe");
    wrongHost.Headers.Host="localhost:32109";
    Check((int)(await pinned.SendAsync(wrongHost)).StatusCode==403,"Bluetooth bridge rejects a wrong Host");
}
Console.WriteLine($"{count} checks passed.");
if(Environment.GetEnvironmentVariable("RUVE_QR_FIXTURE") is string fixture){
    var body=JsonSerializer.SerializeToUtf8Bytes(new {host="192.168.42.20",port=47761,pin=RemoteServer.Pin(cert),code=new string('D',32),scope="lan",prefix=24,exp=1_996_000_000L});
    string text="RM1."+Convert.ToBase64String(body).TrimEnd('=').Replace('+','-').Replace('/','_');
    using var data=QRCodeGenerator.GenerateQrCode(text,QRCodeGenerator.ECCLevel.M);
    using var image=new PngByteQRCode(data);
    File.WriteAllBytes(fixture,image.GetGraphic(7));
}
sealed class OffsetClock:TimeProvider{
    public TimeSpan Offset;
    public TimeSpan MonotonicOffset;
    public override long GetTimestamp()=>base.GetTimestamp()+(long)(MonotonicOffset.TotalSeconds*TimestampFrequency);
    public override DateTimeOffset GetUtcNow()=>DateTimeOffset.UtcNow+Offset;
}
sealed class Fake:IMedia{
    public List<string> Calls {get;}=[];
    string title="First";
    public Artwork? Image {get;private set;}=Wrap([255,216,0,16,255,217]);
    public string Track=>Convert.ToHexString(SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(title)));
    public string Playback="Playing";
    public bool Muted,SeekEnabled=true;
    int position;
    public Task<MediaState> Read()=>Task.FromResult(new MediaState(32,Muted,title,"Fixture",Playback,Image?.Id,Track,position,5000,0,SeekEnabled?5000:null,true,true,Playback=="Playing"?1:0));
    public Task<bool> ApplyGuarded(ActionRequest b){
      if(b.Track!=Track)return Task.FromResult(false);
      if(b.Action=="seek"&&b.Value is >=0 and <=5000&&SeekEnabled){position=b.Value.Value;return Task.FromResult(true);}
      if(b.Action=="pause"){Playback="Paused";return Task.FromResult(true);}
      if(b.Action=="stop"){Playback="Stopped";return Task.FromResult(true);}
      if(b.Action is "previous" or "next")return Task.FromResult(true);
      return Task.FromResult(false);
    }
    public Task<bool> Apply(string a,int? v){Calls.Add(a);return Task.FromResult(true);}
    public Artwork? CurrentArtwork()=>Image;
    public void Change(string t,byte[]? j){title=t;Image=j is null?null:Wrap(j);}
    static Artwork Wrap(byte[] bytes)=>new(Convert.ToHexString(SHA256.HashData(bytes)),bytes);
}

sealed class FakeWallpaper:IWallpaperSource{
    public int Reads,Clears;
    public byte[]? Data=[255,216,255,217];
    public TaskCompletionSource<Artwork?>? Wait;
    public TaskCompletionSource Entered=new(TaskCreationOptions.RunContinuationsAsynchronously);
    public Task<Artwork?> Read(){
        Reads++;
        if(Wait is not null){Entered.TrySetResult();return Wait.Task;}
        return Task.FromResult(Data is null?null:new Artwork(Convert.ToHexString(SHA256.HashData(Data)),Data));
    }
    public void Clear()=>Clears++;
}

sealed class SourceFake:IMedia{
    readonly SessionSourceRegistry<int> registry=new();
    bool present=true,shuffle=false;
    int repeat;
    int replacement=2;
    public void LoseManual()=>present=false;
    public void AddNew(){present=true;replacement++;}
    MediaSource[] Observe()=>registry.Observe(present?[(1,"Browser"),(replacement,"Player")]:[(1,"Browser")]);
    string Track(MediaSource row)=>Convert.ToHexString(SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(row.Id)));
    public Task<MediaState> Read(){
        var rows=Observe();
        if(registry.Active(1) is null&&present)registry.Rebind([(1,"browser",SourceWorkability.Workable),
            (replacement,"player",SourceWorkability.Workable)],true);
        var row=registry.Active(1);
        return Task.FromResult(new MediaState(30,false,row?.Label,null,row is null?"Unavailable":"Playing",Track:row is null?null:Track(row),
            SourceId:row?.Id,Sources:rows,SourceMode:registry.ManualId is null?"auto":"manual",SelectedSourceId:registry.ManualId,
            DefaultAudioEndpoint:"Fixture headphones",CanShuffle:row is not null,Shuffle:row is null?null:shuffle,CanRepeat:row is not null,Repeat:row is null?null:repeat));
    }
    public Task<bool> SelectSource(string? id){Observe();
        return Task.FromResult(registry.Pick(id,registry.Find(1)?.Id==id?"browser":"player"));
    }
    public Task ResetSource(){registry.Clear();return Task.CompletedTask;}
    public Task<bool> Apply(string action,int? value)=>Task.FromResult(action=="volume"||!registry.ManualRebound&&action=="next");
    public Task<bool> ApplyGuarded(ActionRequest request){
        Observe();
        var current=registry.Active(1);
        if(current is null||request.SourceId!=current.Id||request.Track!=Track(current))return Task.FromResult(false);
        if(request.Action=="shuffle")shuffle=request.Value==1;
        else if(request.Action=="repeat")repeat=request.Value!.Value;
        return Task.FromResult(true);
    }
    public Artwork? CurrentArtwork()=>null;
}

sealed class PresentationFixture:IPresentationProvider{
    public bool Supported=>true;
    public PresentationProbe Now=new("unavailable");
    public int Probes,Moves;
    public Action? Revoke;
    public PresentationProbe Probe(){Probes++;return Now;}
    public bool TryMove(string identity,string action,Func<bool> permit){
        if(Now.Identity!=identity||Now.Status!="ready"||!(action=="next"?Now.CanNext:Now.CanPrevious))return false;
        Revoke?.Invoke();
        if(!permit())return false;
        Moves++;return true;
    }
}

sealed class FakeTransferSink:IFileSink
{
    public readonly MemoryStream Buffer=new();
    public bool Committed,Disposed;
    public Stream Open()=>Buffer;
    public void Commit()=>Committed=true;
    public void Dispose(){Disposed=true;Buffer.Dispose();}
}

sealed class BlockedTransfer:Stream {
    public TaskCompletionSource Entered=new(TaskCreationOptions.RunContinuationsAsynchronously);
    public override async ValueTask<int> ReadAsync(Memory<byte> buffer,CancellationToken stop=default){
        Entered.TrySetResult();await Task.Delay(Timeout.Infinite,stop);return 0;
    }
    public override bool CanRead=>true;
    public override bool CanSeek=>false;
    public override bool CanWrite=>false;
    public override long Length=>throw new NotSupportedException();
    public override long Position{get=>throw new NotSupportedException();set=>throw new NotSupportedException();}
    public override void Flush()=>throw new NotSupportedException();
    public override int Read(byte[] buffer,int offset,int count)=>throw new NotSupportedException();
    public override long Seek(long offset,SeekOrigin origin)=>throw new NotSupportedException();
    public override void SetLength(long value)=>throw new NotSupportedException();
    public override void Write(byte[] buffer,int offset,int count)=>throw new NotSupportedException();
}
