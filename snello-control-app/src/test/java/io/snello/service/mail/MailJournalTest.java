package io.snello.service.mail;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class MailJournalTest {
    @Test
    void h2ActionFiltersAndRetention() throws Exception {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE");
        var journal = new MailJournal();
        journal.db = ds;
        journal.days = 90;
        var id = UUID.randomUUID().toString();
        ScopedValue.where(MailJournal.ACTION, "action-123").call(() -> {
            journal.begin(id,Set.of("one@example.org","two@example.org"),"sender","Example","generic");
            return null;
        });
        journal.record(id,"one@example.org","generic","ACCEPTED",10,null,null,"smtp");
        journal.record(id,"two@example.org","generic","ERROR",11,null,"SMTP error","smtp");
        assertEquals(2,journal.list("action-123","",0,Long.MAX_VALUE,0).size());
        assertEquals("two@example.org",journal.list("example","ERROR",0,Long.MAX_VALUE,0).getFirst().recipient());
        assertTrue(journal.list("","",0,1,0).isEmpty());
        try (var c=ds.getConnection(); var s=c.createStatement()) {
            s.executeUpdate("UPDATE snello_mail_logs SET created_at=1");
        }
        journal.begin(UUID.randomUUID().toString(),Set.of("next@example.org"),"sender","Next","generic");
        assertTrue(journal.events(id,"one@example.org").isEmpty());
        assertTrue(journal.list(id,"",0,Long.MAX_VALUE,0).isEmpty());
    }
}
