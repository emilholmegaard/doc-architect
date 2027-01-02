package com.docarchitect.core.export;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.Deployment;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.Relationship;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * Reads and writes an {@link ArchitectureModel} as JSON.
 *
 * <p>The output is sorted, so scanning unchanged code gives an identical file that can be kept in
 * version control and used as a baseline. Scan quality data describes a scan and not the
 * architecture, so it is left out.
 */
public final class ModelJson {

    private static final ObjectMapper MAPPER = JsonMapper.builder()
        .enable(SerializationFeature.INDENT_OUTPUT)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .serializationInclusion(JsonInclude.Include.NON_NULL)
        .build();

    private ModelJson() {
        // Utility class
    }

    /**
     * Serializes a model to formatted JSON.
     *
     * @param model the model
     * @return JSON document ending with a newline
     */
    public static String write(ArchitectureModel model) {
        ArchitectureModel sorted = new ArchitectureModel(
            model.projectName(),
            model.projectVersion(),
            model.repositories(),
            sort(model.components(), Component::id),
            sort(model.dependencies(), Dependency::toString),
            sort(model.relationships(), Relationship::toString),
            sort(model.apiEndpoints(), ApiEndpoint::toString),
            sort(model.messageFlows(), MessageFlow::toString),
            sort(model.dataEntities(), entity -> entity.componentId() + ":" + entity.name()),
            sort(model.apiSchemas(), schema -> schema.sourceFile() + "#" + schema.name()),
            new Deployment(sort(model.deployment().containers(), Component::id),
                sort(model.deployment().relationships(), Relationship::toString)),
            null,
            null
        );
        try {
            return MAPPER.writeValueAsString(sorted) + "\n";
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize architecture model", e);
        }
    }

    /**
     * Reads a model written by {@link #write(ArchitectureModel)}.
     *
     * @param file JSON file
     * @return the model
     * @throws IOException if the file can't be read or isn't an architecture model
     */
    public static ArchitectureModel read(Path file) throws IOException {
        return MAPPER.readValue(file.toFile(), ArchitectureModel.class);
    }

    private static <T> List<T> sort(List<T> items, Function<T, String> key) {
        return items.stream().sorted(Comparator.comparing(key)).toList();
    }
}
