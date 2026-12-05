package io.github.vedmider.dylext.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.IntUnaryOperator;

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
        AnalysisEnvelope all = attempt(rows, budget, tokenizer, build);
        if (all != null) {
            return all;
        }
        AnalysisEnvelope best = attempt(0, budget, tokenizer, build);
        if (best == null) {
            throw new DylextToolException(ErrorCode.BUDGET_EXCEEDED,
                    "token_budget " + budget + " cannot hold even an empty response");
        }
        // S5.31 (UC-G31.10): the size grows with k, so the largest fitting k is found in O(log n) builds
        int lo = 0;
        int hi = rows;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            AnalysisEnvelope out = attempt(mid, budget, tokenizer, build);
            if (out != null) {
                lo = mid;
                best = out;
            } else {
                hi = mid;
            }
        }
        return best;
    }

    /** The envelope for {@code k} rows with its own size as tokensUsed, or null when it does not fit. */
    private static AnalysisEnvelope attempt(int k, int budget, Tokenizer tokenizer,
                                            BiFunction<Integer, Integer, AnalysisEnvelope> build) {
        int size = measure(build.apply(k, 0), tokenizer);
        AnalysisEnvelope out = build.apply(k, size);
        return budget <= 0 || Math.max(size, measure(out, tokenizer)) + RESERVE <= budget ? out : null;
    }

    /**
     * As {@link #fit(int, int, Tokenizer, BiFunction)}, with the {@code metadata_heavy} flag applied before the budget
     * check so the flag can never push the response over the budget (F-066).
     *
     * @param contentOf content tokens of the first {@code k} rows; negative = never flag
     */
    static AnalysisEnvelope fit(int rows, int budget, Tokenizer tokenizer,
                                BiFunction<Integer, Integer, AnalysisEnvelope> build, IntUnaryOperator contentOf,
                                double ceiling) {
        return fit(rows, budget, tokenizer, (k, used) -> {
            AnalysisEnvelope env = build.apply(k, used);
            int content = contentOf.applyAsInt(k);
            return used == 0 || content < 0 ? env : flagOverhead(env, content, ceiling, tokenizer);
        });
    }

    /** Adds {@code metadata_heavy} when metadata tokens / total tokens exceeds the ceiling (§16.A). */
    static AnalysisEnvelope flagOverhead(AnalysisEnvelope env, int contentTokens, double ceiling,
                                         Tokenizer tokenizer) {
        if (env.tokensUsed() == 0 || (env.tokensUsed() - contentTokens) / (double) env.tokensUsed() <= ceiling) {
            return env;
        }
        List<Limitation> limits = new ArrayList<>(env.limitations());
        limits.add(Limitation.METADATA_HEAVY);
        AnalysisEnvelope flagged = with(env, limits, env.tokensUsed());
        return with(flagged, limits, measure(flagged, tokenizer));
    }

    private static AnalysisEnvelope with(AnalysisEnvelope e,
            List<Limitation> limits, int used) {
        return AnalysisEnvelope.builder().analysisId(e.analysisId()).repoId(e.repoId())
                .repoRevision(e.repoRevision()).status(e.status()).payload(e.payload()).tokensUsed(used)
                .tokenBudget(e.tokenBudget()).omitted(e.omitted()).limitations(limits).snapshotId(e.snapshotId())
                .limitationDetails(e.limitationDetails()).sufficiency(e.sufficiency()).dirty(e.dirty()).build();
    }
}
