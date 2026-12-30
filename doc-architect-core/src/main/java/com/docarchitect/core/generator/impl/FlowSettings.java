package com.docarchitect.core.generator.impl;

import com.docarchitect.core.generator.GeneratorConfig;
import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.MessageFlow;

import java.util.List;
import java.util.Map;

/**
 * Settings for how REST events and CRUD resources are shown.
 *
 * @param showExternal whether to show flows from unknown callers
 * @param externalName name of a caller that the path says nothing about
 * @param nameFromPath whether to name callers after the path
 * @param showEvents whether to show REST events
 * @param eventStyle line style of REST events
 * @param includeHttpMethod whether to show the HTTP methods of REST events and CRUD resources
 * @param showCrud whether to show CRUD resources
 * @param crudStyle line style of CRUD resources
 * @param showSelfLoops whether to show CRUD resources that a component is only known to serve itself
 */
record FlowSettings(
    boolean showExternal, String externalName, boolean nameFromPath, boolean showEvents, LineStyle eventStyle,
    boolean includeHttpMethod, boolean showCrud, LineStyle crudStyle, boolean showSelfLoops
) {

    /** Line styles. Mermaid draws dashed and dotted lines the same way. */
    enum LineStyle {
        SOLID("-->", "Solid"), DASHED("-.->", "Dashed"), DOTTED("-.->", "Dashed"), THICK("==>", "Thick");

        private final String arrow;
        private final String label;

        LineStyle(String arrow, String label) {
            this.arrow = arrow;
            this.label = label;
        }

        String arrow() {
            return arrow;
        }

        String label() {
            return label;
        }

        private static LineStyle from(Object name, LineStyle defaultStyle) {
            for (LineStyle style : values()) {
                if (style.name().equalsIgnoreCase(String.valueOf(name))) {
                    return style;
                }
            }
            return defaultStyle;
        }
    }

    /**
     * Reads the settings {@code externalNodes}, {@code restEventFlows} and {@code crudPatterns}.
     */
    static FlowSettings from(GeneratorConfig config) {
        Map<?, ?> external = section(config, "externalNodes");
        Map<?, ?> events = section(config, "restEventFlows");
        Map<?, ?> crud = section(config, "crudPatterns");
        Object name = external.get("defaultName");
        return new FlowSettings(
            isOn(external, "enabled"), name != null ? name.toString() : RestFlows.UNKNOWN_CALLER, isOn(external, "nameFromPath"),
            isOn(events, "enabled"), LineStyle.from(events.get("style"), LineStyle.DASHED), isOn(events, "includeHttpMethod"),
            isOn(crud, "enabled"), LineStyle.from(crud.get("style"), LineStyle.DOTTED), isOn(crud, "showSelfLoops"));
    }

    private static Map<?, ?> section(GeneratorConfig config, String name) {
        Object section = config.getSetting(name);
        return section instanceof Map<?, ?> map ? map : Map.of();
    }

    private static boolean isOn(Map<?, ?> section, String name) {
        return !Boolean.FALSE.equals(section.get(name));
    }

    /**
     * Returns the flows to show.
     */
    List<MessageFlow> select(List<MessageFlow> flows) {
        return flows.stream().filter(this::isShown).toList();
    }

    private boolean isShown(MessageFlow flow) {
        if (RestFlows.isRest(flow) && flow.publisherComponentId() == null && !showExternal) {
            return false;
        }
        if (RestFlows.isCrud(flow)) {
            boolean isSelfLoop = flow.publisherComponentId() != null
                && flow.publisherComponentId().equals(flow.subscriberComponentId());
            return showCrud && (showSelfLoops || !isSelfLoop);
        }
        return showEvents || !RestFlows.isRestEvent(flow);
    }

    String callerName(MessageFlow flow) {
        String name = nameFromPath ? RestFlows.externalCallerName(flow) : RestFlows.UNKNOWN_CALLER;
        return name.equals(RestFlows.UNKNOWN_CALLER) ? externalName : name;
    }

    /**
     * Returns the text of a flow, for example "REST event: POST /webhooks/stripe".
     */
    String label(ArchitectureModel model, MessageFlow flow) {
        String methods = !includeHttpMethod ? "" : String.join(", ", RestFlows.endpoints(model, flow).stream()
            .map(ApiEndpoint::method).filter(method -> method != null).distinct().sorted().toList());
        return (RestFlows.isCrud(flow) ? "CRUD: " : "REST event: ") + (methods.isEmpty() ? "" : methods + " ") + flow.topic();
    }

    /**
     * Explains the lines in a diagram that shows REST flows.
     */
    String legend() {
        String rest = eventStyle.label().equals(crudStyle.label())
            ? eventStyle.label() + " lines are HTTP calls. "
            : eventStyle.label() + " lines are REST events. " + crudStyle.label() + " lines are CRUD resources. ";
        return "Solid lines are asynchronous messages. " + rest + "Grey nodes are external systems.";
    }
}
