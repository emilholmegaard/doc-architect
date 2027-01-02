package com.docarchitect.core.scanner.base;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Knows the path before each route of a file.
 *
 * <p>Web frameworks let code give several routes a common start: {@code v1 := router.Group("/v1")} in Go or
 * {@code var v1 = app.MapGroup("/v1")} in C#. The same variable name can have another path in another function,
 * and groups can be in groups, so the path depends on the variable and on the position in the file.
 */
public final class RouteGroups {

    /** Stands for all variables that aren't a group, for example in a function whose routes all have the same start. */
    public static final String ANY = "*";

    private record Group(String variable, String parent, String path, int position, int from, int to) {
    }

    private final List<Group> groups = new ArrayList<>();

    /**
     * Adds a group.
     *
     * @param variable variable that routes of the group are added to
     * @param parent variable that the group is created from; null if the path is complete
     * @param path path of the group
     * @param position position where the group is created
     * @param from first position where the variable means this group; after {@code position} if there is a parent
     * @param to position where the variable stops to mean this group
     */
    public void add(String variable, String parent, String path, int position, int from, int to) {
        if (parent != null && from <= position) {
            throw new IllegalArgumentException("A group starts after the position where it is created");
        }
        groups.add(new Group(variable, parent, path, position, from, to));
    }

    /**
     * Returns the path before the routes that are added to a variable.
     *
     * @param variable variable name
     * @param position position of the route
     * @return path, or empty text if the variable isn't a group
     */
    public String prefix(String variable, int position) {
        return groups.stream()
            .filter(group -> group.variable().equals(variable) && group.from() <= position && position < group.to())
            .max(Comparator.comparingInt(Group::from))
            .map(group -> group.parent() == null ? group.path()
                : join(prefix(group.parent(), group.position()), group.path()))
            .orElseGet(() -> variable.equals(ANY) ? "" : prefix(ANY, position));
    }

    /**
     * Joins two parts of a path with one slash.
     *
     * @param start first part; can be empty
     * @param end second part; can be empty
     * @return the path
     */
    public static String join(String start, String end) {
        if (end.isEmpty()) {
            return start;
        }
        String first = start.endsWith("/") ? start.substring(0, start.length() - 1) : start;
        return first + (end.startsWith("/") ? end : "/" + end);
    }
}
