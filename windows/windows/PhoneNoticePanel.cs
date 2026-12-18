namespace Ruve.Media;

sealed class PhoneNoticePanel:Form
{
    public PhoneNoticePanel(Func<RemoteServer?> bridge,Action openSettings){
        Text="Уведомления телефона · Ruve Media";
        StartPosition=FormStartPosition.CenterScreen;Font=new("Segoe UI",10);AutoScaleMode=AutoScaleMode.Dpi;
        ClientSize=new(490,270);MinimumSize=new(380,215);
        var flow=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,AutoScroll=true,Padding=new(18)};
        Controls.Add(flow);
        flow.Controls.Add(new Label{Text="Уведомления телефона",Font=new("Segoe UI",16,FontStyle.Bold),AutoSize=true});
        flow.Controls.Add(new Label{Text="Видны только названия выбранных приложений. Текст, отправители и история не передаются.",AutoSize=true,MaximumSize=new(415,0)});
        var state=new Label{AutoSize=true,MaximumSize=new(415,0)};
        var latest=new Label{AutoSize=true,MaximumSize=new(415,0)};
        var settings=new Button{Text="Разрешения…",AutoSize=true,MinimumSize=new(112,36)};
        settings.Click+=(_,_)=>openSettings();
        flow.Controls.AddRange([state,latest,settings]);
        var timer=new System.Windows.Forms.Timer{Interval=250};
        RemoteServer? watched=null;
        void Watch(RemoteServer? next){
            if(watched==next)return;
            watched?.WatchPhoneNotices(false);watched=next;watched?.WatchPhoneNotices(true);latest.Text="";
        }
        void Display(){
            if(!ContainsFocus){Watch(null);return;}
            Watch(bridge());
            var snapshot=watched?.PhoneNoticeSnapshot()??default;
            string status=!snapshot.Enabled?"Пересылка выключена в настройках ПК.":snapshot.Fresh?
                "Телефон на связи.":"Открой «Уведомления телефона» на телефоне и разреши передачу.";
            string last=snapshot.App is { } app && snapshot.Received is { } receivedAt?$"{app} · {receivedAt.ToLocalTime():HH:mm:ss}":"";
            if(state.Text!=status)state.Text=status;
            if(latest.Text!=last)latest.Text=last;
        }
        Activated+=(_,_)=>Display(); Deactivate+=(_,_)=>Watch(null);
        timer.Tick+=(_,_)=>Display();Shown+=(_,_)=>timer.Start();
        Disposed+=(_,_)=>{timer.Dispose();Watch(null);};
    }
}
