package io.github.vedmider.dylext.adapter.in.mcp;

import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.executionMode;
import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.parseFindings;
import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.req;
import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.sarifOf;
import static io.github.vedmider.dylext.adapter.in.mcp.ToolArgs.stringList;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vedmider.dylext.application.RequestResolver;
import io.github.vedmider.dylext.domain.port.in.ChangeSetUseCase;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase;
import java.util.NoSuchElementException;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Change sets and review: change_set, get_change_set, review_change, review_pull_request, get_review_rule. */
@Component
class ReviewToolHandler implements ToolHandler {

    private static final Set<String> TOOLS = Set.of("change_set", "get_change_set", "review_change",
            "review_pull_request", "get_review_rule");

    private final ChangeSetUseCase changeSet;
    private final ReviewChangeUseCase reviewChange;
    private final RequestResolver resolver;

    ReviewToolHandler(ChangeSetUseCase changeSet, ReviewChangeUseCase reviewChange, RequestResolver resolver) {
        this.changeSet = changeSet;
        this.reviewChange = reviewChange;
        this.resolver = resolver;
    }

    @Override
    public Set<String> tools() {
        return TOOLS;
    }

    @Override
    public Object call(String name, JsonNode args) {
        return switch (name) {
            case "change_set" -> changeSet.build(req(args, "repo"), args.path("mode").asText(null),
                    args.path("commit").asText(null));
            case "review_change" -> reviewChange.review(new ReviewChangeUseCase.Request(repo(args),
                    args.path("mode").asText(null), args.path("commit").asText(null), parseFindings(args),
                    stringList(args, "checkedRules"), sarifOf(args), executionMode(args), args.path("limit").asInt(0),
                    null, null, args.path("changesetId").asText(null),
                    args.path("includeIgnoredRules").asBoolean(false)));
            case "get_review_rule" -> reviewChange.rule(req(args, "repo"), req(args, "ruleId")).orElseThrow(() ->
                    new NoSuchElementException("no review rule " + args.path("ruleId").asText()
                            + " in repo " + args.path("repo").asText()));
            case "get_change_set" -> changeSet.find(req(args, "changesetId")).orElseThrow(() ->
                    new NoSuchElementException("unknown or expired changesetId: " + args.path("changesetId")
                            .asText() + " - call change_set again"));
            case "review_pull_request" -> reviewChange.review(new ReviewChangeUseCase.Request(repo(args), null, null,
                    parseFindings(args), stringList(args, "checkedRules"), sarifOf(args), executionMode(args),
                    args.path("limit").asInt(0), req(args, "baseRef"), args.path("headRef").asText(null)));
            default -> throw new IllegalArgumentException("unknown tool: " + name);
        };
    }

    private String repo(JsonNode args) {
        return resolver.resolveRepo(args.path("repo").asText(null), args.path("workspacePath").asText(null));
    }
}
