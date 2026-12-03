package io.github.vedmider.dylext.adapter.in.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;

/** The tools of one area; {@link McpDispatcher} routes a {@code tools/call} to the handler that owns the name. */
interface ToolHandler {

    Set<String> tools();

    Object call(String name, JsonNode args);
}
