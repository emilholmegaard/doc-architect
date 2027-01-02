package com.docarchitect.core.scanner.impl.ruby;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScanStatistics;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Scanner for Rails routes defined in config/routes.rb files.
 *
 * <p>Supported are {@code resources} and {@code resource} with their options, routes in them and around them
 * ({@code member}, {@code collection}, {@code on:}), {@code namespace}, {@code scope}, {@code concern}, {@code root},
 * {@code match}, and single routes such as {@code get}. Routes that only exist in tests are left out, and so are those that a
 * library adds, such as {@code devise_for} and {@code mount}.</p>
 *
 * <pre>{@code
 * resources :users, only: %i[index show] do
 *   post :invite, on: :member
 * end
 * # => GET  /users            -> users#index
 * # => GET  /users/:id        -> users#show
 * # => POST /users/:id/invite -> users#invite
 * }</pre>
 *
 * @see RailsRoutes
 * @see ApiEndpoint
 * @since 1.0.0
 */
public class RailsRouteScanner extends AbstractScanner {

    private static final List<String> ROUTE_FILES = List.of("**/routes.rb", "**/routes/*.rb");

    @Override
    public String getId() {
        return "rails-route";
    }

    @Override
    public String getDisplayName() {
        return "Rails Route Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.RUBY);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.copyOf(ROUTE_FILES);
    }

    @Override
    public int getPriority() {
        return 50;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, ROUTE_FILES.toArray(String[]::new));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        List<Path> files = ROUTE_FILES.stream().flatMap(context::findFiles).distinct().sorted().toList();
        if (files.isEmpty()) {
            return emptyResult();
        }
        List<ApiEndpoint> endpoints = new ArrayList<>();
        ScanStatistics.Builder statistics = new ScanStatistics.Builder();
        statistics.filesDiscovered(files.size());
        for (Path file : files) {
            statistics.incrementFilesScanned();
            try {
                String component = file.getParent() == null || file.getParent().getFileName() == null ? "routes"
                    : file.getParent().getFileName().toString();
                RailsRoutes.read(readFileContent(file)).forEach(route -> endpoints.add(new ApiEndpoint(component, ApiType.REST, route.path(),
                    route.method(), route.action(), null, null, null)));
            } catch (IOException e) {
                log.warn("Failed to read Rails routes: {} - {}", file, e.getMessage());
            }
        }
        log.info("Found {} Rails routes in {} files", endpoints.size(), files.size());
        return buildSuccessResult(List.of(), List.of(), endpoints, List.of(), List.of(), List.of(), List.of(), statistics.build());
    }
}
