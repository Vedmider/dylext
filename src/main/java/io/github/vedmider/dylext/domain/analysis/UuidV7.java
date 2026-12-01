package io.github.vedmider.dylext.domain.analysis;

import java.security.SecureRandom;
import java.util.UUID;

/** Time-ordered UUIDv7 (RFC 9562) so analysis ids sort by creation time for TTL/ring retention (§16.A). */
public final class UuidV7 {

    private static final SecureRandom RANDOM = new SecureRandom();

    private UuidV7() {}

    public static UUID generate() {
        long ts = System.currentTimeMillis() & 0xFFFFFFFFFFFFL;
        long msb = (ts << 16) | (0x7L << 12) | (RANDOM.nextInt(0x1000));
        long lsb = (RANDOM.nextLong() & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(msb, lsb);
    }
}
