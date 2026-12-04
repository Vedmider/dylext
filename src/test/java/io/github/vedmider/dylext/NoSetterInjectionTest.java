package io.github.vedmider.dylext;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Component;

/** UC-G29.9: beans get their collaborators through the constructor; no {@code @Autowired} methods or fields. */
class NoSetterInjectionTest {

    @Test
    void noBeanUsesMethodOrFieldInjection() throws Exception {
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        List<String> offenders = new ArrayList<>();
        var beans = scan.findCandidateComponents("io.github.vedmider.dylext");
        assertThat(beans).as("the scan sees the beans").hasSizeGreaterThan(20);
        for (var bean : beans) {
            Class<?> type = Class.forName(bean.getBeanClassName());
            for (Method m : type.getDeclaredMethods()) {
                if (m.isAnnotationPresent(Autowired.class)) {
                    offenders.add(type.getSimpleName() + "#" + m.getName());
                }
            }
            Arrays.stream(type.getDeclaredFields()).filter(f -> f.isAnnotationPresent(Autowired.class))
                    .forEach(f -> offenders.add(type.getSimpleName() + "." + f.getName()));
        }
        assertThat(offenders).isEmpty();
    }
}
