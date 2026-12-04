package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.port.out.OwnerLeaseStore;
import io.github.vedmider.dylext.domain.port.out.OwnerLeaseStore.Lease;
import io.github.vedmider.dylext.domain.port.out.WriteFence;
import java.time.Duration;
import java.util.UUID;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** This instance's hold on the store's write lease (specs/S5.30 part 1); a no-op unless enabled. */
@Component
public class OwnerLease implements WriteFence {

    private static final Logger LOG = LoggerFactory.getLogger(OwnerLease.class);

    private final OwnerLeaseStore store;
    private final boolean enabled;
    private final long ttlMs;
    private final String holder;
    private final LongSupplier clock;
    private volatile long token;
    private volatile long heldUntil;
    private volatile boolean attempted;
    private volatile String currentHolder;

    @Autowired
    public OwnerLease(OwnerLeaseStore store, @Value("${dylext.store.lease.enabled:false}") boolean enabled,
                      @Value("${dylext.store.lease.ttl:PT30S}") Duration ttl) {
        this(store, enabled, ttl.toMillis(), UUID.randomUUID().toString(), System::currentTimeMillis);
    }

    public OwnerLease(OwnerLeaseStore store, boolean enabled, long ttlMs, String holder, LongSupplier clock) {
        this.store = store;
        this.enabled = enabled;
        this.ttlMs = ttlMs;
        this.holder = holder;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${dylext.store.lease.renew-ms:10000}",
            initialDelayString = "${dylext.store.lease.renew-ms:10000}")
    void scheduled() {
        if (enabled) {
            renew();
        }
    }

    /** Takes or renews the lease; a store error leaves this instance without it. */
    public synchronized void renew() {
        attempted = true;
        long now = clock.getAsLong();
        try {
            Lease lease = store.tryAcquire(holder, now, ttlMs);
            boolean mine = holder.equals(lease.holder());
            if (mine != held()) {
                LOG.info("store write lease {} (holder {})", mine ? "acquired" : "not held", lease.holder());
            }
            currentHolder = lease.holder();
            token = lease.token();
            heldUntil = mine ? lease.expiresAt() : 0;
        } catch (RuntimeException e) {
            heldUntil = 0;
            LOG.warn("store write lease renewal failed: {}", e.toString());
        }
    }

    /** True when this instance may write; always true when the lease is disabled. */
    public boolean held() {
        if (!enabled) {
            return true;
        }
        if (!attempted) {
            renew();
        }
        return clock.getAsLong() < heldUntil;
    }

    public boolean enabled() {
        return enabled;
    }

    public long token() {
        return token;
    }

    /** The current holder as last seen (for error messages); null before the first attempt. */
    public String currentHolder() {
        return currentHolder;
    }

    @Override
    public void check() {
        checkFence();
    }

    public void checkFence() {
        if (enabled && !store.valid(holder, token, clock.getAsLong())) {
            heldUntil = 0;
            throw new DylextToolException(ErrorCode.STORE_UNAVAILABLE, "write lease lost: another owner instance ("
                    + currentHolder + ") holds the store; this instance now answers as a reader");
        }
    }
}
