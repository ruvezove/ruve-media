namespace Ruve.Media;

sealed class PhoneMediaPanel : Form
{
    static readonly Color Ink=Color.FromArgb(243,245,248),Muted=Color.FromArgb(181,190,201),
        Background=Color.FromArgb(15,17,20),Surface=Color.FromArgb(24,27,32),Accent=Color.FromArgb(162,232,210),
        Warning=Color.FromArgb(250,211,151);
    readonly Func<PhoneRelay?> relay;
    readonly System.Windows.Forms.Timer watch=new(){Interval=350};
    readonly Label title=new(){AutoSize=true,Name="MediaTitle",UseMnemonic=false,TabStop=false};
    readonly Label subtitle=new(){AutoSize=true,Name="MediaArtist",UseMnemonic=false,TabStop=false};
    readonly Label status=new(){AutoSize=true,Name="MediaStatus",UseMnemonic=false,TabStop=false,AccessibleRole=AccessibleRole.StaticText};
    readonly Label instructions=new(){AutoSize=true,Name="MediaInstructions",UseMnemonic=false,TabStop=false};
    readonly TableLayoutPanel layout=new(){AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,Dock=DockStyle.Top,ColumnCount=1};
    readonly Label sourceLabel=new(){Text="Плеер телефона",AutoSize=true,Name="PhoneSourceLabel"};
    readonly ComboBox sourcePicker=new(){DropDownStyle=ComboBoxStyle.DropDownList,Dock=DockStyle.Top,AccessibleName="Выбрать плеер телефона",Name="PhoneSource"};
    readonly TableLayoutPanel controls=new(){AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,Dock=DockStyle.Top,ColumnCount=2,RowCount=3};
    readonly (Button Button,int Mask)[] buttons;
    PhonePanelStatus? shown;
    bool? listening;
    string? session;
    sealed record SourceChoice(string? Id,string Label){public override string ToString()=>Label;}
    bool updatingSource;
    string? expectedSource;
    long pendingSourceUntil;
    bool sourceWasPending;

    public PhoneMediaPanel(Func<PhoneRelay?> relay){
        this.relay=relay;
        Text="Ruve Media · Плеер телефона";
        StartPosition=FormStartPosition.CenterScreen;
        AutoScaleDimensions=new(96,96);
        AutoScaleMode=AutoScaleMode.Dpi;
        MinimumSize=new(320,230);
        Size=new(452,400);
        Font=new("Segoe UI",10);
        var hc=SystemInformation.HighContrast;
        ForeColor=hc?SystemColors.WindowText:Ink;
        BackColor=hc?SystemColors.Window:Background;
        var scroll=new Panel{AutoScroll=true,Dock=DockStyle.Fill};
        scroll.Controls.Add(layout);
        Controls.Add(scroll);
        layout.Padding=new(16);
        layout.ColumnStyles.Add(new(SizeType.Percent,100));
        controls.ColumnStyles.Add(new(SizeType.Percent,50));
        controls.ColumnStyles.Add(new(SizeType.Percent,50));
        controls.Padding=new(8);
        controls.BackColor=hc?SystemColors.Window:Surface;
        var header=new Label{
            Text="RUVE MEDIA  ·  ТЕЛЕФОН",AutoSize=true,ForeColor=hc?SystemColors.WindowText:Accent,
            Font=new("Segoe UI Semibold",9),AccessibleRole=AccessibleRole.StaticText,Margin=new(0,0,0,8)
        };
        title.Font=new("Segoe UI Semibold",18);
        title.Margin=new(0,0,0,3);
        subtitle.ForeColor=hc?SystemColors.WindowText:Muted;
        subtitle.Margin=new(0,0,0,8);
        status.Font=new("Segoe UI Semibold",11);
        status.Margin=new(0,12,0,2);
        instructions.ForeColor=hc?SystemColors.WindowText:Muted;
        instructions.Margin=new(0,2,0,0);
        Button Make(string text,string action,int column,int row,int span=1){
            var b=new ControlButton(text,!hc){
                Name=action,AccessibleName=text,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,
                Dock=DockStyle.Fill,Enabled=false,Margin=new(4),MinimumSize=new(0,42)
            };
            b.Click+=(_,_)=>{if(session is not null)relay()?.Queue(session,action);};
            controls.Controls.Add(b,column,row);
            if(span!=1)controls.SetColumnSpan(b,span);
            return b;
        }
        buttons=[(Make("Воспроизвести","play",0,0),1),(Make("Пауза","pause",1,0),2),
                 (Make("Предыдущий","previous",0,1),4),(Make("Следующий","next",1,1),8),
                 (Make("Остановить","stop",0,2,2),16)];
        layout.Controls.Add(header);
        layout.Controls.Add(title);
        layout.Controls.Add(subtitle);
        layout.Controls.Add(sourceLabel);
        layout.Controls.Add(sourcePicker);
        sourcePicker.SelectionChangeCommitted+=(_,_)=>{
            if(updatingSource||sourcePicker.SelectedItem is not SourceChoice picked)return;
            var current=relay();
            if(current?.QueueSource(picked.Id)==true){
                expectedSource=picked.Id;pendingSourceUntil=Environment.TickCount64+3400;
            }
            RefreshPhone();
        };
        layout.Controls.Add(controls);
        layout.Controls.Add(status);
        layout.Controls.Add(instructions);
        scroll.ClientSizeChanged+=(_,_)=>WrapText(scroll.ClientSize.Width);
        WrapText(scroll.ClientSize.Width);
        watch.Tick+=(_,_)=>RefreshPhone();
        VisibleChanged+=(_,_)=>{if(Visible){RefreshPhone();watch.Start();}else watch.Stop();};
        Disposed+=(_,_)=>watch.Dispose();
        RefreshPhone();
    }

