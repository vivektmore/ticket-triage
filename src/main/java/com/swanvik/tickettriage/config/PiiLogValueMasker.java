package com.swanvik.tickettriage.config;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import net.logstash.logback.mask.ValueMasker;
import tools.jackson.core.TokenStreamContext;

/**
 * Redacts sensitive log fields, URL query strings, credentials, emails, and phone numbers.
 */
public class PiiLogValueMasker implements ValueMasker {

    private static final String REDACTED = "[REDACTED]";
    private static final String REDACTED_EMAIL = "[REDACTED_EMAIL]";
    private static final String REDACTED_PHONE = "[REDACTED_PHONE]";

    private static final Set<String> SENSITIVE_FIELD_NAMES = Set.of(
            "api_key",
            "apikey",
            "authorization",
            "body",
            "customer_email",
            "customeremail",
            "email",
            "password",
            "phone",
            "phone_number",
            "phonenumber",
            "reporter",
            "reporter_name",
            "reportername",
            "secret",
            "token",
            "x-api-key");

    private static final Pattern QUERY_PATTERN = Pattern.compile("(/[^\\s\"'?#]*)\\?[^\\s\"'#]+");
    private static final Pattern AUTH_PATTERN =
            Pattern.compile("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]+");
    private static final String KV_REGEX =
            "\\b(authorization|x-api-key|api[_-]?key|password|secret)"
                    + "(\\s*[:=]\\s*)(?!bearer\\b|basic\\b)[^\\s,;\"']+";
    private static final Pattern KV_PATTERN = Pattern.compile(KV_REGEX, Pattern.CASE_INSENSITIVE);
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern E164_PHONE_PATTERN =
            Pattern.compile("(?<![\\d.])\\+\\d{7,15}(?![\\d.])");
    private static final String FORMATTED_PHONE_REGEX =
            "(?<![\\d.])(?:\\+\\d{1,3}[\\s.-]?)?"
                    + "(?:\\(\\d{3}\\)[\\s.-]?|\\d{3}[\\s.-])\\d{3}[\\s.-]\\d{4}(?![\\d.])";
    private static final Pattern FORMATTED_PHONE_PATTERN =
            Pattern.compile(FORMATTED_PHONE_REGEX);
    private static final Pattern INTL_PHONE_PATTERN =
            Pattern.compile("(?<![\\d.])\\+\\d{1,3}(?:[\\s-]\\d{2,4}){2,4}(?![\\d.])");
    private static final Pattern SHORT_PHONE_PATTERN =
            Pattern.compile("(?<![\\d.])\\b\\d{3}-\\d{4}\\b(?![\\d.])");

    public PiiLogValueMasker() {}

    @Override
    public Object mask(TokenStreamContext context, Object value) {
        if (value == null) {
            return null;
        }
        String fieldName = context != null ? context.currentName() : null;
        if (fieldName != null
                && SENSITIVE_FIELD_NAMES.contains(fieldName.toLowerCase(Locale.ROOT))) {
            return REDACTED;
        }
        if (value instanceof CharSequence cs) {
            String original = cs.toString();
            String scrubbed = redactText(original);
            return scrubbed.equals(original) ? null : scrubbed;
        }
        return null;
    }

    public static String redactText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String scrubbed = QUERY_PATTERN.matcher(text).replaceAll("$1");
        scrubbed = AUTH_PATTERN.matcher(scrubbed).replaceAll("$1 " + REDACTED);
        scrubbed = KV_PATTERN.matcher(scrubbed).replaceAll("$1$2" + REDACTED);
        scrubbed = EMAIL_PATTERN.matcher(scrubbed).replaceAll(REDACTED_EMAIL);
        scrubbed = E164_PHONE_PATTERN.matcher(scrubbed).replaceAll(REDACTED_PHONE);
        scrubbed = FORMATTED_PHONE_PATTERN.matcher(scrubbed).replaceAll(REDACTED_PHONE);
        scrubbed = INTL_PHONE_PATTERN.matcher(scrubbed).replaceAll(REDACTED_PHONE);
        return SHORT_PHONE_PATTERN.matcher(scrubbed).replaceAll(REDACTED_PHONE);
    }
}
