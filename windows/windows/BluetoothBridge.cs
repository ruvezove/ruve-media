using System.Net;
using System.Net.Sockets;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Rfcomm;
using Windows.Networking.Sockets;

namespace Ruve.Media;

// Preserve end-to-end pinned TLS by relaying the authenticated RFCOMM stream to a loopback-only listener.
sealed class BluetoothBridge : IDisposable
{
    static readonly Guid ServiceId = new("2f3da661-871e-49c8-9848-31751d51b6cc");
    readonly RfcommServiceProvider provider;
    readonly StreamSocketListener listener = new();
    readonly SemaphoreSlim slots = new(4);
    readonly CancellationTokenSource stop = new();
    readonly int port;

    BluetoothBridge(RfcommServiceProvider provider,int port){this.provider=provider;this.port=port;}
    public static async Task<BluetoothBridge> Start(int port)
    {
        var radio = await BluetoothAdapter.GetDefaultAsync();
        if(radio is null || !radio.IsClassicSupported)throw new InvalidOperationException("Bluetooth Classic недоступен.");
        var provider=await RfcommServiceProvider.CreateAsync(RfcommServiceId.FromUuid(ServiceId));
        var bridge=new BluetoothBridge(provider,port);
        try{
            bridge.listener.ConnectionReceived+=bridge.OnConnection;
            await bridge.listener.BindServiceNameAsync(provider.ServiceId.AsString(),SocketProtectionLevel.BluetoothEncryptionWithAuthentication);
            provider.StartAdvertising(bridge.listener,false);
            return bridge;
        }catch{bridge.Dispose();throw;}
    }
    async void OnConnection(StreamSocketListener sender,StreamSocketListenerConnectionReceivedEventArgs args)
    {
        using var remote=args.Socket;
        if(!slots.Wait(0))return;
        try{
            using var deadline=CancellationTokenSource.CreateLinkedTokenSource(stop.Token);
            deadline.CancelAfter(TimeSpan.FromSeconds(75));
            using var bluetooth=await BluetoothDevice.FromHostNameAsync(remote.Information.RemoteHostName).AsTask(deadline.Token);
            if(bluetooth?.DeviceInformation.Pairing.IsPaired!=true)return;
            using var local=new TcpClient(AddressFamily.InterNetwork){NoDelay=true};
            await local.ConnectAsync(IPAddress.Loopback,port,deadline.Token);
            using var tcp=local.GetStream();
            using var input=remote.InputStream.AsStreamForRead(0);
            using var output=remote.OutputStream.AsStreamForWrite(0);
            var inbound=input.CopyToAsync(tcp,8192,deadline.Token);
            var outbound=tcp.CopyToAsync(output,8192,deadline.Token);
            await Task.WhenAny(inbound,outbound);
            await deadline.CancelAsync();
            local.Close();remote.Dispose();
            await Task.WhenAll(inbound,outbound);
        }catch(Exception e)when(e is IOException or OperationCanceledException or SocketException or InvalidOperationException or System.Runtime.InteropServices.COMException or UnauthorizedAccessException){}
        finally{slots.Release();}
    }
    public void Dispose(){
        stop.Cancel();listener.ConnectionReceived-=OnConnection;
        try{provider.StopAdvertising();}catch(System.Runtime.InteropServices.COMException){}
        listener.Dispose();
    }
}
