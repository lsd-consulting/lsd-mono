package io.github.lsdconsulting.lsd.mono.springboot.fixture;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.opentest4j.TestAbortedException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A plain {@code @SpringBootTest} with one failing and one aborted test. Launched by StarterEndToEndTest. */
@Tag("lsd-fixture")
@SpringBootTest(classes = ShopApp.class, properties = "spring.application.name=shop")
public class OutcomesFixture {
    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("shop.pricing.url", () -> Stubs.url(Stubs.PRICING));
        registry.add("shop.inventory.url", () -> Stubs.url(Stubs.INVENTORY));
    }

    @Test
    void fails() {
        throw new AssertionError("expected to fail");
    }

    @Test
    void aborts() {
        throw new TestAbortedException("stopped early");
    }
}
