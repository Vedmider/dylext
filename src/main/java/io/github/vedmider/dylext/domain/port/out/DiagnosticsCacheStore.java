package io.github.vedmider.dylext.domain.port.out;

import java.util.Optional;

/** Finished analyzer SARIF by key (change set id + analyzer config hash), surviving a restart (S5.23). */
public interface DiagnosticsCacheStore {

    Optional<String> find(String key);

    void save(String key, String sarif);
}
