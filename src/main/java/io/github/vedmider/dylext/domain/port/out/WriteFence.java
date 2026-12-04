package io.github.vedmider.dylext.domain.port.out;

/** Checked inside every file write transaction; throws when this instance may no longer write (S5.30). */
public interface WriteFence {

    void check();
}
