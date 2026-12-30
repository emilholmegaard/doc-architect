package com.docarchitect.core.export;

import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.util.EventMap;
import com.docarchitect.core.util.EventMap.Event;
import com.docarchitect.core.util.EventMap.Participant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Exports the messages of each service as an AsyncAPI 3.0 document.
 *
 * <p>An AsyncAPI document describes one application: what it sends and what it receives. That is why each service gets
 * its own document. Payloads have the fields of the message type if the project declares it.</p>
 */
public final class AsyncApiExporter {

    private static final String UNSAFE = "[^A-Za-z0-9._-]+";
    private static final String DEFAULT_MESSAGE = "Message";

    private AsyncApiExporter() {
        // Utility class
    }

    /**
     * Exports all services that send or receive messages.
     *
     * @param model the architecture model
     * @return YAML documents by a name that can be used for a file
     */
    public static Map<String, String> export(ArchitectureModel model) {
        EventMap events = EventMap.create(model.messageFlows(), model.components());
        Map<String, String> documents = new TreeMap<>();
        for (String service : events.services()) {
            documents.put(unique(service, documents), OpenApiExporter.serialize(document(model, events, service), false));
        }
        return documents;
    }

    private static Map<String, Object> document(ArchitectureModel model, EventMap events, String service) {
        OpenApiSchemas schemas = new OpenApiSchemas(model.apiSchemas(), true);
        Map<String, Object> channels = new LinkedHashMap<>();
        Map<String, Object> operations = new LinkedHashMap<>();
        Map<String, Object> messages = new TreeMap<>();
        for (Event event : events.events()) {
            Participant sender = find(event.senders(), service);
            Participant receiver = find(event.receivers(), service);
            if (sender == null && receiver == null) {
                continue;
            }
            String channel = unique(event.name(), channels);
            Participant known = sender != null ? sender : receiver;
            String file = known.files().isEmpty() ? null : known.files().getFirst();
            List<String> types = event.messageTypes().isEmpty() ? List.of(DEFAULT_MESSAGE) : event.messageTypes();
            Map<String, Object> channelMessages = new LinkedHashMap<>();
            for (String type : types) {
                String name = type.replaceAll(UNSAFE, "_");
                messages.computeIfAbsent(name, key -> message(schemas, type, file));
                channelMessages.put(name, reference("components/messages/" + name));
            }
            channels.put(channel, channel(event, channelMessages));
            if (sender != null) {
                operations.put("send-" + channel, operation("send", channel, sender));
            }
            if (receiver != null) {
                operations.put("receive-" + channel, operation("receive", channel, receiver));
            }
        }

        Map<String, Object> components = new LinkedHashMap<>();
        components.put("messages", messages);
        if (!schemas.components().isEmpty()) {
            components.put("schemas", schemas.components());
        }
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("asyncapi", "3.0.0");
        Map<String, Object> information = new LinkedHashMap<>();
        information.put("title", service);
        information.put("version", model.projectVersion());
        document.put("info", information);
        document.put("defaultContentType", "application/json");
        document.put("channels", channels);
        document.put("operations", operations);
        document.put("components", components);
        return document;
    }

    private static Participant find(List<Participant> participants, String service) {
        return participants.stream().filter(participant -> participant.service().equals(service)).findFirst().orElse(null);
    }

    private static Map<String, Object> channel(Event event, Map<String, Object> messages) {
        Map<String, Object> channel = new LinkedHashMap<>();
        // A null address says that the name is only known at runtime
        channel.put("address", event.status() == EventMap.Status.UNKNOWN_NAME ? null : event.name());
        List<String> description = new ArrayList<>(List.of("Broker: " + event.broker()));
        addServices(description, "Sent by", event.senders());
        addServices(description, "Received by", event.receivers());
        channel.put("description", String.join(". ", description));
        channel.put("messages", messages);
        return channel;
    }

    private static void addServices(List<String> description, String label, List<Participant> participants) {
        if (!participants.isEmpty()) {
            description.add(label + ": " + String.join(", ", participants.stream().map(Participant::service).toList()));
        }
    }

    private static Map<String, Object> message(OpenApiSchemas schemas, String type, String file) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("name", type);
        message.put("payload", type.equals(DEFAULT_MESSAGE) ? Map.of() : schemas.convert(type, file));
        return message;
    }

    private static Map<String, Object> operation(String action, String channel, Participant participant) {
        Map<String, Object> operation = new LinkedHashMap<>();
        operation.put("action", action);
        operation.put("channel", reference("channels/" + channel));
        operation.put("summary", "In " + String.join(", ", participant.components()));
        return operation;
    }

    private static Map<String, Object> reference(String path) {
        return Map.of("$ref", "#/" + path);
    }

    private static String unique(String name, Map<String, ?> existing) {
        String safe = name.replaceAll(UNSAFE, "-").replaceAll("^[.-]+|[.-]+$", "");
        String base = safe.isEmpty() ? "unnamed" : safe;
        String result = base;
        for (int number = 2; existing.containsKey(result); number++) {
            result = base + "-" + number;
        }
        return result;
    }
}
