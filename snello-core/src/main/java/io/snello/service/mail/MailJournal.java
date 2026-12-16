package io.snello.service.mail;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

import static jakarta.transaction.Transactional.TxType.NOT_SUPPORTED;

@ApplicationScoped
public class MailJournal {
    public static final ScopedValue<String> ACTION = ScopedValue.newInstance();
    @Inject DataSource db;
    @Inject ResendStore resend;
    @ConfigProperty(name="snello.mail.tracking.imap.enabled", defaultValue="false") boolean imap;
    @ConfigProperty(name="snello.mail.tracking.imap.bounce.address") Optional<String> bounce = Optional.empty();

    public String bounceAddress() {
        return imap ? bounce.orElse(null) : null;
    }

    @ConfigProperty(name="snello.mail.tracking.retention.days", defaultValue="90") int days;
    private volatile boolean initialized;

    public record Entry(String trackingId, String recipient, String sender, String subject,
                        String provider, String actionId, long createdAt, String status, String messageId, String reason, boolean canResend) {}
    public record Event(long occurredAt, String status, String reason, String messageId) {}

    private synchronized void initialize() throws SQLException {
        if (initialized) return;
        try (var c = db.getConnection(); var s = c.createStatement()) {
            boolean ms = c.getMetaData().getDatabaseProductName().contains("Microsoft");
            String text = ms ? "varchar(max)" : c.getMetaData().getDatabaseProductName().contains("MySQL") ? "mediumtext" : "text";
            String[] tables = {
                "snello_mail_imap (mailbox_id varchar(36) primary key, last_uid bigint not null)",
                "snello_mail_logs (row_id varchar(36) primary key, tracking_id varchar(36) not null, recipient varchar(320) not null, sender varchar(512), subject_line varchar(1000), provider varchar(32), action_id varchar(128), created_at bigint not null, delivery_status varchar(32), priority_level int, message_id varchar(512), reason varchar(512), unique(tracking_id,recipient))",
                "snello_mail_events (event_id varchar(36) primary key, log_id varchar(36) not null, occurred_at bigint, event_status varchar(32), reason varchar(512), message_id varchar(512), foreign key(log_id) references snello_mail_logs(row_id) on delete cascade)",
                "snello_mail_resend (log_id varchar(36) primary key, expires_at bigint not null, payload " + text + " not null, claimed int not null, foreign key(log_id) references snello_mail_logs(row_id) on delete cascade)"
            };
            for (String table : tables) {
                String name = table.substring(0, table.indexOf(' '));
                s.executeUpdate((ms ? "IF OBJECT_ID(N'" + name + "', N'U') IS NULL CREATE TABLE "
                                    : "CREATE TABLE IF NOT EXISTS ") + table);
            }
            initialized = true;
        }
    }

    private Connection connection() throws SQLException {
        if (!initialized) initialize();
        return db.getConnection();
    }

    // Keep SMTP bookkeeping independent from the transaction of the calling Action.
    @FunctionalInterface
    private interface Write { void run(Connection connection) throws SQLException; }

