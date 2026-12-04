package io.github.vedmider.dylext.domain.port.out;

/** The store's single write lease (specs/S5.30 part 1); times are epoch milliseconds. */
public interface OwnerLeaseStore {

    /** Takes or renews the lease when it is free, expired or already {@code holder}'s; returns the current lease. */
    Lease tryAcquire(String holder, long now, long ttlMs);

    /** True while {@code holder} still holds the lease with {@code token}. */
    boolean valid(String holder, long token, long now);

    record Lease(String holder, long token, long expiresAt) {
    }
}
