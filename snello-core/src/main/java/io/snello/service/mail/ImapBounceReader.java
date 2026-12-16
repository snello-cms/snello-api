package io.snello.service.mail;

import io.quarkus.arc.properties.IfBuildProperty;
import io.quarkus.logging.Log;
import io.quarkus.scheduler.Scheduled;
import io.snello.management.SnelloPlane;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.mail.*;
import jakarta.mail.internet.InternetHeaders;
import jakarta.mail.internet.MimeMessage;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.*;
import java.sql.SQLException;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

@ApplicationScoped
@IfBuildProperty(name=SnelloPlane.CONTROL_PLANE_PROPERTY, stringValue="true", enableIfMissing=true)
public class ImapBounceReader {
    @Inject MailJournal journal;
    @ConfigProperty(name="snello.mail.tracking.enabled",defaultValue="true") boolean tracking;
    @ConfigProperty(name="snello.mail.tracking.imap.enabled",defaultValue="false") boolean enabled;
    @ConfigProperty(name="snello.mail.tracking.imap.host") Optional<String> host;
    @ConfigProperty(name="snello.mail.tracking.imap.port",defaultValue="993") int port;
    @ConfigProperty(name="snello.mail.tracking.imap.username") Optional<String> username;
    @ConfigProperty(name="snello.mail.tracking.imap.password") Optional<String> password;
    @ConfigProperty(name="snello.mail.tracking.imap.folder",defaultValue="INBOX") String folderName;

    @Scheduled(identity="snello-imap-bounces",every="{snello.mail.tracking.imap.every:5m}",
            concurrentExecution=Scheduled.ConcurrentExecution.SKIP)
    void tick() {
        if (!tracking || !enabled) return;
        if (host.isEmpty() || username.isEmpty() || password.isEmpty()) {
            Log.error("IMAP bounce reader requires host, username and password");
            return;
        }
        Properties properties = new Properties();
        properties.setProperty("mail.imaps.ssl.checkserveridentity","true");
        properties.setProperty("mail.imaps.peek","true");
        for (String timeout : List.of("timeout","connectiontimeout","writetimeout"))
            properties.setProperty("mail.imaps."+timeout,"15000");
        Session session=Session.getInstance(properties);
        try (Store store=session.getStore("imaps")) {
            store.connect(host.get(),port,username.get(),password.get());
            Folder folder=store.getFolder(folderName);
            folder.open(Folder.READ_ONLY);
            try {
                poll(folder,(UIDFolder) folder);
            } finally {
                folder.close(false);
            }
        } catch (Exception ex) {
            Log.errorf("IMAP bounce check failed (%s)",ex.getClass().getSimpleName());
        }
    }

    private void poll(Folder folder, UIDFolder uids) throws Exception {
        String source=host.get()+":"+port+"/"+username.get()+"/"+folderName+"/"+uids.getUIDValidity();
        String key=UUID.nameUUIDFromBytes(source.getBytes(UTF_8)).toString();
        long last=journal.cursor(key);
        if (folder.getMessageCount()==0) return;
        long next=uids.getUIDNext();
        if (next>0 && last+1>=next) return;
        int count=0;
        for (Message message : uids.getMessagesByUID(last+1,UIDFolder.LASTUID)) {
            long uid=uids.getUID(message);
            if (uid<=last) continue;
            if (++count>100) break;
            if (message.isMimeType("multipart/report") && message.getSize()>=0 && message.getSize()<=2097152) {
                Date received=message.getReceivedDate();
                // Detach the MIME data before parsing so network errors leave the UID for retry.
                var raw=new ByteArrayOutputStream();
                message.writeTo(raw);
                try {
                    parse(new MimeMessage(Session.getInstance(new Properties()),new ByteArrayInputStream(raw.toByteArray())),
                            received==null ? System.currentTimeMillis() : received.getTime(),key+":"+uid);
                } catch (MessagingException | IOException | RuntimeException malformed) {
                    Log.warnf("Skipping malformed delivery report UID %d (%s)",uid,malformed.getClass().getSimpleName());
                }
            }
            journal.advance(key,uid);
        }
    }

    void parse(Message message, long time, String source) throws MessagingException,IOException,SQLException {
        if (!message.isMimeType("multipart/report") || !(message.getContent() instanceof Multipart parts)) return;
        String tracking=null;
        BodyPart report=null;
        for (int i=0;i<parts.getCount();i++) {
            BodyPart part=parts.getBodyPart(i);
            if (part.isMimeType("message/delivery-status")) report=part;
            if (part.isMimeType("message/rfc822") || part.isMimeType("text/rfc822-headers")) {
                try (var in=part.getInputStream()) {
                    tracking=new InternetHeaders(in).getHeader("X-Snello-Tracking-Id",null);
                }
            }
        }
        if (report==null || tracking==null || !tracking.matches("[0-9a-fA-F-]{36}")) return;
        try (var in=new ByteArrayInputStream(report.getInputStream().readNBytes(262144))) {
            new InternetHeaders(in); // Per-message DSN fields.
            while (in.available()>0) {
                var fields=new InternetHeaders(in);
                String recipient=fields.getHeader("Original-Recipient",null);
                if (recipient==null) recipient=fields.getHeader("Final-Recipient",null);
                if (recipient==null || !recipient.contains(";")) continue;
                recipient=recipient.substring(recipient.indexOf(';')+1).trim().toLowerCase(Locale.ROOT);
                String action=fields.getHeader("Action",null);
                String code=Objects.toString(fields.getHeader("Status",null),"").trim();
                String state;
                if ("delayed".equalsIgnoreCase(action)) state="DEFERRED";
                else if ("failed".equalsIgnoreCase(action))
                    state=code.startsWith("4.") ? "SOFT_BOUNCE" : "HARD_BOUNCE";
                else continue;
                String reason=Objects.toString(fields.getHeader("Diagnostic-Code",null),"").replaceAll("[\\r\\n]+"," ");
                journal.bounce(tracking,recipient,state,time,"IMAP "+code+" "+reason,source);
            }
        }
    }
}
