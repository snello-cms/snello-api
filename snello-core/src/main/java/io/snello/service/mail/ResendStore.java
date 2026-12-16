package io.snello.service.mail;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

@ApplicationScoped
public class ResendStore {
    @Inject ObjectMapper json;
    @ConfigProperty(name="snello.mail.tracking.resend.key") Optional<String> key = Optional.empty();
    @ConfigProperty(name="snello.mail.tracking.resend.days", defaultValue="7") int lifetime;
    @ConfigProperty(name="snello.mail.tracking.enabled", defaultValue="true") boolean tracking;

    public record Payload(String subject, String html, String address) {}

    long expiresAt() { return System.currentTimeMillis() + 86400000L * lifetime; }

    boolean enabled() {
        return tracking && key.isPresent() && lifetime > 0;
    }

    private Cipher cipher(int mode, byte[] iv, String row) throws GeneralSecurityException {
        byte[] raw = Base64.getDecoder().decode(key.orElseThrow());
        if (raw.length != 32) throw new InvalidKeyException("Expected 32-byte resend key");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(raw,"AES"), new GCMParameterSpec(128,iv));
        cipher.updateAAD(row.getBytes(UTF_8));
        return cipher;
    }

    String encrypt(String row, Payload payload) throws GeneralSecurityException {
        byte[] iv = new byte[12];
        // Generate the nonce at runtime so native images never embed a seeded PRNG.
        new SecureRandom().nextBytes(iv);
        byte[] bytes = json.writeValueAsBytes(payload);
        if (bytes.length > 1048576) return null;
        byte[] encrypted = cipher(Cipher.ENCRYPT_MODE,iv,row).doFinal(bytes);
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length+encrypted.length)
                .put(iv).put(encrypted).array());
    }

    Payload decrypt(String row, String value) throws GeneralSecurityException {
        byte[] bytes = Base64.getDecoder().decode(value);
        byte[] plain = cipher(Cipher.DECRYPT_MODE,Arrays.copyOf(bytes,12),row)
                .doFinal(bytes,12,bytes.length-12);
        return json.readValue(plain,Payload.class);
    }
}
