package io.github.vedmider.dylext.adapter.in.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** An AI that only sees initialize + tools/list must learn how to use every tool (specs/S5.38). */
class SelfDescribingToolsFromSpecTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode golden() throws Exception {
        JsonNode d = JSON.readTree(Path.of("src/test/resources/golden/tools-list.json").toFile());
        return d.isArray() ? d : d.has("tools") ? d.get("tools") : d.path("result").path("tools");
    }

    @Test
    void everyArgumentOfEveryToolHasADescription() throws Exception {
        List<String> missing = new ArrayList<>();
        for (JsonNode t : golden()) {
            t.path("inputSchema").path("properties").fields().forEachRemaining(p -> {
                if (p.getValue().path("description").asText("").length() < 10) {
                    missing.add(t.path("name").asText() + "." + p.getKey());
                }
            });
        }
        assertThat(missing).isEmpty();
    }

    @Test
    void initializeTellsTheClientHowToUseTheTools() {
        JsonNode init = McpDispatcher.initializeInstructions();
        assertThat(init.asText()).contains("analyze_impact", "prepare_implementation_context", "search_symbols",
                "find_files", "search_text", "review_change", "verify_symbols", "index");
        assertThat(init.asText().length()).as("short enough to send on every connect").isLessThan(2400);
    }

    @Test
    void theAppFirstSkillRoutesEveryTool() throws Exception {
        String skill = Files.readString(Path.of("agents/skills/dylext-app-first/SKILL.md"));
        List<String> unrouted = new ArrayList<>();
        for (JsonNode t : golden()) {
            String name = t.path("name").asText();
            String base = name.startsWith("session_") ? "session_" : name;
            if (!skill.contains("`" + name) && !skill.contains(base)) {
                unrouted.add(name);
            }
        }
        assertThat(unrouted).as("tools the skill never mentions").isEmpty();
    }
}