    void WrapText(int clientWidth){
        var max=new Size(Math.Max(1,clientWidth-layout.Padding.Horizontal-SystemInformation.VerticalScrollBarWidth),0);
        foreach(var label in new[]{title,subtitle,status,instructions})
            if(label.MaximumSize!=max)label.MaximumSize=max;
    }

    internal void RefreshPhone(){
        var receiver=relay();
        var line=receiver is not null;
        var report=receiver?.Snapshot()??new(PhoneAvailability.Awaiting);
        RenderSources(report);
        bool sourcePending=pendingSourceUntil>0;
        if(shown==report&&listening==line&&sourceWasPending==sourcePending)return;
        shown=report;listening=line;sourceWasPending=sourcePending;
        var s=report.Media;
        session=sourcePending?null:s?.Session;
        SetText(title,string.IsNullOrWhiteSpace(s?.Title)?"Медиа телефона":s.Title);
        SetText(subtitle,s?.Artist??"");
        string heading,detail;
        if(!line){
            heading="Доступ на ПК выключен";
            detail="Включи доступ в главном окне Ruve Media.";
        }else{
            (heading,detail)=report.Availability switch{
                PhoneAvailability.Active=>(s?.Playback switch{
                    "Playing"=>"Воспроизводится","Paused"=>"Пауза","Stopped"=>"Остановлено",_=>"Загрузка"},
                    "Кнопки управляют плеером телефона."),
                PhoneAvailability.Empty when report.SourceMode=="manual"=>("Выбранный плеер недоступен","Выбери другой плеер телефона или режим «Авто»."),
                PhoneAvailability.Empty=>("На телефоне нет активной медиасессии","Запусти музыку на телефоне."),
                PhoneAvailability.Disabled=>("Доступ выключен на телефоне","Чтобы управлять им с ПК, снова включи доступ в Ruve Media на телефоне."),
                PhoneAvailability.Expired=>("Нет свежего ответа от телефона","Проверь соединение и открой Ruve Media на телефоне."),
                _=>("Ожидаю данные от телефона","Открой Ruve Media на телефоне и включи управление телефоном с ПК.")
            };
        }
        SetText(status,heading);
        SetText(instructions,detail);
        var tone=SystemInformation.HighContrast?SystemColors.WindowText:report.Availability switch{
            PhoneAvailability.Active=>Accent,PhoneAvailability.Expired=>Warning,_=>Muted};
        if(status.ForeColor!=tone)status.ForeColor=tone;
        foreach(var (button,mask) in buttons){
            bool enabled=!sourcePending&&((s?.Actions??0)&mask)!=0;
            if(button.Enabled!=enabled)button.Enabled=enabled;
        }
    }

