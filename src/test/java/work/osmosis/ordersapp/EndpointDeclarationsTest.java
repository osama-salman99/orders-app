package work.osmosis.ordersapp;

import static org.assertj.core.api.Assertions.assertThat;

import eu.osmosis.auth.core.PublicEndpoint;
import eu.osmosis.auth.core.RequiresPrivilege;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Every endpoint says who may use it, and the only public one is the door mail comes in through.
 * auth-core refuses to start a service with an undeclared endpoint; this walks the running app's handler
 * mappings as well, so the list of what needs which privilege is pinned here and a change to it shows up
 * as a failing test, not as a quiet change in who can read the orders.
 *
 * <p>Same properties as {@link OwnerWithoutOsmosisAuthTest}, so both run on one application context.
 */
@SpringBootTest(properties = {"SSO_SIGNING_KEY=" + OwnerWithoutOsmosisAuthTest.KEY, "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-owner-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=owner-test-ingest",
        "orders.archive-dir=build/test-data/owner/archive", "orders.image-dir=build/test-data/owner/images",
        "orders.marks-file=build/test-data/owner/reader-marks.json",
        "osmosis.auth.lookup-url=http://127.0.0.1:1/api/me"})
@AutoConfigureMockMvc
class EndpointDeclarationsTest {

    /** The library's own two endpoints: /version (public) and /osmosis/me (orders:*), decided by auth-core. */
    private static final List<String> LIBRARY_CONTROLLERS = List.of(
            "eu.osmosis.version.core.VersionController", "eu.osmosis.auth.core.OsmosisMeController");

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Test
    void everyEndpointSaysWhoMayUseIt() {
        List<String> undeclared = new ArrayList<>();
        Map<String, String> rules = new TreeMap<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mappings.getHandlerMethods().entrySet()) {
            HandlerMethod hm = e.getValue();
            String type = hm.getBeanType().getName();
            if (type.startsWith("org.springframework.") || LIBRARY_CONTROLLERS.contains(type)) continue;
            String rule = ruleOf(hm);
            if (rule == null) undeclared.add(e.getKey() + " " + type + "#" + hm.getMethod().getName());
            for (String method : methods(e.getKey())) {
                for (String path : e.getKey().getPatternValues()) rules.put(method + " " + path, rule);
            }
        }
        assertThat(undeclared).as("endpoints with neither @RequiresPrivilege nor @PublicEndpoint").isEmpty();
        Map<String, String> expected = new TreeMap<>(Map.ofEntries(
                // The Cloudflare worker's door: no login, its own shared secret.
                Map.entry("POST /ingest-email", "public"),
                // The page itself and what it needs before it can change anything.
                Map.entry("GET /orders/{id}", "orders:*"),
                Map.entry("GET /order.html", "orders:*"),
                Map.entry("GET /api/csrf", "orders:*"),
                // Reading orders, their emails and pictures.
                Map.entry("GET /api/orders", "orders:view"),
                Map.entry("GET /api/orders/{id}", "orders:view"),
                Map.entry("GET /api/orders/{id}/replacements", "orders:view"),
                Map.entry("GET /api/orders/{id}/image", "orders:view"),
                // Every change the reader can make, and its undo.
                Map.entry("POST /api/orders/{id}/delivered", "orders:edit"),
                Map.entry("DELETE /api/orders/{id}/delivered", "orders:edit"),
                Map.entry("POST /api/orders/{id}/not-delivered", "orders:edit"),
                Map.entry("DELETE /api/orders/{id}/not-delivered", "orders:edit"),
                Map.entry("POST /api/orders/{id}/dismissed", "orders:edit"),
                Map.entry("DELETE /api/orders/{id}/dismissed", "orders:edit"),
                Map.entry("POST /api/orders/{id}/replaced-by/{otherId}", "orders:edit"),
                Map.entry("DELETE /api/orders/{id}/replaced-by", "orders:edit"),
                // The answers to "is this an order?", and taking each back.
                Map.entry("POST /api/orders/{id}/is-order", "orders:edit"),
                Map.entry("DELETE /api/orders/{id}/is-order", "orders:edit"),
                Map.entry("POST /api/orders/{id}/not-order", "orders:edit"),
                Map.entry("DELETE /api/not-order/{undo}", "orders:edit")));
        assertThat(rules).isEqualTo(expected);
    }

    /** The effective declaration, the way auth-core reads it: the method's own, else the class's. */
    private static String ruleOf(HandlerMethod hm) {
        RequiresPrivilege onMethod = hm.getMethodAnnotation(RequiresPrivilege.class);
        if (onMethod != null) return String.join(" or ", onMethod.value());
        if (hm.hasMethodAnnotation(PublicEndpoint.class)) return "public";
        RequiresPrivilege onClass = AnnotatedElementUtils.findMergedAnnotation(hm.getBeanType(), RequiresPrivilege.class);
        if (onClass != null) return String.join(" or ", onClass.value());
        if (AnnotatedElementUtils.hasAnnotation(hm.getBeanType(), PublicEndpoint.class)) return "public";
        return null;
    }

    private static List<String> methods(RequestMappingInfo info) {
        List<String> out = new ArrayList<>();
        info.getMethodsCondition().getMethods().forEach(m -> out.add(m.name()));
        if (out.isEmpty()) out.add("ANY");
        return out;
    }
}
