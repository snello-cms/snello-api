package io.snello.service.producer;

import io.quarkus.logging.Log;
import io.quarkus.mailer.Mailer;
import io.snello.api.service.MailService;
import io.snello.service.mail.SmtpMailService;
import io.snello.service.mail.MailJournal;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

@ApplicationScoped
public class MailProducer {


    @Inject
    Mailer mailer;
    @Inject MailJournal journal;
    @ConfigProperty(name="snello.mail.tracking.enabled", defaultValue="true") boolean tracking;
    @ConfigProperty(name="snello.mail.tracking.provider", defaultValue="generic") String provider;
    @ConfigProperty(name="quarkus.mailer.from", defaultValue="unknown") String sender;
    @ConfigProperty(name="quarkus.mailer.mock", defaultValue="false") boolean mock;

    @ConfigProperty(name = "snello.mailtype", defaultValue = "")
    String mailtype;

    public MailProducer() {
        Log.info("MailProducer");
    }

    @Produces
    @ApplicationScoped
    public MailService db() throws Exception {
        Log.info("mailtype: " + mailtype);
        if (mailtype.equals("smtp")) {
            return new SmtpMailService(mailer, tracking ? journal : null, provider, sender, mock);
        }
        throw new Exception("no mailtype");
    }
}
