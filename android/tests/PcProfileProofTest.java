package dev.ruve.media;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.Locale;
import org.json.JSONObject;

public final class PcProfileProofTest {
    private static int checks;
    private static final String DOMAIN="Ruve Media PC Identity v1\n";
    private static final String LAN="192.168.1.18", TAIL="100.119.143.81";
    private static final String PIN_A="A1".repeat(32), PIN_B="B2".repeat(32), PIN_C="C3".repeat(32);
    private static final String TOKEN="A".repeat(43), TOKEN2="B".repeat(43);
    static void yes(boolean good){checks++;if(!good)throw new AssertionError("PC profile check "+checks);}
    static JSONObject signed(KeyPair pair,String domain,String pin)throws Exception{
        Signature s=Signature.getInstance("SHA256withRSA");s.initSign(pair.getPrivate());
        s.update((domain+pin).getBytes(StandardCharsets.US_ASCII));
        return new JSONObject().put("pcIdentityKey",Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()))
            .put("pcIdentitySignature",Base64.getEncoder().encodeToString(s.sign()));
    }
    static Connection lan(String host,String pin)throws Exception{return new Connection(host,PairCode.PORT,pin,TOKEN);}
    public static void main(String[] args)throws Exception{
        KeyPairGenerator rsa=KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);KeyPair a=rsa.generateKeyPair(),b=rsa.generateKeyPair();
        JSONObject proofA=signed(a,DOMAIN,PIN_A),proofB=signed(a,DOMAIN,PIN_B);
        String identityA=PcIdentity.verified(proofA,PIN_A),identityB=PcIdentity.verified(proofB,PIN_B);
        String otherIdentity=PcIdentity.verified(signed(b,DOMAIN,PIN_A),PIN_A);
        yes(identityA!=null&&Base64.getDecoder().decode(identityA).length==32);
        yes(identityA.equals(identityB));yes(!identityA.equals(otherIdentity));
        yes(identityA.equals(PcIdentity.verified(proofA,PIN_A.toLowerCase(Locale.ROOT))));
        yes(PcIdentity.verified(proofA,PIN_B)==null);
        yes(PcIdentity.verified(signed(a,"unrelated server\n",PIN_A),PIN_A)==null);
        JSONObject mismatched=new JSONObject(proofA.toString()).put("pcIdentityKey",signed(b,DOMAIN,PIN_A).getString("pcIdentityKey"));
        yes(PcIdentity.verified(mismatched,PIN_A)==null);
        byte[] signature=Base64.getDecoder().decode(proofA.getString("pcIdentitySignature"));
        signature[1]^=1;
        yes(PcIdentity.verified(new JSONObject(proofA.toString()).put("pcIdentitySignature",
            Base64.getEncoder().encodeToString(signature)),PIN_A)==null);
        yes(PcIdentity.verified(new JSONObject().put("pcIdentitySignature","%%%").put("pcIdentityKey","%%%"),PIN_A)==null);
        yes(PcIdentity.verified(new JSONObject().put("pcIdentitySignature","A".repeat(601)).put("pcIdentityKey","A".repeat(601)),PIN_A)==null);
        yes(PcIdentity.verified(proofA,"A")==null);yes(PcIdentity.verified(null,PIN_A)==null);
        rsa.initialize(1024);yes(PcIdentity.verified(signed(rsa.generateKeyPair(),DOMAIN,PIN_A),PIN_A)==null);

        Vault.State legacy=new Vault.State();
        Connection lanA=lan(LAN,PIN_A),tailB=lan(TAIL,PIN_B);
        Vault.attach(legacy,lanA,null);String anchor=legacy.selected;
        yes(legacy.current().identity==null&&legacy.connection()==lanA);
        Vault.attach(legacy,tailB,null);
        yes(legacy.pcs.size()==2&&!legacy.selected.equals(anchor));
        // Old bridges have no cross-transport identity; even identical TLS pins cannot auto-merge different addresses.
        Vault.attach(legacy,lan("192.168.1.19",PIN_A),null);
        yes(legacy.pcs.size()==3);
        String route=legacy.pcs.get(0).routes.get(0).id;
        Connection newToken=new Connection(LAN,PairCode.PORT,PIN_A,TOKEN2);
        Vault.attach(legacy,newToken,identityA);
        yes(legacy.pcs.size()==3&&anchor.equals(legacy.selected)&&legacy.connection()==newToken);
        yes(route.equals(legacy.current().active().id)&&identityA.equals(legacy.current().identity));
        PairCode code=PairCode.manual(LAN,PIN_A,"A".repeat(32));
        yes(Vault.hasRoute(legacy,code,null)&&route.equals(Vault.selectKnown(legacy,code,null)));
        yes(!Vault.hasRoute(legacy,PairCode.manual(LAN,PIN_C,"A".repeat(32)),null));

        Vault.State verified=new Vault.State();
        Vault.attach(verified,lanA,identityA);String profile=verified.selected;
        Vault.attach(verified,tailB,identityB);
        yes(verified.pcs.size()==1&&verified.current().routes.size()==2&&profile.equals(verified.selected));
        yes(verified.connection()==tailB&&verified.current().active().label().startsWith("Tailscale"));
        Vault.attach(verified,lan("192.168.8.20",PIN_A),otherIdentity);
        yes(verified.pcs.size()==2&&otherIdentity.equals(verified.current().identity));
        verified.selected=profile;verified.current().wallpaper=true;
        verified.selected=verified.pcs.get(1).id;
        yes(!verified.current().wallpaper);
        verified.selected=profile;
        yes(verified.current().wallpaper&&verified.connection()==tailB);

        yes(TAIL.equals(verified.current().lastIp));
        Connection bt=new Connection(PairCode.LOOPBACK,PairCode.PORT,PIN_C,TOKEN,"02:11:22:33:44:55");
        Vault.attach(verified,bt,identityB);
        yes(verified.pcs.size()==2&&verified.current().routes.size()==3&&verified.connection()==bt);
        yes(TAIL.equals(verified.current().lastIp)); // no IP leak or bogus loopback for BT
        verified.selected=verified.pcs.get(1).id;
        yes(!TAIL.equals(verified.current().lastIp)); // last IP stays scoped to the owning profile
        Vault.State limits=new Vault.State();
        for(int i=1;i<=6;i++)Vault.attach(limits,lan("192.168.1."+i,PIN_A),identityA);
        try{Vault.attach(limits,lan("192.168.1.7",PIN_A),identityA);throw new AssertionError("route limit");}
        catch(IOException expected){yes(limits.current().routes.size()==6);}
        for(int i=21;i<=35;i++)Vault.attach(limits,lan("10.0.0."+i,PIN_A),null);
        try{Vault.attach(limits,lan("10.0.0.99",PIN_A),null);throw new AssertionError("profile limit");}
        catch(IOException expected){yes(limits.pcs.size()==16);}

        System.out.println(checks+" independently signed PC identity and in-memory Vault profile checks passed (not Android Keystore)");
    }
}
