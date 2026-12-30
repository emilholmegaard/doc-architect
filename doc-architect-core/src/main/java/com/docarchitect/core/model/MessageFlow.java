package com.docarchitect.core.model;

import java.util.Objects;

/**
 * Represents a message flow between components (Kafka topics, RabbitMQ queues, etc.).
 *
 * <p>Scanners often see only one side. {@link com.docarchitect.core.util.EventMap} matches both sides by topic.
 *
 * @param publisherComponentId component that publishes messages
 * @param subscriberComponentId component that consumes messages
 * @param topic topic, queue, or exchange name. A name that is only known at runtime has the form {@code ${expression}}
 * @param messageType message type or event name
 * @param schema message schema or payload structure
 * @param broker message broker type (kafka, rabbitmq, etc.)
 * @param publishedIn where the message is published; null if it isn't known
 * @param subscribedIn where the message is consumed; null if it isn't known
 */
public record MessageFlow(
    String publisherComponentId,
    String subscriberComponentId,
    String topic,
    String messageType,
    String schema,
    String broker,
    Origin publishedIn,
    Origin subscribedIn
) {
    /**
     * The code that publishes or consumes a message.
     *
     * @param service service, application or module; null until all components are known
     * @param file source file relative to the project
     */
    public record Origin(String service, String file) {}

    /**
     * Compact constructor with validation.
     */
    public MessageFlow {
        Objects.requireNonNull(topic, "topic must not be null");
        if (publisherComponentId == null && subscriberComponentId == null) {
            throw new IllegalArgumentException("Either publisherComponentId or subscriberComponentId must be non-null");
        }
    }

    /**
     * Creates a flow without saying where it was found.
     *
     * @param publisherComponentId component that publishes messages
     * @param subscriberComponentId component that consumes messages
     * @param topic topic, queue, or exchange name
     * @param messageType message type or event name
     * @param schema message schema or payload structure
     * @param broker message broker type
     */
    public MessageFlow(
        String publisherComponentId, String subscriberComponentId, String topic, String messageType, String schema,
        String broker
    ) {
        this(publisherComponentId, subscriberComponentId, topic, messageType, schema, broker, null, null);
    }

    /**
     * Returns this flow with the places where its two sides are.
     *
     * @param publisher where the message is published
     * @param subscriber where the message is consumed
     * @return the same flow with origins, but none for a side without a component
     */
    public MessageFlow withOrigins(Origin publisher, Origin subscriber) {
        return new MessageFlow(publisherComponentId, subscriberComponentId, topic, messageType, schema, broker,
            publisherComponentId == null ? null : publisher, subscriberComponentId == null ? null : subscriber);
    }

    /**
     * Returns this flow with the file it was found in.
     *
     * @param file source file relative to the project
     * @return the same flow, where each known side is in the file
     */
    public MessageFlow foundIn(String file) {
        Origin origin = new Origin(null, file);
        return withOrigins(origin, origin);
    }
}
