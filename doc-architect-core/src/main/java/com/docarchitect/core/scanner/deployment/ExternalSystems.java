package com.docarchitect.core.scanner.deployment;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Names of systems on the internet, by their addresses and by the words that endpoints use for them.
 */
final class ExternalSystems {

    /** Systems that send a message when something happens, but that the code doesn't name. */
    static final String SENDERS = "Systems that send webhooks";
    /** Systems of customers that get a message when something happens. */
    static final String RECEIVERS = "Systems that receive webhooks";

    private static final Map<String, String> NAMES = new LinkedHashMap<>();

    static {
        // Words in an address or endpoint, and the name to show
        for (String entry : ("facebook=Facebook,fbcdn=Facebook,messenger=Facebook,whatsapp=WhatsApp,instagram=Instagram,telegram=Telegram,twitter=X (Twitter),"
            + "tiktok=TikTok,tiktokapis=TikTok,linkedin=LinkedIn,youtube=YouTube,slack=Slack,discord=Discord,discordapp=Discord,shopify=Shopify,myshopify=Shopify,"
            + "stripe=Stripe,paypal=PayPal,adyen=Adyen,braintree=Braintree,klarna=Klarna,mollie=Mollie,razorpay=Razorpay,paddle=Paddle,squareup=Square,"
            + "twilio=Twilio,sendgrid=SendGrid,mailgun=Mailgun,postmark=Postmark,postmarkapp=Postmark,mailchimp=Mailchimp,brevo=Brevo,sparkpost=SparkPost,"
            + "bandwidth=Bandwidth,vonage=Vonage,nexmo=Vonage,messagebird=MessageBird,zoom=Zoom,"
            + "openai=OpenAI,anthropic=Anthropic,mistral=Mistral,cohere=Cohere,huggingface=Hugging Face,deepl=DeepL,openrouter=OpenRouter,replicate=Replicate,"
            + "github=GitHub,gitlab=GitLab,bitbucket=Bitbucket,atlassian=Atlassian,jira=Jira,linear=Linear,notion=Notion,trello=Trello,asana=Asana,airtable=Airtable,"
            + "hubspot=HubSpot,hubapi=HubSpot,salesforce=Salesforce,zendesk=Zendesk,intercom=Intercom,pipedrive=Pipedrive,segment=Segment,amplitude=Amplitude,"
            + "mixpanel=Mixpanel,posthog=PostHog,plausible=Plausible,googleapis=Google,google=Google,gmail=Google,microsoftonline=Microsoft,microsoft=Microsoft,"
            + "outlook=Microsoft,office365=Microsoft,office=Microsoft,apple=Apple,okta=Okta,auth0=Auth0,sentry=Sentry,datadoghq=Datadog,newrelic=New Relic,pagerduty=PagerDuty,"
            + "amazonaws=Amazon Web Services,cloudflare=Cloudflare,cloudinary=Cloudinary,algolia=Algolia,algolianet=Algolia,mapbox=Mapbox,openstreetmap=OpenStreetMap,"
            + "unsplash=Unsplash,gravatar=Gravatar,giphy=Giphy,dropbox=Dropbox,box=Box,dyte=Dyte,firecrawl=Firecrawl,clearbit=Clearbit,zapier=Zapier,docusign=DocuSign,"
            + "line=LINE,wechat=WeChat,avalara=Avalara,taxjar=TaxJar,fedex=FedEx,ups=UPS,dhl=DHL,usps=USPS,coinbase=Coinbase,plaid=Plaid,wise=Wise,frankfurter=Frankfurter,"
            + "coingecko=CoinGecko,docker=Docker Hub,x=X (Twitter),ecb=European Central Bank,exchangeratesapi=Exchange Rates API").split(",")) {
            NAMES.put(entry.substring(0, entry.indexOf('=')), entry.substring(entry.indexOf('=') + 1));
        }
    }

