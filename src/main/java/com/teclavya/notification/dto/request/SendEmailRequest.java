package com.teclavya.notification.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.*;

import java.util.Map;

/**
 * Request body for POST /api/v1/notifications/email.
 * Internal service-to-service contract — called by cohorts-latest for cohort invite emails.
 */
@Getter
@Setter
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class SendEmailRequest {

    /** Recipient email address. Must be a well-formed email address. */
    @NotBlank
    @Email
    private String to;

    /** Email subject line. */
    @NotBlank
    private String subject;

    /**
     * Template identifier — must match a file under {@code classpath:templates/}.
     * Use {@code "cohort-invite"} for the cohort invitation email
     * (resolves to {@code templates/cohort-invite.html}).
     */
    @NotBlank
    private String templateId;

    /**
     * Template parameters substituted into the template body.
     * For {@code "cohort-invite"}: expects keys {@code cohortName} and {@code acceptUrl}.
     */
    private Map<String, String> params;

    /**
     * Optional caller-supplied idempotency key (prevents double-send on retry).
     */
    private String idempotencyKey;

    /** Optional PDF attachment filename (e.g. Teclavya-Invoice-INV-001.pdf). */
    private String attachmentFilename;

    /** Optional attachment MIME type; when present must be application/pdf. */
    private String attachmentContentType;

    /** Optional Base64-encoded PDF attachment (max 699,052 chars = 512 KB raw). */
    @jakarta.validation.constraints.Size(max = 699052, message = "Attachment exceeds 512 KB limit")
    private String attachmentBase64;
}
