using System.Reflection;
using Ruve.Media;

internal static class Program
{
    static void RunWallpaperFixtures(){
        // Synthetic paths only. Reuse the production encoder and path validation; no COM wallpaper read.
        string fixture=Path.Combine(Path.GetTempPath(),"RuveWallpaperFixture-"+Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(fixture);
        try{
            string first=Path.Combine(fixture,"demo.jpg");
            var tag=System.Text.Encoding.ASCII.GetBytes("Exif\0\0PRIVATE_METADATA_FIXTURE");
            using(var pattern=new Bitmap(1550,1050)){
                using var g=Graphics.FromImage(pattern);
                using var shades=new System.Drawing.Drawing2D.LinearGradientBrush(new Rectangle(0,0,1550,1050),Color.Blue,Color.Orange,22);
                g.FillRectangle(shades,0,0,1550,1050);
                using var jpeg=new MemoryStream();
                pattern.Save(jpeg,System.Drawing.Imaging.ImageFormat.Jpeg);
                var clean=jpeg.ToArray();
                using var tagged=File.Create(first);
                tagged.Write(clean.AsSpan(0,2));
                tagged.Write(new byte[]{255,225,0,(byte)(tag.Length+2)});
                tagged.Write(tag);
                tagged.Write(clean.AsSpan(2));
            }
            int calls=0;
            var src=new DesktopWallpaper(()=>{calls++;return first;});
            var data=src.Read().GetAwaiter().GetResult()??throw new Exception("synthetic render absent");
            if(data.Jpeg.Length<32||data.Jpeg.Length>RemoteServer.WallpaperMaxBytes)throw new Exception("JPEG payload bound");
            using var raw=new MemoryStream(data.Jpeg);
            using var img=Image.FromStream(raw);
            if(Math.Max(img.Width,img.Height)!=720||img.RawFormat.Guid!=System.Drawing.Imaging.ImageFormat.Jpeg.Guid||
                img.PropertyIdList.Contains(0x010E)||data.Jpeg.AsSpan().IndexOf(tag)>=0||Math.Abs(img.Width/(double)img.Height-1550d/1050)>0.01)
                throw new Exception("JPEG profile");
            if(src.Read().GetAwaiter().GetResult()?.Id!=data.Id||calls!=1)throw new Exception("cached");
            src.Clear();
            if(src.Read().GetAwaiter().GetResult()?.Id!=data.Id||calls!=2)throw new Exception("cache revocation");
            File.WriteAllText(first,"not an image");
            src.Clear();
            if(src.Read().GetAwaiter().GetResult() is not null)throw new Exception("invalid signature");
            using(var tooBig=File.OpenWrite(first))tooBig.SetLength(41*1024*1024);
            src.Clear();
            if(src.Read().GetAwaiter().GetResult() is not null)throw new Exception("input cap");
            foreach(string path in new[]{@"\\localhost\share\some.jpg",@"C:\some.jpg:ADS",@"file:///not-a-file",@"C:\..\Windows\demo.png"})
                if(new DesktopWallpaper(()=>path).Read().GetAwaiter().GetResult() is not null)throw new Exception("remote or ambiguous path");
            Console.WriteLine("Synthetic wallpaper encoding, metadata stripping, bounds, cache and path checks passed.");
        }finally{Directory.Delete(fixture,true);}
    }
    static void VerifyPowerPointAdapter()
    {
        var type=Assembly.Load("RuveMedia").GetType("Ruve.Media.PowerPointRemote",true)!;
        var provider=(IPresentationProvider)Activator.CreateInstance(type)!;
        var diagnostics=new System.Collections.Concurrent.ConcurrentQueue<string>();
        type.GetProperty("FixtureDiagnostic",BindingFlags.Instance|BindingFlags.NonPublic)!.SetValue(provider,(Action<string>)diagnostics.Enqueue);
        var app=new PresentationAccess(provider);
        if(!provider.Supported||!app.Enable(true))throw new Exception("PowerPoint not recognized as installed");
        PresentationSnapshot Read()=>app.Read(CancellationToken.None).GetAwaiter().GetResult();
        bool Move(string action,string token)=>app.Move(action,token,CancellationToken.None).GetAwaiter().GetResult();
        var one=Read();
        for(int i=0;i<8&&one.Status!="ready";i++){Thread.Sleep(200);one=Read();}
        if(one is not { Status:"ready",Provider:"powerpoint",CanPrevious:false,CanNext:true,Token:not null })
            throw new Exception($"No exact trusted foreground fullscreen PowerPoint show: {one.Status}, previous={one.CanPrevious}, next={one.CanNext}, {string.Join("/",diagnostics.Distinct())}");
        if(Move("previous",one.Token)||!Move("next",one.Token))throw new Exception("First slide guard or Next failed");
        var two=Read();
        if(two.Token!=one.Token||!two.CanPrevious||!two.CanNext||!Move("next",two.Token!))throw new Exception("Middle slide navigation failed");
        var three=Read();
        if(three.Token!=one.Token||three.CanNext||!three.CanPrevious||Move("next",three.Token!))throw new Exception("Last slide guard failed");
        if(Read().Status!="ready"||!Move("previous",three.Token!))throw new Exception("Show ended or back navigation failed");
        var back=Read();
        app.Enable(false);
        if(back.Token!=one.Token||!back.CanPrevious||!back.CanNext||Move("next",one.Token))throw new Exception("Return or revocation failed");
        Console.WriteLine("PASS PowerPoint native fullscreen next/previous, first/last safety, stable same-show token, local revocation");
    }
    static void VerifyBridgeSettings(){
        var type=Assembly.Load("RuveMedia").GetType("Ruve.Media.BridgeSettingsDialog",true)!;
        Form Create(BridgePermissions permissions)=>(Form)Activator.CreateInstance(type,permissions,false)!;
        CheckBox Control(Form form,string name)=>(CheckBox)form.Controls.Find(name,true).Single();
        using var blank=Create(new(0,false,false,false,false));
        if(blank.Visible||new[]{"PresentationPermission","WallpaperPermission","ClipboardPermission","FilePermission"}
           .Any(k=>Control(blank,k).Checked||Control(blank,k).Enabled))throw new Exception("unpaired defaults");
        using var paired=Create(new(12,true,true,false,false));
        if(paired.Visible||!Control(paired,"PresentationPermission").Enabled||!Control(paired,"WallpaperPermission").Enabled||
           Control(paired,"PresentationPermission").Checked||Control(paired,"WallpaperPermission").Checked)throw new Exception("paired defaults");
        using var granted=Create(new(12,true,true,true,true,true,true));
        if(new[]{"PresentationPermission","WallpaperPermission","ClipboardPermission","FilePermission"}.Any(k=>!Control(granted,k).Checked))throw new Exception("confirmed existing grants");
        var clip=Assembly.Load("RuveMedia").GetType("Ruve.Media.PrivateTransferClipboard",true)!;
        string format=(string)clip.GetField("ExclusionFormat",BindingFlags.Static|BindingFlags.NonPublic)!.GetRawConstantValue()!;
        byte[] payload=(byte[])clip.GetMethod("TextPayload",BindingFlags.Static|BindingFlags.NonPublic)!.Invoke(null,["Ж"])!;
        if(format!="ExcludeClipboardContentFromMonitorProcessing"||!payload.SequenceEqual(new byte[]{22,4,0,0}))
            throw new Exception("native clipboard privacy format and null-terminated Unicode payload");
        Console.WriteLine("3 native bridge Settings and 1 clipboard-format fixtures passed without visible windows or clipboard access.");
    }
    static void VerifyTransferStorage(){
        string directory=Path.Combine(Path.GetTempPath(),"RuveStoreFixture-"+Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(directory);
        try{
            var payload=new byte[]{5,6,7,8};
            string source=Path.Combine(directory,"source.bin");
            File.WriteAllBytes(source,payload);
            using var peer=new PeerTransfer(PeerTransfer.NetworkFileLimit);
            peer.SetPermissions(false,true);
            if(!TransferStage.Offer(peer,peer.FileEpoch,source,CancellationToken.None).GetAwaiter().GetResult())throw new Exception("staging");
            File.WriteAllText(source,"changed after offering");
            var file=peer.Snapshot().Outgoing!;
            byte[]? downloaded=null;
            if(!peer.Download(file.Id,async (_,from,stop)=>{
                using var copy=new MemoryStream();await from.CopyToAsync(copy,stop);downloaded=copy.ToArray();
            },CancellationToken.None).GetAwaiter().GetResult()||downloaded is null||!downloaded.SequenceEqual(payload))
                throw new Exception("staged bytes changed when source changed");
            string dest=Path.Combine(directory,"safe.bin");
            using(var target=new TransferDestination(dest)){
                using(var part=target.Open())part.Write(payload);
                if(File.Exists(dest))throw new Exception("published before integrity");
                target.Commit();
            }
            if(!File.ReadAllBytes(dest).SequenceEqual(payload))throw new Exception("wrong published bytes");
            string race=Path.Combine(directory,"raced.bin");
            using(var target=new TransferDestination(race)){
                using(var part=target.Open())part.Write(payload);
                File.WriteAllText(race,"protected");
                try{target.Commit();throw new Exception("overwrote destination");}catch(IOException){}
            }
            if(File.ReadAllText(race)!="protected"||Directory.EnumerateFiles(directory,"*.part").Any())
                throw new Exception("collision touched existing destination or left temporary file");
            string uncommitted=Path.Combine(directory,"cancelled.bin");
            using(var target=new TransferDestination(uncommitted)){
                using(var part=target.Open())part.Write(payload);
            }
            if(File.Exists(uncommitted)||Directory.EnumerateFiles(directory,"*.part").Any())throw new Exception("cancelled part remains");
            foreach(var excluded in new[]{@"\\localhost\share\sample.bin",Path.Combine(directory,"..","danger.txt"),source+":hidden"})
                try{using var rejected=new TransferPath(excluded);throw new Exception("unsafe local path");}catch(IOException){}
            var consent=peer.FilePermission(peer.FileEpoch);
            peer.SetPermissions(false,false);
            if(!consent.IsCancellationRequested)throw new Exception("revoked staging not cancelled");
            Console.WriteLine("9 actual Windows file fixture checks passed, without visible UI/clipboard.");
        }finally{
            foreach(var item in Directory.GetFiles(directory))File.Delete(item);
            Directory.Delete(directory);
        }
    }
    [STAThread]
    static void Main(){
        if(Environment.GetEnvironmentVariable("RUVE_TRANSFER_STORAGE_FIXTURE")=="1"){VerifyTransferStorage();return;}
        if(Environment.GetEnvironmentVariable("RUVE_BRIDGE_SETTINGS_FIXTURE")=="1"){VerifyBridgeSettings();return;}
        if(Environment.GetEnvironmentVariable("RUVE_LIVE_PPT_FIXTURE")=="1"){
            Application.SetHighDpiMode(HighDpiMode.PerMonitorV2);
            VerifyPowerPointAdapter();return;
        }
        if(Environment.GetEnvironmentVariable("RUVE_TEST_WALLPAPER")=="1"){
            RunWallpaperFixtures();
            return;
        }

        Application.SetHighDpiMode(HighDpiMode.PerMonitorV2);
        var clock=new FixtureClock();
        var fixture=new PhoneRelay(clock);
        PhoneRelay? relay=null;
        var assembly=Assembly.Load("RuveMedia");
        var type=assembly.GetType("Ruve.Media.PhoneMediaPanel",throwOnError:true)!;
        using var form=(Form)Activator.CreateInstance(type, (Func<PhoneRelay?>)(()=>relay))!;
        var refresh=type.GetMethod("RefreshPhone",BindingFlags.Instance|BindingFlags.NonPublic)!;
        void Tick()=>refresh.Invoke(form,null);
        T Element<T>(string name) where T:Control => (T)form.Controls.Find(name,true).Single();
        var state=Element<Label>("MediaStatus");
        var title=Element<Label>("MediaTitle");
        var next=Element<Button>("next");
        var play=Element<Button>("play");
        var allButtons=new[]{"play","pause","previous","next","stop"}.Select(Element<Button>).ToArray();
        int count=0;
        void Check(bool result,string test){
            if(!result)throw new InvalidOperationException(test);
            Console.WriteLine("PASS "+test);count++;
        }
        Check(!form.Visible&&state.Text=="Доступ на ПК выключен","isolated Forms fixture never shows window");
        relay=fixture;
        Tick();
        Check(state.Text=="Ожидаю данные от телефона"&&allButtons.All(x=>!x.Enabled),"awaiting differs from desktop disabled");
        fixture.Exchange(null,true);
        Tick();
        Check(state.Text=="На телефоне нет активной медиасессии"&&!next.Enabled,"fresh empty differs from awaiting");
        var session=Guid.NewGuid().ToString("D");
        fixture.Exchange(new PhoneState(session,"Проверяю воспроизведение очень длинной композиции","Артист","Playing",8));
        Tick();
        Check(state.Text=="Воспроизводится"&&next.Enabled&&!play.Enabled&&title.Text.StartsWith("Проверяю"),"active data and capability-gated controls");
        int changed=0;
        state.TextChanged+=(_,_)=>changed++;
        title.TextChanged+=(_,_)=>changed++;
        foreach(var b in allButtons)b.EnabledChanged+=(_,_)=>changed++;
        for(int i=0;i<8;i++)Tick();
        Check(changed==0,"unchanged state does not touch labels or enabled flags");
        foreach(var width in new[]{320,390,550}){
            form.Width=width;
            form.PerformLayout();
            Check(form.Controls[0] is Panel {AutoScroll:true}&&title.MaximumSize.Width>0&&
                  title.MaximumSize.Width<form.ClientSize.Width&&allButtons.All(b=>b.MinimumSize.Height>=42),
                  $"width {width}: player labels wrap and controls retain minimum height");
        }
        Check(form.AutoScaleMode==AutoScaleMode.Dpi&&next.TabStop&&next.AccessibleName=="Следующий","explicit DPI scaling and named keyboard target");
        fixture.Exchange(null,false);
        Tick();
        Check(state.Text=="Доступ выключен на телефоне"&&allButtons.All(x=>!x.Enabled),"authenticated disabled health state");
        clock.Plus(5);
        Tick();
        Check(state.Text=="Нет свежего ответа от телефона"&&title.Text=="Медиа телефона"&&!next.Enabled,"expired state neither renders old metadata nor enables actions");
        fixture.Clear();
        Tick();
        Check(state.Text=="Ожидаю данные от телефона","clear resets old presence label");
        var picker=Element<ComboBox>("PhoneSource");
        var oldSource=new MediaSource(Guid.NewGuid().ToString("N"),"Phone source A");
        var otherSource=new MediaSource(Guid.NewGuid().ToString("N"),"Phone source B");
        fixture.Exchange(null,true,[otherSource],"manual",oldSource.Id);Tick();
        Check(picker.Items.Count==3&&picker.SelectedItem!.ToString()=="Выбранный плеер недоступен","missing manual phone source stays selected alongside Auto");
        fixture.Exchange(null,true,[otherSource],"auto");Tick();
        Check(picker.Items.Count==2&&picker.SelectedItem!.ToString()=="Авто","phone picker follows confirmed auto selection");
        fixture.Exchange(null,false);Tick();
        Check(!picker.Visible,"opt-out hides phone sources");
        Console.WriteLine($"{count} WinForms checks passed without a visible window");
    }

    sealed class FixtureClock:TimeProvider
    {
        DateTimeOffset now=new(2025,1,1,0,0,0,TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow()=>now;
        public void Plus(int seconds)=>now+=TimeSpan.FromSeconds(seconds);
    }
}

