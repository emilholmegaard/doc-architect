package com.docarchitect.core.scanner.impl;

import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.Scanner;
import com.docarchitect.core.scanner.ScannerTestBase;
import com.docarchitect.core.scanner.impl.dotnet.DotNetNamespaceDependencyScanner;
import com.docarchitect.core.scanner.impl.go.GoPackageDependencyScanner;
import com.docarchitect.core.scanner.impl.java.JavaPackageDependencyScanner;
import com.docarchitect.core.scanner.impl.javascript.JavaScriptPackageDependencyScanner;
import com.docarchitect.core.scanner.impl.python.PythonPackageDependencyScanner;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.ServiceLoader;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the scanners that find dependencies between the packages of a project.
 */
class PackageDependencyScannersTest extends ScannerTestBase {

    private List<String> scan(Scanner scanner) {
        assertThat(scanner.appliesTo(context)).isTrue();
        ScanResult result = scanner.scan(context);
        assertThat(result.success()).isTrue();
        assertThat(result.relationships()).allMatch(relationship -> relationship.type() == RelationshipType.IMPORTS);
        return result.relationships().stream()
            .map(relationship -> relationship.sourceId() + " > " + relationship.targetId()).toList();
    }

    @Test
    void serviceLoader_findsAllScanners() {
        assertThat(ServiceLoader.load(Scanner.class).stream().map(provider -> provider.get().getId()))
            .contains("java-package-dependencies", "python-package-dependencies", "dotnet-namespace-dependencies",
                "go-package-dependencies", "javascript-package-dependencies");
    }

    @Test
    void java_readsImportsAndQualifiedNames() throws IOException {
        createFile("src/main/java/shop/web/OrderController.java", """
            package shop.web;
            import java.util.List;
            import shop.service.OrderService;
            import shop.missing.Library;
            import shop.web.OrderView;
            public class OrderController { OrderService service; }
            """);
        createFile("src/main/java/shop/service/OrderService.java", """
            package shop.service;
            import static shop.util.Money.round;
            import shop.model.*;
            public record OrderService(shop.data.Orders orders) {
                Object find() { return shop.audit.Log.INSTANCE.write("find"); }
            }
            """);
        createFile("src/main/java/shop/Library.java", "package shop; class Main {}");
        createFile("src/main/java/shop/util/Money.java", "package shop.util; public class Money {}");
        createFile("src/main/java/shop/model/Order.java", "package shop.model; public class Order {}");
        createFile("src/main/java/shop/data/Orders.java", "package shop.data; public interface Orders {}");
        createFile("src/main/java/shop/audit/Log.java", "package shop.audit; public enum Log { INSTANCE }");
        createFile("src/test/java/shop/data/FakeTest.java", "package shop.data; import shop.web.OrderController;");

        assertThat(scan(new JavaPackageDependencyScanner())).containsExactly(
            "shop.service > shop.audit", "shop.service > shop.data", "shop.service > shop.model",
            "shop.service > shop.util", "shop.web > shop.service");
    }

    @Test
    void java_withSeveralModules_prefersOwnModuleAndReadsBrokenFiles() throws IOException {
        for (String module : List.of("orders", "billing")) {
            createFile(module + "/src/main/java/shop/model/Item.java", "package shop.model; public class Item {}");
        }
        createFile("common/src/main/java/shop/common/Id.java", "package shop.common; public class Id {}");
        createFile("orders/src/main/java/shop/api/Api.java",
            "package shop.api;\nimport shop.model.Item;\nimport shop.common.*;\nclass Api { void broken( }");
        createFile("gateway/src/main/java/shop/gateway/Route.java",
            "package shop.gateway; import shop.model.Item; class Route {}");

        assertThat(scan(new JavaPackageDependencyScanner())).containsExactly(
            "orders:shop.api > common:shop.common", "orders:shop.api > orders:shop.model");
    }

    @Test
    void python_readsAbsoluteAndRelativeImports() throws IOException {
        createFile("backend/pyproject.toml", "");
        for (String directory : List.of("app", "app/core", "app/api", "app/api/routes")) {
            createFile("backend/" + directory + "/__init__.py", "");
        }
        createFile("backend/app/models.py", "import uuid\n");
        createFile("backend/app/crud.py", "from app import models as m\nfrom app.core.config import settings\n");
        createFile("backend/app/core/config.py", "import logging\n\"\"\"\nfrom app import crud\n\"\"\"\n");
        createFile("backend/app/core/logging.py", "from app.main import app\n");
        createFile("backend/app/main.py", "import app.api.routes.users, os\n# import app.crud\n");
        createFile("backend/app/api/deps.py", "from ..core import (\n    config,  # settings\n    logging as log,\n)\n");
        createFile("backend/app/api/routes/users.py", "from .. import deps\nfrom ...models import User\nimport app.crud\n");

        assertThat(scan(new PythonPackageDependencyScanner())).containsExactly(
            "backend:app/api > backend:app/core",
            "backend:app/api/routes > backend:app/api", "backend:app/api/routes > backend:app/crud",
            "backend:app/api/routes > backend:app/models",
            "backend:app/core > backend:app/main",
            "backend:app/crud > backend:app/core", "backend:app/crud > backend:app/models",
            "backend:app/main > backend:app/api/routes");
    }

