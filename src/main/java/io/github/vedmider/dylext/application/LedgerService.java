package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.LedgerEntry;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.out.LedgerStore;
import io.github.vedmider.dylext.domain.port.out.LedgerStore.Totals;
import io.github.vedmider.dylext.domain.port.out.LedgerStore.ToolTotal;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Tokenizes served vs baseline text and records the delta to the ledger. Totals (the footer of every response) are
 * loaded once per principal and then kept current with this instance's own records; another instance's records
 * appear after {@code dylext.ledger.totals-refresh-ms} (S5.31 UC-G31.9).
 */
@Service
public class LedgerService implements LedgerUseCase {

    private record Cached(long loadedAt, Totals totals) {
    }

    private final LedgerStore store;
    private final Tokenizer tokenizer;
    private final long refreshMs;
    private final LongSupplier clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public LedgerService(LedgerStore store, Tokenizer tokenizer) {
        this(store, tokenizer, 30_000, System::currentTimeMillis);
    }

    @Autowired
    public LedgerService(LedgerStore store, Tokenizer tokenizer,
                         @Value("${dylext.ledger.totals-refresh-ms:30000}") long refreshMs) {
        this(store, tokenizer, refreshMs, System::currentTimeMillis);
    }

    LedgerService(LedgerStore store, Tokenizer tokenizer, long refreshMs, LongSupplier clock) {
        this.store = store;
        this.tokenizer = tokenizer;
        this.refreshMs = refreshMs;
        this.clock = clock;
    }

    @Override
    public void recordServed(String taskId, String tool, String servedText, String baselineText) {
        record(new LedgerEntry(taskId == null ? "" : taskId, tool,
                tokenizer.count(servedText), tokenizer.count(baselineText)));
    }

    @Override
    public void recordServed(String taskId, String tool, String servedText, int baselineTokens) {
        record(new LedgerEntry(taskId == null ? "" : taskId, tool, tokenizer.count(servedText), baselineTokens));
    }

    @Override
    public void recordTokens(String taskId, String tool, int servedTokens, int baselineTokens) {
        record(new LedgerEntry(taskId == null ? "" : taskId, tool, servedTokens, baselineTokens));
    }

    @Override
    public void recordCost(String taskId, String tool, int costTokens) {
        record(new LedgerEntry(taskId == null ? "" : taskId, tool, costTokens, 0));
    }

    @Override
    public Totals totals() {
        String who = principal();
        long now = clock.getAsLong();
        Cached c = cache.get(who);
        if (c == null || now - c.loadedAt() > refreshMs) {
            c = new Cached(now, store.totals());
            cache.put(who, c);
        }
        return c.totals();
    }

    private void record(LedgerEntry e) {
        store.record(e);
        cache.computeIfPresent(principal(), (k, c) -> new Cached(c.loadedAt(), plus(c.totals(), e)));
    }

    private static Totals plus(Totals t, LedgerEntry e) {
        List<ToolTotal> byTool = new ArrayList<>();
        boolean seen = false;
        for (ToolTotal tt : t.byTool() == null ? List.<ToolTotal>of() : t.byTool()) {
            if (tt.tool().equals(e.tool())) {
                tt = new ToolTotal(tt.tool(), tt.calls() + 1, tt.tokensServed() + e.tokensServed(),
                        tt.baselineTokens() + e.baselineTokens());
                seen = true;
            }
            byTool.add(tt);
        }
        if (!seen) {
            byTool.add(new ToolTotal(e.tool(), 1, e.tokensServed(), e.baselineTokens()));
        }
        byTool.sort(Comparator.comparingLong(ToolTotal::baselineTokens).reversed().thenComparing(ToolTotal::tool));
        return new Totals(t.calls() + 1, t.tokensServed() + e.tokensServed(), t.baselineTokens() + e.baselineTokens(),
                byTool);
    }

    private static String principal() {
        String p = MDC.get("principal");
        return p == null ? "" : p;
    }
}