    /** These words also mean something else, so only an address counts. */
    private static final Set<String> AMBIGUOUS = Set.of("box", "line", "linear", "segment", "apple", "office", "wise", "ups", "paddle", "replicate", "mollie", "zoom",
        "messenger", "x", "docker", "context", "bandwidth", "jira", "plausible");
    /** Parts of an address that a program calls, unlike a link for a person. */
    private static final Pattern CALLED = Pattern.compile(
        "^(?:api|apis|graph|hooks|hook|login|oauth2?|accounts|auth|sso|www-api|rest|gateway|webhooks?|sandbox|data|open-api|openapi|app-api)[.-]"
            + "|[.-]api\\.|/api(?:/|$)|/v\\d+(?:\\.\\d+)?(?:/|$)|/oauth2?(?:/|$)|/webhooks?(?:/|$)|/graphql\\b|/rest/");
    private static final Pattern NOT_SYSTEMS = Pattern.compile(
        "(?:^|\\.)(?:example\\.\\w+|example|test|localhost|local|internal|invalid|lan|svc|w3\\.org|xmlsoap\\.org|schema\\.org|zod\\.dev|cctray\\.org|letsencrypt\\.org|dummy[\\w-]*\\.\\w+|[\\w-]+cdn\\.net|openxmlformats\\.org|json-schema\\.org|apache\\.org"
            + "|purl\\.org|xml\\.org|ietf\\.org|iana\\.org|mozilla\\.org|npmjs\\.org|npmjs\\.com|unpkg\\.com|jsdelivr\\.net|nuget\\.org|maven\\.org|pypi\\.org|rubygems\\.org|docker\\.io|ghcr\\.io"
            + "|readthedocs\\.io|stackoverflow\\.com|wikipedia\\.org|opensource\\.org|creativecommons\\.org|gnu\\.org|domain\\.com|yourdomain\\.com|mydomain\\.com|acme\\.\\w+|foo\\.\\w+|host\\.com)$"
            + "|^(?:docs?|developers?|help|support|blog|learn|community|wiki|status|fonts|cdn|static|www)\\.");

    private ExternalSystems() {
        // Utility class
    }

    /**
     * Finds the system that code calls.
     *
     * @param host for example {@code api.telegram.org}
     * @param path what comes after the host
     * @return name of the system, or empty for links, namespaces and examples
     */
    static Optional<String> ofAddress(String host, String path) {
        String name = host.toLowerCase(Locale.ROOT);
        if (!name.contains(".") || name.matches("[\\d.]+") || NOT_SYSTEMS.matcher(name).find() || !CALLED.matcher(name + path.toLowerCase(Locale.ROOT)).find()) {
            return Optional.empty();
        }
        return Optional.of(ofHost(name));
    }

    /**
     * Returns the name of the system with a host.
     *
     * @param host for example {@code api.telegram.org}
     * @return the known name, or the domain
     */
    static String ofHost(String host) {
        String name = host.toLowerCase(Locale.ROOT);
        if (name.equals("t.me")) {
            return "Telegram";
        }
        String[] parts = name.split("\\.");
        for (int i = parts.length - 2; i >= 0; i--) {
            if (NAMES.containsKey(parts[i])) {
                return NAMES.get(parts[i]);
            }
        }
        // For "api.shop.co.uk" the name is before the last two parts
        int owner = parts.length > 2 && parts[parts.length - 2].matches("com?|org|net|gov|ac|edu") && parts[parts.length - 1].length() == 2 ? parts.length - 3 : parts.length - 2;
        return String.join(".", Arrays.copyOfRange(parts, Math.max(owner, 0), parts.length));
    }

    /**
     * Finds the system that a word in an endpoint or setting means.
     *
     * @param word for example {@code whatsapp} or {@code stripe_app}
     * @param isCertain whether the place of the word already says that it is another system
     * @return name of the system
     */
    static Optional<String> ofWord(String word, boolean isCertain) {
        for (String part : word.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (NAMES.containsKey(part) && (isCertain || !AMBIGUOUS.contains(part))) {
                return Optional.of(NAMES.get(part));
            }
        }
        return Optional.empty();
    }
}
