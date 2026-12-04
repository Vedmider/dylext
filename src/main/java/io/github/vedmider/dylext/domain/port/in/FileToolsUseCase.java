package io.github.vedmider.dylext.domain.port.in;

import java.util.List;

/** Repo files beyond the code index: find by name, read verbatim, search inside bodies (specs/S5.34). */
public interface FileToolsUseCase {

    /** {@code limit <= 0}: the default. */
    FoundFiles findFiles(String repo, String pattern, int limit);

    /** {@code from}/{@code to <= 0}: the start/end of the file. */
    FileLines readFile(String repo, String path, int from, int to);

    TextHits searchText(String repo, String query, boolean regex, String pathPrefix, int limit);

    record FoundFiles(List<String> files, boolean truncated) {
    }

    record FileLines(String path, int from, int to, int totalLines, String revision, boolean dirty, String text) {
    }

    record TextHit(String path, int line, String text, String section) {
    }

    record TextHits(List<TextHit> hits, boolean truncated, int filesSearched) {
    }
}
