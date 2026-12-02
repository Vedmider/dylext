package io.github.vedmider.dylext.adapter.out.diagnostics;

import io.github.vedmider.dylext.domain.port.out.DiagnosticsPort;
import java.time.Duration;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DiagnosticsConfig {

    @Bean
    DiagnosticsPort diagnostics(@Value("${dylext.diagnostics.command:}") String[] command,
                                @Value("${dylext.diagnostics.timeout:PT20S}") Duration timeout) {
        return new CommandDiagnostics(Arrays.asList(command), timeout);
    }
}
