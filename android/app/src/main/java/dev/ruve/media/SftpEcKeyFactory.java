package dev.ruve.media;

import java.security.*;
import java.security.spec.*;

/** SSHJ calls the public EC decoder by the nonstandard name ECDSA. */
public final class SftpEcKeyFactory extends KeyFactorySpi {
    static synchronized void ensurePublicKeyDecoder() throws GeneralSecurityException {
        try {
            KeyFactory.getInstance("ECDSA");
            return;
        } catch (NoSuchAlgorithmException ignored) {}
        KeyFactory.getInstance("EC");
        Provider alias = new Provider("RuveSftpPublicEC", 1.0, "Alias for SSH public-key decoding") {};
        alias.put("KeyFactory.ECDSA", SftpEcKeyFactory.class.getName());
        Security.addProvider(alias);
        KeyFactory.getInstance("ECDSA");
    }

    @Override protected PublicKey engineGeneratePublic(KeySpec spec) throws InvalidKeySpecException {
        try { return KeyFactory.getInstance("EC").generatePublic(spec); }
        catch (NoSuchAlgorithmException e) { throw new InvalidKeySpecException(e); }
    }
    @Override protected PrivateKey engineGeneratePrivate(KeySpec spec) throws InvalidKeySpecException {
        throw new InvalidKeySpecException("Public EC only");
    }
    @Override protected <T extends KeySpec> T engineGetKeySpec(Key key, Class<T> type) throws InvalidKeySpecException {
        throw new InvalidKeySpecException("Public EC decoding only");
    }
    @Override protected Key engineTranslateKey(Key key) throws InvalidKeyException {
        throw new InvalidKeyException("Public EC decoding only");
    }
}

