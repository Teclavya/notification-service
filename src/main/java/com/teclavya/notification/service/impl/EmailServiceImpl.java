package com.teclavya.notification.service.impl;

import com.teclavya.notification.service.EmailService;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.MailException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Optional;

@Service
@Slf4j
public class EmailServiceImpl implements EmailService {

    private final Optional<JavaMailSender> mailSender;
    private final String fromAddress;
    private final boolean forceLogOnly;

    public EmailServiceImpl(
            Optional<JavaMailSender> mailSender,
            @Value("${spring.mail.username:no-reply@teclavya.com}") String fromAddress,
            @Value("${notification.email.force-log-only:false}") boolean forceLogOnly,
            Environment environment) {
        this.mailSender = mailSender;
        this.forceLogOnly = forceLogOnly || Arrays.asList(environment.getActiveProfiles()).contains("dev");
        this.fromAddress = (fromAddress == null || fromAddress.isBlank())
                ? "no-reply@teclavya.com"
                : fromAddress;
    }

    @Override
    public boolean isLogOnlyMode() {
        return forceLogOnly || mailSender.isEmpty();
    }

    @Override
    public void sendEmail(String to, String subject, String htmlBody) {
        sendEmailInternal(to, subject, htmlBody, null, null, null, null);
    }

    @Override
    public void sendEmail(String to, String subject, String htmlBody, String replyTo) {
        sendEmailInternal(to, subject, htmlBody, replyTo, null, null, null);
    }

    @Override
    public void sendEmailWithAttachment(
            String to,
            String subject,
            String htmlBody,
            String attachmentFilename,
            String attachmentContentType,
            byte[] attachmentBytes) {
        sendEmailInternal(to, subject, htmlBody, null, attachmentFilename, attachmentContentType, attachmentBytes);
    }

    private void sendEmailInternal(
            String to,
            String subject,
            String htmlBody,
            String replyTo,
            String attachmentFilename,
            String attachmentContentType,
            byte[] attachmentBytes) {
        String maskedTo = maskEmail(to);
        if (isLogOnlyMode()) {
            log.warn("[EMAIL LOG-ONLY] to='{}' subject='{}' hasAttachment={} — JavaMailSender not configured; "
                    + "set spring.mail.host to enable outbound dispatch", maskedTo, subject, attachmentBytes != null);
            return;
        }

        JavaMailSender sender = mailSender.get();
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(fromAddress);
            helper.setTo(to);
            helper.setSubject(subject != null ? subject.replaceAll("[\\r\\n]+", " ") : "");
            if (replyTo != null && !replyTo.isBlank()) {
                helper.setReplyTo(replyTo.replaceAll("[\\r\\n]+", "").trim());
            }
            helper.setText(htmlBody, true);
            if (attachmentBytes != null && attachmentBytes.length > 0 && attachmentFilename != null) {
                String contentType = (attachmentContentType != null && !attachmentContentType.isBlank())
                        ? attachmentContentType
                        : "application/pdf";
                helper.addAttachment(attachmentFilename, new ByteArrayResource(attachmentBytes), contentType);
            }
            sender.send(message);
            log.info("Email sent to '{}' with subject '{}' hasAttachment={}",
                    maskedTo, subject, attachmentBytes != null);
        } catch (MessagingException e) {
            log.error("Failed to build MIME message to '{}': {}", maskedTo, e.getMessage());
            throw new MailPreparationException("Failed to build MIME message", e);
        }
    }

    public static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "***";
        }
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + (at >= 0 ? email.substring(at) : "");
        }
        return email.charAt(0) + "***" + email.substring(at);
    }
}
