package io.github.vedmider.dylext.adapter.in.mcp;

import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.req;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vedmider.dylext.domain.port.in.FileToolsUseCase;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Repo files beyond the code index: find_files, read_file, search_text (specs/S5.34). */
@Component
class FileToolHandler implements ToolHandler {

    private static final Set<String> TOOLS = Set.of("find_files", "read_file", "search_text");

    private final FileToolsUseCase files;

    FileToolHandler(FileToolsUseCase files) {
        this.files = files;
    }

    @Override
    public Set<String> tools() {
        return TOOLS;
    }

    @Override
    public Object call(String name, JsonNode args) {
        return switch (name) {
            case "find_files" -> files.findFiles(req(args, "repo"), req(args, "pattern"), args.path("limit").asInt(0));
            case "read_file" -> files.readFile(req(args, "repo"), req(args, "path"), args.path("from").asInt(0),
                    args.path("to").asInt(0));
            case "search_text" -> files.searchText(req(args, "repo"), req(args, "query"),
                    args.path("regex").asBoolean(false), args.path("pathPrefix").asText(null), args.path("limit").asInt(0));
            default -> throw new IllegalArgumentException("unknown tool: " + name);
        };
    }
}
