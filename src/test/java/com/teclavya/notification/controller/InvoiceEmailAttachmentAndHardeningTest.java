package com.teclavya.notification.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.teclavya.notification.config.TestSecurityConfig;
import com.teclavya.notification.dto.request.SendEmailRequest;
import com.teclavya.notification.entities.EmailSendEvent;
import com.teclavya.notification.security.JwtAuthenticationFilter;
import com.teclavya.notification.security.JwtUtil;
import com.teclavya.notification.service.EmailSendAuditService;
import com.teclavya.notification.service.EmailService;
import com.teclavya.notification.service.NotificationService;
import com.teclavya.notification.service.SuppressionService;
import com.teclavya.notification.service.impl.EmailTemplateRenderer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(
        controllers = NotificationController.class,
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.ASSIGNABLE_TYPE,
                classes = { JwtAuthenticationFilter.class }
        )
)
@Import(TestSecurityConfig.class)
@TestPropertySource(properties = "internal.service.token=test-internal-token")
class InvoiceEmailAttachmentAndHardeningTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private NotificationService notificationService;

    @MockBean
    private EmailService emailService;

    @MockBean
    private EmailTemplateRenderer emailTemplateRenderer;

    @MockBean
    private SuppressionService suppressionService;

    @MockBean
    private EmailSendAuditService emailSendAuditService;

    @MockBean
    private JwtUtil jwtUtil;

    private static final String VALID_PDF_B64 = Base64.getEncoder()
            .encodeToString("%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF".getBytes(StandardCharsets.UTF_8));

    @Test
    @DisplayName("REQ-03: valid PDF attachment triggers sendEmailWithAttachment and returns 202")
    void sendEmail_validPdfAttachment_returns202() throws Exception {
        when(suppressionService.isSuppressed("student@teclavya.com")).thenReturn(false);
        when(emailTemplateRenderer.render(eq("payment-invoice"), anyMap())).thenReturn("<html>Invoice</html>");
        EmailSendEvent pending = EmailSendEvent.builder().id(java.util.UUID.randomUUID()).status("PENDING").attemptCount(1).build();
        when(emailSendAuditService.recordPending(anyString(), anyString(), eq("payment-invoice"), anyString()))
                .thenReturn(pending);

        SendEmailRequest req = SendEmailRequest.builder()
                .to("student@teclavya.com")
                .subject("Your Teclavya Payment Invoice")
                .templateId("payment-invoice")
                .params(Map.of("invoiceNumber", "INV-PR-202612-000101"))
                .idempotencyKey("invoice-email:pr_101")
                .attachmentFilename("Teclavya-Invoice-INV-PR-202612-000101.pdf")
                .attachmentContentType("application/pdf")
                .attachmentBase64(VALID_PDF_B64)
                .build();

        mockMvc.perform(post("/api/v1/notifications/email")
                        .header("X-Internal-Token", "test-internal-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("SENT"));

        verify(emailService).sendEmailWithAttachment(
                eq("student@teclavya.com"),
                eq("Your Teclavya Payment Invoice"),
                eq("<html>Invoice</html>"),
                eq("Teclavya-Invoice-INV-PR-202612-000101.pdf"),
                eq("application/pdf"),
                any(byte[].class)
        );
    }

    @Test
    @DisplayName("SEC-03: rejects non-PDF magic bytes with 400 Bad Request")
    void sendEmail_invalidPdfMagicBytes_returns400() throws Exception {
        String notPdf = Base64.getEncoder().encodeToString("<html>fake</html>".getBytes(StandardCharsets.UTF_8));

        SendEmailRequest req = SendEmailRequest.builder()
                .to("student@teclavya.com")
                .subject("Invoice")
                .templateId("payment-invoice")
                .attachmentFilename("invoice.pdf")
                .attachmentContentType("application/pdf")
                .attachmentBase64(notPdf)
                .build();

        mockMvc.perform(post("/api/v1/notifications/email")
                        .header("X-Internal-Token", "test-internal-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(emailService);
    }

    @Test
    @DisplayName("SEC-03: rejects path-traversal attachment filename with 400 Bad Request")
    void sendEmail_invalidFilename_returns400() throws Exception {
        SendEmailRequest req = SendEmailRequest.builder()
                .to("student@teclavya.com")
                .subject("Invoice")
                .templateId("payment-invoice")
                .attachmentFilename("../evil.pdf")
                .attachmentContentType("application/pdf")
                .attachmentBase64(VALID_PDF_B64)
                .build();

        mockMvc.perform(post("/api/v1/notifications/email")
                        .header("X-Internal-Token", "test-internal-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(emailService);
    }

    @Test
    @DisplayName("DBA-P2-04: retrying a FAILED idempotencyKey increments existing event instead of duplicate INSERT")
    void sendEmail_retryAfterFailed_incrementsAttempt() throws Exception {
        EmailSendEvent failed = EmailSendEvent.builder()
                .id(java.util.UUID.randomUUID())
                .idempotencyKey("invoice-email:pr_101")
                .status("FAILED")
                .attemptCount(1)
                .build();
        when(emailSendAuditService.findByIdempotencyKey("invoice-email:pr_101"))
                .thenReturn(Optional.of(failed));
        when(suppressionService.isSuppressed("student@teclavya.com")).thenReturn(false);
        when(emailTemplateRenderer.render(eq("payment-invoice"), anyMap())).thenReturn("<html>Invoice</html>");

        SendEmailRequest req = SendEmailRequest.builder()
                .to("student@teclavya.com")
                .subject("Invoice")
                .templateId("payment-invoice")
                .idempotencyKey("invoice-email:pr_101")
                .build();

        mockMvc.perform(post("/api/v1/notifications/email")
                        .header("X-Internal-Token", "test-internal-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("SENT"));

        verify(emailSendAuditService).incrementAttempt(failed);
        verify(emailSendAuditService, never()).recordPending(any(), any(), any(), any());
    }

    @Test
    @DisplayName("SEC-03: EmailTemplateRenderer escapes HTML and rejects path traversal templateId")
    void templateRenderer_escapesHtmlAndBlocksTraversal() {
        EmailTemplateRenderer renderer = new EmailTemplateRenderer();
        assertThatThrownBy(() -> renderer.render("../application", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);

        String html = renderer.render("payment-invoice", Map.of(
                "studentName", "<script>alert(1)</script>",
                "invoiceNumber", "INV-123"
        ));
        assertThat(html).doesNotContain("<script>");
        assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;");

        String digest = renderer.render("weekly_at_risk_digest", Map.of(
                "body", "<table><tr><td>At Risk</td></tr></table>"
        ));
        assertThat(digest).contains("<table><tr><td>At Risk</td></tr></table>");
    }
}
