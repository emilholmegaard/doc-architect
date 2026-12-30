package com.docarchitect.core.scanner.impl.java;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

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
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;

/**
 * Scanner for RabbitMQ message flows in Java source files.
 *
 * <p>Uses JavaParser to extract RabbitMQ consumers (@RabbitListener) and producers
 * (RabbitTemplate.convertAndSend()).
 *
 * @see MessageFlow
 * @since 1.0.0
 */
public class RabbitMQScanner extends AbstractJavaParserScanner {

    private static final String SCANNER_ID = "rabbitmq-messaging";
    private static final String SCANNER_DISPLAY_NAME = "RabbitMQ Message Flow Scanner";
    private static final String FILE_PATTERN = "**/*.java";
    private static final int SCANNER_PRIORITY = 70;
    private static final String TECHNOLOGY = "rabbitmq";

    private static final String RABBIT_LISTENER_ANNOTATION = "RabbitListener";
    private static final String RABBIT_HANDLER_ANNOTATION = "RabbitHandler";
    private static final Set<String> SEND_METHODS = Set.of("convertAndSend", "send", "convertSendAndReceive");
    private static final java.util.regex.Pattern TEMPLATE_TYPE =
        java.util.regex.Pattern.compile("^(?:\\w+\\.)*(?:\\w*RabbitTemplate|AmqpTemplate|RabbitOperations|AmqpOperations)\\b");
    private static final java.util.regex.Pattern BEAN_TYPE = java.util.regex.Pattern.compile("\\w*Queue|\\w+Exchange");
    private static final String RABBIT_TEMPLATE_IDENTIFIER = "rabbitTemplate";
    private static final String RABBIT_TEMPLATE_CLASS_IDENTIFIER = "RabbitTemplate";

    private static final String QUEUES_PARAM_NAME = "queues";
    private static final String QUEUE_TO_DECLARE_PARAM = "queuesToDeclare";
    private static final String BINDINGS_PARAM_NAME = "bindings";
    private static final String DEFAULT_MESSAGE_TYPE = "Object";
    private static final String DEFAULT_QUEUE = "unknown-queue";


    // Regex patterns for fallback parsing (compiled once for performance)
    private static final java.util.regex.Pattern LISTENER_PATTERN =
        java.util.regex.Pattern.compile("@RabbitListener\\s*\\([^)]*queues\\s*=\\s*[{\"']([^}\"']+)[}\"']");

