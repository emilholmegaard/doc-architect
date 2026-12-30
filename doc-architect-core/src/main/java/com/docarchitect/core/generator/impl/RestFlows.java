package com.docarchitect.core.generator.impl;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.MessageFlow;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Describes message flows that the REST event flow scanner derived from HTTP endpoints.
 */
final class RestFlows {

    /** Name of a caller that nothing is known about. */
    static final String UNKNOWN_CALLER = "External System";

    private static final String REST_EVENT = "rest-event";
    private static final String CRUD = "restful-crud";
    private static final Pattern WEBHOOK_SENDER = Pattern.compile("/webhooks?/([a-z0-9]+)|/([a-z0-9]+)/webhooks?(?:/|$)");

    private RestFlows() {
        // Utility class
    }

    static boolean isRestEvent(MessageFlow flow) {
        return REST_EVENT.equals(flow.broker());
    }

    static boolean isCrud(MessageFlow flow) {
        return CRUD.equals(flow.broker());
    }

    static boolean isRest(MessageFlow flow) {
        return isRestEvent(flow) || isCrud(flow);
    }

    /**
     * Finds the endpoints behind a flow. A CRUD resource covers all paths below its topic.
     */
    static List<ApiEndpoint> endpoints(ArchitectureModel model, MessageFlow flow) {
        if (!isRest(flow)) {
            return List.of();
        }
        return model.apiEndpoints().stream()
            .filter(endpoint -> endpoint.componentId().equals(flow.subscriberComponentId()))
            .filter(endpoint -> isCrud(flow)
                ? endpoint.path().equals(flow.topic())
                    || endpoint.path().startsWith(flow.topic().replaceFirst("/$", "") + "/")
                : endpoint.path().equals(flow.topic()) && Objects.equals(endpoint.requestSchema(), flow.schema()))
            .toList();
    }

    /**
     * Names the unknown caller of a REST event endpoint, for example "Stripe Webhook" for
     * {@code /webhooks/stripe}.
     */
    static String externalCallerName(MessageFlow flow) {
        String path = flow.topic().toLowerCase(Locale.ROOT);
        Matcher sender = WEBHOOK_SENDER.matcher(path);
        if (sender.find()) {
            String name = sender.group(1) != null ? sender.group(1) : sender.group(2);
            if (!name.equals("api") && !name.matches("v\\d+")) {
                return Character.toUpperCase(name.charAt(0)) + name.substring(1) + " Webhook";
            }
        }
        if (path.contains("webhook")) {
            return "External Webhook Caller";
        }
        return path.contains("event") ? "External Event Publisher" : UNKNOWN_CALLER;
    }
}
