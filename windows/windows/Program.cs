using System.ComponentModel;
using System.Net;
using System.Runtime.InteropServices;
using System.Security.Cryptography.X509Certificates;
using System.Security.Cryptography;
using System.Text.Json;
using Microsoft.Win32;
using QRCoder;

namespace Ruve.Media;

static class Program
{
    [STAThread]
    static void Main(string[] args)
    {
        using var singleton=new Mutex(true,"Local\\RuveMedia.LocalControl.v1",out bool first);
        if(!first){
            if(!args.Contains("--startup"))MessageBox.Show("Ruve Media уже работает. Для обновления сначала выбери «Выход» у старой версии в трее.", "Ruve Media",MessageBoxButtons.OK,MessageBoxIcon.Information);
            return;
        }
        ApplicationConfiguration.Initialize();
        try{Application.Run(new MainWindow(args.Contains("--startup")));}
        catch(Exception ex){MessageBox.Show("Не удалось запустить: "+ex.GetType().Name,"Ruve Media",MessageBoxButtons.OK,MessageBoxIcon.Error);}
    }
}
sealed record Settings(string Pfx, Pair? Peer=null,string? Preferred=null,bool StartNetwork=false,string? CertAddress=null,string? BluetoothPfx=null,Pair? BluetoothPeer=null,Dictionary<string,HostPair>? Hosts=null,string? InstallationKey=null,string? SftpHostKey=null);
sealed record HostPair(string Pfx,Pair? Peer);

