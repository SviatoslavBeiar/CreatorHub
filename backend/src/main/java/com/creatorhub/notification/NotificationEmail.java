package com.creatorhub.notification;

import com.creatorhub.auth.security.AuthSettings;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;

import static com.creatorhub.notification.NotificationModels.fixedTarget;
import static com.creatorhub.notification.NotificationModels.message;

@Component
class NotificationEmail {
    private final JavaMailSender mail;
    private final AuthSettings settings;

    NotificationEmail(JavaMailSender mail, AuthSettings settings) {
        this.mail = mail;
        this.settings = settings;
    }

    void send(String recipient, Kind kind) throws MessagingException {
        String text = message(kind);
        String url = settings.frontendUrl().resolve(fixedTarget(kind)).toASCIIString();
        var mailMessage = mail.createMimeMessage();
        var helper = new MimeMessageHelper(mailMessage, true, StandardCharsets.UTF_8.name());
        helper.setValidateAddresses(true);
        helper.setFrom(new InternetAddress(settings.mailFrom(), true));
        helper.setTo(new InternetAddress(recipient, true));
        helper.setSubject("CreatorHub billing update");
        helper.setText("CreatorHub\n\n" + text + "\n\nOpen CreatorHub: " + url, """
                <!doctype html><html lang="en"><head><meta charset="utf-8"><title>CreatorHub billing update</title></head>
                <body><main><h1>CreatorHub billing update</h1><p>%s</p><p><a href="%s">Open CreatorHub</a></p></main></body></html>
                """.formatted(HtmlUtils.htmlEscape(text), HtmlUtils.htmlEscape(url)));
        mail.send(mailMessage);
    }
}