    private void write(Write operation) throws SQLException {
        try (var c = connection()) {
            c.setAutoCommit(false);
            try {
                operation.run(c);
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    private static String limit(String value, int size) {
        return value == null ? null : value.substring(0, Math.min(value.length(), size));
    }

    @Transactional(NOT_SUPPORTED)
    public void begin(String id, Set<String> recipients, String from, String subject, String provider) throws SQLException {
        write(c -> {
            try (var expired = c.prepareStatement("DELETE FROM snello_mail_resend WHERE expires_at < ?");
                 var cleanup = c.prepareStatement("DELETE FROM snello_mail_logs WHERE created_at < ?");
                 var insert = c.prepareStatement("INSERT INTO snello_mail_logs (row_id,tracking_id,recipient,sender,subject_line,provider,action_id,created_at,delivery_status,priority_level) VALUES (?,?,?,?,?,?,?,?,'PENDING',0)")) {
                long now = System.currentTimeMillis();
                expired.setLong(1,now);
                expired.executeUpdate();
                if (days > 0) {
                    cleanup.setLong(1, now - days * 86400000L);
                    cleanup.executeUpdate();
                }
                for (String email : recipients) {
                    insert.setString(1, UUID.randomUUID().toString());
                    insert.setString(2, id);
                    insert.setString(3, email);
                    insert.setString(4, limit(from,512));
                    insert.setString(5, limit(subject,1000));
                    insert.setString(6, provider);
                    insert.setString(7, limit(ACTION.isBound() ? ACTION.get() : null,128));
                    insert.setLong(8, now);
                    insert.executeUpdate();
                }
            }
        });
    }

    public void archive(String id, String subject, String html, Map<String,String> recipients) throws Exception {
        if (resend == null || !resend.enabled()) return;
        try (var c=connection();
             var rows=c.prepareStatement("SELECT row_id,recipient FROM snello_mail_logs WHERE tracking_id=?");
             var save=c.prepareStatement("INSERT INTO snello_mail_resend (log_id,expires_at,payload,claimed) VALUES (?,?,?,0)")) {
            rows.setString(1,id);
            try (var rs=rows.executeQuery()) {
                while (rs.next()) {
                    String row=rs.getString(1);
                    String address=recipients.get(rs.getString(2));
                    if (address == null) continue;
                    String encrypted=resend.encrypt(row,new ResendStore.Payload(subject,html,address));
                    if (encrypted == null) continue;
                    save.setString(1,row);
                    save.setLong(2,resend.expiresAt());
                    save.setString(3,encrypted);
                    save.addBatch();
                }
            }
            save.executeBatch();
        }
    }

    public record Retry(ResendStore.Payload payload, String provider) {}

    public Optional<Retry> claim(String id, String recipient) throws Exception {
        if (resend == null || !resend.enabled()) return Optional.empty();
        try (var c=connection();
             var rows=c.prepareStatement("""
                SELECT l.row_id,l.provider,r.payload FROM snello_mail_logs l
                JOIN snello_mail_resend r ON r.log_id=l.row_id
                WHERE l.tracking_id=? AND l.recipient=? AND r.claimed=0 AND r.expires_at>?""");
             var claim=c.prepareStatement("UPDATE snello_mail_resend SET claimed=1 WHERE log_id=? AND claimed=0 AND expires_at>?")) {
            rows.setString(1,id);
            rows.setString(2,recipient);
            rows.setLong(3,System.currentTimeMillis());
            try (var rs=rows.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                String row=rs.getString(1);
                var payload=resend.decrypt(row,rs.getString(3));
                if (!payload.address().toLowerCase(Locale.ROOT).equals(recipient)) return Optional.empty();
                var retry=new Retry(payload,rs.getString(2));
                claim.setString(1,row);
                claim.setLong(2,System.currentTimeMillis());
                return claim.executeUpdate()==1 ? Optional.of(retry) : Optional.empty();
            }
        }
    }

    @Transactional(NOT_SUPPORTED)
    public void record(String id, String email, String provider, String status, long time,
                       String messageId, String reason, String eventId) throws SQLException {
        int rank = switch (status) {
            case "ACCEPTED", "MOCK" -> 1;
            case "SENT" -> 2;
            case "DEFERRED", "SOFT_BOUNCE" -> 3;
            case "DELIVERED" -> 4;
            case "BLOCKED", "HARD_BOUNCE", "ERROR" -> 5;
            default -> -1; // Engagement does not replace delivery status.
        };
        write(c -> {
            try (var find = c.prepareStatement("SELECT row_id FROM snello_mail_logs WHERE tracking_id=? AND recipient=? AND provider=?");
                 var update = c.prepareStatement("UPDATE snello_mail_logs SET delivery_status=?,priority_level=?,message_id=COALESCE(?,message_id),reason=? WHERE row_id=? AND priority_level<=?");
                 var add = c.prepareStatement("INSERT INTO snello_mail_events (event_id,log_id,occurred_at,event_status,reason,message_id) VALUES (?,?,?,?,?,?)")) {
                find.setString(1,id);
                find.setString(2,email.toLowerCase(Locale.ROOT));
                find.setString(3,provider);
                String row;
                try (var rs=find.executeQuery()) {
                    if (!rs.next()) return;
                    row=rs.getString(1);
                }
                String key = UUID.nameUUIDFromBytes((row + ":" + eventId).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                try (var check=c.prepareStatement("SELECT event_id FROM snello_mail_events WHERE event_id=?")) {
                    check.setString(1,key);
                    try (var rs=check.executeQuery()) { if (rs.next()) return; }
                }
                add.setString(1,key);
                add.setString(2,row);
                add.setLong(3,time);
                add.setString(4,status);
                add.setString(5,limit(reason,512));
                add.setString(6,limit(messageId,512));
                add.executeUpdate();
                update.setString(1,status);
                update.setInt(2,rank);
                update.setString(3,limit(messageId,512));
                update.setString(4,limit(reason,512));
                update.setString(5,row);
                update.setInt(6,rank);
                update.executeUpdate();
            }
        });
    }

    long cursor(String key) throws SQLException {
        try (var c=connection(); var p=c.prepareStatement("SELECT last_uid FROM snello_mail_imap WHERE mailbox_id=?")) {
            p.setString(1,key);
            try (var r=p.executeQuery()) { if (r.next()) return r.getLong(1); }
            try (var insert=c.prepareStatement("INSERT INTO snello_mail_imap (mailbox_id,last_uid) VALUES (?,0)")) {
                insert.setString(1,key);
                insert.executeUpdate();
            }
            return 0;
        }
    }

    void advance(String key, long uid) throws SQLException {
        try (var c=connection(); var p=c.prepareStatement("UPDATE snello_mail_imap SET last_uid=? WHERE mailbox_id=? AND last_uid<?")) {
            p.setLong(1,uid);
            p.setString(2,key);
            p.setLong(3,uid);
            p.executeUpdate();
        }
    }

    void bounce(String id, String address, String state, long time, String reason, String source) throws SQLException {
        String provider;
        try (var c=connection(); var p=c.prepareStatement("SELECT provider FROM snello_mail_logs WHERE tracking_id=? AND recipient=?")) {
            p.setString(1,id);
            p.setString(2,address);
            try (var r=p.executeQuery()) {
                if (!r.next()) return;
                provider=r.getString(1);
            }
        }
        record(id,address,provider,state,time,null,reason,"imap:"+source);
    }

    public List<Entry> list(String query, String status, long since, long until, int offset) throws SQLException {
        List<Entry> rows = new ArrayList<>();
        String sql = """
            SELECT tracking_id,recipient,sender,subject_line,provider,action_id,created_at,delivery_status,message_id,reason,
                   (SELECT expires_at FROM snello_mail_resend r WHERE r.log_id=l.row_id AND r.claimed=0)
            FROM snello_mail_logs l WHERE created_at >= ? AND created_at < ?
            AND (LOWER(recipient) LIKE ? OR LOWER(subject_line) LIKE ? OR tracking_id LIKE ? OR LOWER(message_id) LIKE ? OR LOWER(action_id) LIKE ?)
            """ + (status.isBlank() ? "" : " AND delivery_status=?") + " ORDER BY created_at DESC,row_id";
        try (var c=connection(); var p=c.prepareStatement(sql)) {
            p.setLong(1,since);
            p.setLong(2,until);
            for (int i=3;i<=7;i++) p.setString(i,"%"+limit(query,256).toLowerCase(Locale.ROOT)+"%");
            if (!status.isBlank()) p.setString(8,status);
            p.setMaxRows(offset+51);
            try (var r=p.executeQuery()) {
                while (r.next()) {
                    if (offset-- > 0) continue;
                    rows.add(new Entry(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),
                            r.getString(6),r.getLong(7),r.getString(8),r.getString(9),r.getString(10),
                            resend != null && resend.enabled() && r.getLong(11)>System.currentTimeMillis()));
                }
            }
        }
        return rows;
    }

    public List<Event> events(String id, String recipient) throws SQLException {
        List<Event> rows=new ArrayList<>();
        try (var c=connection(); var p=c.prepareStatement("""
                SELECT e.occurred_at,e.event_status,e.reason,e.message_id FROM snello_mail_events e
                JOIN snello_mail_logs l ON l.row_id=e.log_id WHERE l.tracking_id=? AND l.recipient=?
                ORDER BY e.occurred_at,e.event_id""")) {
            p.setString(1,id);
            p.setString(2,recipient);
            try (var r=p.executeQuery()) {
                while (r.next()) rows.add(new Event(r.getLong(1),r.getString(2),r.getString(3),r.getString(4)));
            }
        }
        return rows;
    }
}
