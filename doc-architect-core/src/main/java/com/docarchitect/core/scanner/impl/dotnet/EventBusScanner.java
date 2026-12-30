package com.docarchitect.core.scanner.impl.dotnet;

import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.scanner.ApplicabilityStrategies;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScanStatistics;
import com.docarchitect.core.scanner.ScannerApplicabilityStrategy;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.scanner.base.AbstractRegexScanner;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds events that .NET services exchange over an event bus, where the type of the event replaces a topic.
 *
 * <p>Handlers implement {@code IConsumer<T>} (MassTransit), {@code IHandleMessages<T>} (NServiceBus, Rebus) or
 * {@code IIntegrationEventHandler<T>} (Microsoft's reference architecture). Code that creates such an event outside the
 * event itself is its publisher, because the call that sends it often gets the event from somewhere else.</p>
 */
public class EventBusScanner extends AbstractRegexScanner {

    private static final String CUSTOM_BUS = "event-bus";
    private static final String MASS_TRANSIT = "masstransit";
    private static final Pattern COMMENTS = Pattern.compile("/\\*.*?\\*/|(?<!:)//[^\\r\\n]*", Pattern.DOTALL);
    private static final Pattern NAMESPACE = Pattern.compile("\\bnamespace\\s+([\\w.]+)");
    private static final Pattern TYPE = Pattern.compile(
        "\\b(?:class|record|struct|interface)\\s+(?:(?:class|struct)\\s+)?([A-Z]\\w*)(?:<[^>{(]*>)?\\s*(?:\\((?:[^()]|\\([^()]*\\))*\\))?"
            + "\\s*(?::\\s*([^{;]+))?[{;]");
    private static final Pattern HANDLED = Pattern.compile(
        "\\b(IConsumer|IHandleMessages|IIntegrationEventHandler)<\\s*(?:Batch<\\s*)?([\\w.]+)\\s*>");
    private static final Pattern INTEGRATION_EVENT = Pattern.compile("\\b\\w*IntegrationEvent\\b");
    private static final Pattern CREATED = Pattern.compile("\\bnew\\s+([A-Z][\\w.]*)\\s*[({]");
    private static final Pattern PUBLISHED = Pattern.compile("\\.(?:Publish|Send)(?:Async)?<\\s*([\\w.]+)\\s*>\\s*\\(");

    /** A type declaration and its position in the code. */
    private record Declaration(String name, String superTypes, int position) {}

    private record Source(String path, String namespace, String code, List<Declaration> types) {

        String classAt(int position) {
            String name = types.stream().filter(type -> type.position() <= position)
                .reduce((first, second) -> second).map(Declaration::name)
                .orElseGet(() -> path.substring(path.lastIndexOf('/') + 1).replaceFirst("\\.cs$", ""));
            return namespace.isEmpty() ? name : namespace + "." + name;
        }
    }

    @Override
    public String getId() {
        return "dotnet-event-bus";
    }

    @Override
    public String getDisplayName() {
        return ".NET Event Bus Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.CSHARP, Technologies.DOTNET);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.cs");
    }

    @Override
    public int getPriority() {
        return 70;
    }

    @Override
    public ScannerApplicabilityStrategy getApplicabilityStrategy() {
        return ApplicabilityStrategies.hasCSharpFiles();
    }

    @Override
    public ScanResult scan(ScanContext context) {
        ScanStatistics.Builder statistics = new ScanStatistics.Builder();
        List<Source> sources = readSources(context, statistics);
        Map<String, String> brokers = new TreeMap<>();
        List<MessageFlow> flows = new ArrayList<>();
        for (Source source : sources) {
            for (Declaration type : source.types()) {
                Matcher handled = HANDLED.matcher(type.superTypes());
                while (handled.find()) {
                    String broker = broker(handled.group(1), source.code());
                    String event = simpleName(handled.group(2));
                    // The generic base class of all handlers handles no event itself
                    if (event.length() > 1 && !event.matches("T[A-Z]\\w*")) {
                        brokers.put(event, broker);
                        flows.add(new MessageFlow(null, source.classAt(type.position()), event, event, null, broker)
                            .foundIn(source.path()));
                    }
                }
            }
        }
        for (Source source : sources) {
            source.types().stream()
                .filter(type -> INTEGRATION_EVENT.matcher(baseClass(type)).matches() && type.name().endsWith("Event"))
                .forEach(type -> brokers.putIfAbsent(type.name(), CUSTOM_BUS));
        }
        sources.forEach(source -> addPublishers(source, brokers, flows));
        log.info("Found {} event bus flows in {} files", flows.size(), sources.size());
        return buildSuccessResult(
            List.of(), List.of(), List.of(), flows, List.of(), List.of(), List.of(), statistics.build());
    }

    private List<Source> readSources(ScanContext context, ScanStatistics.Builder statistics) {
        List<Path> files = context.findFiles("**/*.cs").sorted().toList();
        statistics.filesDiscovered(files.size());
        List<Source> sources = new ArrayList<>();
        for (Path file : files) {
            statistics.incrementFilesScanned();
            try {
                String code = COMMENTS.matcher(readFileContent(file)).replaceAll(" ");
                Matcher namespace = NAMESPACE.matcher(code);
                List<Declaration> types = new ArrayList<>();
                TYPE.matcher(code).results().forEach(type -> types.add(
                    new Declaration(type.group(1), type.group(2) == null ? "" : type.group(2), type.start())));
                sources.add(new Source(relativePath(context, file), namespace.find() ? namespace.group(1) : "", code, types));
                statistics.incrementFilesParsedSuccessfully();
            } catch (IOException e) {
                log.warn("Could not read {}: {}", file, e.toString());
                statistics.incrementFilesFailed();
                statistics.addError("File read error", file.getFileName() + ": " + e.getMessage());
            }
        }
        return sources;
    }

    private static String broker(String handler, String code) {
        return switch (handler) {
            case "IConsumer" -> MASS_TRANSIT;
            case "IHandleMessages" -> code.contains("Rebus") ? "rebus" : "nservicebus";
            default -> CUSTOM_BUS;
        };
    }

    private static String baseClass(Declaration type) {
        return type.superTypes().replaceFirst("(?s)[,(].*", "").strip();
    }

    private static void addPublishers(Source source, Map<String, String> brokers, List<MessageFlow> flows) {
        Map<String, Set<String>> publishers = new LinkedHashMap<>();
        List.of(CREATED, PUBLISHED).forEach(pattern -> {
            Matcher matcher = pattern.matcher(source.code());
            while (matcher.find()) {
                String event = simpleName(matcher.group(1));
                boolean isOwnFactory = source.types().stream().anyMatch(type -> type.name().equals(event));
                if (brokers.containsKey(event) && !isOwnFactory) {
                    publishers.computeIfAbsent(event, key -> new TreeSet<>()).add(source.classAt(matcher.start()));
                }
            }
        });
        publishers.forEach((event, classes) -> classes.forEach(publisher ->
            flows.add(new MessageFlow(publisher, null, event, event, null, brokers.get(event)).foundIn(source.path()))));
    }

    private static String simpleName(String type) {
        return type.substring(type.lastIndexOf('.') + 1);
    }

    private static String relativePath(ScanContext context, Path file) {
        return AbstractPackageDependencyScanner.relativePath(context, file);
    }
}
