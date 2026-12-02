package tz.co.nlolo.lifeplatform.login.infrastructure;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.List;
import java.util.UUID;

/**
 * The keys that sign the platform's tokens (2026-12-01), kept in {@code login.signing_key} so a restart signs nobody
 * out. The private half is stored encrypted with AES-256-GCM under {@code app.login.key-encryption-key}; the settings
 * hold that key, the database never holds a usable private key on its own.
 *
 * <p>On the first start there is no key, and one is made. Exactly one key signs at a time (the newest unretired one):
 * the token encoder refuses a JWK source that offers two signing keys. Rotation, when it is needed, adds a new key and
 * retires the old one, which keeps verifying until its tokens expire -- see {@link #verificationKeys()}.
 */
@Component
public class SigningKeys {

    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final JdbcClient jdbc;
    private final SecretKeySpec encryptionKey;
    private final SecureRandom random = new SecureRandom();

    private volatile RSAKey signingKey;

    public SigningKeys(JdbcClient jdbc, @Value("${app.login.key-encryption-key}") String keyEncryptionKey) {
        this.jdbc = jdbc;
        this.encryptionKey = new SecretKeySpec(sha256(keyEncryptionKey), "AES");
    }

    /** The key tokens are signed with: the newest unretired one, made on the first call when there is none. */
    public synchronized RSAKey signingKey() {
        RSAKey current = signingKey;
        if (current != null) return current;
        List<StoredKey> live = jdbc.sql("""
                SELECT key_id, public_key, private_key_enc FROM login.signing_key
                WHERE retired_at IS NULL ORDER BY created_at DESC""")
            .query((rs, n) -> new StoredKey(rs.getString(1), rs.getBytes(2), rs.getBytes(3))).list();
        current = live.isEmpty() ? create() : load(live.get(0), true);
        signingKey = current;
        return current;
    }

    /**
     * Every key a token still in circulation may be signed with: the signing key and the retired ones, public halves.
     * Read again at most every five minutes -- every API request verifies a token, and the set changes only when a
     * key is rotated.
     */
    public List<JWK> verificationKeys() {
        CachedKeys cached = verification;
        if (cached != null && cached.readAt() > System.nanoTime() - VERIFICATION_CACHE_NANOS) return cached.keys();
        RSAKey signing = signingKey();
        List<JWK> keys = new java.util.ArrayList<>();
        keys.add(signing.toPublicJWK());
        // A retired key checks tokens for one hour more -- every token it signed has expired by then (access tokens
        // live 5 minutes) -- and never again, so a key that leaked stops working an hour after it is retired
        // (security audit 2026-12-02; it verified for ever before).
        jdbc.sql("""
                SELECT key_id, public_key, private_key_enc FROM login.signing_key
                WHERE key_id <> :kid AND (retired_at IS NULL OR retired_at > now() - interval '1 hour')""")
            .param("kid", signing.getKeyID())
            .query((rs, n) -> new StoredKey(rs.getString(1), rs.getBytes(2), rs.getBytes(3))).list()
            .forEach(k -> keys.add(load(k, false)));
        List<JWK> result = List.copyOf(keys);
        verification = new CachedKeys(result, System.nanoTime());
        return result;
    }

    private static final long VERIFICATION_CACHE_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(5);

    private record CachedKeys(List<JWK> keys, long readAt) {}

    private volatile CachedKeys verification;

    /** For the token encoder: the one signing key, with its private half. */
    public JWKSource<SecurityContext> signingSource() {
        return (selector, context) -> selector.select(new JWKSet(signingKey()));
    }

    /** For verifying tokens, in this process and at the JWKS endpoint: public halves only. */
    public JWKSource<SecurityContext> verificationSource() {
        return (selector, context) -> selector.select(new JWKSet(verificationKeys()));
    }

    private RSAKey create() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048, random);
            KeyPair pair = generator.generateKeyPair();
            String keyId = UUID.randomUUID().toString();
            jdbc.sql("INSERT INTO login.signing_key (key_id, public_key, private_key_enc) VALUES (:id, :pub, :priv)")
                .param("id", keyId)
                .param("pub", pair.getPublic().getEncoded())
                .param("priv", encrypt(pair.getPrivate().getEncoded()))
                .update();
            return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate()).keyID(keyId).build();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not make a signing key", e);
        }
    }

    private RSAKey load(StoredKey stored, boolean withPrivate) {
        try {
            KeyFactory factory = KeyFactory.getInstance("RSA");
            RSAPublicKey publicKey = (RSAPublicKey) factory.generatePublic(new X509EncodedKeySpec(stored.publicKey()));
            RSAKey.Builder builder = new RSAKey.Builder(publicKey).keyID(stored.keyId());
            if (withPrivate) {
                builder.privateKey((RSAPrivateKey) factory.generatePrivate(
                    new PKCS8EncodedKeySpec(decrypt(stored.privateKeyEnc()))));
            }
            return builder.build();
        } catch (GeneralSecurityException e) {
            // Most often: app.login.key-encryption-key is not the value the key was stored under.
            throw new IllegalStateException("Could not read signing key " + stored.keyId()
                + " -- is app.login.key-encryption-key the value it was stored with?", e);
        }
    }

    private byte[] encrypt(byte[] plain) throws GeneralSecurityException {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, new GCMParameterSpec(TAG_BITS, iv));
        byte[] sealed = cipher.doFinal(plain);
        return ByteBuffer.allocate(iv.length + sealed.length).put(iv).put(sealed).array();
    }

    private byte[] decrypt(byte[] stored) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey, new GCMParameterSpec(TAG_BITS, stored, 0, IV_BYTES));
        return cipher.doFinal(stored, IV_BYTES, stored.length - IV_BYTES);
    }

    /** The setting may be any string; its SHA-256 is the AES-256 key, so its length never matters. */
    private static byte[] sha256(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private record StoredKey(String keyId, byte[] publicKey, byte[] privateKeyEnc) {}
}
