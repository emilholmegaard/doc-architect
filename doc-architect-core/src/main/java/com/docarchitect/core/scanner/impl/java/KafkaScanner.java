package com.docarchitect.core.scanner.impl.java;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.scanner.ApplicabilityStrategies;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScanStatistics;
import com.docarchitect.core.scanner.ScannerApplicabilityStrategy;
import com.docarchitect.core.scanner.base.AbstractJavaParserScanner;
import com.docarchitect.core.scanner.base.FallbackParsingStrategy;
import com.docarchitect.core.scanner.base.JavaValues;
import com.docarchitect.core.scanner.base.RegexPatterns;
import com.docarchitect.core.util.Technologies;
import com.docarchitect.core.util.TypeExpression;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;

/**
 * Scanner for Kafka message flows in Java source files.
 *
 * <p>Finds the listeners and templates of Spring ({@code @KafkaListener}, {@code @SendTo}, {@code KafkaTemplate}), the
 * clients and listeners of Micronaut ({@code @KafkaClient}, {@code @Topic}), and Kafka's own producers and consumers.
 *
 * @see MessageFlow
 * @since 1.0.0
 */
public class KafkaScanner extends AbstractJavaParserScanner {

    private static final String SCANNER_ID = "kafka-messaging";
    private static final String SCANNER_DISPLAY_NAME = "Kafka Message Flow Scanner";
    private static final String FILE_PATTERN = "**/*.java";
    private static final int SCANNER_PRIORITY = 70;
    private static final String TECHNOLOGY = "kafka";
    
    private static final String KAFKA_LISTENER_ANNOTATION = "KafkaListener";
    private static final String SEND_TO_ANNOTATION = "SendTo";
    private static final String TOPIC_ANNOTATION = "Topic";
    private static final Set<String> NOT_PAYLOAD = Set.of("KafkaKey", "Header", "MessageHeader", "Headers", "KafkaPartition", "KafkaTimestamp");
    private static final Pattern PRODUCER_TYPE = Pattern.compile("^(?:\\w+\\.)*(?:\\w*KafkaTemplate|KafkaOperations|KafkaProducer|Producer)\\b");
    private static final Pattern CONSUMER_TYPE = Pattern.compile("^(?:\\w+\\.)*(?:KafkaConsumer|Consumer)\\b");
    private static final String KAFKA_TEMPLATE_METHOD = "send";
    private static final String KAFKA_TEMPLATE_IDENTIFIER = "kafkaTemplate";
    private static final String KAFKA_TEMPLATE_CLASS_IDENTIFIER = "KafkaTemplate";
    
    private static final String TOPICS_PARAM_NAME = "topics";
    private static final String DEFAULT_MESSAGE_TYPE = "Object";
    private static final String DEFAULT_TOPIC = "unknown-topic";
    
    private static final int FIRST_ARGUMENT_INDEX = 0;

    // Regex patterns for fallback parsing (compiled once for performance)
    private static final Pattern LISTENER_PATTERN =
        Pattern.compile("@KafkaListener\\s*\\([^)]*topics\\s*=\\s*[{\"']([^}\"']+)[}\"']");

    private static final Pattern SEND_TO_PATTERN =
        Pattern.compile("@SendTo\\s*\\(\\s*[\"']([^\"']+)[\"']");

    private static final Pattern TEMPLATE_PATTERN =
        Pattern.compile("kafkaTemplate\\.send\\s*\\(\\s*[\"']([^\"']+)[\"']");

    @Override
    public String getId() {
        return SCANNER_ID;
    }

