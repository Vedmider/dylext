package io.github.vedmider.dylext.application;

import org.springframework.stereotype.Component;

/** When the last tool call arrived, so background work can yield to interactive traffic (specs/S5.11b). */
@Component
public class InteractiveActivity {

    private volatile long lastCallNanos = System.nanoTime() - java.util.concurrent.TimeUnit.DAYS.toNanos(1);

    public void touch() {
        lastCallNanos = System.nanoTime();
    }

    public boolean idleFor(long millis) {
        return System.nanoTime() - lastCallNanos >= java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(millis);
    }
}
