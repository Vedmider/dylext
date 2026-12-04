package io.github.vedmider.dylext.adapter.out.diagnostics;

import io.github.vedmider.dylext.domain.port.out.DiagnosticsCacheStore;
import io.github.vedmider.dylext.domain.port.out.DiagnosticsPort;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** {@code dylext.diagnostics.command} (analyzer "default") plus {@code dylext.diagnostics.analyzers.<name>} (S5.23). */
@Configuration
public class DiagnosticsConfig {

    @Bean
    DiagnosticsPort diagnostics(@Value("${dylext.diagnostics.command:}") String[] command,
                                @Value("${dylext.diagnostics.timeout:PT20S}") Duration timeout,
                                @Value("${dylext.diagnostics.env-allow:}") String[] envAllow, Environment env,
                                ObjectProvider<DiagnosticsCacheStore> store) {
        Map<String, List<String>> analyzers = new LinkedHashMap<>();
        if (command.length > 0) {
            analyzers.put("default", Arrays.asList(command));
        }
        Binder.get(env).bind("dylext.diagnostics.analyzers", Bindable.mapOf(String.class, String.class))
                .ifBound(named -> named.forEach((name, cmd) -> analyzers.put(name, Arrays.asList(cmd.split(",")))));
        return CompositeDiagnostics.of(analyzers, timeout, store.getIfAvailable(),
                CommandDiagnostics.sandboxEnv(System.getenv(), Set.of(envAllow)));
    }
}
