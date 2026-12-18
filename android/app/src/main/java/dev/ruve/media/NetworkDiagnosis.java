package dev.ruve.media;

import android.content.Context;
import android.net.*;
import java.net.*;

final class NetworkDiagnosis {
    static String message(Context c,Exception e,PairCode pair){
        Throwable cause=e;
        for(int depth=0;cause!=null&&depth<8;depth++,cause=cause.getCause()){
            String detail=cause.getMessage();
            if(detail!=null&&detail.contains("RM-TLS-IP-SAN"))
                return "Сертификат выпущен не для этого адреса или запущена старая версия ПК. Выйди из Ruve Media через трей, запусти 0.1.7 и получи новый код.";
            if(cause instanceof Connection.PinMismatch || detail!=null&&detail.contains("RM-TLS-PIN"))
                return "Это другой сертификат ПК. Не продолжай: проверь выбранный адрес и отсканируй свежий QR на своём ПК.";
            if(cause instanceof java.security.cert.CertificateExpiredException ||
               cause instanceof java.security.cert.CertificateNotYetValidException)
                return "Сертификат просрочен или ещё не действует. Сверь дату на ПК и телефоне.";
        }
        if(e instanceof Connection.Response)return e.getMessage();
        if(e instanceof javax.net.ssl.SSLException)
            return "ПК ответил, но не установил защищённое соединение (TLS). Проверь, что на этом адресе и порту запущена только Windows-версия Ruve Media 0.1.7.";
        if(!(e instanceof SocketTimeoutException||e instanceof ConnectException||e instanceof NoRouteToHostException))
            return e instanceof java.io.IOException&&e.getMessage()!=null?e.getMessage():"Проверь код сопряжения и доступ на ПК.";
        if(pair==null)return "ПК не отвечает. Проверь, что он включён и доступ открыт в Ruve Media.";
        if(pair.bluetooth())return "Нет ответа по Bluetooth. Проверь системное сопряжение и включи Bluetooth в Ruve Media на ПК.";
        if("tailscale".equals(pair.scope))
            return "Нет ответа по Tailscale. Проверь, что он подключён на обоих устройствах, выбран адрес Tailscale ПК и правила сети разрешают соединение.";
        boolean localNetwork=false,hasIpv4=false,matching=false;
        try{
            ConnectivityManager m=(ConnectivityManager)c.getSystemService(Context.CONNECTIVITY_SERVICE);
            for(Network net:m.getAllNetworks()){
                NetworkCapabilities cap=m.getNetworkCapabilities(net);
                if(cap==null||!(cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))continue;
                localNetwork=true;LinkProperties props=m.getLinkProperties(net);
                if(props==null)continue;
                for(LinkAddress addr:props.getLinkAddresses())if(addr.getAddress() instanceof Inet4Address){
                    hasIpv4=true;int prefix=pair.prefix>0?pair.prefix:addr.getPrefixLength();
                    if(PairCode.sameSubnet(pair.host,addr.getAddress().getHostAddress(),prefix))matching=true;
                }
            }
            if(!localNetwork)return "Для такого QR нужна одна локальная сеть. Подключи телефон к Wi‑Fi или создай QR на адресе Tailscale.";
            if(hasIpv4&&!matching)return "Телефон и адрес из QR в разных подсетях. Выбери на ПК нужный Wi‑Fi/Ethernet и создай новый QR.";
        }catch(SecurityException ignored){}
        if(e instanceof ConnectException)
            return "ПК не принимает соединение. Проверь, что в новой версии нажато «Включить доступ» на адресе из QR и выбран профиль частной сети.";
        return "ПК не ответил в локальной сети. Проверь, не гостевой ли Wi‑Fi, нет ли изоляции клиентов и пропускает ли брандмауэр частной сети порт 47761.";
    }
}
