package com.docarchitect.core.scanner.base;

import com.docarchitect.core.scanner.DeploymentFacts.Evidence;
import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.scanner.Scanner;
import com.docarchitect.core.scanner.ScannerTestBase;
import com.docarchitect.core.scanner.impl.dotnet.DotNetServiceScanner;
import com.docarchitect.core.scanner.impl.go.GoServiceScanner;
import com.docarchitect.core.scanner.impl.java.JavaServiceScanner;
import com.docarchitect.core.scanner.impl.javascript.JavaScriptServiceScanner;
import com.docarchitect.core.scanner.impl.php.PhpServiceScanner;
import com.docarchitect.core.scanner.impl.python.PythonServiceScanner;
import com.docarchitect.core.scanner.impl.ruby.RubyServiceScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Checks that the scanners of all technologies report services in the same form.
 */
class ServiceScannersTest extends ScannerTestBase {

    static Stream<Arguments> services() {
        return Stream.of(
            arguments(new JavaServiceScanner(), "a/App.java", "@SpringBootApplication class App {}", "Spring Boot"),
            arguments(new JavaServiceScanner(), "a/App.java", "void run() { Micronaut.run(App.class); }", "Micronaut"),
            arguments(new PythonServiceScanner(), "a/app.py", "app = FastAPI()", "FastAPI"),
            arguments(new PythonServiceScanner(), "a/manage.py", "environ.setdefault('DJANGO_SETTINGS_MODULE', 'a')", "Django"),
            arguments(new DotNetServiceScanner(), "a/A.csproj", "<Project Sdk=\"Microsoft.NET.Sdk.Web\"/>", "ASP.NET Core"),
            arguments(new JavaScriptServiceScanner(), "a/package.json",
                "{\"scripts\": {\"start\": \"node .\"}, \"dependencies\": {\"express\": \"5\"}}", "Express"),
            arguments(new PhpServiceScanner(), "a/artisan", "#!/usr/bin/env php artisan", "Laravel"),
            arguments(new PhpServiceScanner(), "a/bin/console", "use App\\Kernel;", "Symfony"),
            arguments(new RubyServiceScanner(), "a/config.ru", "run Rails.application", "Ruby on Rails"));
    }

    @ParameterizedTest
    @MethodSource("services")
    void scan_withService_reportsFramework(Scanner scanner, String file, String content, String technology) throws IOException {
        createFile(file, content);

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(scanner.scan(context).deployment().evidence()).contains(new Evidence(file, Kind.SERVICE, technology));
    }

    @Test
    void scan_withGoProgram_reportsProgramAndServer() throws IOException {
        createFile("a/main.go", "package main\n\nfunc main() {\n\thttp.ListenAndServe(\":80\", nil)\n}\n");

        assertThat(new GoServiceScanner().scan(context).deployment().evidence())
            .containsExactly(new Evidence("a/main.go", Kind.PROGRAM, "Go"), new Evidence("a/main.go", Kind.SERVER, null));
    }

    static Stream<Arguments> others() {
        return Stream.of(
            arguments(new DotNetServiceScanner(), "a/A.csproj",
                "<Project Sdk=\"Microsoft.NET.Sdk.Web\"><PackageReference Include=\"Microsoft.NET.Test.Sdk\"/></Project>"),
            arguments(new JavaScriptServiceScanner(), "a/package.json",
                "{\"scripts\": {\"dev\": \"vite\"}, \"exports\": {}, \"dependencies\": {\"react-dom\": \"19\"}, \"devDependencies\": {\"vite\": \"7\"}}"),
            arguments(new JavaScriptServiceScanner(), "a/package.json",
                "{\"scripts\": {\"dev\": \"email dev\"}, \"dependencies\": {\"react-dom\": \"19\"}}"),
            arguments(new JavaScriptServiceScanner(), "a/package.json", "{"),
            arguments(new JavaServiceScanner(), "a/Util.java", "class Util {}"));
    }

    @ParameterizedTest
    @MethodSource("others")
    void scan_withTestsAndLibraries_reportsNothing(Scanner scanner, String file, String content) throws IOException {
        createFile(file, content);

        assertThat(scanner.scan(context).deployment().isEmpty()).isTrue();
    }

    @Test
    void scan_withPages_reportsUserInterface() throws IOException {
        createFile("a/A.csproj", "<Project Sdk=\"Microsoft.NET.Sdk.Web\"/>");
        createFile("a/Pages/Home.razor", "<h1>Home</h1>");

        assertThat(new DotNetServiceScanner().scan(context).deployment().evidence())
            .contains(new Evidence("a/Pages/Home.razor", Kind.USER_INTERFACE, null));
    }
}