sealed class MainWindow : Form
{
    static string VersionLabel=>$"Ruve Media {typeof(Program).Assembly.GetName().Version?.ToString(3)}";
    const string NameInRun="RuveMedia";
    const string RunPath=@"Software\Microsoft\Windows\CurrentVersion\Run";
    readonly ComboBox addresses=new(){DropDownStyle=ComboBoxStyle.DropDownList,Width=490};
    readonly Button connect=new(){Text="Включить доступ",AutoSize=true,Height=34};
    readonly Button phoneMedia=new(){Text="Медиа телефона",AutoSize=true,Height=34};
    PhoneMediaPanel? phonePanel;
    FindPhonePanel? findPhonePanel;
    ContactsPanel? contactsPanel;
    PhoneNoticePanel? phoneNoticePanel;
    ContactsPipeHost? contactsPipe;
    TransferPanel? transferPanel;
    PeerTransfer? viewedTransfer;
    readonly Button refresh=new(){Text="Обновить адреса",AutoSize=true,Height=34};
    readonly Button makeCode=new(){Text="Ввести без QR",AutoSize=true,Height=34};
    readonly Button copy=new(){Text="Копировать",AutoSize=true,Height=34};
    readonly Button showQr=new(){Text="Показать QR",AutoSize=true,Height=34};
    readonly Button revoke=new(){Text="Отозвать пару",AutoSize=true,Height=34};
    readonly TextBox code=new(){ReadOnly=true,Width=490,UseSystemPasswordChar=true};
    readonly Label status=new(){Text="Доступ выключен",AutoSize=true};
    readonly Label paired=new(){Text="Телефон не подключён",AutoSize=true};
    readonly Label tip=new(){Text="Нажми «Показать QR» и наведи сканер Ruve Media на экране телефона.\nКод действует 2 минуты. Запрос подтверждается на этом ПК.",AutoSize=true};
    readonly CheckBox startup=new(){Text="Запускать приложение при входе в Windows",AutoSize=true};
    readonly CheckBox allowStartup=new(){Text="При автозапуске включать доступ на выбранном адресе",AutoSize=true};
    readonly System.Windows.Forms.Timer expiry=new(){Interval=120_000};
    readonly NotifyIcon tray=new(){Icon=SystemIcons.Application,Text=VersionLabel,Visible=true};
    readonly WindowsMedia media=new();
    readonly object storage=new();
    Settings settings;
    X509Certificate2? cert;
    BluetoothBridge? bluetooth;
    bool bluetoothMode;
    RemoteServer? server;
    bool busy,exit,initializing=true;
    string? pairCode;
    DateTime pairExpiry;
    Form? qrWindow;
    static string FileName=>Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"RuveMedia","state.bin");

    public MainWindow(bool fromStartup)
    {
        Text=$"{VersionLabel} · управление с телефона";
        StartPosition=FormStartPosition.CenterScreen;MinimumSize=new(555,425);Size=new(565,500);
        AutoScaleMode=AutoScaleMode.Dpi;
        Font=new("Segoe UI",10);
        if(File.Exists(FileName)){
            settings=JsonSerializer.Deserialize<Settings>(Dpapi.Decode(File.ReadAllBytes(FileName)))??throw new InvalidDataException();
        }else settings=new Settings("");
        var flow=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,AutoScroll=true,Padding=new(18)};
        Controls.Add(flow);
        var heading=new Label{Text="Управление медиа",Font=new("Segoe UI",21,FontStyle.Bold),AutoSize=true};
        flow.Controls.Add(heading);
        flow.Controls.Add(new Label{Text="Выбери Wi-Fi / Ethernet, Tailscale или Bluetooth.",AutoSize=true});
        flow.Controls.Add(addresses);
        var settingsButton=new Button{Text="Настройки",AutoSize=true,Height=34};
        flow.Controls.Add(Row(connect,refresh,phoneMedia,settingsButton));
        settingsButton.Click+=(_,_)=>OpenBridgeSettings();
        phoneMedia.Click+=(_,_)=>OpenPhoneMedia();
        var transferButton=new Button{Text="Передача файлов и текста",AutoSize=true,Height=34};
        transferButton.Click+=(_,_)=>OpenTransfer();
        var findPhoneButton=new Button{Text="Поиск телефона",AutoSize=true,Height=34};
        findPhoneButton.Click+=(_,_)=>OpenFindPhone();
        var contactsButton=new Button{Text="Синхронизация контактов",AutoSize=true,Height=34};
        contactsButton.Click+=(_,_)=>OpenContacts();
        flow.Controls.Add(Row(transferButton,findPhoneButton));
        var noticesButton=new Button{Text="Уведомления телефона",AutoSize=true,Height=34};
        noticesButton.Click+=(_,_)=>OpenPhoneNotices();
        flow.Controls.Add(Row(contactsButton,noticesButton));
        flow.Controls.Add(status);
        flow.Controls.Add(new Label{Text="Сопряжение",Font=new("Segoe UI",13,FontStyle.Bold),AutoSize=true,Margin=new(3,12,3,3)});
        flow.Controls.Add(paired);flow.Controls.Add(tip);flow.Controls.Add(code);
        flow.Controls.Add(Row(makeCode,copy,showQr,revoke));
        showQr.Click+=(_,_)=>ShowQr();
        flow.Controls.Add(new Label{Text="Запуск",Font=new("Segoe UI",13,FontStyle.Bold),AutoSize=true,Margin=new(3,12,3,3)});
        flow.Controls.Add(startup);flow.Controls.Add(allowStartup);

        var menu=new ContextMenuStrip();
        menu.Items.Add("Открыть",null,(_,_)=>Restore());
        menu.Items.Add("Медиа телефона",null,(_,_)=>OpenPhoneMedia());
        menu.Items.Add("Поиск телефона",null,(_,_)=>OpenFindPhone());
        menu.Items.Add("Уведомления телефона",null,(_,_)=>OpenPhoneNotices());
        menu.Items.Add("Синхронизация контактов",null,(_,_)=>OpenContacts());
        menu.Items.Add("Настройки",null,(_,_)=>OpenBridgeSettings());
        menu.Items.Add("Передача файлов и текста",null,(_,_)=>OpenTransfer());
        menu.Items.Add("Листать презентацию с телефона",null,(_,_)=>OpenBridgeSettings(presentationFocus:true));
        menu.Items.Add("Выход",null,(_,_)=>{exit=true;Close();});
        tray.ContextMenuStrip=menu;tray.DoubleClick+=(_,_)=>Restore();
        startup.Checked=Registry.CurrentUser.OpenSubKey(RunPath)?.GetValue(NameInRun) is string;
        allowStartup.Checked=settings.StartNetwork;
        RefreshAddresses(settings.Preferred);
        allowStartup.Enabled=startup.Checked;
        initializing=false;
        UpdateButtons();
        refresh.Click+=(_,_)=>RefreshAddresses((addresses.SelectedItem as ListenChoice)?.Address.ToString());
        addresses.SelectedIndexChanged+=(_,_)=>{if(!busy&&server is null){bluetoothMode=(addresses.SelectedItem as ListenChoice)?.Bluetooth==true;UpdateButtons();}};
        connect.Click+=async (_,_)=>await ToggleConnection();
        makeCode.Click+=(_,_)=>ShowManual();
        copy.Click+=(_,_)=>{try{if(pairCode is not null)Clipboard.SetText(pairCode);}catch(ExternalException){status.Text="Буфер обмена занят."; } };
        revoke.Click+=async (_,_)=>{
            if(MessageBox.Show(this,"Отозвать доступ у сопряжённого телефона?","Ruve Media",MessageBoxButtons.YesNo,MessageBoxIcon.Question)!=DialogResult.Yes)return;
            try{StopContactsPipe();if(server is not null)await server.Forget();else ForgetSelectedProfile();
                ClearCode();UpdateButtons();}catch(IOException){status.Text="Не удалось сохранить отзыв. Отключи доступ и проверь диск.";}
        };
        startup.CheckedChanged+=(_,_)=>{
            if(initializing)return;
            try{
                using var reg=Registry.CurrentUser.CreateSubKey(RunPath);
                if(startup.Checked)reg.SetValue(NameInRun,$"\"{Application.ExecutablePath}\" --startup",RegistryValueKind.String);
                else reg.DeleteValue(NameInRun,false);
                allowStartup.Enabled=startup.Checked;
                if(!startup.Checked)allowStartup.Checked=false;
            }catch(UnauthorizedAccessException){status.Text="Windows не разрешила изменить автозапуск.";}
        };
        allowStartup.CheckedChanged+=(_,_)=>{
            if(initializing)return;
            if(allowStartup.Checked && addresses.SelectedItem is not ListenChoice){
                allowStartup.Checked=false;status.Text="Сначала выбери адрес сети.";return;
            }
            if(allowStartup.Checked && MessageBox.Show(this,
              "Разрешить автоматическое прослушивание только выбранного адреса? Используй доверенную сеть. Телефон всё равно должен быть сопряжён.",
              "Автозапуск доступа",MessageBoxButtons.YesNo,MessageBoxIcon.Question)!=DialogResult.Yes){
                allowStartup.Checked=false;return;
            }
            lock(storage)Persist(settings with {StartNetwork=allowStartup.Checked,Preferred=(addresses.SelectedItem as ListenChoice)?.Address.ToString()});
        };
        expiry.Tick+=(_,_)=>{server?.ClosePairing();ClearCode();UpdateButtons();};
        FormClosing+=async (_,e)=>{
            if(!exit&&e.CloseReason==CloseReason.UserClosing){e.Cancel=true;Hide();return;}
            if(server is not null&&e.CloseReason==CloseReason.UserClosing){
                e.Cancel=true;await Stop();Close();return;
            }
            phonePanel?.Close();transferPanel?.Close();findPhonePanel?.Close();contactsPanel?.Close();phoneNoticePanel?.Close();StopContactsPipe();tray.Visible=false;tray.Dispose();expiry.Dispose(); cert?.Dispose();
        };
        if(fromStartup){
            WindowState=FormWindowState.Minimized;ShowInTaskbar=false;
            Shown+=async (_,_)=>{
                Hide();
                if(settings.StartNetwork && addresses.SelectedItem is ListenChoice n && n.Address.ToString()==settings.Preferred)
                    await ToggleConnection();
            };
        }
    }
    void StopContactsPipe(){contactsPipe?.Dispose();contactsPipe=null;}
    void OpenPhoneNotices(){
        if(phoneNoticePanel is null||phoneNoticePanel.IsDisposed)phoneNoticePanel=new PhoneNoticePanel(()=>server,()=>OpenBridgeSettings());
        if(!phoneNoticePanel.Visible)phoneNoticePanel.Show();
        if(phoneNoticePanel.WindowState==FormWindowState.Minimized)phoneNoticePanel.WindowState=FormWindowState.Normal;
        phoneNoticePanel.Activate();
    }
    void OpenContacts(){
        if(contactsPanel is null||contactsPanel.IsDisposed)contactsPanel=new ContactsPanel(()=>server,()=>OpenBridgeSettings());
        if(!contactsPanel.Visible)contactsPanel.Show();
        if(contactsPanel.WindowState==FormWindowState.Minimized)contactsPanel.WindowState=FormWindowState.Normal;
        contactsPanel.Activate();
    }
    void OpenFindPhone(){
        if(findPhonePanel is null||findPhonePanel.IsDisposed)findPhonePanel=new FindPhonePanel(()=>server,()=>OpenBridgeSettings());
        if(!findPhonePanel.Visible)findPhonePanel.Show();
        if(findPhonePanel.WindowState==FormWindowState.Minimized)findPhonePanel.WindowState=FormWindowState.Normal;
        findPhonePanel.Activate();
    }
    void OpenPhoneMedia(){
        if(phonePanel is null||phonePanel.IsDisposed)phonePanel=new PhoneMediaPanel(()=>server?.Phone);
        if(!phonePanel.Visible)phonePanel.Show();
        if(phonePanel.WindowState==FormWindowState.Minimized)phonePanel.WindowState=FormWindowState.Normal;
        phonePanel.Activate();
    }
    void OpenTransfer(){
        if(server is not {PairedLabel:not null} active){
            MessageBox.Show("Сначала включи доступ и сопряги телефон.","Передача · Ruve Media",MessageBoxButtons.OK,MessageBoxIcon.Information);
            return;
        }
        if(transferPanel is null||transferPanel.IsDisposed||viewedTransfer!=active.Transfer){
            transferPanel?.Close();viewedTransfer=active.Transfer;
            transferPanel=new TransferPanel(active.Transfer);
        }
        if(!transferPanel.Visible)transferPanel.Show();
        if(transferPanel.WindowState==FormWindowState.Minimized)transferPanel.WindowState=FormWindowState.Normal;
        transferPanel.Activate();
    }
    void OpenBridgeSettings(bool presentationFocus=false){
        var active=server;
        var permissions=active?.PermissionSnapshot()??new(0,false,false,false,false);
        using var dialog=new BridgeSettingsDialog(permissions,presentationFocus,active is null?null:()=>{
            using var share=new SftpSettingsDialog(active,permissions.Revision);
            share.ShowDialog(Form.ActiveForm);
        },contactsPipe is not null,
        ()=>active is not null&&active==server&&active.PermissionSnapshot().Revision==permissions.Revision?active.BulkPermissions():null,
        plan=>active is not null&&active==server?active.EnableBulk(plan,true):BulkPermissionResult.Stale,
        ()=>active?.PermissionSnapshot()??permissions);
        if(dialog.ShowDialog()!=DialogResult.OK)return;
        if(active is null||server!=active||!active.ApplyPermissions(permissions.Revision,dialog.PresentationEnabled,dialog.WallpaperEnabled,dialog.ClipboardEnabled,dialog.FilesEnabled,dialog.YasbEnabled,dialog.MonitorEnabled,dialog.FindPhoneEnabled,dialog.ContactsEnabled,dialog.PhoneNoticesEnabled))
            MessageBox.Show("Сопряжение изменилось. Открой настройки ещё раз.","Настройки Ruve Media",MessageBoxButtons.OK,MessageBoxIcon.Information);
        else if(dialog.ContactsEnabled&&dialog.YasbContactsEnabled)contactsPipe??=ContactsPipeHost.Start(active.Contacts);
        else StopContactsPipe();
    }
    void Restore(){Show();ShowInTaskbar=true;WindowState=FormWindowState.Normal;Activate();}
    static FlowLayoutPanel Row(params Control[] children){
        var p=new FlowLayoutPanel{AutoSize=true,WrapContents=false,Margin=new(0),Padding=new(0)};
        p.Controls.AddRange(children);return p;
    }
    void RefreshAddresses(string? preferred){
        var all=ListenChoice.Choices().Append(new ListenChoice(IPAddress.Loopback,8,"Bluetooth",false,true)).ToList();
        addresses.Items.Clear();
        foreach(var choice in all)addresses.Items.Add(choice);
        addresses.SelectedIndex=all.ToList().FindIndex(x=>x.Address.ToString()==preferred);
        if(addresses.SelectedIndex<0&&all.Count==1)addresses.SelectedIndex=0;
        if(all.Count==0) status.Text="Нет доступного локального IPv4 или адаптера Tailscale.";
    }
    async Task ToggleConnection(){
        if(busy)return;
        if(server is not null){await Stop();return;}
        if(addresses.SelectedItem is not ListenChoice choice){status.Text="Сначала выбери адрес сети.";return;}
        if(!choice.Bluetooth&&!ListenChoice.Choices().Any(n=>n.Address.Equals(choice.Address)&&n.Adapter==choice.Adapter&&n.Tailnet==choice.Tailnet)){
            status.Text="Выбранный адрес больше не доступен.";return;
        }
        busy=true;UpdateButtons();
        RemoteServer? s=null;
        try{
            bluetoothMode=choice.Bluetooth;
            var renewed=PrepareCertificate(choice);
            s=new RemoteServer(choice,RemoteServer.DefaultPort,cert!,media,bluetoothMode?settings.BluetoothPeer:settings.Peer,Ask,SaveOnUi,wallpaper:new DesktopWallpaper(),identity:IdentityFor(cert!),presentationProvider:new PresentationProviders(new PowerPointRemote()),yasbLocal:new YasbRegistry(),sftpHost:new WindowsSftpHost(SftpKey),monitorSource:new WindowsMonitor());
            await s.Start();server=s;
            if(choice.Bluetooth)bluetooth=await BluetoothBridge.Start(RemoteServer.DefaultPort);
            if(renewed&&!choice.Bluetooth){status.Text=$"Доступ включён: {choice.Address}:{RemoteServer.DefaultPort}. Создай новую пару.";return;}
            status.Text=choice.Bluetooth?"Bluetooth активен. Используй QR и выбери этот ПК на телефоне.":$"Доступ включён: {choice.Address}:{RemoteServer.DefaultPort}";
        }catch(Exception e)when(e is IOException or InvalidOperationException or System.Net.Sockets.SocketException or COMException or UnauthorizedAccessException){
            if(s is not null)await s.DisposeAsync();server=null;
            status.Text=choice.Bluetooth?"Не удалось открыть Bluetooth. Проверь адаптер и сопряжение Windows.":"Не удалось открыть доступ. Проверь выбранный адрес, порт 47761 и доступ к папке приложения.";
        }catch(System.Security.Cryptography.CryptographicException){
            if(s is not null)await s.DisposeAsync();server=null;status.Text="Не удалось подготовить локальный сертификат Windows.";
        }finally{busy=false;UpdateButtons();}
    }
    byte[] SftpKey(){
        lock(storage){
            if(settings.SftpHostKey is { } saved)return Convert.FromBase64String(saved);
            using var key=ECDsa.Create(ECCurve.NamedCurves.nistP256);
            var data=key.ExportPkcs8PrivateKey();
            try{Persist(settings with{SftpHostKey=Convert.ToBase64String(data)});return data;}
            catch{CryptographicOperations.ZeroMemory(data);throw;}
        }
    }
    PcIdentityProof IdentityFor(X509Certificate2 selected){
        lock(storage){
            using var key=RSA.Create(2048);
            if(settings.InstallationKey is { } saved){
                byte[] bytes=Convert.FromBase64String(saved);
                try{
                    key.ImportPkcs8PrivateKey(bytes,out int count);
                    if(count!=bytes.Length||key.KeySize!=2048)throw new CryptographicException();
                }finally{CryptographicOperations.ZeroMemory(bytes);}
            }else{
                byte[] bytes=key.ExportPkcs8PrivateKey();
                try{Persist(settings with{InstallationKey=Convert.ToBase64String(bytes)});}
                finally{CryptographicOperations.ZeroMemory(bytes);}
            }
            return PcIdentityProof.Sign(key,RemoteServer.Pin(selected));
        }
    }
    Pair? PairFor(ListenChoice? choice){
        if(choice is null)return null;
        if(choice.Bluetooth)return settings.BluetoothPeer;
        string host=choice.Address.ToString();
        return settings.CertAddress==host?settings.Peer:settings.Hosts?.GetValueOrDefault(host)?.Peer;
    }
    void ForgetSelectedProfile(){
        if(addresses.SelectedItem is not ListenChoice chosen)return;
        lock(storage){
            if(chosen.Bluetooth){Persist(settings with{BluetoothPeer=null});return;}
            string host=chosen.Address.ToString();
            if(settings.CertAddress==host){Persist(settings with{Peer=null});return;}
            if(settings.Hosts is null||!settings.Hosts.TryGetValue(host,out var profile))return;
            var routes=new Dictionary<string,HostPair>(settings.Hosts,StringComparer.Ordinal){[host]=profile with{Peer=null}};
            Persist(settings with{Hosts=routes});
        }
    }
    bool PrepareCertificate(ListenChoice choice){
        var address=choice.Address;
        cert?.Dispose();cert=null;
        string host=address.ToString();
        string? encoded=choice.Bluetooth?settings.BluetoothPfx:settings.CertAddress==host?settings.Pfx:settings.Hosts?.GetValueOrDefault(host)?.Pfx;
        if(!string.IsNullOrEmpty(encoded)){
            var pfx=Convert.FromBase64String(encoded);
            X509Certificate2 existing;
            try{existing=RemoteServer.LoadServerCertificate(pfx);}
            finally{System.Security.Cryptography.CryptographicOperations.ZeroMemory(pfx);}
            if(existing.NotAfter>DateTime.Now&&existing.NotBefore<=DateTime.Now&&existing.MatchesHostname(host,false,false)){
                cert=existing;
                if(!choice.Bluetooth&&settings.CertAddress!=host)UseProfile(host,encoded,settings.Hosts?.GetValueOrDefault(host)?.Peer);
                return false;
            }
            existing.Dispose();
        }
        cert=RemoteServer.CreateCertificate(address);
        string created=Convert.ToBase64String(cert.Export(X509ContentType.Pfx));
        if(choice.Bluetooth){lock(storage)Persist(settings with{BluetoothPfx=created,BluetoothPeer=null});}
        else UseProfile(host,created,null);
        return true;
    }
    void UseProfile(string address,string pfx,Pair? pair){
        lock(storage){
            var profiles=settings.Hosts is null?new Dictionary<string,HostPair>(StringComparer.Ordinal):
                new Dictionary<string,HostPair>(settings.Hosts,StringComparer.Ordinal);
            if(settings.CertAddress is { } old&&settings.Pfx.Length>0)profiles[old]=new(settings.Pfx,settings.Peer);
            profiles.Remove(address);
            Persist(settings with{CertAddress=address,Pfx=pfx,Peer=pair,Hosts=profiles});
        }
    }
    async Task Stop(){
        var active=server;if(active is null)return;
        busy=true;server=null;UpdateButtons();
        ClearCode();
        try{StopContactsPipe();bluetooth?.Dispose();bluetooth=null;await active.DisposeAsync();transferPanel?.Close();await media.ResetSource();status.Text="Доступ выключен";}
        finally{busy=false;UpdateButtons();}
    }
    Task<bool> Ask(string device){
        var t=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        try{BeginInvoke((Action)(()=>{
            qrWindow?.Close();
            ClearCode();
            if(IsDisposed||server is null){t.TrySetResult(false);return;}
            Restore();
            var result=MessageBox.Show(this,$"Разрешить телефону «{device}» управлять медиа на этом ПК?\nПодтверждай только собственное устройство.",
                "Сопряжение Ruve Media",MessageBoxButtons.YesNo,MessageBoxIcon.Question,MessageBoxDefaultButton.Button2);
            t.TrySetResult(result==DialogResult.Yes);
        }));}catch(InvalidOperationException){t.TrySetResult(false);}
        return t.Task;
    }
    Task SaveOnUi(Pair? p){
        SavePair(p);
        try{BeginInvoke((Action)(()=>{ClearCode();UpdateButtons();}));}catch(InvalidOperationException){}
        return Task.CompletedTask;
    }
    void SavePair(Pair? p){
        lock(storage)Persist(bluetoothMode?settings with{BluetoothPeer=p}:settings with{Peer=p});
    }
    void Persist(Settings next){
        string file=FileName, tmp=file+".part";
        Directory.CreateDirectory(Path.GetDirectoryName(file)!);
        File.WriteAllBytes(tmp,Dpapi.Encode(JsonSerializer.SerializeToUtf8Bytes(next)));
        File.Move(tmp,file,true);settings=next;
    }
    void PrepareCode(){
        if(server is null)return;
        try{pairCode=server.NewPairCode(); pairExpiry=DateTime.UtcNow.AddMinutes(2);code.Text=pairCode; expiry.Stop();expiry.Start();UpdateButtons();}
        catch(InvalidOperationException ex){status.Text=ex.Message;}
    }
    void ShowManual(){
        if(pairCode is null)PrepareCode();
        if(pairCode is null || cert is null || addresses.SelectedItem is not ListenChoice choice)return;
        using var dialog=new Form{Text="Ручное сопряжение",ClientSize=new(630,310),StartPosition=FormStartPosition.CenterParent,FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false};
        var flow=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,Padding=new(16)};
        dialog.Controls.Add(flow);
        flow.Controls.Add(new Label{Text="На телефоне выбери «Ввести без QR». Перенеси данные ниже. Не отправляй их в чат.",AutoSize=true});
        var encoded=pairCode[4..].Replace('-','+').Replace('_','/');
        encoded=encoded.PadRight((encoded.Length+3)/4*4,'=');
        using var details=JsonDocument.Parse(Convert.FromBase64String(encoded));
        void Field(string title,string value){
            flow.Controls.Add(new Label{Text=title,AutoSize=true,Margin=new(3,8,3,2)});
            flow.Controls.Add(new TextBox{Text=value,ReadOnly=true,Width=585,Font=new Font("Consolas",10)});
        }
        Field("IPv4-адрес",choice.Address.ToString());
        Field("Отпечаток сертификата SHA-256",RemoteServer.Pin(cert));
        Field("Одноразовый код",details.RootElement.GetProperty("code").GetString()!);
        var hint=new Label{AutoSize=true};flow.Controls.Add(hint);
        var original=pairCode;
        using var timer=new System.Windows.Forms.Timer{Interval=200};
        timer.Tick+=(_,_)=>{
            if(pairCode!=original){dialog.Close();return;}
            var remaining=pairExpiry-DateTime.UtcNow;
            hint.Text=$"Осталось {Math.Max(0,(int)remaining.TotalSeconds)} сек. Затем потребуется подтверждение на ПК.";
        };
        qrWindow=dialog;
        try{timer.Start();dialog.ShowDialog(this);}
        finally{qrWindow=null;}
    }
    void ShowQr(){
        if(pairCode is null)PrepareCode();
        if(pairCode is null)return;
        using var data=QRCodeGenerator.GenerateQrCode(pairCode,QRCodeGenerator.ECCLevel.M);
        using var qr=new PngByteQRCode(data);
        using var stream=new MemoryStream(qr.GetGraphic(6));
        using var bmp=new System.Drawing.Bitmap(stream);
        using var dialog=new Form{Text="Открой сканер Ruve Media на телефоне",ClientSize=new(370,410),StartPosition=FormStartPosition.CenterParent,FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false};
        using var view=new PictureBox{Image=bmp,SizeMode=PictureBoxSizeMode.Zoom,Dock=DockStyle.Fill,BackColor=System.Drawing.Color.White};
        var hint=new Label{Text="Действует 2:00 · Не показывай код другим",Dock=DockStyle.Bottom,TextAlign=System.Drawing.ContentAlignment.MiddleCenter,Height=34};
        dialog.Controls.Add(view);dialog.Controls.Add(hint);
        var original=pairCode;
        using var refreshQr=new System.Windows.Forms.Timer{Interval=200};
        refreshQr.Tick+=(_,_)=>{
            if(!string.Equals(pairCode,original,StringComparison.Ordinal)){dialog.Close();return;}
            var remaining=pairExpiry-DateTime.UtcNow;if(remaining<TimeSpan.Zero)remaining=TimeSpan.Zero;
            hint.Text=$"Действует {remaining.Minutes}:{remaining.Seconds:00}  ·  Не показывай код другим";
        };
        qrWindow=dialog;
        try{refreshQr.Start();dialog.ShowDialog(this);}
        finally{qrWindow=null;}
    }
    void ClearCode(){expiry.Stop();pairCode=null;code.Clear();}
    void UpdateButtons(){
        bool running=server is not null;
        connect.Enabled=!busy;connect.Text=running?"Отключить доступ":"Включить доступ";
        refresh.Enabled=!busy&&!running;addresses.Enabled=!busy&&!running;
        var label=PairFor(addresses.SelectedItem as ListenChoice)?.Label;
        paired.Text=label is null?"Телефон не подключён":$"Сопряжено: {label}";
        makeCode.Enabled=running&&!bluetoothMode&&label is null;copy.Enabled=pairCode is not null;showQr.Enabled=running&&label is null;revoke.Enabled=label is not null;
    }
}
static class Dpapi
{
    [StructLayout(LayoutKind.Sequential)]struct Blob{public int Length; public IntPtr Data;}
    [DllImport("crypt32.dll",SetLastError=true,CharSet=CharSet.Unicode)]
    [return:MarshalAs(UnmanagedType.Bool)]
    static extern bool CryptProtectData(ref Blob src,string? desc,IntPtr entropy,IntPtr reserved,IntPtr prompt,int flags,out Blob dst);
    [DllImport("crypt32.dll",SetLastError=true)]
    [return:MarshalAs(UnmanagedType.Bool)]
    static extern bool CryptUnprotectData(ref Blob src,IntPtr desc,IntPtr entropy,IntPtr reserved,IntPtr prompt,int flags,out Blob dst);
    [DllImport("kernel32.dll")]static extern IntPtr LocalFree(IntPtr h);
    internal static byte[] Encode(byte[] src)=>Copy(src,true);
    internal static byte[] Decode(byte[] src)=>Copy(src,false);
    static byte[] Copy(byte[] src,bool protect){
        var g=GCHandle.Alloc(src,GCHandleType.Pinned); Blob output=default;
        try{
            var input=new Blob{Length=src.Length,Data=g.AddrOfPinnedObject()};
            bool ok=protect?CryptProtectData(ref input,"Ruve Media",IntPtr.Zero,IntPtr.Zero,IntPtr.Zero,1,out output):
                CryptUnprotectData(ref input,IntPtr.Zero,IntPtr.Zero,IntPtr.Zero,IntPtr.Zero,1,out output);
            if(!ok)throw new Win32Exception(Marshal.GetLastWin32Error());
            var bytes=new byte[output.Length];Marshal.Copy(output.Data,bytes,0,bytes.Length);return bytes;
        }finally{g.Free();if(output.Data!=IntPtr.Zero)LocalFree(output.Data);}
    }
}
