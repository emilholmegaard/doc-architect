package com.docarchitect.core.util;

import com.docarchitect.core.model.Relationship;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Leaves out the second half of relationships between tables that code describes from both sides.
 *
 * <p>An order has a key to its user, and the user class has a list of orders. The list isn't another reference in the database.</p>
 */
public final class InverseRelationships {

    private InverseRelationships() {
        // Utility class
    }

    /**
     * Removes relationships that only repeat another one.
     *
     * @param relationships relationships of a project
     * @param mayRepeat tells whether a relationship can be the other side of a key, such as a list of children
     * @return the relationships without those that repeat a key between the same two tables
     */
    public static List<Relationship> remove(List<Relationship> relationships, Predicate<Relationship> mayRepeat) {
        Set<List<String>> keys = new HashSet<>();
        relationships.stream().filter(mayRepeat.negate()).forEach(key -> keys.add(List.of(key.sourceId(), key.targetId())));
        return relationships.stream().filter(link -> !mayRepeat.test(link)
            || !keys.contains(List.of(link.sourceId(), link.targetId())) && !keys.contains(List.of(link.targetId(), link.sourceId())))
            .toList();
    }
}
