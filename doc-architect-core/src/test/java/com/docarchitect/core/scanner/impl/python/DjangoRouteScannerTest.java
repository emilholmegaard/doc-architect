package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link DjangoRouteScanner}.
 */
class DjangoRouteScannerTest extends ScannerTestBase {

    private final DjangoRouteScanner scanner = new DjangoRouteScanner();

    private List<String> routes() {
        return scanner.scan(context).apiEndpoints().stream().map(endpoint -> endpoint.method() + " " + endpoint.path()).toList();
    }

    @Test
    void scan_withIncludedRoutes_returnsFullPaths() throws IOException {
        createFile("manage.py", "");
        createFile("shop/settings.py", "ROOT_URLCONF = 'shop.urls'\n");
        createFile("shop/urls.py", """
            from django.urls import include, path, re_path
            from orders.views import health
            urlpatterns = [
                path("api/", include("orders.urls")),
                re_path(r"^health/$", health),
            ]
            """);
        createFile("orders/__init__.py", "");
        createFile("orders/urls.py", """
            from django.urls import path
            from .views import OrderView, OrderSet, login
            urlpatterns = [
                path("orders/<int:pk>/", OrderView.as_view()),
                path("sets/", OrderSet.as_view({"get": "list", "post": "create"})),
                path("login/", login),
            ]
            """);
        createFile("orders/base.py", """
            from rest_framework.views import APIView
            class BaseView(APIView):
                def delete(self, request, pk):
                    pass
            """);
        createFile("orders/views.py", """
            from rest_framework.decorators import api_view
            from .base import BaseView
            class OrderView(BaseView):
                def get(self, request, pk):
                    pass
            class OrderSet:
                pass
            @api_view(["POST"])
            def login(request):
                pass
            @require_GET
            def health(request):
                pass
            """);

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(routes()).containsExactlyInAnyOrder("GET /api/orders/{pk}/", "DELETE /api/orders/{pk}/", "GET /api/sets/",
            "POST /api/sets/", "POST /api/login/", "GET /health/");
    }

    @Test
    void scan_withRouter_returnsTheActionsOfTheViewSet() throws IOException {
        createFile("shop/settings.py", "ROOT_URLCONF = 'shop.urls'\n");
        createFile("shop/urls.py", """
            from django.urls import include, path
            from rest_framework.routers import DefaultRouter
            from shop.views import OrderViewSet, TagViewSet
            router = DefaultRouter()
            router.register(r"orders", OrderViewSet)
            router.register("tags", TagViewSet, basename="tag")
            urlpatterns = [path("v1/", include(router.urls))]
            """);
        createFile("shop/views.py", """
            from rest_framework import viewsets
            from rest_framework.decorators import action
            class OrderViewSet(viewsets.ReadOnlyModelViewSet):
                @action(detail=True, methods=["post"], url_path="pay-now")
                def pay(self, request, pk=None):
                    pass
            class TagViewSet(viewsets.ModelViewSet):
                http_method_names = ["get", "delete"]
            """);

        assertThat(routes()).containsExactlyInAnyOrder("GET /v1/orders/", "GET /v1/orders/{pk}/", "POST /v1/orders/{pk}/pay-now/",
            "GET /v1/tags/", "GET /v1/tags/{pk}/", "DELETE /v1/tags/{pk}/");
    }

    @Test
    void scan_withoutRoutes_returnsNothing() throws IOException {
        createFile("tool.py", "print('hi')\n");

        assertThat(routes()).isEmpty();
    }
}
