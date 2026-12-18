using System.Buffers.Binary;
using System.Net;
using System.Net.Http.Json;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Ruve.Media;

static class ContactsFixtures
{
    static void Check(bool valid,string name){if(!valid)throw new Exception(name);Console.WriteLine("PASS CONTACTS "+name);}
    public static async Task Run(){
        var clock=new Clock(); var contacts=new ContactBroker(clock);
        var one=IPAddress.Parse("100.78.4.18");var other=IPAddress.Parse("100.78.4.19");
        string nonce=new('a',32);
        Check(contacts.Open(1,one,nonce).Status=="disabled", "phone opt-in off by default");
        contacts.Enable(true);
        Check(contacts.Open(1,one,nonce).Status=="pending"&&contacts.Open(1,other,nonce).Status=="busy","pending exact peer scope");
        Check(contacts.Approve(nonce,false)&&contacts.Open(1,one,nonce).Status=="denied","local decline cannot be replayed");
        nonce=new('b',32);contacts.Open(1,one,nonce);contacts.Approve(nonce,true);
        var lease=contacts.Open(1,one,nonce);
        Check(lease is {Status:"ready",TtlMs:60000,LeaseId:not null}&&!contacts.Poll(2,one,lease.LeaseId).Accepted,"lease at most one minute and exact pair");
        Check(!contacts.Poll(1,other,lease.LeaseId!).Accepted,"lease rejects different route source");
        Check((await contacts.Submit("x")).Status=="invalid"&&(await contacts.Submit("111")).Status=="invalid","reject sparse and digit-only query");
        var request=contacts.Submit("Мар Тест");
        Check((await contacts.Submit("Мар")).Status=="busy","only one query across consumers");
        var poll=contacts.Poll(1,one,lease.LeaseId!);
        Check(poll.Query is {Query:"Мар Тест",TtlMs:8000}&&contacts.Poll(1,one,lease.LeaseId!).Query is null,"query is delivered once only");
        var id=poll.Query!.RequestId;
        Check(!contacts.Answer(1,one,lease.LeaseId!,id,[new("Другой Человек","••12")])&&
              !contacts.Answer(1,one,lease.LeaseId!,id,[new("Мария Тестова","123456")])&&
              !contacts.Answer(1,one,lease.LeaseId!,id,[new("Мария Тестова9","••42")]),"only approved prefix match and masked number");
        Check(contacts.Answer(1,one,lease.LeaseId!,id,[new("Мария Тестова","••42")])&&(await request).Status=="ok","approved matching row reaches caller");
        clock.Add(2);
        request=contacts.Submit("Мар");
        contacts.Revoke();
        Check((await request).Status=="unavailable"&&!contacts.Poll(1,one,lease.LeaseId!).Accepted,"local revocation cancels outstanding search");
        Check(contacts.Open(1,one,lease.LeaseId!).Status=="pending","new nonce pending");
        clock.Add(31);
        Check(!contacts.Approve(lease.LeaseId!,true)&&contacts.Open(1,one,lease.LeaseId!).Status=="denied","pending expires and remains retired");
        const long now=1234000;
        byte[] wire=JsonSerializer.SerializeToUtf8Bytes(new {v=1,id=nonce,kind="contacts.search",query="Мар",issuedAtUnixMs=now});
        Check(ContactPipeProtocol.Parse(wire,now)?.Query=="Мар"&&ContactPipeProtocol.Parse(wire,now+11_000)==null,"pipe exact key schema/expiry");
        Check(ContactPipeProtocol.Parse(Encoding.UTF8.GetBytes(Encoding.UTF8.GetString(wire).TrimEnd('}')+",\"mask\":null}"),now)==null,
            "pipe never accepts contacts/mask input");
        using var shortFrame=new MemoryStream(new byte[]{1,2,3,4});
        Check(await ContactPipeProtocol.ReadFrame(shortFrame,default) is null,"pipe reject oversized frame before allocation");
        var bytes=ContactPipeProtocol.Reply(nonce,new("ok",[new("Мария Тестова","••42")]));
        using var projected=JsonDocument.Parse(bytes.AsMemory(4));
        var ipcRow=projected.RootElement.GetProperty("rows")[0];
        Check(BinaryPrimitives.ReadInt32LittleEndian(bytes)==bytes.Length-4&&ipcRow.GetProperty("maskedPhone").GetString()=="••42"&&!ipcRow.TryGetProperty("mask",out _),
            "pipe framed response only maskedPhone, not phone wire mask");
        await SnapshotFixture();
        await WireFixture();
    }
    static async Task SnapshotFixture(){
        var clock=new Clock();var broker=new ContactBroker(clock);
        var peer=IPAddress.Loopback;var other=IPAddress.IPv6Loopback;
        broker.Enable(true);
        string Start(){
            string n=Guid.NewGuid().ToString("N");
            Check(broker.Open(1,peer,n,true).Status=="pending"&&broker.State().SnapshotMode
                 &&!broker.Approve(n,true)&&broker.Approve(n,true,true),"snapshot approval explicitly distinguishes whole address book");
            return broker.Open(1,peer,n,true).LeaseId!;
        }
        const string q="Fixture Example";
        var lease=Start();
        clock.Add(19);
        Check(!broker.Sync(1,other,lease,0,true,[new(q,null)])
             &&!broker.Sync(2,peer,lease,0,true,[new(q,null)]),"snapshot same revision, peer, lease scope");
        Check(broker.Sync(1,peer,lease,0,false,[new(q,"••42")]),"first snapshot chunk after preparation delay");
        Check(!broker.Sync(1,peer,lease,0,true,[new(q,null)])&&!broker.Sync(1,peer,lease,3,true,[new(q,null)]),
            "snapshot replay and reordered offsets ignored");
        Check((await broker.Submit(q)).Status=="unavailable","uncommitted data invisible");
        Check(broker.Sync(1,peer,lease,1,true,[new("Fixture Examples",null)])&&broker.State().SnapshotCount==2,
            "commit single full snapshot, names without numbers accepted");
        Check((await broker.Submit(q)).Contacts?.Length==2&&!broker.Sync(1,peer,lease,2,true,[]),
            "committed snapshot serves local bounded search; immutable");
        clock.Add(5);Check(broker.Poll(1,peer,lease).Accepted,"lease heartbeat can be renewed by same peer");
        clock.Add(6);Check((await broker.Submit(q)).Status=="unavailable"&&broker.State().SnapshotCount is null,
            "disconnected phone heartbeat expires and clears snapshot");
        lease=Start();clock.Add(20);
        Check(!broker.Sync(1,peer,lease,0,true,[]),"first snapshot preparation expires");
        lease=Start();
        Check(broker.Sync(1,peer,lease,0,true,[])&&broker.State().SnapshotCount==0
            &&(await broker.Submit(q)).Contacts?.Length==0,"empty book can be committed exactly once");
        broker.Close(1,peer,lease,null);
        Check(broker.State().SnapshotCount is null&&(await broker.Submit(q)).Status=="unavailable","close clears snapshot");
        lease=Start();
        for(int offset=0;offset<4900;offset+=100)
            if(!broker.Sync(1,peer,lease,offset,false,Enumerable.Repeat(new ContactRow(q,null),100).ToArray()))
                throw new Exception("fixture staging rejected");
        Check(!broker.Sync(1,peer,lease,4900,false,Enumerable.Repeat(new ContactRow(q,null),100).ToArray())
            &&broker.State().SnapshotCount is null&&!(broker.Poll(1,peer,lease).Accepted),"over-bound aggregate rejected as whole");
        lease=Start();
        Check(!broker.Sync(1,peer,lease,0,true,[new(q,"1234567")])&&broker.State().SnapshotCount is null,
            "raw phone numbers never accepted");
        lease=Start();broker.Sync(1,peer,lease,0,true,[new(q,null)]);broker.Enable(false);
        Check((await broker.Submit(q)).Status=="disabled"&&broker.State().SnapshotCount is null,"permission withdrawal clears snapshot");
        lease="";broker.Enable(true);lease=Start();broker.Sync(1,peer,lease,0,true,[new(q,null)]);broker.Revoke();
        Check((await broker.Submit(q)).Status=="unavailable"&&broker.State().SnapshotCount is null,"revocation clears even committed snapshot");
    }
    static async Task WireFixture(){
        using var listener=new TcpListener(IPAddress.Loopback,0);listener.Start();
        int port=((IPEndPoint)listener.LocalEndpoint).Port;listener.Stop();
        using var cert=RemoteServer.CreateCertificate(IPAddress.Loopback);
        string token=RemoteServer.Token(32);
        var pair=new Pair("Synthetic",Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(token))));
        await using var server=new RemoteServer(new(IPAddress.Loopback,8,"fixture"),port,cert,new Fake(),pair,_=>Task.FromResult(false),_=>Task.CompletedTask);
        await server.Start();
        using var client=new HttpClient(new HttpClientHandler{UseProxy=false,
            ServerCertificateCustomValidationCallback=(_,c,_,_)=>c is not null&&RemoteServer.Pin(c)==RemoteServer.Pin(cert)})
            {BaseAddress=new Uri($"https://127.0.0.1:{port}")};
        Task<HttpResponseMessage> Post(string route,object body,bool auth=true){
            var message=new HttpRequestMessage(HttpMethod.Post,"/contacts/"+route){Content=JsonContent.Create(body)};
            if(auth){message.Headers.Add("Authorization","Bearer "+token);message.Headers.Add("X-Ruve-Nonce",Guid.NewGuid().ToString("N"));
                message.Headers.Add("X-Ruve-Time",DateTimeOffset.UtcNow.ToUnixTimeSeconds().ToString());}
            return Send(message);
        }
        async Task<HttpResponseMessage> Send(HttpRequestMessage message){using(message)return await client.SendAsync(message);}
        async Task<int> Code(Task<HttpResponseMessage> message){using var r=await message;return (int)r.StatusCode;}
        async Task<JsonElement> Json(Task<HttpResponseMessage> message){
            using var reply=await message;reply.EnsureSuccessStatusCode();
            return await reply.Content.ReadFromJsonAsync<JsonElement>();
        }
        string nonce=Guid.NewGuid().ToString("N");
        var open=new {v=1,nonce};
        Check(await Code(Post("open",open,false))==401,"real pinned HTTP auth required");
        Check((await Json(Post("open",open))).GetProperty("status").GetString()=="disabled","v1 disabled exact");
        var p=server.PermissionSnapshot();
        Check(server.ApplyPermissions(p.Revision,false,false,contactsEnabled:true),"real owner permission");
        Check((await Json(Post("open",open))).GetProperty("status").GetString()=="pending","default v1 request pending");
        Check((await Json(Post("close",new {v=1,nonce}))).GetProperty("closed").GetBoolean()&&
            (await Json(Post("open",open))).GetProperty("status").GetString()=="denied","v1 pending cancel nonce");
        nonce=Guid.NewGuid().ToString("N");open=new {v=1,nonce};
        await Json(Post("open",open));Check(server.Contacts.Approve(nonce,true),"local approval exact nonce");
        var legacyReady=await Json(Post("open",open));
        Check(legacyReady.EnumerateObject().Count()==4&&!legacyReady.TryGetProperty("syncV",out _),"older strict JSON client still sees exactly four ready fields");
        var lease=legacyReady.GetProperty("leaseId").GetString();
        Check((await Json(Post("poll",new {v=1,leaseId=lease}))).GetProperty("query").ValueKind==JsonValueKind.Null,"v1 null idle result");
        var waiting=server.Contacts.Submit("Мария Тест");
        var request=(await Json(Post("poll",new {v=1,leaseId=lease}))).GetProperty("query").GetProperty("requestId").GetString();
        Check(await Code(Post("answer",new{v=1,leaseId=lease,requestId=request,rows=new[]{new {name="Мария Тестова",maskedPhone="••42"}}}))==400,
            "v1 phone answer refuses IPC field name");
        string? external=Environment.GetEnvironmentVariable("RUVE_CONTACTS_SYNTHETIC_ROWS");
        JsonElement approved=JsonSerializer.SerializeToElement(new[]{new {name="Мария Тестова",mask="••42"}});
        if(!string.IsNullOrEmpty(external)){
            var full=Path.GetFullPath(external);
            var tmp=Path.GetFullPath(Path.GetTempPath());
            if(!full.StartsWith(tmp,StringComparison.OrdinalIgnoreCase)||new FileInfo(full).Length>8192)throw new IOException("Only short temp fixture accepted");
            using var fixture=JsonDocument.Parse(File.ReadAllBytes(full));
            approved=fixture.RootElement.Clone();
        }
        var accepted=await Json(Post("answer",new {v=1,leaseId=lease,requestId=request,rows=approved}));
        var answer=await waiting;
        Check(accepted.GetProperty("accepted").GetBoolean()&&answer is {Status:"ok",Contacts:[{Name:"Мария Тестова",Mask:"••42"}]},"v1 approved masked fixture only");
        Check((await Json(Post("close",new {v=1,leaseId=lease}))).GetProperty("closed").GetBoolean()&&
            await Code(Post("poll",new {v=1,leaseId=lease}))==409,"v1 close expires lease");
        Check((await Json(Post("open",open))).GetProperty("status").GetString()=="denied","closed legacy grant remains retired");
        string syn=Guid.NewGuid().ToString("N");
        var syncOpen=new {v=1,nonce=syn,syncV=1};
        Check((await Json(Post("open",syncOpen))).GetProperty("status").GetString()=="pending","snapshot HTTP negotiation pending");
        Check(server.Contacts.Approve(syn,true,true),"local snapshot HTTP approval");
        var rd=await Json(Post("open",syncOpen));
        Check(rd.EnumerateObject().Count()==5&&rd.GetProperty("syncV").GetInt32()==1,"snapshot capability only on request");
        var syncedLease=rd.GetProperty("leaseId").GetString();
        var snapshot=new {v=1,leaseId=syncedLease,offset=0,last=true,rows=new[]{new {name="Fixture Example",mask=(string?)null}}};
        Check(await Code(Post("sync",snapshot,false))==401,"snapshot HTTP requires paired caller");
        Check(await Code(Post("sync",new {v=1,leaseId=syncedLease,offset=0,last=true,rows=new[]{new {name="Fixture Example",mask=(string?)null,id=1}}}))==400,
            "snapshot HTTP rejects all extra fields");
        Check((await Json(Post("sync",snapshot))).GetProperty("accepted").GetBoolean()
         &&(await server.Contacts.Submit("Fixture")).Contacts?.Length==1,"snapshot real pinned TLS accepted and locally searchable");
        Check(await Code(Post("sync",snapshot))==409,"snapshot HTTP rejects replay");
        await server.Forget();
        Check(await Code(Post("open",open))==401,"pair revoke withdraws contacts authorization");
    }
    sealed class Clock:TimeProvider{
        long ticks;
        public override long GetTimestamp()=>ticks;
        public override long TimestampFrequency=>TimeSpan.TicksPerSecond;
        public void Add(int seconds)=>ticks+=seconds*TimeSpan.TicksPerSecond;
    }
}

