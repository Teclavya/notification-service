package com.teclavya.notification.controller;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.MailException;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.teclavya.notification.dto.request.SendEmailRequest;
import com.teclavya.notification.dto.request.SendNotificationRequest;
import com.teclavya.notification.dto.request.UpdatePreferencesRequest;
import com.teclavya.notification.dto.response.NotificationDto;
import com.teclavya.notification.dto.response.NotificationPreferenceDto;
import com.teclavya.notification.dto.response.SendEmailResponse;
import com.teclavya.notification.entities.EmailSendEvent;
import com.teclavya.notification.service.EmailSendAuditService;
import com.teclavya.notification.service.EmailService;
import com.teclavya.notification.service.NotificationService;
import com.teclavya.notification.service.SuppressionService;
import com.teclavya.notification.service.impl.EmailTemplateRenderer;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/notifications")
@Validated
@Slf4j
public class NotificationController {

    private final NotificationService notificationService;
    private final EmailService emailService;
    private final EmailTemplateRenderer emailTemplateRenderer;
    private final SuppressionService suppressionService;
    private final EmailSendAuditService emailSendAuditService;

    @Value("${internal.service.token:}")
    private String internalServiceToken;

    /**
     * Internal service-to-service email endpoint for cohort invite emails.
     * Protected by {@code X-Internal-Token} header (not user JWT).
     * Returns 202 on success, 200 on suppression, 401 for missing/invalid token, 500 if SMTP is unconfigured.
     */
    @PostMapping("/email")
    public ResponseEntity<SendEmailResponse> sendEmail(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestBody @Valid SendEmailRequest request) {

        byte[] tokenBytes = token != null ? token.getBytes(java.nio.charset.StandardCharsets.UTF_8) : new byte[0];
        byte[] expectedBytes = internalServiceToken.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (internalServiceToken.isBlank() || !java.security.MessageDigest.isEqual(expectedBytes, tokenBytes)) {
            log.warn("Rejected /email request — invalid or missing X-Internal-Token");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        if (request.getSubject().contains("\r") || request.getSubject().contains("\n")) {
            log.warn("Rejected /email request — CRLF in subject");
            return ResponseEntity.badRequest().<SendEmailResponse>build();
        }

        // SEC-03: Validate optional PDF attachment before rendering or persisting
        byte[] attachmentBytes = null;
        if (StringUtils.hasText(request.getAttachmentBase64())) {
            String filename = request.getAttachmentFilename();
            String contentType = request.getAttachmentContentType();
            if (!StringUtils.hasText(filename) || !filename.matches("^[a-zA-Z0-9._-]{1,100}\\.pdf$")
                    || !"application/pdf".equalsIgnoreCase(contentType)) {
                log.warn("Rejected /email request — invalid attachment metadata");
                return ResponseEntity.badRequest().<SendEmailResponse>build();
            }
            try {
                attachmentBytes = java.util.Base64.getDecoder().decode(request.getAttachmentBase64());
            } catch (IllegalArgumentException e) {
                log.warn("Rejected /email request — invalid Base64 attachment");
                return ResponseEntity.badRequest().<SendEmailResponse>build();
            }
            if (attachmentBytes.length > 524_288
                    || attachmentBytes.length < 5
                    || attachmentBytes[0] != '%' || attachmentBytes[1] != 'P'
                    || attachmentBytes[2] != 'D' || attachmentBytes[3] != 'F' || attachmentBytes[4] != '-') {
                log.warn("Rejected /email request — attachment failed PDF magic-byte or size check");
                return ResponseEntity.badRequest().<SendEmailResponse>build();
            }
        }

        String maskedTo = com.teclavya.notification.service.impl.EmailServiceImpl.maskEmail(request.getTo());
        String idempotencyKey = request.getIdempotencyKey();
        EmailSendEvent existingEvent = null;
        if (StringUtils.hasText(idempotencyKey)) {
            Optional<EmailSendEvent> existing = emailSendAuditService.findByIdempotencyKey(idempotencyKey);
            if (existing.isPresent()) {
                EmailSendEvent ev = existing.get();
                if ("SENT".equals(ev.getStatus())) {
                    log.info("email_idempotency_hit key='{}' to='{}' status=SENT", idempotencyKey, maskedTo);
                    return ResponseEntity.status(HttpStatus.ACCEPTED)
                            .body(SendEmailResponse.builder().status("SENT").idempotencyHit(true).build());
                } else if ("SUPPRESSED".equals(ev.getStatus())) {
                    log.info("email_idempotency_hit key='{}' to='{}' status=SUPPRESSED", idempotencyKey, maskedTo);
                    return ResponseEntity.status(HttpStatus.OK)
                            .body(SendEmailResponse.builder().status("SUPPRESSED").idempotencyHit(true).build());
                } else if ("PENDING".equals(ev.getStatus())) {
                    log.info("email_idempotency_hit key='{}' to='{}' status=PENDING", idempotencyKey, maskedTo);
                    return ResponseEntity.status(HttpStatus.ACCEPTED)
                            .body(SendEmailResponse.builder().status("PENDING").idempotencyHit(true).build());
                }
                existingEvent = ev;
            }
        }

        if (suppressionService.isSuppressed(request.getTo())) {
            log.info("email_suppressed to='{}' subject='{}' — blocked by active suppression",
                    maskedTo, request.getSubject());
            if (existingEvent == null) {
                emailSendAuditService.recordSuppressed(request.getTo(), request.getSubject(), request.getTemplateId(), idempotencyKey);
            }
            return ResponseEntity.status(HttpStatus.OK)
                    .body(SendEmailResponse.builder().status("SUPPRESSED").build());
        }

        String templateId = request.getTemplateId();
        Map<String, String> params = request.getParams() != null
                ? request.getParams() : Collections.emptyMap();

        String htmlBody;
        try {
            htmlBody = emailTemplateRenderer.render(templateId, params);
        } catch (IllegalArgumentException e) {
            log.error("Unknown templateId '{}': {}", templateId, e.getMessage());
            return ResponseEntity.badRequest().<SendEmailResponse>build();
        }

        EmailSendEvent sendEvent;
        if (existingEvent != null) {
            emailSendAuditService.incrementAttempt(existingEvent);
            sendEvent = existingEvent;
        } else {
            sendEvent = emailSendAuditService.recordPending(
                    request.getTo(), request.getSubject(), templateId, idempotencyKey);
        }

        try {
            if (attachmentBytes != null) {
                emailService.sendEmailWithAttachment(
                        request.getTo(), request.getSubject(), htmlBody,
                        request.getAttachmentFilename(), request.getAttachmentContentType(), attachmentBytes);
            } else {
                emailService.sendEmail(request.getTo(), request.getSubject(), htmlBody);
            }
            emailSendAuditService.recordSent(sendEvent, null);
        } catch (MailException e) {
            log.error("Failed to send email to '{}': {}", maskedTo, e.getMessage());
            emailSendAuditService.recordFailed(sendEvent, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).<SendEmailResponse>build();
        } catch (Exception e) {
            log.error("Unexpected error sending email to '{}': {}", maskedTo, e.getMessage());
            emailSendAuditService.recordFailed(sendEvent, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).<SendEmailResponse>build();
        }

        String finalStatus = emailService.isLogOnlyMode() ? "LOG_ONLY" : "SENT";
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(SendEmailResponse.builder().status(finalStatus).build());
    }

    @PostMapping("/send")
    public ResponseEntity<Void> sendNotification(@RequestBody @Valid SendNotificationRequest request) {
        notificationService.sendNotification(request);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/{studentId}/unread")
    public ResponseEntity<List<NotificationDto>> getUnread(
            @PathVariable String studentId,
            @RequestParam(required = false) String category) {
        return ResponseEntity.ok(notificationService.getUnreadNotifications(studentId, category));
    }

    @GetMapping("/{studentId}/unread-count")
    public ResponseEntity<Map<String, Object>> getUnreadCount(
            @PathVariable String studentId,
            @RequestParam(required = false) String category) {
        long count = notificationService.getUnreadCount(studentId, category);
        if (StringUtils.hasText(category)) {
            return ResponseEntity.ok(Map.of("count", count, "category", category));
        }
        return ResponseEntity.ok(Map.of("count", count));
    }

    @GetMapping("/{studentId}")
    public ResponseEntity<List<NotificationDto>> getAll(
            @PathVariable String studentId,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(notificationService.getAllNotifications(studentId, limit));
    }

    @PostMapping("/{notificationId}/read")
    public ResponseEntity<Void> markAsRead(@PathVariable String notificationId) {
        notificationService.markAsRead(notificationId);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{studentId}/read-all")
    public ResponseEntity<Void> markAllAsRead(@PathVariable String studentId) {
        notificationService.markAllAsRead(studentId);
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/{notificationId}")
    public ResponseEntity<Void> deleteNotification(@PathVariable String notificationId) {
        notificationService.deleteNotification(notificationId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{studentId}/preferences")
    public ResponseEntity<List<NotificationPreferenceDto>> getPreferences(@PathVariable String studentId) {
        return ResponseEntity.ok(notificationService.getPreferences(studentId));
    }

    @PutMapping("/{studentId}/preferences")
    public ResponseEntity<Void> updatePreference(
            @PathVariable String studentId,
            @RequestBody @Valid UpdatePreferencesRequest request) {
        notificationService.updatePreference(studentId, request);
        return ResponseEntity.ok().build();
    }
}