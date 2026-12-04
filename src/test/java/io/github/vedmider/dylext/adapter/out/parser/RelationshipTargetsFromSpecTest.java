package io.github.vedmider.dylext.adapter.out.parser;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.model.Symbol;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Authored from specs/S5.28-sidecar-type-references.md (part 3, Java emission), not from any implementation. */
class RelationshipTargetsFromSpecTest {

    private static final String CONTROLLER = """
            package app;
            import lib.Job;
            import java.util.*;
            import static java.util.Objects.requireNonNull;
            @RestController
            @RequestMapping("/api/orders")
            public class OrderController implements Port {
              @GetMapping("/{id}")
              public String get(String id) { return id; }
              @PostMapping
              public void create() {}
              @RequestMapping(value = "/bulk", method = RequestMethod.PUT)
              public void bulk() {}
              @Override
              public String fetch(String q) { return q; }
              public void plain() {}
            }
            """;

    private static final String JAXRS = """
            package app;
            @Path("/v1")
            public class Res {
              @GET
              @Path("items")
              public String items() { return ""; }
            }
            """;

    private static final String TEST = """
            package app;
            class OrderControllerTest {
              void t() {}
            }
            """;

    private static List<String> targets(String file, String src, String symbolPath) {
        return new JavaSkeletonExtractor().extract("r", file, src).stream()
                .filter(s -> s.symbolPath().equals(symbolPath)).findFirst().map(Symbol::callTargets).orElseThrow();
    }

    private static List<String> relationships(List<String> targets) {
        return targets.stream().filter(t -> t.startsWith("@")).toList();
    }

    @Test
    void singleTypeImportsAreImportTargetsOfTheModule() {
        assertThat(relationships(targets("app/OrderController.java", CONTROLLER, "<module>")))
                .containsExactly("@import:lib.Job");
    }

    @Test
    void springMappingsAreEndpointsWithTheClassPrefix() {
        assertThat(relationships(targets("app/OrderController.java", CONTROLLER, "app.OrderController#get(String)")))
                .containsExactly("@endpoint:GET /api/orders/{id}");
        assertThat(relationships(targets("app/OrderController.java", CONTROLLER, "app.OrderController#create()")))
                .containsExactly("@endpoint:POST /api/orders");
        assertThat(relationships(targets("app/OrderController.java", CONTROLLER, "app.OrderController#bulk()")))
                .containsExactly("@endpoint:PUT /api/orders/bulk");
        assertThat(relationships(targets("app/OrderController.java", CONTROLLER, "app.OrderController#plain()")))
                .isEmpty();
    }

    @Test
    void jaxRsVerbAndPathAreAnEndpoint() {
        assertThat(relationships(targets("app/Res.java", JAXRS, "app.Res#items()")))
                .containsExactly("@endpoint:GET /v1/items");
    }

    @Test
    void anOverrideAnnotatedMethodTargetsTheSameNamedSupertypeMethod() {
        assertThat(relationships(targets("app/OrderController.java", CONTROLLER, "app.OrderController#fetch(String)")))
                .containsExactly("@overrides:fetch/1");
    }

    @Test
    void aTestClassUnderATestPathTargetsItsSubject() {
        assertThat(relationships(targets("src/test/java/app/OrderControllerTest.java", TEST, "app.OrderControllerTest")))
                .containsExactly("@tests:app.OrderController");
        assertThat(relationships(targets("src/test/java/app/Helper.java", "package app;\nclass Helper {}\n",
                "app.Helper"))).as("not named after a subject").isEmpty();
    }
}
