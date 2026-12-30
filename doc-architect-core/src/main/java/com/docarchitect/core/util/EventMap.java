package com.docarchitect.core.util;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.MessageFlow.Origin;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Shows which services exchange which events.
 *
 * <p>Scanners see one side of a message at a time. This class matches senders and receivers that use the same topic,
 * queue or event type on the same kind of broker, also if they are in different services and repositories.</p>
 *
 * <p>An event with only one side isn't always a mistake. The other side can be in a system that wasn't scanned, or use a
 * library that no scanner knows.</p>
 */
public final class EventMap {

    private static final Set<String> REST_BROKERS = Set.of("rest-event", "restful-crud");
    /** Types that say nothing about the message. */
    private static final Set<String> UNKNOWN_TYPES = Set.of("Object", "object", "?", "unknown", "void", "Void", "bytes", "T",
        "KStream", "KTable", "IKStream", "IKTable", "GenericRecord", "Exception", "Throwable");
    /** Types that carry the message as their last type argument. */
    private static final Set<String> ENVELOPES = Set.of("ConsumerRecord", "ConsumerRecords", "ProducerRecord", "Message",
        "ConsumeContext", "KafkaRecord", "Record");
    private static final Pattern TYPE_NAME = Pattern.compile("[A-Za-z_][\\w.$-]*");
    private static final String UNKNOWN_TOPIC = "unknown-";

    /** Which sides of an event were found. */
    public enum Status {
        /** At least one sender and one receiver. */
        MATCHED,
        /** Senders only. */
        NO_RECEIVER,
        /** Receivers only. */
        NO_SENDER,
        /** The name is only known at runtime, so the event can't be matched. */
        UNKNOWN_NAME
    }

    /**
     * A service on one side of an event.
     *
     * @param service name of the service
     * @param components names of the classes or modules that send or receive the event
     * @param files source files, relative to the project
     */
    public record Participant(String service, List<String> components, List<String> files) {}

    /**
     * An event and the services that exchange it.
     *
     * @param name topic, queue or event type
     * @param broker kind of broker, for example "kafka"
     * @param messageTypes types of the messages
     * @param senders services that send the event
     * @param receivers services that receive the event
     */
    public record Event(
        String name, String broker, List<String> messageTypes, List<Participant> senders, List<Participant> receivers
    ) {
        /**
         * Returns which sides of the event were found.
         *
         * @return the status
         */
        public Status status() {
            if (!hasKnownName(name)) {
                return Status.UNKNOWN_NAME;
            }
            return senders.isEmpty() ? Status.NO_SENDER : receivers.isEmpty() ? Status.NO_RECEIVER : Status.MATCHED;
        }
    }

    private record Key(String name, String broker, String service) {}

    /** The participants of one side by service, with components as keys and files as values. */
    private static final class Side {
        private final Map<String, Set<String>> components = new TreeMap<>();
        private final Map<String, Set<String>> files = new TreeMap<>();

        private void add(String component, Origin origin) {
            String service = service(origin, component);
            components.computeIfAbsent(service, key -> new TreeSet<>()).add(component);
            if (origin != null) {
                files.computeIfAbsent(service, key -> new TreeSet<>()).add(origin.file());
            }
        }

        private List<Participant> participants() {
            return components.entrySet().stream().map(entry -> new Participant(entry.getKey(),
                List.copyOf(entry.getValue()), List.copyOf(files.getOrDefault(entry.getKey(), Set.of())))).toList();
        }
    }

    private final List<Event> events;

    private EventMap(List<Event> events) {
        this.events = events;
    }

