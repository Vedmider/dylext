package io.github.vedmider.dylext.application;

import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.function.SingletonSupplier;

/**
 * {@code dylext.store.role}: owner (indexes, default) | reader (queries a store another instance maintains, S4.10).
 * An owner without the store's write lease (S5.30) also answers as a reader.
 */
@Component
public class StoreRole {

    public static final String READER = "reader";

    private final boolean reader;
    private final Supplier<OwnerLease> lease;

    public StoreRole(String role) {
        this(role, () -> null);
    }

    @Autowired
    public StoreRole(@Value("${dylext.store.role:owner}") String role, ObjectProvider<OwnerLease> lease) {
        this(role, SingletonSupplier.of(lease::getIfAvailable));
    }

    private StoreRole(String role, Supplier<OwnerLease> lease) {
        this.reader = READER.equalsIgnoreCase(role == null ? "" : role.strip());
        this.lease = lease;
    }

    public boolean reader() {
        if (reader) {
            return true;
        }
        OwnerLease l = lease.get();
        return l != null && l.enabled() && !l.held();
    }
}
