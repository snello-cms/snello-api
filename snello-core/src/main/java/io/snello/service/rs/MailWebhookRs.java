package io.snello.service.rs;

import io.quarkus.arc.properties.IfBuildProperty;
import io.snello.management.SnelloPlane;
import io.snello.service.mail.MailJournal;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import tools.jackson.databind.ObjectMapper;

import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.sql.SQLException;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Outside the OIDC-protected API. Authenticate the provider before parsing any event. */
@Path("/webhooks/mail")
@ApplicationScoped
@RunOnVirtualThread
@Consumes(MediaType.APPLICATION_JSON)
@IfBuildProperty(name = SnelloPlane.CONTROL_PLANE_PROPERTY, stringValue = "true", enableIfMissing = true)
public class MailWebhookRs {
    @Inject MailJournal journal;
    @Inject ObjectMapper json;
    @ConfigProperty(name="snello.mail.tracking.provider", defaultValue="generic") String provider;
    @ConfigProperty(name="snello.mail.tracking.enabled", defaultValue="true") boolean enabled;
    @ConfigProperty(name="snello.mail.tracking.webhook.secret") Optional<String> secret;
    @ConfigProperty(name="snello.mail.tracking.sendgrid.public.key") Optional<String> publicKey;

    @POST @Path("brevo")
    public void brevo(@HeaderParam("X-Snello-Secret") String token, byte[] body) throws SQLException {
        if (!enabled || !"brevo".equalsIgnoreCase(provider) || secret.isEmpty()) throw new NotFoundException();
        if (token == null || !MessageDigest.isEqual(secret.get().getBytes(UTF_8),token.getBytes(UTF_8)))
            throw new ForbiddenException();
        process(body, false);
    }

    @POST @Path("sendgrid")
    public void sendgrid(@HeaderParam("X-Twilio-Email-Event-Webhook-Signature") String signature,
                         @HeaderParam("X-Twilio-Email-Event-Webhook-Timestamp") String timestamp,
                         byte[] body) throws SQLException {
        if (!enabled || !"sendgrid".equalsIgnoreCase(provider) || publicKey.isEmpty()) throw new NotFoundException();
        if (signature == null || timestamp == null || body == null) throw new ForbiddenException();
        try {
            var key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(
                    Base64.getDecoder().decode(publicKey.get())));
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(key);
            verifier.update(timestamp.getBytes(UTF_8));
            verifier.update(body);
            if (!verifier.verify(Base64.getDecoder().decode(signature))) throw new ForbiddenException();
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new ForbiddenException();
        }
        process(body, true);
    }

    private void process(byte[] body, boolean sendgrid) throws SQLException {
        if (body == null || body.length > 1048576) throw new BadRequestException();
        Object root;
        try {
            root = json.readValue(body,Object.class);
        } catch (RuntimeException invalid) {
            throw new BadRequestException();
        }
        if (root == null) throw new BadRequestException();
        List<?> events = root instanceof List<?> list ? list : List.of(root);
        for (Object item : events) {
            if (!(item instanceof Map<?,?> e)) throw new BadRequestException();
            String id = field(e,sendgrid ? "snello_id" : "X-Mailin-custom");
            String email = field(e,"email");
            if (id.length()!=36 || email.isBlank()) continue;
            String state = switch (field(e,"event").toLowerCase(Locale.ROOT)) {
                case "processed","request","sent" -> "SENT";
                case "delivered" -> "DELIVERED";
                case "deferred" -> "DEFERRED";
                case "soft_bounce","softbounce" -> "SOFT_BOUNCE";
                case "hard_bounce","hardbounce","invalid" -> "HARD_BOUNCE";
                case "bounce" -> "blocked".equals(field(e,"type")) ? "BLOCKED" : "HARD_BOUNCE";
                case "blocked","dropped" -> "BLOCKED";
                case "error" -> "ERROR";
                case "opened","open","unique_opened","unique_open" -> "OPENED";
                case "click","clicked" -> "CLICKED";
                case "spam","spamreport" -> "SPAM";
                default -> null;
            };
            if (state == null) continue;
            String message = field(e,sendgrid ? "sg_message_id" : "message-id");
            String reason = field(e,"reason");
            String time = field(e,sendgrid ? "timestamp" : "ts_event");
            if (time.isBlank()) time = field(e,"ts");
            long epoch;
            try {
                epoch = time.isBlank() ? Long.parseLong(field(e,"ts_epoch")) : Math.multiplyExact(Long.parseLong(time),1000L);
            } catch (NumberFormatException | ArithmeticException invalid) {
                continue;
            }
            String eventId = field(e,"sg_event_id");
            if (eventId.isBlank()) eventId = message + ":" + state + ":" + epoch + ":" + field(e,"ts_epoch");
            journal.record(id,email,sendgrid ? "sendgrid" : "brevo",state,epoch,
                    message.isBlank() ? null : message, reason.isBlank() ? null : reason, eventId);
        }
    }

    private static String field(Map<?,?> event, String key) {
        return Objects.toString(event.get(key),"");
    }
}
