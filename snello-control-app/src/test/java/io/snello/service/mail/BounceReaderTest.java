package io.snello.service.mail;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class BounceReaderTest {
    @Test
    void matchesReturnedHeadersAndEachRecipientAndDeduplicates() throws Exception {
        var ds=new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        var journal=new MailJournal();
        journal.db=ds;
        var reader=new ImapBounceReader();
        reader.journal=journal;
        String id=UUID.randomUUID().toString();
        journal.begin(id,Set.of("one@example.org","two@example.org","other@example.org"),"sender","Example","generic");
        String report="""
                MIME-Version: 1.0
                Content-Type: multipart/report; report-type=delivery-status; boundary=report

                --report
                Content-Type: text/plain

                Delivery failure
                --report
                Content-Type: message/delivery-status

                Reporting-MTA: dns; mail.example.org

                Final-Recipient: rfc822; one@example.org
                Action: failed
                Status: 5.1.1
                Diagnostic-Code: smtp; 550 Unknown user

                Final-Recipient: rfc822; two@example.org
                Action: delayed
                Status: 4.2.0

                --report
                Content-Type: text/rfc822-headers

                X-Snello-Tracking-Id: %s

                --report--
                """.replace("\n","\r\n");
        for (String token:List.of("missing",UUID.randomUUID().toString(),id,id)) {
            var message=new MimeMessage(Session.getInstance(new Properties()),
                    new ByteArrayInputStream(report.formatted(token).getBytes(UTF_8)));
            reader.parse(message,123,"mailbox:12");
        }
        var events=journal.events(id,"one@example.org");
        assertEquals(1,events.size());
        assertEquals("HARD_BOUNCE",events.getFirst().status());
        assertTrue(events.getFirst().reason().contains("550"));
        assertEquals("DEFERRED",journal.events(id,"two@example.org").getFirst().status());
        assertTrue(journal.events(id,"other@example.org").isEmpty());
        assertEquals(0,journal.cursor("test"));
        journal.advance("test",12);
        journal.advance("test",11);
        assertEquals(12,journal.cursor("test"));
    }
}
