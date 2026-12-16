package io.snello.service.rs;

import io.snello.service.mail.MailJournal;
import jakarta.ws.rs.ForbiddenException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.security.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class MailWebhookTest {
    final MailWebhookRs hook = new MailWebhookRs();
    final List<String> seen = new ArrayList<>();
    final String id = UUID.randomUUID().toString();

    MailWebhookTest() {
        hook.enabled = true;
        hook.json = new ObjectMapper();
        hook.journal = new MailJournal() {
            @Override
            public void record(String tracking, String email, String provider, String status, long time,
                               String message, String reason, String eventId) {
                assertEquals(id,tracking);
                assertEquals("one@example.org",email);
                assertEquals(123000,time);
                seen.add(provider+" "+status+" "+message);
            }
        };
    }

    @Test
    void brevoRequiresSecret() throws Exception {
        hook.provider = "brevo";
        hook.secret = Optional.of("local-test");
        byte[] body = """
            {"event":"delivered","email":"one@example.org","ts_event":123,"message-id":"b1","X-Mailin-custom":"%s"}
            """.formatted(id).getBytes(UTF_8);
        assertThrows(ForbiddenException.class, () -> hook.brevo("wrong",body));
        hook.brevo("local-test",body);
        assertEquals(List.of("brevo DELIVERED b1"),seen);
    }

    @Test
    void sendgridAuthenticatesOriginalBytes() throws Exception {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        var pair = generator.generateKeyPair();
        hook.provider = "sendgrid";
        hook.publicKey = Optional.of(Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
        byte[] body = """
            [{"event":"bounce","email":"one@example.org","timestamp":123,"sg_message_id":"s1","snello_id":"%s"}]
            """.formatted(id).getBytes(UTF_8);
        var signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(pair.getPrivate());
        signer.update("123".getBytes(UTF_8));
        signer.update(body);
        var signature = Base64.getEncoder().encodeToString(signer.sign());
        assertThrows(ForbiddenException.class, () -> hook.sendgrid(signature,"124",body));
        hook.sendgrid(signature,"123",body);
        assertEquals(List.of("sendgrid HARD_BOUNCE s1"),seen);
    }
}
