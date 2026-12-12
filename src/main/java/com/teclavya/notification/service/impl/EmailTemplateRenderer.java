package com.teclavya.notification.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads HTML email templates from {@code classpath:templates/} and substitutes
 * {@code {key}} placeholders in a single pass with HTML-escaped caller params.
 */
@Component
@Slf4j
public class EmailTemplateRenderer {

    private static final Pattern SAFE_TEMPLATE_ID = Pattern.compile("^[a-z0-9_-]+$");
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{([a-zA-Z0-9_]+)\\}");

    public String render(String templateId, Map<String, String> params) {
        if (templateId == null || !SAFE_TEMPLATE_ID.matcher(templateId).matches()) {
            throw new IllegalArgumentException("Invalid email templateId");
        }
        String resourcePath = "templates/" + templateId + ".html";
        ClassPathResource resource = new ClassPathResource(resourcePath);
        if (!resource.exists()) {
            throw new IllegalArgumentException("Email template not found: " + resourcePath);
        }
        try {
            String content = resource.getContentAsString(StandardCharsets.UTF_8);
            if (params == null || params.isEmpty()) {
                return content;
            }
            // Single-pass replacement prevents {key} placeholder chaining across params.
            Matcher matcher = PLACEHOLDER_PATTERN.matcher(content);
            StringBuilder sb = new StringBuilder();
            while (matcher.find()) {
                String key = matcher.group(1);
                if (params.containsKey(key)) {
                    String raw = params.get(key);
                    String safe = sanitizeParam(templateId, key, raw);
                    matcher.appendReplacement(sb, Matcher.quoteReplacement(safe));
                } else {
                    matcher.appendReplacement(sb, Matcher.quoteReplacement(matcher.group(0)));
                }
            }
            matcher.appendTail(sb);
            return sb.toString();
        } catch (IOException e) {
            log.error("Failed to read email template '{}': {}", resourcePath, e.getMessage());
            throw new IllegalStateException("Cannot read email template: " + resourcePath, e);
        }
    }

    private static String sanitizeParam(String templateId, String key, String raw) {
        if (raw == null) {
            return "";
        }
        // ARCH-P3-01: adminserv weekly_at_risk_digest passes pre-rendered HTML table in {body};
        // PublicEnquiryService already HTML-escapes contact-enquiry params before calling render().
        if (("weekly_at_risk_digest".equals(templateId) && "body".equals(key))
                || "contact-enquiry".equals(templateId)) {
            return raw;
        }
        if (key.endsWith("Url") || key.endsWith("URL")) {
            String trimmed = raw.trim();
            if (!trimmed.toLowerCase(java.util.Locale.ROOT).startsWith("https://")) {
                return "#";
            }
        }
        return HtmlUtils.htmlEscape(raw);
    }
}