    void RenderSources(PhonePanelStatus report){
        bool shown=report.Sources is not null;
        if(sourceLabel.Visible!=shown)sourceLabel.Visible=shown;
        if(sourcePicker.Visible!=shown)sourcePicker.Visible=shown;
        if(!shown){pendingSourceUntil=0;return;}
        if(pendingSourceUntil>0&&(Environment.TickCount64>=pendingSourceUntil||
            report.SelectedSourceId==expectedSource))pendingSourceUntil=0;
        var rows=new List<SourceChoice>{new(null,"Авто")};
        rows.AddRange(report.Sources!.Select(s=>new SourceChoice(s.Id,s.Label)));
        if(report.SelectedSourceId is { } current&&!rows.Any(x=>x.Id==current))
            rows.Add(new(current,"Выбранный плеер недоступен"));
        var match=pendingSourceUntil>0?expectedSource:report.SelectedSourceId;
        updatingSource=true;
        try{
            // Preserve keyboard focus and an open dropdown while the phone sends identical snapshots.
            if(!sourcePicker.DroppedDown&&!sourcePicker.Items.Cast<SourceChoice>().SequenceEqual(rows)){
                sourcePicker.BeginUpdate();
                sourcePicker.Items.Clear();sourcePicker.Items.AddRange(rows.Cast<object>().ToArray());
                sourcePicker.EndUpdate();
            }
            if(!sourcePicker.DroppedDown){
                int i=Array.FindIndex(sourcePicker.Items.Cast<SourceChoice>().ToArray(),x=>x.Id==match);
                if(i>=0&&sourcePicker.SelectedIndex!=i)sourcePicker.SelectedIndex=i;
            }
            bool enabled=pendingSourceUntil==0&&rows.Count>1;
            if(sourcePicker.Enabled!=enabled)sourcePicker.Enabled=enabled;
            SetText(sourceLabel,pendingSourceUntil>0?"Переключение плеера…":"Плеер телефона");
        }finally{updatingSource=false;}
    }
    static void SetText(Label label,string text){if(label.Text!=text)label.Text=text;}

    sealed class ControlButton : Button
    {
        readonly bool styled;
        public ControlButton(string text,bool styled){
            this.styled=styled;
            Text=text;
            if(!styled)return;
            ForeColor=Ink;
            BackColor=Color.FromArgb(41,46,54);
            FlatStyle=FlatStyle.Flat;
            FlatAppearance.BorderColor=Color.FromArgb(76,84,96);
            FlatAppearance.MouseOverBackColor=Color.FromArgb(57,64,75);
            FlatAppearance.MouseDownBackColor=Color.FromArgb(70,81,91);
            UseVisualStyleBackColor=false;
        }
        protected override void OnGotFocus(EventArgs e){base.OnGotFocus(e);Invalidate();}
        protected override void OnLostFocus(EventArgs e){base.OnLostFocus(e);Invalidate();}
        protected override void OnPaint(PaintEventArgs e){
            base.OnPaint(e);
            if(!styled||!Enabled||!Focused)return;
            int inset=Math.Max(3,(int)Math.Round(DeviceDpi/24d));
            if(ClientSize.Width<=2*inset||ClientSize.Height<=2*inset)return;
            using var pen=new Pen(Accent,Math.Max(1,DeviceDpi/64f));
            e.Graphics.DrawRectangle(pen,inset,inset,ClientSize.Width-2*inset-1,ClientSize.Height-2*inset-1);
        }
    }
}

