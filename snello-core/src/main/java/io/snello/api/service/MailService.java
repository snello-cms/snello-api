package io.snello.api.service;

import io.quarkus.mailer.Attachment;

import java.util.List;

public interface MailService {

    default String sendTracked(String subject, String body, List<String> to, List<String> cc, List<String> bcc, List<Attachment> attachments) {
        send(subject, body, to, cc, bcc, attachments);
        return null;
    }

    public void send(String subject, String body, List<String> to, List<String> cc, List<String> bcc, List<Attachment> attachments);
}
