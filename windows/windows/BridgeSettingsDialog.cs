namespace Ruve.Media;

sealed class BridgeSettingsDialog:Form
{
    static readonly (BulkPermission Flag,string Label)[] BulkLabels=[
        (BulkPermission.Presentation,"Перелистывание совместимого показа презентации"),
        (BulkPermission.Wallpaper,"Сжатая копия обоев ПК"),
        (BulkPermission.Clipboard,"Разовая передача текста с подтверждением"),
        (BulkPermission.Files,"Передача файлов с подтверждением"),
        (BulkPermission.Yasb,"YASB: видимость карточки «Питание»"),
        (BulkPermission.Monitor,"Общие показатели ПК"),
        (BulkPermission.FindPhone,"Ручной поиск телефона со звуковым сигналом при разрешении телефона"),
        (BulkPermission.Contacts,"Поиск контактов: имя и две последние цифры, после отдельного разрешения"),
        (BulkPermission.Notices,"Сигналы выбранных уведомлений: только названия приложений")
    ];
    readonly CheckBox presentation=new(){Text="Листать презентацию с телефона",Name="PresentationPermission",AutoSize=true};
    readonly CheckBox wallpaper=new(){Text="Поделиться обоями ПК с телефоном",Name="WallpaperPermission",AutoSize=true};
    readonly CheckBox clipboard=new(){Text="Разрешить разовую передачу текста",Name="ClipboardPermission",AutoSize=true};
    readonly CheckBox files=new(){Text="Разрешить передачу файлов",Name="FilePermission",AutoSize=true};
    readonly CheckBox yasb=new(){Text="Разрешить интеграцию YASB",Name="YasbPermission",AutoSize=true};
    readonly CheckBox monitor=new(){Text="Разрешить мониторинг ПК",Name="MonitorPermission",AutoSize=true};
    readonly CheckBox findPhone=new(){Text="Разрешить поиск телефона",Name="FindPhonePermission",AutoSize=true};
    readonly CheckBox contacts=new(){Text="Разрешить поиск контактов",Name="ContactsPermission",AutoSize=true};
    readonly CheckBox yasbContacts=new(){Text="Разрешить поиск контактов через YASB",Name="YasbContactsPermission",AutoSize=true};
    public bool YasbContactsEnabled=>yasbContacts.Enabled&&yasbContacts.Checked;
    readonly CheckBox notices=new(){Text="Принимать сигналы уведомлений телефона",Name="PhoneNoticePermission",AutoSize=true};
    public bool PhoneNoticesEnabled=>notices.Enabled&&notices.Checked;
    public bool ContactsEnabled=>contacts.Checked;
    public bool FindPhoneEnabled=>findPhone.Checked;
    public bool MonitorEnabled=>monitor.Checked;
    public bool YasbEnabled=>yasb.Checked;
    public bool ClipboardEnabled=>clipboard.Checked;
    public bool FilesEnabled=>files.Checked;
    public bool PresentationEnabled=>presentation.Checked;
    public bool WallpaperEnabled=>wallpaper.Checked;
    public BridgeSettingsDialog(BridgePermissions permissions,bool presentationFocus=false,Action? openSftp=null,bool yasbContactsOn=false,Func<BulkPermissionPlan?>? prepareBulk=null,Func<BulkPermissionPlan,BulkPermissionResult>? applyBulk=null,Func<BridgePermissions>? refresh=null){
        Text="Настройки Ruve Media";
        StartPosition=FormStartPosition.CenterScreen;
        Font=new("Segoe UI",10);
        AutoScaleMode=AutoScaleMode.Dpi;
        MinimumSize=new(420,295);
        ClientSize=new(510,475);
        ShowInTaskbar=false;
        var flow=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,AutoScroll=true,Padding=new(18)};
        Controls.Add(flow);
        flow.Controls.Add(new Label{Text="Доступ с сопряжённого телефона",Font=new("Segoe UI",16,FontStyle.Bold),AutoSize=true});
        flow.Controls.Add(new Label{Text=permissions.Paired?"Разрешения действуют, пока включён этот доступ.":"Сначала включи доступ и сопряги телефон.",AutoSize=true,Margin=new(3,8,3,10)});
        var bulk=new Button{Text="Включить все, кроме SFTP",Name="BulkPermissions",AutoSize=true,MinimumSize=new(0,36),
            Enabled=permissions.Paired&&prepareBulk is not null&&applyBulk is not null&&refresh is not null};
        bulk.Click+=(_,_)=>{
            var plan=prepareBulk?.Invoke();
            if(plan is null){
                MessageBox.Show(this,"Сопряжение изменилось. Открой настройки заново.",Text,MessageBoxButtons.OK,MessageBoxIcon.Information);
                return;
            }
            if(plan.Pending==BulkPermission.None){
                MessageBox.Show(this,"Все доступные разрешения уже включены. SFTP не изменён.",Text,MessageBoxButtons.OK,MessageBoxIcon.Information);
                return;
            }
            string peer=new(plan.Peer.Select(c=>char.IsControl(c)||char.GetUnicodeCategory(c) is
                System.Globalization.UnicodeCategory.Format or System.Globalization.UnicodeCategory.LineSeparator or System.Globalization.UnicodeCategory.ParagraphSeparator?' ':c).ToArray());
            string list=string.Join(Environment.NewLine,BulkLabels.Where(item=>(plan.Pending&item.Flag)!=0).Select(item=>"• "+item.Label));
            var confirm=MessageBox.Show(this,$"Включить для «{peer}» (текущее сопряжение)?\n\n{list}\n\nТелефон сможет запрашивать разрешённые данные. Действия, системные разрешения, выбор приложений и разовые подтверждения не меняются. SFTP и отдельный поиск контактов через YASB не меняются.",
                "Подтвердить разрешения",MessageBoxButtons.YesNo,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2);
            if(confirm!=DialogResult.Yes)return;
            var result=applyBulk!(plan);
            if(result is BulkPermissionResult.Applied or BulkPermissionResult.Unchanged){
                var fresh=refresh!();
                presentation.Checked=fresh.Presentation;wallpaper.Checked=fresh.Wallpaper;clipboard.Checked=fresh.Clipboard;files.Checked=fresh.Files;
                yasb.Checked=fresh.YasbEnabled;monitor.Checked=fresh.MonitorEnabled;findPhone.Checked=fresh.FindPhoneEnabled;
                notices.Checked=fresh.PhoneNoticesEnabled;contacts.Checked=fresh.ContactsEnabled;
                MessageBox.Show(this,result==BulkPermissionResult.Applied?"Доступные разрешения включены. SFTP не изменён. Любое разрешение можно выключить отдельно.":"Все выбранные разрешения уже включены. SFTP не изменён.",
                    Text,MessageBoxButtons.OK,MessageBoxIcon.Information);
            }else MessageBox.Show(this,"Сопряжение или доступные функции изменились. Разрешения не применены. Открой настройки заново.",
                Text,MessageBoxButtons.OK,MessageBoxIcon.Warning);
        };
        flow.Controls.Add(bulk);
        presentation.Checked=permissions.Presentation;
        presentation.Enabled=permissions.Paired&&permissions.CanPresent;
        presentation.AccessibleDescription="Перелистывание только в проверенном полноэкранном показе PowerPoint или Impress";
        flow.Controls.Add(presentation);
        flow.Controls.Add(new Label{Text="Только «Назад» и «Вперёд» в проверенном окне показа. Для Impress номер слайда не передаётся.",MaximumSize=new(422,0),AutoSize=true,Margin=new(22,0,3,12)});
        wallpaper.Checked=permissions.Wallpaper;
        wallpaper.Enabled=permissions.Paired;
        wallpaper.AccessibleDescription="Сжатая копия обоев рабочего стола, без содержимого экрана";
        flow.Controls.Add(wallpaper);
        flow.Controls.Add(new Label{Text="Передаётся только сжатая копия обоев, не экран.",MaximumSize=new(422,0),AutoSize=true,Margin=new(22,0,3,12)});
        clipboard.Checked=permissions.Clipboard;clipboard.Enabled=permissions.Paired;
        files.Checked=permissions.Files;files.Enabled=permissions.Paired;
        flow.Controls.Add(clipboard);
        flow.Controls.Add(files);
        flow.Controls.Add(new Label{Text="В окне «Передача файлов и текста» подтверждай каждое действие. Буфер сам не читается, файлы не открываются автоматически.",
            MaximumSize=new(422,0),AutoSize=true,Margin=new(22,0,3,12)});
        yasb.Checked=permissions.YasbEnabled;yasb.Enabled=permissions.Paired&&permissions.YasbSupported;
        flow.Controls.Add(yasb);
        flow.Controls.Add(new Label{Text="На телефоне можно менять только видимость «Питания» в карусели YASB.",MaximumSize=new(422,0),AutoSize=true,Margin=new(22,0,3,12)});
        monitor.Checked=permissions.MonitorEnabled;monitor.Enabled=permissions.Paired&&permissions.MonitorSupported;
        flow.Controls.Add(monitor);
        flow.Controls.Add(new Label{Text="Только общие показатели процессора, памяти, батареи, сети и дисков. Не передаёт экран, список программ, имена файлов или сетевые адреса.",MaximumSize=new(422,0),AutoSize=true,Margin=new(22,0,3,12)});
        findPhone.Checked=permissions.FindPhoneEnabled;findPhone.Enabled=permissions.Paired;
        flow.Controls.Add(findPhone);
        flow.Controls.Add(new Label{Text="Ручной сигнал, пока приложение на телефоне открыто и функция разрешена на нём. Геопозиция недоступна.",MaximumSize=new(422,0),AutoSize=true,Margin=new(22,0,3,12)});
        notices.Checked=permissions.PhoneNoticesEnabled;notices.Enabled=permissions.Paired&&permissions.PhoneNoticesSupported;
        flow.Controls.Add(notices);
        flow.Controls.Add(new Label{Text="Только названия разрешённых на телефоне приложений, по локальной сети или Tailscale, пока окно уведомлений на ПК активно.",
            MaximumSize=new(422,0),AutoSize=true,Margin=new(22,0,3,12)});
        contacts.Checked=permissions.ContactsEnabled;contacts.Enabled=permissions.Paired;
        flow.Controls.Add(contacts);
        flow.Controls.Add(new Label{Text="После разового разрешения на обоих устройствах можно найти контакт по имени. Передаются только имя и две последние цифры номера.",MaximumSize=new(422,0),AutoSize=true,Margin=new(22,0,3,12)});
        yasbContacts.Checked=yasbContactsOn;
        void SetYasbAvailability(){
            yasbContacts.Enabled=contacts.Enabled&&contacts.Checked&&ContactsPipeHost.Provisioned;
            if(!yasbContacts.Enabled)yasbContacts.Checked=false;
        }
        contacts.CheckedChanged+=(_,_)=>SetYasbAvailability();
        SetYasbAvailability();
        flow.Controls.Add(yasbContacts);
        var sftp=new Button{Text="Папка и разрешения SFTP…",AutoSize=true,MinimumSize=new(0,36),Enabled=permissions.Paired&&openSftp is not null};
        sftp.Click+=(_,_)=>openSftp?.Invoke();
        flow.Controls.Add(sftp);
        var buttons=new FlowLayoutPanel{AutoSize=true,WrapContents=false,Margin=new(0)};
        var save=new Button{Text="Применить",DialogResult=DialogResult.OK,Enabled=permissions.Paired,AutoSize=true,MinimumSize=new(100,36)};
        var cancel=new Button{Text=permissions.Paired?"Отмена":"Закрыть",DialogResult=DialogResult.Cancel,AutoSize=true,MinimumSize=new(100,36)};
        buttons.Controls.Add(save);buttons.Controls.Add(cancel);flow.Controls.Add(buttons);
        AcceptButton=save;CancelButton=cancel;
        if(presentationFocus&&presentation.Enabled)Shown+=(_,_)=>presentation.Focus();
    }
}

