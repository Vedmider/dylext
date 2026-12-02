package io.github.vedmider.dylext.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.util.function.BiFunction;

/** Finds the largest row prefix whose serialized envelope fits the token budget (§16.A accounting). */
final class EnvelopeFitter {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final int RESERVE = 4;

    private EnvelopeFitter() {}

    static int measure(AnalysisEnvelope e, Tokenizer tokenizer) {
        try {
            return tokenizer.count(JSON.writeValueAsString(e));
        } catch (Exception ex) {
            throw new IllegalStateException("serializing envelope", ex);
        }
    }

    /**
     * @param rows   candidate row count, in rank order
     * @param budget {@code <= 0} unbounded
     * @param build  builds the envelope showing the first {@code k} rows with the given {@code tokensUsed}
     * @return the envelope for the largest fitting {@code k}, with {@code tokensUsed} set to its size
     */
    static AnalysisEnvelope fit(int rows, int budget, Tokenizer tokenizer,
                                BiFunction<Integer, Integer, AnalysisEnvelope> build) {
        for (int k = rows; k >= 0; k--) {
            int size = measure(build.apply(k, 0), tokenizer);
            AnalysisEnvelope out = build.apply(k, size);
            if (budget <= 0 || Math.max(size, measure(out, tokenizer)) + RESERVE <= budget) {
                return out;
            }
        }
        throw new DylextToolException(ErrorCode.BUDGET_EXCEEDED,
                "token_budget " + budget + " cannot hold even an empty response");
    }

    /** Adds {@code metadata_heavy} when metadata tokens / total tokens exceeds the ceiling (§16.A). */
    static AnalysisEnvelope flagOverhead(AnalysisEnvelope env, int contentTokens, double ceiling,
                                         Tokenizer tokenizer) {
        if (env.tokensUsed() == 0 || (env.tokensUsed() - contentTokens) / (double) env.tokensUsed() <= ceiling) {
            return env;
        }
        java.util.List<io.github.vedmider.dylext.domain.analysis.Limitation> limits =
                new java.util.ArrayList<>(env.limitations());
        limits.add(io.github.vedmider.dylext.domain.analysis.Limitation.METADATA_HEAVY);
        AnalysisEnvelope flagged = with(env, limits, env.tokensUsed());
        return with(flagged, limits, measure(flagged, tokenizer));
    }

    private static AnalysisEnvelope with(AnalysisEnvelope e,
            java.util.List<io.github.vedmider.dylext.domain.analysis.Limitation> limits, int used) {
        return AnalysisEnvelope.builder().analysisId(e.analysisId()).repoId(e.repoId())
                .repoRevision(e.repoRevision()).status(e.status()).payload(e.payload()).tokensUsed(used)
                .tokenBudget(e.tokenBudget()).omitted(e.omitted()).limitations(limits).snapshotId(e.snapshotId())
                .limitationDetails(e.limitationDetails()).build();
    }
}
