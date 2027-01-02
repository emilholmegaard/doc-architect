package com.docarchitect.core.scanner.impl.deployment;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Knows which settings the code of a service reads.
 *
 * <p>Services often get the same settings, but only use some of them. The code of a service is in the directory with its
 * name, such as {@code src/orders} for the workload "orders".</p>
 */
final class ServiceCode {

    private static final Pattern SOURCE = Pattern.compile(
        ".*\\.(java|kt|scala|py|go|js|mjs|ts|cs|php|rb|rs|ex|exs|properties|xml|sh|conf)|.*/(application|bootstrap)[\\w.-]*\\.ya?ml|.*/Dockerfile");
    private static final Pattern TEST = Pattern.compile("(^|.*/)(tests?|testing|node_modules|vendor)/.*");
    /** Settings that a framework reads by itself. */
    private static final Pattern FRAMEWORK_SETTING = Pattern.compile("SPRING_\\w+|QUARKUS_\\w+|MICRONAUT_\\w+|ConnectionStrings__\\w+");

    private final ScanContext context;
    /** Source files by their path in the project, with "/" before it. */
    private Map<String, Path> files;
    private final Map<String, List<String>> sources = new HashMap<>();

    /**
     * Prepares to look for code.
     *
     * @param context project to look in
     */
    ServiceCode(ScanContext context) {
        this.context = context;
    }

    /**
     * Checks if a service reads a setting.
     *
     * @param service name of the service
     * @param setting name of an environment variable
     * @return true if its code has the name, or if a framework reads it; false if its code isn't in this project
     */
    boolean uses(String service, String setting) {
        List<String> code = sources.computeIfAbsent(name(service), this::read);
        if (code.isEmpty()) {
            return false;
        }
        Pattern use = Pattern.compile("(?<!\\w)(?:" + Pattern.quote(setting) + "|" + Pattern.quote(setting.replace("__", ":")) + ")(?!\\w)");
        return FRAMEWORK_SETTING.matcher(setting).matches() || code.stream().anyMatch(source -> use.matcher(source).find());
    }

    private List<String> read(String service) {
        if (files == null) {
            files = new HashMap<>();
            context.findFiles("**/*").forEach(file -> {
                String path = "/" + AbstractPackageDependencyScanner.relativePath(context, file);
                if (SOURCE.matcher(path).matches() && !TEST.matcher(path).matches()) {
                    files.put(path, file);
                }
            });
        }
        return files.entrySet().stream().filter(file -> isIn(file.getKey(), service)).map(file -> {
            try {
                return Files.readString(file.getValue());
            } catch (IOException e) {
                return ""; // Another encoding
            }
        }).toList();
    }

    private static boolean isIn(String path, String service) {
        String[] parts = path.split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            if (name(parts[i]).equals(service)) {
                return true;
            }
        }
        return false;
    }

    private static String name(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[-_.]", "");
    }
}
