package com.docarchitect.core.util;

import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the names of services in configuration.
 */
public final class HostReferences {

    private static final Pattern LOCAL_URL = Pattern.compile("://(?:localhost|127\\.0\\.0\\.1):(\\d{2,5})");
    /** The port of a server in properties, YAML, environment files and the launch settings of .NET. */
    private static final Pattern OWN_PORT = Pattern.compile(
        "^\\s*server\\.port\\s*[=:]\\s*(?:\\$\\{[^:}]*:)?(\\d+)"
            + "|^\\s*server:\\s*(?:\\R[ \\t]+[^\\r\\n]*){0,5}?\\R[ \\t]+port:\\s*(?:\\$\\{[^:}]*:)?(\\d+)"
            + "|^\\s*PORT\\s*=\\s*(\\d+)", Pattern.MULTILINE);
    private static final Pattern LAUNCH_URLS = Pattern.compile("\"applicationUrl\"\\s*:\\s*\"([^\"]*)\"");

    /** Lists of allowed callers, and API documentation with the address of the gateway. The service calls neither. */
    private static final Pattern OWN_CLIENTS =
        Pattern.compile("^.*(origins?|cors\\w*)\"?\\s*:\\s*\\[[^\\]]*]|^.*(swagger|openapi|springdoc|api-docs|origin|cors|redirect).*$",
            Pattern.MULTILINE | Pattern.CASE_INSENSITIVE);

    private HostReferences() {
        // Utility class
    }

    /**
     * Tells whether a configuration has the name of a container as a host, such as in a URL.
     *
     * @param content text of the configuration
     * @param name name of the container
     * @return true if the name is used as a host
     */
    public static boolean mentions(String content, String name) {
        String host = Pattern.quote(name);
        return Pattern.compile("(://|@|[\"'\\s=,])" + host + ":\\d|(://|@)" + host + "(?=[/\"'\\s?;,]|$)"
            + "|(host|server|data source|service-?id)[\"']?\\s*[:=]\\s*[\"']?" + host + "(?=[\"'\\s;,]|$)",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE).matcher(OWN_CLIENTS.matcher(content).replaceAll("")).find();
    }

    /**
     * Returns the ports of other programs on the same computer that a configuration has URLs for.
     *
     * @param content text of the configuration
     * @return ports in URLs with localhost
     */
    public static Set<Integer> localPorts(String content) {
        // The launch settings of .NET have the service's own address
        String others = OWN_CLIENTS.matcher(LAUNCH_URLS.matcher(content).replaceAll("")).replaceAll("");
        return ports(LOCAL_URL.matcher(others));
    }

    /**
     * Returns the ports that a service listens on according to its configuration.
     *
     * @param content text of the configuration
     * @return its own ports
     */
    public static Set<Integer> ownPorts(String content) {
        Set<Integer> ports = ports(OWN_PORT.matcher(content));
        LAUNCH_URLS.matcher(content).results().forEach(urls -> ports.addAll(ports(LOCAL_URL.matcher(urls.group(1)))));
        return ports;
    }

    private static Set<Integer> ports(Matcher matcher) {
        Set<Integer> ports = new TreeSet<>();
        while (matcher.find()) {
            for (int group = 1; group <= matcher.groupCount(); group++) {
                if (matcher.group(group) != null) {
                    ports.add(Integer.valueOf(matcher.group(group)));
                }
            }
        }
        return ports;
    }
}
