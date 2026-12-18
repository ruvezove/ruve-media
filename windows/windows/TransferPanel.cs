using System.Runtime.InteropServices;

namespace Ruve.Media;

sealed class TransferPanel : Form
{
    readonly PeerTransfer peer;
    readonly System.Windows.Forms.Timer watch=new(){Interval=500};
    readonly CancellationTokenSource closing=new();
    readonly Label headline=new(){AutoSize=true,MaximumSize=new(410,0)};
    readonly Label state=new(){AutoSize=true,MaximumSize=new(410,0),UseMnemonic=false};
    readonly Label fileIn=new(){AutoSize=true,MaximumSize=new(410,0),UseMnemonic=false};
    readonly Label fileOut=new(){AutoSize=true,MaximumSize=new(410,0),UseMnemonic=false};
    readonly Button sendText=new(){Text="Предложить текст из буфера",AutoSize=true};
    readonly Button applyText=new(){Text="Применить полученный текст",AutoSize=true};
    readonly Button discardText=new(){Text="Отклонить текст",AutoSize=true};
    readonly Button sendFile=new(){Text="Выбрать файл для телефона",AutoSize=true};
    readonly Button acceptFile=new(){Text="Принять и выбрать место",AutoSize=true};
    readonly Button discardFile=new(){Text="Отклонить или отменить",AutoSize=true};
    readonly Button cancelOutgoing=new(){Text="Отменить отправку",AutoSize=true};
    bool preparing;
    public TransferPanel(PeerTransfer peer){
        this.peer=peer;
        Text="Передача · Ruve Media";MinimumSize=new(485,430);ClientSize=new(535,470);
        StartPosition=FormStartPosition.CenterScreen;
        AutoScaleMode=AutoScaleMode.Dpi;Font=new("Segoe UI",10);
        var layout=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,Padding=new(16),AutoScroll=true};
        Controls.Add(layout);
        headline.Font=new("Segoe UI Semibold",15);
        layout.Controls.Add(headline);
        layout.Controls.Add(new Label{Text="Буфер обмена",AutoSize=true,Margin=new(3,12,3,2)});
        layout.Controls.Add(Line(sendText,applyText));layout.Controls.Add(discardText);
        layout.Controls.Add(new Label{Text="На телефон",AutoSize=true,Margin=new(3,12,3,2)});
        layout.Controls.Add(fileOut);layout.Controls.Add(Line(sendFile,cancelOutgoing));
        layout.Controls.Add(new Label{Text="С телефона",AutoSize=true,Margin=new(3,12,3,2)});
        layout.Controls.Add(fileIn);layout.Controls.Add(Line(acceptFile,discardFile));layout.Controls.Add(state);
        sendText.Click+=(_,_)=>OfferClipboard();applyText.Click+=(_,_)=>ApplyClipboard();
        discardText.Click+=(_,_)=>{if(peer.PendingText() is { } text)peer.RejectText(text.Id);RefreshFlags();};
        sendFile.Click+=async (_,_)=>await OfferFile();
        acceptFile.Click+=(_,_)=>AcceptFile();
        discardFile.Click+=(_,_)=>{if(peer.Snapshot().Incoming is { } file)peer.Cancel(file.Id);RefreshFlags();};
        cancelOutgoing.Click+=(_,_)=>{if(peer.Snapshot().Outgoing is { } file)peer.Cancel(file.Id);RefreshFlags();};
        watch.Tick+=(_,_)=>RefreshFlags();
        Shown+=(_,_)=>{RefreshFlags();watch.Start();};
        FormClosed+=(_,_)=>{watch.Stop();watch.Dispose();closing.Cancel();};
        Disposed+=(_,_)=>closing.Dispose();
        RefreshFlags();
    }
    static FlowLayoutPanel Line(params Control[] controls){
        var pane=new FlowLayoutPanel{AutoSize=true,WrapContents=true,Margin=new(0),MaximumSize=new(480,0)};
        pane.Controls.AddRange(controls);return pane;
    }
    static string FileLine(FileOffer? file,string empty){
        if(file is null)return empty;
        string status=file.Status switch{
            "waiting"=>"ожидает подтверждения", "accepted"=>"разрешено", "transferring"=>"передача",
            "completed"=>"сохранено", "rejected"=>"передача отклонена или не завершилась",_=>"ожидание"
        };
        return $"{file.Name} · {file.Size:N0} Б · {status}";
    }
    void RefreshFlags(){
        var queue=peer.Snapshot();
        var clipboard=peer.ClipboardEnabled;var files=peer.FilesEnabled;var pending=peer.PendingText();
        headline.Text=clipboard||files?"Передача только по запросу":"Доступ выключен в настройках";
        sendText.Enabled=clipboard;applyText.Enabled=clipboard&&pending is not null;discardText.Enabled=applyText.Enabled;
        sendFile.Enabled=files&&!preparing&&queue.Outgoing?.Status!="transferring";
        acceptFile.Enabled=files&&queue.Incoming?.Status=="waiting";
        discardFile.Enabled=files&&queue.Incoming?.Status is "waiting" or "accepted" or "transferring";
        cancelOutgoing.Enabled=files&&queue.Outgoing is not null;
        fileOut.Text=FileLine(queue.Outgoing,"Файл не предложен.");
        fileIn.Text=FileLine(queue.Incoming,"Файл не предложен.");
    }
    void OfferClipboard(){
        if(!peer.ClipboardEnabled)return;
        long version=peer.ClipboardEpoch;
        if(MessageBox.Show(this,"Прочитать текущий текст из буфера Windows и разово предложить его сопряжённому телефону?","Передача текста",
            MessageBoxButtons.YesNo,MessageBoxIcon.Question,MessageBoxDefaultButton.Button2)!=DialogResult.Yes)return;
        try{
            state.Text=peer.ClipboardEnabled&&peer.ClipboardEpoch==version&&Clipboard.ContainsText(TextDataFormat.UnicodeText)&&
                peer.OfferText(version,Clipboard.GetText(TextDataFormat.UnicodeText))?"Текст предложен на 60 секунд.":"Нет подходящего текста (до 32 КиБ), или доступ выключен.";
        }catch(ExternalException){state.Text="Буфер занят. Попробуй ещё раз.";}
        RefreshFlags();
    }
    void ApplyClipboard(){
        if(peer.PendingText() is not { } text)return;
        if(MessageBox.Show(this,"Заменить буфер Windows полученным текстом? Текст не будет вставлен или выполнен.","Применить текст",
            MessageBoxButtons.YesNo,MessageBoxIcon.Question,MessageBoxDefaultButton.Button2)!=DialogResult.Yes)return;
        try{state.Text=peer.ApplyText(text.Id,content=>PrivateTransferClipboard.Apply(Handle,content))?
            "Текст помещён в буфер.":"Предложение уже недоступно.";}
        catch(ExternalException){state.Text="Буфер занят. Попробуй ещё раз.";}
        RefreshFlags();
    }
    async Task OfferFile(){
        if(!peer.FilesEnabled||preparing)return;
        long version=peer.FileEpoch;
        using var picker=new OpenFileDialog{Title="Выбери один локальный файл для отправки",CheckFileExists=true,CheckPathExists=true,
            Multiselect=false,RestoreDirectory=true,AddToRecent=false};
        if(picker.ShowDialog(this)!=DialogResult.OK||!peer.FilesEnabled||peer.FileEpoch!=version)return;
        preparing=true;state.Text="Подготавливаю копию и контрольную сумму…";RefreshFlags();
        try{
            using var deadline=CancellationTokenSource.CreateLinkedTokenSource(closing.Token);
            deadline.CancelAfter(TimeSpan.FromSeconds(30));
            bool queued=await Task.Run(()=>TransferStage.Offer(peer,version,picker.FileName,deadline.Token));
            if(!IsDisposed)state.Text=queued?"Файл можно принять на телефоне в течение двух минут.":
                $"Файл превышает лимит маршрута ({peer.FileMaxBytes/1048576} МиБ), либо доступ изменился.";
        }catch(Exception e)when(e is IOException or OperationCanceledException or UnauthorizedAccessException or ArgumentException or NotSupportedException){
            if(!IsDisposed)state.Text="Не удалось безопасно подготовить указанный локальный файл.";
        }finally{preparing=false;if(!IsDisposed)RefreshFlags();}
    }
    void AcceptFile(){
        if(peer.Snapshot().Incoming is not {Status:"waiting"} row)return;
        using var picker=new SaveFileDialog{Title="Разреши приём и укажи новый файл",FileName=row.Name,AddExtension=false,
            CheckPathExists=true,OverwritePrompt=false,RestoreDirectory=true,AddToRecent=false};
        if(picker.ShowDialog(this)!=DialogResult.OK)return;
        TransferDestination? target=null;
        try{
            target=new(picker.FileName);
            if(peer.Accept(row.Id,target)){target=null;state.Text="Приём разрешён. Подтверди отправку на телефоне.";}
            else state.Text="Выбранное предложение уже недоступно.";
        }catch(Exception e)when(e is IOException or UnauthorizedAccessException or ArgumentException or NotSupportedException){
            state.Text="Нужен новый файл в доступной локальной папке, без ссылок и перезаписи.";
        }finally{target?.Dispose();RefreshFlags();}
    }
}