    private static final java.util.regex.Pattern TEMPLATE_PATTERN =
        java.util.regex.Pattern.compile("rabbitTemplate\\.(convertAndSend|send)\\s*\\(\\s*[\"']([^\"']+)[\"']");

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
            .and(ApplicabilityStrategies.hasRabbitMQ()
                .or(ApplicabilityStrategies.hasFileContaining("org.springframework.amqp", "@RabbitListener", "RabbitTemplate")));
    }

    /**
     * Pre-filter files to only scan those containing RabbitMQ-related imports or annotations.
     *
     * <p>This avoids attempting to parse files that don't contain RabbitMQ code,
     * reducing unnecessary WARN logs and improving performance.
     *
     * <p><b>Detection Strategy (ordered by likelihood):</b>
     * <ol>
     *   <li>Filename convention: *Listener.java, *Consumer.java, *Producer.java, *Config.java</li>
     *   <li>Spring AMQP package imports (loose pattern for wildcards): springframework + amqp</li>
     *   <li>RabbitMQ package imports: rabbitmq</li>
     *   <li>Direct RabbitMQ annotations: @RabbitListener, @EnableRabbit, etc.</li>
     *   <li>RabbitMQ classes: RabbitTemplate, Queue, Exchange, Binding</li>
     * </ol>
     *
     * @param file path to Java source file
     * @return true if file contains RabbitMQ patterns, false otherwise
     */
    @Override
    protected boolean shouldScanFile(Path file) {
        // Priority 1: Filename convention (fastest check, no I/O)
        String fileName = file.getFileName().toString();
        if (fileName.endsWith("Listener.java") ||
            fileName.endsWith("Consumer.java") ||
            fileName.endsWith("Producer.java") ||
            fileName.endsWith("MessageHandler.java") ||
            fileName.contains("RabbitMQ") ||
            fileName.contains("Rabbit") ||
            (fileName.contains("Config") && fileName.endsWith(".java"))) {
            log.debug("Including file by naming convention: {}", fileName);
            return true;
        }

        // Skip test files unless they contain RabbitMQ patterns
        String filePath = file.toString();
        boolean isTestFile = filePath.contains("/test/") || filePath.contains("\\test\\");

        try {
            String content = readFileContent(file);

            // Priority 2: Check for Spring AMQP package imports (loose pattern for wildcards)
            // Matches: org.springframework.amqp.* OR individual imports
            boolean hasSpringAmqpImport =
                (content.contains("springframework") && content.contains("amqp")) ||
                (content.contains("springframework") && content.contains("rabbit"));

            // Priority 3: Check for RabbitMQ package imports
            boolean hasRabbitMQImport =
                content.contains("rabbitmq") ||
                content.contains("com.rabbitmq");

            // Priority 4: Check for direct RabbitMQ annotations
            boolean hasRabbitMQAnnotations =
                content.contains("@RabbitListener") ||
                content.contains("@RabbitHandler") ||
                content.contains("@EnableRabbit") ||
                content.contains("@Queue") ||
                content.contains("@Exchange") ||
                content.contains("@QueueBinding");

            // Priority 5: Check for RabbitMQ classes (catches usage even without annotations)
            boolean hasRabbitMQClasses =
                content.contains("RabbitTemplate") ||
                (content.contains("Queue") && content.contains("amqp")) ||
                (content.contains("Exchange") && content.contains("amqp")) ||
                (content.contains("Binding") && content.contains("amqp")) ||
                content.contains("SimpleMessageListenerContainer") ||
                content.contains("RabbitAdmin");

            boolean hasRabbitMQPatterns = hasSpringAmqpImport || hasRabbitMQImport ||
                                         hasRabbitMQAnnotations || hasRabbitMQClasses;

            if (hasRabbitMQPatterns) {
                log.debug("Including file with RabbitMQ patterns: {} (amqpImport={}, rabbitImport={}, annotations={}, classes={})",
                    fileName, hasSpringAmqpImport, hasRabbitMQImport, hasRabbitMQAnnotations, hasRabbitMQClasses);
            } else {
                log.debug("Skipping file without RabbitMQ patterns: {}", fileName);
            }

            // For test files, require RabbitMQ patterns
            // For non-test files, allow if they have RabbitMQ patterns
            if (isTestFile) {
                return hasRabbitMQPatterns;
            }

            return hasRabbitMQPatterns;
        } catch (IOException e) {
            log.debug("Failed to read file for pre-filtering: {}", file);
            return false;
        }
    }

    @Override
    public ScanResult scan(ScanContext context) {
        log.info("Scanning RabbitMQ message flows in: {}", context.rootPath());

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
        Map<String, Set<String>> bindings = new HashMap<>();

        for (Path javaFile : javaFiles) {
            if (!shouldScanFile(javaFile)) {
                skippedCount++;
                continue;
            }

            statsBuilder.incrementFilesScanned();

            // Use three-tier parsing with fallback
            FileParseResult<MessageFlow> result = parseWithFallback(
                javaFile,
                cu -> extractMessageFlowsFromAST(cu, javaFile, values, bindings),
                createFallbackStrategy(),
                statsBuilder
            );

            if (result.isSuccess()) {
                messageFlows.addAll(foundIn(context, javaFile, result.getData()));
            }
        }
        addExchanges(messageFlows, bindings);

        ScanStatistics statistics = statsBuilder.build();
        log.info("Found {} RabbitMQ message flows (success rate: {:.1f}%, overall parse rate: {:.1f}%, skipped {} files)",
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
     * @param values resolver for the names of queues and exchanges
     * @param bindings gets the exchanges of each queue that is bound in the file
     * @return list of discovered message flows
     */
    private List<MessageFlow> extractMessageFlowsFromAST(
        CompilationUnit cu, Path file, JavaValues values, Map<String, Set<String>> bindings
    ) {
        List<MessageFlow> messageFlows = new ArrayList<>();
        cu.findAll(ClassOrInterfaceDeclaration.class).forEach(classDecl -> {
            String className = classDecl.getFullyQualifiedName().orElse(classDecl.getNameAsString());
            classDecl.getAnnotationByName(RABBIT_LISTENER_ANNOTATION).ifPresent(listener -> classDecl.getMethods().stream()
                .filter(method -> method.isAnnotationPresent(RABBIT_HANDLER_ANNOTATION))
                .forEach(method -> addListener(listener, method, className, file, values, bindings, messageFlows)));
            classDecl.getMethods().forEach(method -> method.getAnnotationByName(RABBIT_LISTENER_ANNOTATION)
                .ifPresent(listener -> addListener(listener, method, className, file, values, bindings, messageFlows)));
            classDecl.findAll(MethodCallExpr.class,
                    call -> call.findAncestor(ClassOrInterfaceDeclaration.class).filter(classDecl::equals).isPresent())
                .forEach(call -> {
                    addTemplateCall(call, className, file, values, messageFlows);
                    addBinding(call, classDecl, file, values, bindings);
                });
        });
        return messageFlows;
    }

    private static void addListener(
        AnnotationExpr listener, MethodDeclaration method, String className, Path file, JavaValues values,
        Map<String, Set<String>> bindings, List<MessageFlow> messageFlows
    ) {
        String messageType = method.getParameters().stream().filter(parameter -> !parameter.isAnnotationPresent("Header")).findFirst()
            .map(parameter -> parameter.getType().asString()).orElse(DEFAULT_MESSAGE_TYPE);
        Set<String> queues = new LinkedHashSet<>();
        JavaValues.member(listener, QUEUES_PARAM_NAME, QUEUE_TO_DECLARE_PARAM, "value")
            .ifPresent(names -> elements(names).forEach(name -> queues.add(queueName(name, file, values))));
        JavaValues.member(listener, BINDINGS_PARAM_NAME).ifPresent(all -> elements(all).stream()
            .filter(Expression::isAnnotationExpr).map(Expression::asAnnotationExpr).forEach(binding -> {
                Optional<String> exchange = JavaValues.member(binding, "exchange").map(name -> queueName(name, file, values));
                String queue = JavaValues.member(binding, "value").map(name -> queueName(name, file, values))
                    .filter(name -> !name.isEmpty()).or(() -> exchange).orElse(DEFAULT_QUEUE);
                exchange.ifPresent(name -> bindings.computeIfAbsent(queue, key -> new TreeSet<>()).add(name));
                queues.add(queue);
            }));
        queues.forEach(queue -> messageFlows.add(new MessageFlow(null, className, queue, messageType, null, TECHNOLOGY)));
    }

    private static List<Expression> elements(Expression expression) {
        return expression.isArrayInitializerExpr() ? expression.asArrayInitializerExpr().getValues() : List.of(expression);
    }

    /** Returns the name in {@code "orders"}, {@code @Queue("orders")} or {@code @Exchange(name = "orders")}. */
    private static String queueName(Expression expression, Path file, JavaValues values) {
        return expression.isAnnotationExpr()
            ? JavaValues.member(expression.asAnnotationExpr(), "value", "name").map(name -> values.text(name, file)).orElse("")
            : values.text(expression, file);
    }

    private static void addTemplateCall(
        MethodCallExpr call, String className, Path file, JavaValues values, List<MessageFlow> messageFlows
    ) {
        if (!SEND_METHODS.contains(call.getNameAsString()) || call.getScope().isEmpty() || call.getArguments().isEmpty()) {
            return;
        }
        String type = JavaValues.type(call.getScope().get()).orElse("");
        String scope = call.getScope().get().toString();
        if (type.isEmpty() ? !scope.contains(RABBIT_TEMPLATE_IDENTIFIER) && !scope.contains(RABBIT_TEMPLATE_CLASS_IDENTIFIER)
            : !TEMPLATE_TYPE.matcher(type).find()) {
            return;
        }
        List<Expression> arguments = call.getArguments();
        String target = values.text(arguments.getFirst(), file);
        if (target.isEmpty() && arguments.size() > 2) {
            target = values.text(arguments.get(1), file); // The default exchange delivers to the queue with this name
        }
        // The message comes after the routing key: (key, message) or (exchange, key, message, ...)
        String messageType = arguments.size() < 2 ? DEFAULT_MESSAGE_TYPE
            : JavaValues.type(arguments.get(Math.min(2, arguments.size() - 1))).orElse(DEFAULT_MESSAGE_TYPE);
        messageFlows.add(new MessageFlow(className, null, target, messageType, null, TECHNOLOGY));
    }

    /** Reads {@code BindingBuilder.bind(queue).to(exchange)}, where both are beans of the same class. */
    private static void addBinding(
        MethodCallExpr call, ClassOrInterfaceDeclaration type, Path file, JavaValues values, Map<String, Set<String>> bindings
    ) {
        if (!call.getNameAsString().equals("to") || call.getArguments().size() != 1
            || !(call.getScope().orElse(null) instanceof MethodCallExpr bind) || !bind.getNameAsString().equals("bind")
            || bind.getArguments().size() != 1) {
            return;
        }
        Optional<String> queue = beanName(bind.getArgument(0), type, file, values);
        Optional<String> exchange = beanName(call.getArgument(0), type, file, values);
        if (queue.isPresent() && exchange.isPresent()) {
            bindings.computeIfAbsent(queue.get(), key -> new TreeSet<>()).add(exchange.get());
        }
    }

    /** Finds {@code new Queue("name")} or {@code QueueBuilder.durable("name")} in the method that creates a bean. */
    private static Optional<String> beanName(Expression bean, ClassOrInterfaceDeclaration type, Path file, JavaValues values) {
        String name = bean.isMethodCallExpr() ? bean.asMethodCallExpr().getNameAsString() : bean.toString();
        Optional<MethodDeclaration> factory = type.getMethodsByName(name).stream().findFirst()
            .or(() -> soleFactory(bean, type));
        return factory.flatMap(method -> method.findFirst(ObjectCreationExpr.class,
                creation -> BEAN_TYPE.matcher(creation.getType().getNameAsString()).matches() && !creation.getArguments().isEmpty())
                .map(creation -> creation.getArgument(0))
                .or(() -> method.findFirst(MethodCallExpr.class, builder -> !builder.getArguments().isEmpty()
                    && builder.getScope().filter(scope -> scope.toString().matches("QueueBuilder|ExchangeBuilder")).isPresent())
                    .map(builder -> builder.getArgument(0))))
            .map(argument -> values.text(argument, file));
    }

    /** Spring also injects a bean by its type if there is only one. */
    private static Optional<MethodDeclaration> soleFactory(Expression bean, ClassOrInterfaceDeclaration type) {
        Optional<String> beanType = JavaValues.type(bean);
        List<MethodDeclaration> candidates = type.getMethods().stream()
            .filter(method -> beanType.filter(method.getType().asString()::equals).isPresent()).toList();
        return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
    }

    /**
     * Connects listeners to the exchanges of their queues, because publishers only name the exchange. The queue is
     * left out unless someone publishes to it directly.
     */
    private static void addExchanges(List<MessageFlow> messageFlows, Map<String, Set<String>> bindings) {
        Set<String> targets = messageFlows.stream().filter(flow -> flow.publisherComponentId() != null)
            .map(MessageFlow::topic).collect(Collectors.toSet());
        List<MessageFlow> exchanges = new ArrayList<>();
        messageFlows.removeIf(flow -> {
            Set<String> names = flow.subscriberComponentId() == null ? Set.of() : bindings.getOrDefault(flow.topic(), Set.of());
            names.forEach(name -> exchanges.add(new MessageFlow(null, flow.subscriberComponentId(), name, flow.messageType(),
                flow.schema(), flow.broker(), null, flow.subscribedIn())));
            return !names.isEmpty() && !targets.contains(flow.topic());
        });
        messageFlows.addAll(exchanges);
    }

    /**
     * Creates a regex-based fallback parsing strategy for when AST parsing fails.
     * This is the Tier 2 (MEDIUM confidence) parsing strategy.
     *
     * <p>The fallback strategy uses regex patterns to extract:
     * <ul>
     *   <li>@RabbitListener annotations with queues</li>
     *   <li>RabbitTemplate.convertAndSend() and RabbitTemplate.send() method calls</li>
     * </ul>
     *
     * @return fallback parsing strategy
     */
    private FallbackParsingStrategy<MessageFlow> createFallbackStrategy() {
        return (file, content) -> {
            List<MessageFlow> flows = new ArrayList<>();

            // Check if file contains RabbitMQ patterns
            if (!content.contains("RabbitListener") && !content.contains("RabbitTemplate")) {
                return flows;
            }

            // Extract class name and package using shared utility
            String className = RegexPatterns.extractClassName(content, file);
            String packageName = RegexPatterns.extractPackageName(content);
            String fullyQualifiedName = RegexPatterns.buildFullyQualifiedName(packageName, className);

            // Extract @RabbitListener flows (consumers) using pre-compiled pattern
            java.util.regex.Matcher listenerMatcher = LISTENER_PATTERN.matcher(content);
            while (listenerMatcher.find()) {
                String queues = listenerMatcher.group(1);
                for (String queue : queues.split(",")) {
                    queue = queue.trim().replaceAll("\"", "");
                    if (!queue.isEmpty()) {
                        flows.add(new MessageFlow(null, fullyQualifiedName, queue,
                            DEFAULT_MESSAGE_TYPE, null, TECHNOLOGY));
                    }
                }
            }

            // Extract RabbitTemplate flows (producers) using pre-compiled pattern
            java.util.regex.Matcher templateMatcher = TEMPLATE_PATTERN.matcher(content);
            while (templateMatcher.find()) {
                String queue = templateMatcher.group(2); // Group 2 is the queue name
                flows.add(new MessageFlow(fullyQualifiedName, null, queue,
                    DEFAULT_MESSAGE_TYPE, null, TECHNOLOGY));
            }

            log.debug("Fallback parsing found {} message flows in {}", flows.size(), file.getFileName());
            return flows;
        };
    }
}
