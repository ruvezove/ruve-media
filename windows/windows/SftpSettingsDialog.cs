namespace Ruve.Media;

sealed class SftpSettingsDialog:Form
{
    public SftpSettingsDialog(RemoteServer bridge,long revision){
        Text="SFTP · Ruve Media";
        StartPosition=FormStartPosition.CenterParent;
        Font=new("Segoe UI",10);
        AutoScaleMode=AutoScaleMode.Dpi;
        MinimumSize=new(455,425);
        ClientSize=new(560,505);
        ShowInTaskbar=false;
        var body=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,AutoScroll=true,Padding=new(18)};
        Controls.Add(body);
        Label Info(string text){
            var label=new Label{Text=text,AutoSize=true,MaximumSize=new(460,0)};
            body.Controls.Add(label);return label;
        }
        Info("Доступ к папке по SFTP");
        Info("Выбери до четырёх отдельных папок. Подтверждённый доступ позволяет телефону только просматривать и скачивать файлы из этих папок.");
        Info("Только локальная сеть или Tailscale. Доступ действует не более 10 минут. После выключения моста SFTP отключается.");
        var current=Info("");
        var path=new ListBox{Width=480,Height=99,HorizontalScrollbar=true,AccessibleName="Папки SFTP и их имена на телефоне"};
        body.Controls.Add(path);
        string[] displayed=[];
        Button Button(string caption,Action run){
            var button=new Button{Text=caption,AutoSize=true,MinimumSize=new(0,32)};
            body.Controls.Add(button);button.Click+=(_,_)=>run();return button;
        }
        var choose=Button("Добавить папку SFTP",()=>{
            using var picker=new FolderBrowserDialog{Description="Выбери отдельную папку для передачи файлов",UseDescriptionForTitle=true,ShowNewFolderButton=true};
            if(picker.ShowDialog(this)!=DialogResult.OK)return;
            var selected=Path.TrimEndingDirectorySeparator(picker.SelectedPath);
            if(!bridge.ConfigureSftp(revision,[..bridge.SftpSnapshot().Folders,selected]))MessageBox.Show(this,
                "Не удалось включить SFTP. Проверь сопряжение и выбери новую обычную локальную папку, не ссылку и не корень диска.",Text,MessageBoxButtons.OK,MessageBoxIcon.Warning);
        });
        var remove=Button("Убрать выбранную папку",()=>{
            int idx=path.SelectedIndex;
            var latest=bridge.SftpSnapshot().Folders;
            if(idx>=0&&displayed.SequenceEqual(latest,StringComparer.OrdinalIgnoreCase))
                bridge.ConfigureSftp(revision,latest.Where((_,i)=>i!=idx).ToArray());
        });
        var disable=Button("Отключить SFTP и отозвать доступ",()=>bridge.ConfigureSftp(revision,[]));
        Info("Изменение списка папок отзывает текущий доступ.");
        var request=Info("");
        SftpPending? pending=null;
        var approve=Button("Разрешить на срок до 10 минут",()=>{
            if(pending is { } listed)bridge.ApproveSftp(revision,listed.RequestId,true);
        });
        var decline=Button("Отклонить запрос",()=>{
            if(pending is { } listed)bridge.ApproveSftp(revision,listed.RequestId,false);
        });
        var close=Button("Закрыть",Close);
        close.DialogResult=DialogResult.Cancel;CancelButton=close;
        var timer=new System.Windows.Forms.Timer{Interval=400};
        void RefreshStatus(){
            var paired=bridge.PermissionSnapshot();
            if(!paired.Paired||paired.Revision!=revision){Close();return;}
            var state=bridge.SftpSnapshot();
            choose.Enabled=state.Supported&&state.Folders.Count<4;disable.Enabled=state.Enabled;
            remove.Enabled=path.SelectedIndex>=0;
            if(!displayed.SequenceEqual(state.Folders,StringComparer.OrdinalIgnoreCase)){
                int selected=path.SelectedIndex;
                displayed=state.Folders.ToArray();
                path.BeginUpdate();
                try{
                    path.Items.Clear();
                    for(int i=0;i<displayed.Length;i++)path.Items.Add($"folder-{i+1} · {displayed[i]}");
                    if(selected>=0&&selected<displayed.Length)path.SelectedIndex=selected;
                }finally{path.EndUpdate();}
                remove.Enabled=path.SelectedIndex>=0;
            }
            string message=!state.Supported?"SFTP недоступен на выбранном маршруте или в этой сборке.":state.Active?"Доступ подтверждён.":"Ожидание запроса с телефона.";
            if(!state.Enabled&&state.Supported)message="SFTP выключен.";
            if(current.Text!=message)current.Text=message;
            pending=state.Pending;
            string detail=pending is null?"":$"Запрос от {pending.Peer}\nКлюч: {pending.Fingerprint}";
            if(request.Text!=detail)request.Text=detail;
            approve.Enabled=decline.Enabled=pending is not null;
        }
        timer.Tick+=(_,_)=>RefreshStatus();
        Shown+=(_,_)=>{RefreshStatus();timer.Start();};
        Disposed+=(_,_)=>timer.Dispose();
    }
}

