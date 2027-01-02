package com.docarchitect.core.scanner.impl.rust;

import com.docarchitect.core.scanner.base.AbstractServiceScanner;
import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.util.Technologies;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Finds Rust programs and the ones that listen for requests.
 */
public class RustServiceScanner extends AbstractServiceScanner {

    private static final Marker SERVER = marker("HttpServer::new|axum::serve|tonic::transport::Server|Server::builder\\(\\)|warp::serve"
        + "|rocket::build|#\\[launch]|TcpListener::bind|axum_server::", Kind.SERVER, null);
    private static final Marker PROGRAM = marker("^\\s*(pub\\s+)?(async\\s+)?fn\\s+main\\s*\\(", Kind.PROGRAM, "Rust");

    @Override
    protected List<Marker> markers(Path file) {
        // Build scripts and examples have a main function too
        String path = file.toString().replace('\\', '/');
        return path.endsWith("/src/main.rs") || path.contains("/src/bin/") ? List.of(PROGRAM, SERVER)
            : path.contains("/src/") ? List.of(SERVER) : List.of();
    }

    @Override
    public String getId() {
        return "rust-services";
    }

    @Override
    public String getDisplayName() {
        return "Rust Service Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.RUST);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.rs");
    }
}
