package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.scanner.base.AbstractServiceScanner;
import com.docarchitect.core.util.Technologies;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Finds services written in Python, such as Django, FastAPI and Flask applications and Celery workers.
 */
public class PythonServiceScanner extends AbstractServiceScanner {

    private static final List<Marker> FRAMEWORKS = List.of(
        marker("=\\s*FastAPI\\s*\\(|return\\s+FastAPI\\s*\\(", Kind.SERVICE, "FastAPI"),
        marker("=\\s*Flask\\s*\\(", Kind.SERVICE, "Flask"),
        marker("=\\s*(Starlette|Litestar|Quart|Sanic)\\s*\\(", Kind.SERVICE, "Python"),
        marker("=\\s*faust\\.App\\s*\\(", Kind.SERVICE, "Faust"),
        marker("=\\s*Celery\\s*\\(", Kind.SERVICE, "Celery"));
    private static final List<Marker> DJANGO = List.of(marker("DJANGO_SETTINGS_MODULE", Kind.SERVICE, "Django"));

    @Override
    protected List<Marker> markers(Path file) {
        return file.endsWith("manage.py") ? DJANGO : FRAMEWORKS;
    }

    @Override
    public String getId() {
        return "python-services";
    }

    @Override
    public String getDisplayName() {
        return "Python Service Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PYTHON);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.py");
    }
}