    /**
     * Matches the senders and receivers of all asynchronous messages.
     *
     * @param flows message flows of a project
     * @param components components of the project, for their names
     * @return the event map
     */
    public static EventMap create(Collection<MessageFlow> flows, Collection<Component> components) {
        Map<String, String> names = components.stream()
            .collect(Collectors.toMap(Component::id, Component::name, (first, second) -> first));
        Map<Key, List<MessageFlow>> groups = new LinkedHashMap<>();
        for (MessageFlow flow : flows) {
            // A flow with a schema only says that a message type exists, but not who sends it
            if (isAsynchronous(flow) && flow.schema() == null) {
                boolean isKnown = hasKnownName(flow.topic());
                String service = isKnown ? "" : flow.publisherComponentId() != null
                    ? service(flow.publishedIn(), flow.publisherComponentId())
                    : service(flow.subscribedIn(), flow.subscriberComponentId());
                groups.computeIfAbsent(new Key(flow.topic(), broker(flow.broker()), service), key -> new java.util.ArrayList<>()).add(flow);
            }
        }
        return new EventMap(groups.entrySet().stream()
            .map(entry -> event(entry.getKey(), entry.getValue(), names))
            .sorted(java.util.Comparator.comparing(Event::name).thenComparing(Event::broker).thenComparing(Event::toString))
            .toList());
    }

    /**
     * Returns whether a flow is a message, and not an HTTP call that was derived from a REST endpoint.
     *
     * @param flow message flow
     * @return true if the message goes through a broker
     */
    public static boolean isAsynchronous(MessageFlow flow) {
        return !REST_BROKERS.contains(String.valueOf(flow.broker()));
    }

    private static Event event(Key key, List<MessageFlow> flows, Map<String, String> names) {
        Side senders = new Side();
        Side receivers = new Side();
        Set<String> types = new TreeSet<>();
        for (MessageFlow flow : flows) {
            if (flow.publisherComponentId() != null) {
                senders.add(name(flow.publisherComponentId(), names), flow.publishedIn());
            }
            if (flow.subscriberComponentId() != null) {
                receivers.add(name(flow.subscriberComponentId(), names), flow.subscribedIn());
            }
            // An event bus uses the type as the name, so it says something even if it is a common word
            String type = flow.topic().equals(flow.messageType()) ? flow.topic() : messageType(flow.messageType());
            if (type != null) {
                types.add(type);
            }
        }
        return new Event(key.name(), key.broker(), List.copyOf(types), senders.participants(), receivers.participants());
    }

    /**
     * Returns all events, sorted by name.
     *
     * @return events with one or two known sides
     */
    public List<Event> events() {
        return events;
    }

    /**
     * Returns the events of one status.
     *
     * @param status which sides were found
     * @return matching events
     */
    public List<Event> events(Status status) {
        return events.stream().filter(event -> event.status() == status).toList();
    }

    /**
     * Returns all services that send or receive events.
     *
     * @return sorted names
     */
    public Set<String> services() {
        Set<String> services = new TreeSet<>();
        events.forEach(event -> List.of(event.senders(), event.receivers())
            .forEach(side -> side.forEach(participant -> services.add(participant.service()))));
        return services;
    }

    /**
     * Returns the type of the message without the envelope of the messaging library.
     *
     * @param type type in the source code, may be null
     * @return the type, or null if it says nothing about the message
     */
    public static String messageType(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        TypeExpression expression = TypeExpression.parse(type);
        if ((expression.isCollection() || ENVELOPES.contains(expression.name())) && !expression.arguments().isEmpty()) {
            return messageType(text(expression.arguments().getLast()));
        }
        return UNKNOWN_TYPES.contains(expression.name()) || ENVELOPES.contains(expression.name())
            || !TYPE_NAME.matcher(expression.name()).matches() ? null : text(expression);
    }

    private static String text(TypeExpression type) {
        return type.arguments().isEmpty() ? type.name()
            : type.name() + "<" + type.arguments().stream().map(EventMap::text).collect(Collectors.joining(", ")) + ">";
    }

    private static boolean hasKnownName(String topic) {
        return !topic.contains("${") && !topic.startsWith(UNKNOWN_TOPIC);
    }

    /** Libraries for the same broker use different names for it. */
    private static String broker(String broker) {
        String name = broker == null ? "unknown" : broker.toLowerCase(Locale.ROOT);
        return name.contains("kafka") || name.equals("faust") ? "kafka" : name;
    }

    /** Without an origin, the component itself is the best known name. */
    private static String service(Origin origin, String component) {
        return origin == null || origin.service() == null ? component : origin.service();
    }

    /** Class names are enough, because the service is known. */
    private static String name(String component, Map<String, String> names) {
        String name = names.getOrDefault(component, component);
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
