package dev.ruve.media;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

// Only a private loopback transport adapter: requests sent through it still use pinned HTTPS.
final class BluetoothLink implements AutoCloseable {
    private static final UUID SERVICE=UUID.fromString("2f3da661-871e-49c8-9848-31751d51b6cc");
    private final BluetoothSocket radio;
    private final ServerSocket server;
    private volatile Socket local;

    static boolean validAddress(String value){return BluetoothAdapter.checkBluetoothAddress(value);}
    static List<BluetoothDevice> peers(){
        BluetoothAdapter adapter=BluetoothAdapter.getDefaultAdapter();
        if(adapter==null||!adapter.isEnabled())return new ArrayList<>();
        List<BluetoothDevice> peers=new ArrayList<>(adapter.getBondedDevices());
        peers.sort(Comparator.comparing(BluetoothDevice::getAddress));
        return peers;
    }
    static BluetoothLink open(String address)throws IOException{
        BluetoothDevice chosen=null;
        for(BluetoothDevice peer:peers())if(address.equals(peer.getAddress())){chosen=peer;break;}
        if(chosen==null)throw new IOException("Bluetooth: сначала выполни системное сопряжение с ПК.");
        BluetoothSocket socket=chosen.createRfcommSocketToServiceRecord(SERVICE);
        try{
            socket.connect();
            return new BluetoothLink(socket);
        }catch(IOException|RuntimeException e){closeSocket(socket);throw e;}
    }
    private BluetoothLink(BluetoothSocket radio)throws IOException{
        this.radio=radio;server=new ServerSocket(0,1,InetAddress.getByName(PairCode.LOOPBACK));
        server.setSoTimeout(5000);
        start(()->{
            try{
                Socket incoming=server.accept();local=incoming;
                server.close();
                start(()->copy(incoming.getInputStream(),radio.getOutputStream()));
                copy(radio.getInputStream(),incoming.getOutputStream());
            }catch(IOException ignored){}finally{close();}
        });
    }
    int port(){return server.getLocalPort();}
    private static void copy(InputStream in,OutputStream out)throws IOException{
        byte[] data=new byte[8192];int size;
        while((size=in.read(data))!=-1){out.write(data,0,size);out.flush();}
    }
    private interface Pump {void run()throws IOException;}
    private void start(Pump body){
        Thread thread=new Thread(()->{try{body.run();}catch(IOException e){close();}},"ruve-rfcomm");
        thread.setDaemon(true);thread.start();
    }
    private static void closeSocket(AutoCloseable c){if(c!=null)try{c.close();}catch(Exception ignored){}}
    @Override public void close(){closeSocket(server);closeSocket(local);closeSocket(radio);}
}
