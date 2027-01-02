package com.docarchitect.core.util;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Names the external systems behind the addresses in code and configuration.
 */
public final class ExternalSystems {

    private static final Pattern HOST = Pattern.compile("([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}");
    /** Names for tests, local networks and examples. */
    private static final Pattern PRIVATE = Pattern.compile(
        ".*\\.(test|example|invalid|local|localhost|internal|fake|lan|svc)|(.*\\.)?(example|your-?\\w*|my-?(domain|site|app))\\.\\w+");
    /** Identifiers of XML namespaces and pages for people, which programs don't call. */
    private static final Pattern NOT_CALLED = Pattern.compile(
        "(www\\.)?(w3\\.org|tempuri\\.org|xmlsoap\\.org|google\\.com|github\\.com|php\\.net|laravel\\.com|schema\\.org)"
            + "|schemas?\\..*|(docs?|developers?|support|learn|help)\\..*");
    private static final Pattern SECOND_LEVEL = Pattern.compile("(co|com|org|net|gov|ac)\\.[a-z]{2}");
    private static final Map<String, String> PRODUCTS = Map.ofEntries(
        Map.entry("googleapis.com", "Google APIs"), Map.entry("graph.microsoft.com", "Microsoft Graph"),
        Map.entry("microsoftonline.com", "Microsoft login"), Map.entry("amazonaws.com", "Amazon Web Services"),
        Map.entry("facebook.com", "Facebook"), Map.entry("github.com", "GitHub"), Map.entry("slack.com", "Slack"),
        Map.entry("stripe.com", "Stripe"), Map.entry("paypal.com", "PayPal"), Map.entry("twilio.com", "Twilio"),
        Map.entry("sendgrid.com", "SendGrid"), Map.entry("mailgun.net", "Mailgun"), Map.entry("mailgun.org", "Mailgun"),
        Map.entry("postmarkapp.com", "Postmark"), Map.entry("openai.com", "OpenAI"), Map.entry("anthropic.com", "Anthropic"),
        Map.entry("sentry.io", "Sentry"));

    private ExternalSystems() {
        // Utility class
    }

    /**
     * Returns the name of the system at an address.
     *
     * @param host host name, without protocol and port
     * @return name of a well-known product, or else the domain without subdomains. Empty for local names, examples and
     *     addresses that aren't meant to be called
     */
    public static Optional<String> nameOf(String host) {
        String name = host.toLowerCase(Locale.ROOT);
        if (!HOST.matcher(name).matches() || PRIVATE.matcher(name).matches() || NOT_CALLED.matcher(name).matches()) {
            return Optional.empty();
        }
        String domain = domain(name);
        return Optional.of(PRODUCTS.getOrDefault(name, PRODUCTS.getOrDefault(domain, domain)));
    }

    /**
     * Returns the domain that an organization registers, such as "example.com" for "api.example.com".
     *
     * @param host host name
     * @return the last two parts, or three for domains such as "example.co.uk"
     */
    public static String domain(String host) {
        String[] parts = host.split("\\.");
        int count = parts.length > 2 && SECOND_LEVEL.matcher(parts[parts.length - 2] + "." + parts[parts.length - 1]).matches() ? 3 : 2;
        return String.join(".", java.util.Arrays.copyOfRange(parts, Math.max(0, parts.length - count), parts.length));
    }
}
