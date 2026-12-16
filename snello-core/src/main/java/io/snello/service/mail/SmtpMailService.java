package io.snello.service.mail;

import io.quarkus.logging.Log;
import io.quarkus.mailer.Attachment;
import io.quarkus.mailer.Mail;
import io.quarkus.mailer.Mailer;
import io.snello.api.service.MailService;

import java.util.*;

public class SmtpMailService implements MailService {

    Mailer mailer;

    private final MailJournal journal;
    private final String provider;
    private final String sender;
    private final boolean mock;

    public SmtpMailService(Mailer mailer, MailJournal journal, String provider, String sender, boolean mock) {
        this.journal = journal;
        this.provider = provider.toLowerCase(Locale.ROOT);
        this.sender = sender;
        this.mock = mock;
        this.mailer = mailer;
    }

    @Override
    public void send(String subject, String body, List<String> to, List<String> cc, List<String> bcc, List<Attachment> attachments) {
        sendTracked(subject, body, to, cc, bcc, attachments);
    }

    @Override
    public String sendTracked(String subject, String body, List<String> to, List<String> cc, List<String> bcc, List<Attachment> attachments) {
        if (to == null || to.isEmpty()) {
            throw new IllegalArgumentException("mail has no recipients (to is empty)");
        }
        // Mail.withHtml(to, ...) already sets the first recipient; setTo(...) would REPLACE it, so use the
        // full list (the old code passed subList(1..) and sent mails with no To at all).
        Mail mail = new Mail().setSubject(subject).setHtml(body).setTo(to);
        if (cc != null && !cc.isEmpty()) {
            mail.setCc(cc);
        }
        if (bcc != null && !bcc.isEmpty()) {
            mail.setBcc(bcc);
        }
        if (attachments != null && !attachments.isEmpty()) {
            mail.setAttachments(attachments);
        }
        String id = UUID.randomUUID().toString();
        Map<String,String> addresses = new LinkedHashMap<>();
        Set<String> recipients = addresses.keySet();
        if (journal != null) {
            for (List<String> group : Arrays.asList(to, cc, bcc)) {
                if (group == null) continue;
                for (String value : group) {
                    int start = value.lastIndexOf('<');
                    String address = start >= 0 && value.endsWith(">") ? value.substring(start+1,value.length()-1) : value;
                    address = address.trim();
                    addresses.putIfAbsent(address.toLowerCase(Locale.ROOT),address);
                }
            }
            if (journal.bounceAddress() != null) mail.setBounceAddress(journal.bounceAddress());
            mail.addHeader("X-Snello-Tracking-Id", id);
            if ("brevo".equals(provider)) mail.addHeader("X-Mailin-custom", id);
            if ("sendgrid".equals(provider)) mail.addHeader("X-SMTPAPI",
                    "{\"unique_args\":{\"snello_id\":\"" + id + "\"}}");
            try {
                journal.begin(id, recipients, sender, subject, provider);
            } catch (Exception ex) {
                Log.errorf(ex, "Cannot start mail tracking %s", id);
                recipients.clear();
            }
            if (!recipients.isEmpty() && (attachments == null || attachments.isEmpty())) {
                try {
                    journal.archive(id,subject,body,addresses);
                } catch (Exception ex) {
                    Log.warnf("Resend archive unavailable for %s (%s)",id,ex.getClass().getSimpleName());
                }
            }
        }
        try {
            mailer.send(mail);
        } catch (RuntimeException ex) {
            finish(id, recipients, "ERROR", ex.getClass().getSimpleName());
            throw ex;
        }
        finish(id, recipients, mock ? "MOCK" : "ACCEPTED", null);
        return recipients.isEmpty() ? null : id;
    }

    private void finish(String id, Set<String> recipients, String state, String reason) {
        for (String email : recipients) {
            try {
                journal.record(id,email,provider,state,System.currentTimeMillis(),null,reason,state);
            } catch (Exception ex) {
                // A journal outage must never cause a duplicate SMTP submission.
                Log.errorf(ex, "Cannot update mail tracking %s", id);
            }
        }
    }
}
