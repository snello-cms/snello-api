package io.snello.test.actions;

import io.quarkus.mailer.MockMailbox;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import io.snello.service.mail.MailJournal;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import java.util.*;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;
import static org.hamcrest.Matchers.*;

@QuarkusTest
@TestSecurity(user="mail-admin", roles={"Admin"})
class MailTrackingTest {
    @Inject MailJournal journal;
    @Inject MockMailbox mailbox;

    @Test
    void logsEveryRecipientWithoutBody() {
        String address = UUID.randomUUID()+"@example.org";
        String id = given().contentType(ContentType.JSON).body(Map.of("to",List.of(address),
                "bcc",List.of("copy@example.org"),"subject","Journal test","html","body-private"))
                .post("/api/mail/send").then().statusCode(200).body("sent",is(true),"recipients",is(2))
                .extract().path("trackingId");
        assertNotNull(id);
        assertEquals(id,mailbox.getMailsSentTo(address).getFirst().getHeaders().get("X-Snello-Tracking-Id").getFirst());
        given().queryParam("q",id).get("/api/mail/logs").then().statusCode(200)
                .body("items.size()",is(2),"items.status",everyItem(is("MOCK")))
                .body(not(containsString("body-private")));
        given().queryParam("recipient",address).get("/api/mail/logs/"+id+"/events").then()
                .statusCode(200).body("[0].status",is("MOCK"));
    }

    @Test
    void resendsOnlyTheSelectedRecipientOnce() {
        String address=UUID.randomUUID()+"@example.org";
        String copy=UUID.randomUUID()+"@example.org";
        String id = given().contentType(ContentType.JSON).body(Map.of("to",List.of(address),
                "cc",List.of(copy),"subject","Retry","html","<b>private</b>"))
                .post("/api/mail/send").then().statusCode(200).extract().path("trackingId");
        String url="/api/mail/logs/"+id+"/resend";
        given().queryParam("q",id).get("/api/mail/logs").then().statusCode(200)
                .body("items.canResend",everyItem(is(true)));
        given().contentType(ContentType.JSON).body(Map.of("recipient","other@example.org"))
                .post(url).then().statusCode(409);
        String next=given().contentType(ContentType.JSON).body(Map.of("recipient",address))
                .post(url).then().statusCode(200).extract().path("trackingId");
        assertNotNull(next);
        assertNotEquals(id,next);
        given().contentType(ContentType.JSON).body(Map.of("recipient",address)).post(url).then().statusCode(409);
        assertEquals(2,mailbox.getMailsSentTo(address).size());
        assertEquals(1,mailbox.getMailsSentTo(copy).size());
        assertEquals("<b>private</b>",mailbox.getMailsSentTo(address).getLast().getHtml());
        given().queryParam("recipient",address).get("/api/mail/logs/"+id+"/events").then()
                .body("find { it.status == 'RESENT' }.reason",is(next));
    }

    @Test
    void lateOrDuplicateEventsCannotUndoDelivery() throws Exception {
        String id = UUID.randomUUID().toString();
        String email="user@example.org";
        journal.begin(id,Set.of(email),"sender","hello","brevo");
        for (int i=0;i<2;i++) journal.record(id,email,"brevo","DELIVERED",20,"provider-id",null,"delivery");
        journal.record(id,email,"brevo","SENT",10,"provider-id",null,"send");
        journal.record(id,email,"brevo","OPENED",30,"provider-id",null,"open");
        journal.record(id,email,"sendgrid","ERROR",40,"bad",null,"wrong-provider");
        assertEquals(3,journal.events(id,email).size());
        assertEquals("DELIVERED",journal.list(id,"",0,Long.MAX_VALUE,0).getFirst().status());
    }

    @Test @TestSecurity(user="reader",roles={"User"})
    void protectedLogs() {
        given().get("/api/mail/logs").then().statusCode(403);
        given().contentType(ContentType.JSON).body(Map.of("recipient","a@example.org"))
                .post("/api/mail/logs/any/resend").then().statusCode(403);
        given().contentType(ContentType.JSON).body("{}").post("/webhooks/mail/brevo").then().statusCode(404);
    }
}
