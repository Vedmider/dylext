package io.github.vedmider.dylext.adapter.out.store;

import org.slf4j.MDC;

/** The calling principal (MDC {@code principal}, set from the gateway's header); "" for local/stdio callers (S5.30). */
final class Principals {

    private Principals() {
    }

    static String current() {
        String p = MDC.get("principal");
        return p == null ? "" : p;
    }
}
