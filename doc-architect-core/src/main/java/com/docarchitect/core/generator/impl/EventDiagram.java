package com.docarchitect.core.generator.impl;

import com.docarchitect.core.util.EventMap;
import com.docarchitect.core.util.EventMap.Event;
import com.docarchitect.core.util.EventMap.Participant;
import com.docarchitect.core.util.EventMap.Status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Shows which services exchange which events, as a diagram and as tables.
 */
final class EventDiagram {

    /** Mermaid refuses diagrams with more than 500 edges, and long before that nobody can read them. */
    private static final int MAX_EDGES = 80;
    private static final int MAX_LABELS = 3;
    private static final int MAX_TYPES = 5;

    private EventDiagram() {
        // Utility class
    }

    /**
     * Draws the services and events, or only the services if there are too many events.
     *
     * @return Markdown, or an empty string if fewer than two services exchange events
     */
    static String diagram(EventMap map) {
        List<Event> events = map.events().stream().filter(event -> event.status() != Status.UNKNOWN_NAME).toList();
        Set<String> services = events.stream().flatMap(event -> Stream.of(event.senders(), event.receivers()))
            .flatMap(List::stream).map(Participant::service).collect(Collectors.toCollection(TreeSet::new));
        if (services.size() < 2) {
            return "";
        }
        Map<String, String> ids = new LinkedHashMap<>();
        services.forEach(service -> ids.put(service, "s" + ids.size()));
        StringBuilder sb = new StringBuilder("## Events Between Services\n\n```mermaid\nflowchart LR\n");
        ids.forEach((service, id) -> sb.append("  ").append(id).append("[\"").append(escape(service)).append("\"]\n"));
        long edges = events.stream().mapToLong(event -> event.senders().size() + event.receivers().size()).sum();
        boolean isDetailed = edges <= MAX_EDGES;
        if (isDetailed) {
            appendEvents(sb, events, ids);
        } else {
            appendServices(sb, events, ids);
        }
        sb.append("```\n\n");
        if (isDetailed && events.stream().anyMatch(event -> event.status() != Status.MATCHED)) {
            sb.append("Events with a dashed border have only one known side.\n\n");
        } else if (!isDetailed) {
            sb.append("The labels name some of the events. The message flow catalog has all of them.\n\n");
        }
        return sb.toString();
    }

    private static void appendEvents(StringBuilder sb, List<Event> events, Map<String, String> ids) {
        int number = 0;
        for (Event event : events) {
            String id = "e" + number++;
            sb.append("  ").append(id).append("{{\"").append(escape(event.name())).append("\"}}")
                .append(event.status() == Status.MATCHED ? "" : ":::single").append('\n');
            event.senders().forEach(sender -> sb.append("  ").append(ids.get(sender.service())).append(" --> ").append(id).append('\n'));
            event.receivers().forEach(receiver -> sb.append("  ").append(id).append(" --> ").append(ids.get(receiver.service())).append('\n'));
        }
        sb.append("  classDef single stroke-dasharray: 5 5\n");
    }

    private static void appendServices(StringBuilder sb, List<Event> events, Map<String, String> ids) {
        Map<String, List<String>> connections = new TreeMap<>();
        for (Event event : events) {
            for (Participant sender : event.senders()) {
                for (Participant receiver : event.receivers()) {
                    if (!sender.service().equals(receiver.service())) {
                        connections.computeIfAbsent(ids.get(sender.service()) + " -->|\"%s\"| " + ids.get(receiver.service()),
                            key -> new java.util.ArrayList<>()).add(event.name());
                    }
                }
            }
        }
        connections.forEach((edge, names) -> sb.append("  ")
            .append(edge.replace("%s", escape(limited(names, MAX_LABELS)))).append('\n'));
    }

    /**
     * Lists the events with their senders and receivers.
     *
     * @return Markdown, or an empty string if there are no events
     */
    static String tables(EventMap map) {
        if (map.events().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("## Events\n\n");
        appendTable(sb, map.events(Status.MATCHED), "", "");
        appendTable(sb, map.events(Status.NO_RECEIVER), "### No Receiver Found",
            "Nothing in the scanned code receives these events. The receiver can be in another system, or nobody needs the event.");
        appendTable(sb, map.events(Status.NO_SENDER), "### No Sender Found",
            "Nothing in the scanned code sends these events. The sender can be in another system, use a name that is only known "
                + "when the system runs, or misspell the name.");
        appendTable(sb, map.events(Status.UNKNOWN_NAME), "### Name Not Known",
            "The names of these events are only known when the system runs, so they can't be matched.");
        return sb.toString();
    }

    private static void appendTable(StringBuilder sb, List<Event> events, String title, String explanation) {
        if (events.isEmpty()) {
            return;
        }
        if (!title.isEmpty()) {
            sb.append(title).append("\n\n").append(explanation).append("\n\n");
        }
        sb.append("| Event | Broker | Message | Sent by | Received by |\n|---|---|---|---|---|\n");
        for (Event event : events) {
            sb.append("| ").append(cell(event.name())).append(" | ").append(cell(event.broker())).append(" | ")
                .append(cell(limited(event.messageTypes(), MAX_TYPES))).append(" | ")
                .append(cell(participants(event.senders()))).append(" | ")
                .append(cell(participants(event.receivers()))).append(" |\n");
        }
        sb.append('\n');
    }

    private static String participants(List<Participant> participants) {
        return participants.stream()
            .map(participant -> participant.components().equals(List.of(participant.service())) ? participant.service()
                : participant.service() + " (" + limited(participant.components(), MAX_TYPES) + ")")
            .collect(Collectors.joining(", "));
    }

    private static String limited(List<String> names, int limit) {
        String shown = names.stream().limit(limit).collect(Collectors.joining(", "));
        return names.size() <= limit ? shown : shown + " and " + (names.size() - limit) + " more";
    }

    private static String cell(String text) {
        return text.isEmpty() ? "-" : text.replace("|", "\\|").replace("<", "&lt;").replace(">", "&gt;").replace("\n", " ");
    }

    private static String escape(String text) {
        return text.replace("\"", "#quot;").replace("<", "#lt;").replace(">", "#gt;").replace("\n", " ");
    }
}
