package com.creatorhub.auth.mail;

import com.creatorhub.auth.security.AuthSettings;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;

@Component
public class AuthMail {

    private static final Logger LOG = LoggerFactory.getLogger(AuthMail.class);

    private final JavaMailSender mailSender;
    private final TaskExecutor executor;
    private final AuthSettings settings;

    public AuthMail(JavaMailSender mailSender, @Qualifier("authenticationMailExecutor") TaskExecutor executor,
                    AuthSettings settings) {
        this.mailSender = mailSender;
        this.executor = executor;
        this.settings = settings;
    }

    public void verification(String recipient, String token) {
        submitAfterCommit(recipient, "Verify your CreatorHub email", "Verify email", "/verify-email#token=" + token,
                "Confirm your email address to activate your CreatorHub account.",
                "If you did not sign up for CreatorHub, you can ignore this message.");
    }

    public void reset(String recipient, String token) {
        submitAfterCommit(recipient, "Reset your CreatorHub password", "Reset password", "/reset-password#token=" + token,
                "Use this link to choose a new password for your CreatorHub account.",
                "If you did not request a reset, you can ignore this message.");
    }

    public void passwordChanged(String recipient) {
        submitAfterCommit(recipient, "Your CreatorHub password changed", null, null,
                "Your CreatorHub password was updated and your existing sessions were signed out.",
                "If you did not make this change, request a password reset to secure your account.");
    }

    private void submitAfterCommit(String recipient, String subject, String action, String path,
                                   String description, String footer) {
        Runnable submit = () -> {
            try {
                executor.execute(() -> send(recipient, subject, action, path, description, footer));
            } catch (TaskRejectedException error) {
                LOG.warn("Authentication email queue full or stopped (type={})", subject);
            }
        };

        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit.run();
                }
            });
        } else {
            submit.run();
        }
    }

    private void send(String recipient, String subject, String action, String path, String description, String footer) {
        try {
            String url = path == null ? null : settings.frontendUrl().resolve(path).toASCIIString();
            String plain = "CreatorHub\n\n" + subject + "\n\n" + description + "\n\n"
                    + (url == null ? "" : action + ": " + url + "\n\n") + footer;
            String button = url == null ? "" : """
                    <p style="margin:28px 0"><a href="%s" style="background:#a53420;color:#fff;padding:12px 20px;\
                    border-radius:8px;display:inline-block;text-decoration:none;font-weight:bold">%s</a></p>
                    """.formatted(HtmlUtils.htmlEscape(url), action);
            String html = """
                    <!doctype html>
                    <html lang="en"><head><meta charset="utf-8"><title>%s</title></head>
                    <body style="background:#f9f4ed;color:#26211f;font:16px/1.6 Arial,sans-serif;margin:0;padding:24px">
                      <main style="margin:auto;max-width:540px;background:#fff;border:1px solid #e8dfd7;\
                      border-radius:12px;padding:24px">
                        <p style="font-size:20px;font-weight:bold;margin:0 0 24px;color:#a53420">CreatorHub</p>
                        <h1 style="font-size:24px;line-height:1.3;margin:0 0 16px">%s</h1>
                        <p>%s</p>%s
                        <p style="color:#574f49">%s</p>
                      </main>
                    </body></html>
                    """.formatted(subject, subject, description, button, footer);

            var message = mailSender.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setValidateAddresses(true);
            helper.setFrom(new InternetAddress(settings.mailFrom(), true));
            helper.setTo(new InternetAddress(recipient, true));
            helper.setSubject(subject);
            helper.setText(plain, html);
            mailSender.send(message);
        } catch (MailException | MessagingException | IllegalArgumentException error) {
            LOG.warn("Authentication email delivery failed (type={}, failure={})", subject, error.getClass().getSimpleName());
        }
    }
}
