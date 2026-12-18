package dev.ruve.media;

import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

final class PcIdentity {
    static String verified(JSONObject state,String pin){
        try{
            if(state==null||!PairCode.PIN.matcher(pin).matches())return null;
            String raw=state.optString("pcIdentityKey",""),signed=state.optString("pcIdentitySignature","");
            if(raw.isEmpty()||raw.length()>600||signed.isEmpty()||signed.length()>600)return null;
            byte[] der=Base64.getDecoder().decode(raw);
            RSAPublicKey key=(RSAPublicKey)KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
            if(key.getModulus().bitLength()!=2048)return null;
            Signature verifier=Signature.getInstance("SHA256withRSA");verifier.initVerify(key);
            verifier.update(("Ruve Media PC Identity v1\n"+pin.toUpperCase(java.util.Locale.ROOT)).getBytes(StandardCharsets.US_ASCII));
            if(!verifier.verify(Base64.getDecoder().decode(signed)))return null;
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
        }catch(Exception invalid){return null;}
    }
}

