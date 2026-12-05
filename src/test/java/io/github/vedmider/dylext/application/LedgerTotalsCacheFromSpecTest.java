package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.model.LedgerEntry;
import io.github.vedmider.dylext.domain.port.out.LedgerStore;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** S5.31 UC-G31.9: the tokens footer on every response must not re-aggregate the whole ledger table. */
class LedgerTotalsCacheFromSpecTest {

    private static final class CountingStore implements LedgerStore {
        final List<LedgerEntry> rows = new ArrayList<>();
        final List<String> principals = new ArrayList<>();
        int totalsCalls;

        @Override
        public void record(LedgerEntry e) {
            rows.add(e);
            principals.add(MDC.get("principal") == null ? "" : MDC.get("principal"));
        }

        @Override
        public Totals totals() {
            totalsCalls++;
            String me = MDC.get("principal") == null ? "" : MDC.get("principal");
            long calls = 0, served = 0, base = 0;
            Map<String, long[]> by = new LinkedHashMap<>();
            for (int i = 0; i < rows.size(); i++) {
                if (!principals.get(i).equals(me)) {
                    continue;
                }
                LedgerEntry e = rows.get(i);
                calls++;
                served += e.tokensServed();
                base += e.baselineTokens();
                long[] t = by.computeIfAbsent(e.tool(), k -> new long[3]);
                t[0]++;
                t[1] += e.tokensServed();
                t[2] += e.baselineTokens();
            }
            List<ToolTotal> byTool = new ArrayList<>();
            by.forEach((k, v) -> byTool.add(new ToolTotal(k, v[0], v[1], v[2])));
            byTool.sort((a, b) -> a.baselineTokens() != b.baselineTokens()
                    ? Long.compare(b.baselineTokens(), a.baselineTokens()) : a.tool().compareTo(b.tool()));
            return new Totals(calls, served, base, byTool);
        }
    }

    private static final Tokenizer CHARS = String::length;

    @Test
    void totalsAfterEveryCallComeFromOneStoreReadAndStayExact() {
        CountingStore store = new CountingStore();
        AtomicLong now = new AtomicLong(1_000);
        LedgerService ledger = new LedgerService(store, CHARS, 30_000, now::get);
        ledger.totals();
        for (int i = 0; i < 20; i++) {
            ledger.recordServed(null, i % 2 == 0 ? "outline" : "expand", "abc", "abcdefgh");
            assertThat(ledger.totals()).isEqualTo(store.totals());
            store.totalsCalls--;
        }
        assertThat(store.totalsCalls).as("one load, then incremental").isEqualTo(1);
    }

    @Test
    void eachPrincipalKeepsItsOwnTotals() {
        CountingStore store = new CountingStore();
        LedgerService ledger = new LedgerService(store, CHARS, 30_000, () -> 1_000);
        try {
            MDC.put("principal", "alice");
            ledger.recordTokens(null, "outline", 1, 5);
            MDC.put("principal", "bob");
            ledger.recordTokens(null, "expand", 2, 9);
            assertThat(ledger.totals().calls()).isEqualTo(1);
            assertThat(ledger.totals().baselineTokens()).isEqualTo(9);
            MDC.put("principal", "alice");
            assertThat(ledger.totals().baselineTokens()).isEqualTo(5);
        } finally {
            MDC.remove("principal");
        }
    }

    @Test
    void anotherInstancesRowsShowUpAfterTheRefreshInterval() {
        CountingStore store = new CountingStore();
        AtomicLong now = new AtomicLong(1_000);
        LedgerService ledger = new LedgerService(store, CHARS, 30_000, now::get);
        ledger.totals();
        store.record(new LedgerEntry("", "outline", 1, 4));   // written by another instance
        assertThat(ledger.totals().calls()).isZero();
        now.addAndGet(30_001);
        assertThat(ledger.totals().calls()).isEqualTo(1);
    }
}
