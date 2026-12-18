namespace Ruve.Media;

sealed class ContactsPanel:Form
{
    readonly Func<RemoteServer?> bridge;
    readonly System.Windows.Forms.Timer timer=new(){Interval=300};
    readonly ListBox rows=new(){Width=490,Height=145,HorizontalScrollbar=true,AccessibleName="Результат поиска контактов"};
    readonly TextBox input=new(){Width=290,MaxLength=64,PlaceholderText="Имя или фамилия",AccessibleName="Имя или фамилия"};
    readonly Button search=new(){Text="Найти",AutoSize=true,MinimumSize=new(82,34)};
    readonly Label state=new(){AutoSize=true,MaximumSize=new(470,0)};
    readonly Label detail=new(){AutoSize=true,MaximumSize=new(470,0)};
    readonly Button accept=new(){Text="Разрешить на минуту",AutoSize=true,MinimumSize=new(140,34)};
    readonly Button decline=new(){Text="Отклонить",AutoSize=true,MinimumSize=new(100,34)};
    readonly Button revoke=new(){Text="Отозвать доступ",AutoSize=true,MinimumSize=new(130,34)};
    RemoteServer? shown;
    string? nonce;
    bool snapshotMode;
    CancellationTokenSource? searchRun;
    long generation;
    public ContactsPanel(Func<RemoteServer?> bridge,Action openSettings){
        this.bridge=bridge;
        Text="Синхронизация контактов · Ruve Media";
        StartPosition=FormStartPosition.CenterScreen;Font=new("Segoe UI",10);AutoScaleMode=AutoScaleMode.Dpi;
        ClientSize=new(540,360);MinimumSize=new(475,320);
        var body=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,AutoScroll=true,Padding=new(18)};
        Controls.Add(body);
        body.Controls.Add(new Label{Text="Синхронизация контактов",Font=new Font("Segoe UI",16,FontStyle.Bold),AutoSize=true});
        body.Controls.Add(state);body.Controls.Add(detail);
        var settings=new Button{Text="Разрешения…",AutoSize=true,MinimumSize=new(96,34)};
        settings.Click+=(_,_)=>openSettings();
        void Row(params Control[] widgets){
            var group=new FlowLayoutPanel{AutoSize=true,WrapContents=false,Margin=new(0)};
            group.Controls.AddRange(widgets);body.Controls.Add(group);
        }
        Row(accept,decline,revoke,settings);Row(input,search);body.Controls.Add(rows);
        body.Controls.Add(new Label{Text="При синхронизации ПК временно получает имена и последние две цифры номеров. Данные удаляются при отзыве, разрыве связи или окончании сеанса. Телефоны, фото и другие поля не передаются.",AutoSize=true,MaximumSize=new(470,0)});
        accept.Click+=(_,_)=>Approval(true);
        decline.Click+=(_,_)=>Approval(false);
        revoke.Click+=(_,_)=>{if(bridge()==shown)shown?.Contacts.Revoke();RefreshSession();};
        input.TextChanged+=(_,_)=>RefreshSession();
        search.Click+=async (_,_)=>await Search();
        input.KeyDown+=(_,e)=>{if(e.KeyCode==Keys.Enter&&search.Enabled){e.SuppressKeyPress=true;search.PerformClick();}};
        Shown+=(_,_)=>{RefreshSession();timer.Start();};
        timer.Tick+=(_,_)=>RefreshSession();
        Disposed+=(_,_)=>{timer.Dispose();searchRun?.Cancel();};
    }
    void Approval(bool allow){
        if(shown==bridge()&&nonce is { } expected)shown?.Contacts.Approve(expected,allow,snapshotMode);
        RefreshSession();
    }
    void ClearContactData(){
        if(rows.Items.Count!=0)rows.Items.Clear();
        if(input.Text.Length!=0)input.Clear();
        if(detail.Text.Length!=0)detail.Text="";
        searchRun?.Cancel();
    }
    void RefreshSession(){
        var current=bridge();
        var ctr=current?.Contacts;
        var session=ctr?.State()??new(false,false,false);
        var next=session.ViewRevision;
        if(shown!=current||generation!=next||!session.Ready){
            bool changed=shown!=current||generation!=next;
            shown=current;generation=next;
            if(changed||!session.Ready)ClearContactData();
        }
        var label=current?.PairedLabel is null?"Сначала подключи и сопряги телефон.":!session.Enabled?"Поиск контактов выключен в разрешениях на ПК.":
            session.Pending?(session.SnapshotMode?$"Телефон просит временно передать все имена и маски номеров: ещё {session.Seconds} с.":$"Сопряжённый телефон запрашивает доступ: ещё {session.Seconds} с."):
            session.Ready?(session.SnapshotMode?(session.SnapshotCount is int n?$"Синхронизировано: {n}. Доступно ещё {session.Seconds} с.":$"Синхронизация… ещё {session.Seconds} с."):
            $"Поиск доступен ещё {session.Seconds} с."):"Открой Ruve Media на телефоне и включи поиск контактов для этого ПК.";
        if(state.Text!=label)state.Text=label;
        nonce=session.PendingId;snapshotMode=session.SnapshotMode;
        accept.Enabled=decline.Enabled=session.Pending&&nonce is not null;
        revoke.Enabled=session.Ready||session.Pending;
        input.Enabled=session.Ready&&(!session.SnapshotMode||session.SnapshotCount.HasValue);
        search.Enabled=input.Enabled&&searchRun is null&&ContactBroker.ValidQuery(input.Text);
    }
    async Task Search(){
        if(shown!=bridge()||shown is not { } server||!server.Contacts.State().Ready||searchRun is not null)return;
        using var cancel=new CancellationTokenSource();
        searchRun=cancel;search.Enabled=false;rows.Items.Clear();detail.Text="Ожидаем поиск на телефоне…";
        if(server.Contacts.State().SnapshotMode)detail.Text="Поиск в синхронизированных контактах…";
        var epoch=generation;
        try{
            var answer=await server.Contacts.Submit(input.Text,cancel.Token);
            if(cancel.IsCancellationRequested||IsDisposed||bridge()!=server||!server.Contacts.State().Ready||epoch!=server.Contacts.State().ViewRevision)return;
            if(answer.Status=="ok"){
                foreach(var entry in answer.Contacts??[])rows.Items.Add(entry.Mask is null?entry.Name:$"{entry.Name}  {entry.Mask}");
                detail.Text=rows.Items.Count>0?$"Найдено: {rows.Items.Count}":"Совпадений нет.";
            }else detail.Text=answer.Status=="busy"?"Поиск уже идёт или достигнут лимит.":"Телефон не ответил на запрос.";
        }finally{searchRun=null;if(!IsDisposed)RefreshSession();}
    }
}