    @Test
    void python_withoutPackageFiles_findsScriptsNextToEachOther() throws IOException {
        createFile("main.py", "import helper\nfrom lib.tools import run\n");
        createFile("helper.py", "import requests\n");
        createFile("lib/tools.py", "import missing.thing\n");

        assertThat(scan(new PythonPackageDependencyScanner())).containsExactly("main > helper", "main > lib/tools");
    }

    @Test
    void dotnet_readsUsingsAndQualifiedNames() throws IOException {
        createFile("src/Web/Web.csproj", "<Project/>");
        createFile("src/Data/Data.csproj", "<Project/>");
        createFile("src/Web/Pages/Order.cs", """
            using System.Text;
            using Shop.Data.Missing;
            using static Shop.Web.Util.Money;
            using Repo = Shop.Data.Orders;
            // using Shop.Web.Commented;
            namespace Shop.Web.Pages;
            public class Order { string text = "Shop.Web.Text.Quoted"; object x = Shop.Data.Audit.Log.Write(); }
            """);
        createFile("src/Web/GlobalUsings.cs", "global using Shop.Web.Text;\nnamespace Shop.Web { class Startup {} }");
        createFile("src/Web/Util/Money.cs", "namespace Shop.Web.Util { public static class Money { } }");
        createFile("src/Web/Text/Quoted.cs", "namespace Shop.Web.Text; class Quoted {}");
        createFile("src/Web/Commented.cs", "namespace Shop.Web.Commented; class C {}");
        createFile("src/Data/Orders.cs", "namespace Shop.Data; public record Orders(int Id);");
        createFile("src/Data/Audit/Log.cs", "using Shop.Data;\nnamespace Shop.Data.Audit; public class Log {}");

        assertThat(scan(new DotNetNamespaceDependencyScanner())).containsExactly(
            "Data:Shop.Data.Audit > Data:Shop.Data", "Web:Shop.Web.Pages > Data:Shop.Data",
            "Web:Shop.Web.Pages > Data:Shop.Data.Audit", "Web:Shop.Web.Pages > Web:Shop.Web.Util");
    }

    @Test
    void go_readsImportsOfAllModulesInTheProject() throws IOException {
        createFile("api/go.mod", "module github.com/shop/api\n");
        createFile("lib/go.mod", "module github.com/shop/lib\n");
        createFile("api/main.go", """
            package main
            import "fmt"
            import (
                // comment
                db "github.com/shop/api/internal/db"
                "github.com/shop/lib/log"
                "github.com/shop/api/missing"
                _ "github.com/lib/pq"
            )
            """);
        createFile("api/internal/db/db.go", "package db\nimport \"github.com/shop/api/internal/model\"\n");
        createFile("api/internal/model/model.go", "package model\n");
        createFile("lib/log/log.go", "package log\n");
        createFile("scripts/tool.go", "package main\nimport \"github.com/shop/lib/log\"\n");

        assertThat(scan(new GoPackageDependencyScanner())).containsExactly(
            "api:api > api:internal/db", "api:api > lib:log", "api:internal/db > api:internal/model");
    }

    @Test
    void javascript_readsImportsAndPathAliases() throws IOException {
        createFile("web/package.json", "{}");
        createFile("web/tsconfig.json", """
            { /* comment */ "compilerOptions": { "paths": { "@/*": ["./src/*"], "$env": ["./src/config/env.ts"], } } }
            """);
        createFile("web/src/main.tsx", """
            import React from 'react'
            import {
              Button,
            } from "@/components/Button"
            export * from './routes'
            // import x from './legacy/old'
            import './styles.css'
            """);
        createFile("web/src/components/Button.tsx", "import type { User } from '../models/user.js'\n");
        createFile("web/src/components/Lazy.vue", "<script>\nconst page = () => import('@/routes/index')\n</script>\n");
        createFile("web/src/models/user.ts", "const env = require('$env')\n");
        createFile("web/src/config/env.ts", "export const url = ''\n");
        createFile("web/src/routes/index.ts", "import { missing } from '@/nothing'\n");
        createFile("web/src/legacy/old.js", "");
        createFile("web/src/types.d.ts", "import './legacy/old'");

        assertThat(scan(new JavaScriptPackageDependencyScanner())).containsExactly(
            "web:src/components > web:src/models", "web:src/components > web:src/routes",
            "web:src/main > web:src/components", "web:src/main > web:src/routes",
            "web:src/models > web:src/config");
    }

    @Test
    void javascript_withBaseUrlAndBrokenConfiguration_stillReadsRelativeImports() throws IOException {
        createFile("package.json", "{}");
        createFile("jsconfig.json", "{ \"compilerOptions\": { \"baseUrl\": \"lib\" } }");
        createFile("tsconfig.json", "{ broken");
        createFile("index.js", "const a = require('./lib/a/one'); const b = require('b/two')\n");
        createFile("lib/a/one.js", "");
        createFile("lib/b/two.js", "");

        assertThat(scan(new JavaScriptPackageDependencyScanner())).containsExactly("index > lib/a", "index > lib/b");
    }
}