    @Override
    public String getDisplayName() {
        return SCANNER_DISPLAY_NAME;
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVA);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(FILE_PATTERN);
    }

    @Override
    public int getPriority() {
        return SCANNER_PRIORITY;
    }

    @Override
    public ScannerApplicabilityStrategy getApplicabilityStrategy() {
        return ApplicabilityStrategies.hasJavaFiles()
            .and(ApplicabilityStrategies.hasKafka()
                .or(ApplicabilityStrategies.hasFileContaining("org.springframework.kafka", "@KafkaListener", "KafkaTemplate")));
    }

    /**
     * Pre-filter files to only scan those containing Kafka-related imports or annotations.
     *
     * <p>This avoids attempting to parse files that don't contain Kafka code,
     * reducing unnecessary WARN logs and improving performance.
     *
     * <p><b>Detection Strategy (ordered by likelihood):</b>
     * <ol>
     *   <li>Filename convention: *Listener.java, *Consumer.java, *Producer.java, *Config.java</li>
     *   <li>Apache Kafka package imports: org.apache.kafka</li>
     *   <li>Spring Kafka package imports: org.springframework.kafka</li>
     *   <li>Direct Kafka annotations: @KafkaListener, @EnableKafka, @SendTo</li>
     *   <li>Kafka classes: KafkaTemplate</li>
     * </ol>
     *
     * @param file path to Java source file
     * @return true if file contains Kafka patterns, false otherwise
     */
    @Override
    protected boolean shouldScanFile(Path file) {
        // Priority 1: Filename convention (fastest check, no I/O)
        String fileName = file.getFileName().toString();
        if (fileName.endsWith("Listener.java") ||
            fileName.endsWith("Consumer.java") ||
            fileName.endsWith("Producer.java") ||
            fileName.endsWith("MessageHandler.java") ||
            fileName.contains("Kafka") ||
            (fileName.contains("Config") && fileName.endsWith(".java"))) {
            log.debug("Including file by naming convention: {}", fileName);
            return true;
        }

        // Skip test files unless they contain Kafka patterns
        String filePath = file.toString();
        boolean isTestFile = filePath.contains("/test/") || filePath.contains("\\test\\");

        try {
            String content = readFileContent(file);

            // Priority 2-5: Check for Kafka imports, annotations, and classes
            boolean hasApacheKafkaImport = content.contains("org.apache.kafka");
            boolean hasSpringKafkaImport = content.contains("org.springframework.kafka")
                || content.contains("io.micronaut.configuration.kafka");
            boolean hasKafkaAnnotations =
                content.contains("@KafkaListener") ||
                content.contains("@EnableKafka") ||
                content.contains("@SendTo");
            boolean hasKafkaClasses = content.contains("KafkaTemplate");

            boolean hasKafkaPatterns = hasApacheKafkaImport || hasSpringKafkaImport ||
                                      hasKafkaAnnotations || hasKafkaClasses;

            if (hasKafkaPatterns) {
                log.debug("Including file with Kafka patterns: {} (apacheImport={}, springImport={}, annotations={}, classes={})",
                    fileName, hasApacheKafkaImport, hasSpringKafkaImport, hasKafkaAnnotations, hasKafkaClasses);
            } else {
                log.debug("Skipping file without Kafka patterns: {}", fileName);
            }

            // For test files, require Kafka patterns
            // For non-test files, allow if they have Kafka patterns
            if (isTestFile) {
                return hasKafkaPatterns;
            }

            return hasKafkaPatterns;
        } catch (IOException e) {
            log.debug("Failed to read file for pre-filtering: {}", file);
            return false;
        }
    }

    @Override
    public ScanResult scan(ScanContext context) {
        log.info("Scanning Kafka message flows in: {}", context.rootPath());

        List<MessageFlow> messageFlows = new ArrayList<>();
        ScanStatistics.Builder statsBuilder = new ScanStatistics.Builder();

        List<Path> javaFiles = context.findFiles(FILE_PATTERN).toList();
        statsBuilder.filesDiscovered(javaFiles.size());

        log.debug("Found {} total Java files to examine", javaFiles.size());

        if (javaFiles.isEmpty()) {
            log.debug("No Java files found in: {}", context.rootPath());
            return emptyResult();
        }

        int skippedCount = 0;
        JavaValues values = new JavaValues(context, javaFiles);

        for (Path javaFile : javaFiles) {
            if (!shouldScanFile(javaFile)) {
                skippedCount++;
                continue;
            }

            statsBuilder.incrementFilesScanned();

            // Use three-tier parsing with fallback
            FileParseResult<MessageFlow> result = parseWithFallback(
                javaFile,
                cu -> extractMessageFlowsFromAST(cu, javaFile, values),
                createFallbackStrategy(),
                statsBuilder
            );

            if (result.isSuccess()) {
                messageFlows.addAll(foundIn(context, javaFile, result.getData()));
            }
        }

        ScanStatistics statistics = statsBuilder.build();
        log.info("Found {} Kafka message flows (success rate: {:.1f}%, overall parse rate: {:.1f}%, skipped {} files)",
                 messageFlows.size(), statistics.getSuccessRate(), statistics.getOverallParseRate(), skippedCount);

        return buildSuccessResult(
            List.of(),
            List.of(),
            List.of(),
            messageFlows,
            List.of(),
            List.of(),
            List.of(),
            statistics
        );
    }

    /**
     * Extracts message flows from a parsed CompilationUnit using AST analysis.
     * This is the Tier 1 (HIGH confidence) parsing strategy.
     *
     * @param cu the parsed CompilationUnit
     * @param file the parsed file
     * @param values resolver for topic names
     * @return list of discovered message flows
     */
    private List<MessageFlow> extractMessageFlowsFromAST(CompilationUnit cu, Path file, JavaValues values) {
        List<MessageFlow> messageFlows = new ArrayList<>();
        cu.findAll(ClassOrInterfaceDeclaration.class).forEach(classDecl -> {
            String className = classDecl.getFullyQualifiedName().orElse(classDecl.getNameAsString());
            Topics topics = new Topics(className, file, values, messageFlows);
            extractClassListener(classDecl, topics);
            extractMicronautFlows(classDecl, topics);
            classDecl.getMethods().forEach(method -> {
                method.getAnnotationByName(KAFKA_LISTENER_ANNOTATION).flatMap(KafkaScanner::topicsOf)
                    .ifPresent(names -> topics.consume(names, payloadType(method)));
                method.getAnnotationByName(SEND_TO_ANNOTATION).ifPresent(sendTo -> JavaValues.member(sendTo, "value")
                    .ifPresentOrElse(name -> topics.publish(name, method.getType().asString()),
                        () -> messageFlows.add(new MessageFlow(className, null, DEFAULT_TOPIC, method.getType().asString(), null, TECHNOLOGY))));
            });
            classDecl.findAll(MethodCallExpr.class,
                    call -> call.findAncestor(ClassOrInterfaceDeclaration.class).filter(classDecl::equals).isPresent())
                .forEach(call -> extractClientCall(call, topics));
        });
        return messageFlows;
    }

    /** Collects the flows of one class. */
    private record Topics(String className, Path file, JavaValues values, List<MessageFlow> flows) {

        void consume(Expression names, String messageType) {
            values.texts(names, file).forEach(topic ->
                flows.add(new MessageFlow(null, className, topic, messageType, null, TECHNOLOGY)));
        }

        void publish(Expression names, String messageType) {
            values.texts(names, file).forEach(topic ->
                flows.add(new MessageFlow(className, null, topic, messageType, null, TECHNOLOGY)));
        }
    }

    private static Optional<Expression> topicsOf(AnnotationExpr listener) {
        return JavaValues.member(listener, TOPICS_PARAM_NAME, "topicPattern", "value");
    }

    /** Returns the type of the parameter with the message. Keys and headers have an annotation of their own. */
    private static String payloadType(MethodDeclaration method) {
        List<Parameter> parameters = method.getParameters().stream()
            .filter(parameter -> parameter.getAnnotations().stream()
                .noneMatch(annotation -> NOT_PAYLOAD.contains(annotation.getNameAsString())))
            .toList();
        return parameters.stream().filter(parameter -> parameter.isAnnotationPresent("Payload")
                || parameter.isAnnotationPresent("MessageBody")).findFirst()
            .or(() -> parameters.stream().findFirst())
            .map(parameter -> parameter.getType().asString()).orElse(DEFAULT_MESSAGE_TYPE);
    }

    /** Handles a Spring listener class that has one handler method for each message type. */
    private static void extractClassListener(ClassOrInterfaceDeclaration type, Topics topics) {
        type.getAnnotationByName(KAFKA_LISTENER_ANNOTATION)
            .flatMap(listener -> JavaValues.member(listener, TOPICS_PARAM_NAME, "topicPattern"))
            .ifPresent(names -> type.getMethods().stream().filter(method -> method.isAnnotationPresent("KafkaHandler"))
                .forEach(method -> topics.consume(names, payloadType(method))));
    }

    /** Handles Micronaut, where {@code @Topic} names the topic of a client or a listener. */
    private static void extractMicronautFlows(ClassOrInterfaceDeclaration type, Topics topics) {
        boolean isClient = type.isAnnotationPresent("KafkaClient");
        if (!isClient && !type.isAnnotationPresent(KAFKA_LISTENER_ANNOTATION)) {
            return;
        }
        Optional<Expression> shared = type.getAnnotationByName(TOPIC_ANNOTATION).flatMap(topic -> JavaValues.member(topic, "value"));
        for (MethodDeclaration method : type.getMethods()) {
            Optional<Expression> own = method.getAnnotationByName(TOPIC_ANNOTATION).flatMap(topic -> JavaValues.member(topic, "value"));
            own.or(() -> isClient || !method.isPrivate() ? shared : Optional.empty()).ifPresent(names -> {
                if (isClient) {
                    topics.publish(names, payloadType(method));
                } else {
                    topics.consume(names, payloadType(method));
                }
            });
        }
    }

    private static void extractClientCall(MethodCallExpr call, Topics topics) {
        String method = call.getNameAsString();
        if (call.getArguments().isEmpty() || call.getScope().isEmpty()
            || !method.equals(KAFKA_TEMPLATE_METHOD) && !method.equals("subscribe")) {
            return;
        }
        Expression scope = call.getScope().get();
        String type = JavaValues.type(scope).orElse("");
        Expression first = call.getArgument(FIRST_ARGUMENT_INDEX);
        if (method.equals("subscribe")) {
            if (CONSUMER_TYPE.matcher(type).find()) {
                // The topics are in List.of(...), Arrays.asList(...) or a similar call
                List<Expression> names = first.isMethodCallExpr() ? first.asMethodCallExpr().getArguments() : List.of(first);
                names.forEach(name -> topics.consume(name, secondTypeArgument(type)));
            }
            return;
        }
        String scopeName = scope.toString();
        boolean isKafka = type.isEmpty()
            ? scopeName.contains(KAFKA_TEMPLATE_IDENTIFIER) || scopeName.contains(KAFKA_TEMPLATE_CLASS_IDENTIFIER)
            : PRODUCER_TYPE.matcher(type).find();
        if (!isKafka) {
            return;
        }
        ObjectCreationExpr producerRecord = producerRecord(first);
        if (producerRecord != null && !producerRecord.getArguments().isEmpty()) {
            topics.publish(producerRecord.getArgument(0), messageType(producerRecord.getArguments(), type));
        } else {
            topics.publish(first, messageType(call.getArguments(), type));
        }
    }

    private static ObjectCreationExpr producerRecord(Expression expression) {
        Expression value = expression;
        if (expression.isNameExpr()) {
            value = JavaValues.variable(expression, expression.asNameExpr().getNameAsString())
                .filter(VariableDeclarator.class::isInstance).flatMap(node -> ((VariableDeclarator) node).getInitializer())
                .orElse(expression);
        }
        return value.isObjectCreationExpr() && value.asObjectCreationExpr().getType().getNameAsString().equals("ProducerRecord")
            ? value.asObjectCreationExpr() : null;
    }

    /** The message is the last argument. If its type isn't declared in the file, the client's type can say it. */
    private static String messageType(List<Expression> arguments, String clientType) {
        return arguments.size() < 2 ? DEFAULT_MESSAGE_TYPE
            : JavaValues.type(arguments.getLast()).orElseGet(() -> secondTypeArgument(clientType));
    }

    private static String secondTypeArgument(String type) {
        TypeExpression expression = TypeExpression.parse(type);
        if (expression.arguments().size() != 2) {
            return DEFAULT_MESSAGE_TYPE;
        }
        String name = expression.arguments().getLast().name();
        return name.equals("?") ? DEFAULT_MESSAGE_TYPE : name;
    }

    /**
     * Creates a regex-based fallback parsing strategy for when AST parsing fails.
     * This is the Tier 2 (MEDIUM confidence) parsing strategy.
     *
     * <p>The fallback strategy uses regex patterns to extract:
     * <ul>
     *   <li>@KafkaListener annotations with topics</li>
     *   <li>@SendTo annotations</li>
     *   <li>KafkaTemplate.send() method calls</li>
     * </ul>
     *
     * @return fallback parsing strategy
     */
    private FallbackParsingStrategy<MessageFlow> createFallbackStrategy() {
        return (file, content) -> {
            List<MessageFlow> flows = new ArrayList<>();

            // Check if file contains Kafka patterns
            if (!content.contains("KafkaListener") && !content.contains("SendTo") &&
                !content.contains("KafkaTemplate")) {
                return flows;
            }

            // Extract class name and package using shared utility
            String className = RegexPatterns.extractClassName(content, file);
            String packageName = RegexPatterns.extractPackageName(content);
            String fullyQualifiedName = RegexPatterns.buildFullyQualifiedName(packageName, className);

            // Extract @KafkaListener flows (consumers) using pre-compiled pattern
            Matcher listenerMatcher = LISTENER_PATTERN.matcher(content);
            while (listenerMatcher.find()) {
                String topics = listenerMatcher.group(1);
                for (String topic : topics.split(",")) {
                    topic = topic.trim().replaceAll("\"", "");
                    if (!topic.isEmpty()) {
                        flows.add(new MessageFlow(null, fullyQualifiedName, topic,
                            DEFAULT_MESSAGE_TYPE, null, TECHNOLOGY));
                    }
                }
            }

            // Extract @SendTo flows (producers) using pre-compiled pattern
            Matcher sendToMatcher = SEND_TO_PATTERN.matcher(content);
            while (sendToMatcher.find()) {
                String topic = sendToMatcher.group(1);
                flows.add(new MessageFlow(fullyQualifiedName, null, topic,
                    DEFAULT_MESSAGE_TYPE, null, TECHNOLOGY));
            }

            // Extract KafkaTemplate.send() flows (producers) using pre-compiled pattern
            Matcher templateMatcher = TEMPLATE_PATTERN.matcher(content);
            while (templateMatcher.find()) {
                String topic = templateMatcher.group(1);
                flows.add(new MessageFlow(fullyQualifiedName, null, topic,
                    DEFAULT_MESSAGE_TYPE, null, TECHNOLOGY));
            }

            log.debug("Fallback parsing found {} message flows in {}", flows.size(), file.getFileName());
            return flows;
        };
    }
}
