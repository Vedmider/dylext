package io.github.vedmider.dylext.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** {@code dylext.store.role}: owner (indexes, default) | reader (queries a store another instance maintains, S4.10). */
@Component
public class StoreRole {

    public static final String READER = "reader";

    private final boolean reader;

    public StoreRole(@Value("${dylext.store.role:owner}") String role) {
        this.reader = READER.equalsIgnoreCase(role == null ? "" : role.strip());
    }

    public boolean reader() {
        return reader;
    }
}
