package com.teclavya.notification.service;

/**
 * Outbound email dispatch service.
 * When JavaMailSender is not configured (spring.mail.host absent), implementations
 * log the email and not throw — this is the dev/no-credentials fallback.
 */
public interface EmailService {

    /**
     * Send a plain HTML email.
     */
    void sendEmail(String to, String subject, String htmlBody);

    /**
     * Send an HTML email with an optional Reply-To header.
     */
    default void sendEmail(String to, String subject, String htmlBody, String replyTo) {
        sendEmail(to, subject, htmlBody);
    }

    /**
     * Send an HTML email with an optional binary attachment (e.g. PDF invoice).
     */
    default void sendEmailWithAttachment(
            String to,
            String subject,
            String htmlBody,
            String attachmentFilename,
            String attachmentContentType,
            byte[] attachmentBytes) {
        sendEmail(to, subject, htmlBody);
    }

    /**
     * True when running in log-only mode (JavaMailSender absent or dev profile).
     */
    default boolean isLogOnlyMode() {
        return false;
    }
}
