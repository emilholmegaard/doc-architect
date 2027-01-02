package com.docarchitect.core.generator.impl;

import com.docarchitect.core.model.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Groups the parts of a large service by directory, so that a diagram shows its structure instead of single classes.
 *
 * <p>The largest directory is split until the diagram is full. Directories with few parts stay in the one above.</p>
 */
final class PartGroups {

    /** Directories with less than this share of all parts aren't shown on their own. */
    private static final int MIN_SHARE = 200;

    private PartGroups() {
        // Utility class
    }

    /**
     * Groups parts by their directories.
     *
     * @param parts parts with directories
     * @param maxGroups most groups to create
     * @return parts by directory, in alphabetical order
     */
    static Map<String, List<Component>> byDirectory(List<Component> parts, int maxGroups) {
        int minSize = Math.max(2, parts.size() / MIN_SHARE);
        Map<String, List<Component>> groups = new TreeMap<>(Map.of("", parts));
        Set<String> finished = new HashSet<>();
        while (true) {
            String largest = groups.keySet().stream().filter(name -> !finished.contains(name))
                .max(Comparator.comparingInt((String name) -> groups.get(name).size()).thenComparing(Comparator.reverseOrder()))
                .orElse(null);
            if (largest == null) {
                return groups;
            }
            finished.add(largest);
            Map<String, List<Component>> split = split(largest, groups.get(largest), minSize);
            if (groups.size() - 1 + split.size() <= maxGroups) {
                groups.remove(largest);
                groups.putAll(split);
            }
        }
    }

    private static Map<String, List<Component>> split(String directory, List<Component> parts, int minSize) {
        Map<String, List<Component>> split = parts.stream()
            .collect(Collectors.groupingBy(part -> child(directory, part.repository()), TreeMap::new, Collectors.toList()));
        List<Component> rest = new ArrayList<>(split.getOrDefault(directory, List.of()));
        split.remove(directory);
        if (split.size() > 1 || !rest.isEmpty()) {
            List.copyOf(split.keySet()).stream().filter(name -> split.get(name).size() < minSize)
                .forEach(name -> rest.addAll(split.remove(name)));
        }
        if (!rest.isEmpty()) {
            split.put(directory, rest);
        }
        return split;
    }

    /** Returns the directory directly below another one that leads to a path, or the directory itself. */
    private static String child(String directory, String path) {
        String normal = path.replace('\\', '/');
        int start = directory.isEmpty() ? 0 : directory.length() + 1;
        if (normal.length() <= start || normal.equals(".")) {
            return directory;
        }
        int end = normal.indexOf('/', start);
        return end < 0 ? normal : normal.substring(0, end);
    }
}
