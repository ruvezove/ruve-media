namespace Ruve.Media;

sealed class FindPhonePanel:Form
{
    public FindPhonePanel(Func<RemoteServer?> bridge,Action openPermissions){
        Text="Поиск телефона · Ruve Media";
        StartPosition=FormStartPosition.CenterScreen;
        Font=new("Segoe UI",10);
        AutoScaleMode=AutoScaleMode.Dpi;
        ClientSize=new(495,290);
        MinimumSize=new(410,270);
        var flow=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,AutoScroll=true,Padding=new(18)};
        Controls.Add(flow);
        flow.Controls.Add(new Label{Text="Поиск телефона",Font=new Font("Segoe UI",16,FontStyle.Bold),AutoSize=true});
        var hint=new Label{AutoSize=true,MaximumSize=new(420,0)};
        var seen=new Label{AutoSize=true};
        var power=new Label{AutoSize=true};
        var sound=new Label{AutoSize=true};
        flow.Controls.AddRange([hint,seen,power,sound]);
        var row=new FlowLayoutPanel{AutoSize=true,WrapContents=false,Margin=new(0,12,0,0)};
        var ring=new Button{Text="Подать сигнал",AutoSize=true,MinimumSize=new(120,36)};
        var stop=new Button{Text="Остановить",AutoSize=true,MinimumSize=new(100,36)};
        var permissions=new Button{Text="Разрешения…",AutoSize=true,MinimumSize=new(115,36)};
        var sent=new Label{AutoSize=true,MaximumSize=new(425,0)};
        row.Controls.AddRange([ring,stop,permissions]);flow.Controls.Add(row);flow.Controls.Add(sent);
        RemoteServer? viewed=null;
        string? run=null;
        ring.Click+=(_,_)=>Send(true);
        stop.Click+=(_,_)=>Send(false);
        permissions.Click+=(_,_)=>openPermissions();
        void Send(bool start){
            if(run is { } expected&&viewed is { } same&&same==bridge()&&same.QueueFindPhone(start,expected))
                sent.Text=start?"Запрос поставлен в очередь. Ждём ответ телефона.":"Запрос остановки принят мостом.";
            else sent.Text="Нет свежего ответа или действие сейчас недоступно.";
            RefreshReport();
        }
        static void Set(Label label,string value){if(label.Text!=value)label.Text=value;}
        void RefreshReport(){
            var active=bridge();
            var state=active?.FindPhoneSnapshot()??new(false,false);
            Set(hint,active?.PairedLabel is null?"Подключи и сопряги телефон.":!state.Enabled?"Включи поиск телефона в разрешениях Ruve Media на ПК.":
                !state.Fresh?"Открой Ruve Media на телефоне и включи поиск для этого ПК.":"Телефон на связи. Повторный сигнал не чаще раза в минуту.");
            Set(seen,state.LastSeen is { } time?$"Последний ответ: {time.ToLocalTime():HH:mm:ss}":"Последний ответ: —");
            string battery=state.Battery is { } percentage?$"{percentage}%":"—";
            string charging=state.Charging is bool b?(b?" · заряжается":" · не заряжается"):"";
            Set(power,$"Батарея: {battery}{charging}");
            Set(sound,!state.Fresh?"Звук: —":state.Ringing==true?"Звук: телефон сообщает о сигнале":state.Audible==true?"Звук: можно подать сигнал":"Звук: телефон сейчас не разрешает сигнал");
            viewed=active;run=state.Run;
            ring.Enabled=state.CanRing;stop.Enabled=state.CanStop;
            if(!state.Enabled)Set(sent,"");
        }
        var timer=new System.Windows.Forms.Timer{Interval=300};
        timer.Tick+=(_,_)=>RefreshReport();
        Shown+=(_,_)=>{RefreshReport();timer.Start();};
        Disposed+=(_,_)=>timer.Dispose();
    }
}

