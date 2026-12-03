#!/bin/bash
# S5.26: ambiguous fan-out share per repo (by call site) and the worst names. Usage: REPOS="a b" TOP=8 bash e2e/edge_stats.sh
q() { docker exec "${PG:-dylext-agent-pg}" psql -U dylext -d dylext -tAc "$1" 2>&1; }
for r in ${REPOS:-dylext rw-sec-certm}; do
  q "with s as (select src_id, dst_name, coalesce(dst_arity,-1) a, bool_or(ambiguous) amb, count(*) n
               from edges where repo='$r' and edge_type='CALLS' and dst_id is not null group by 1,2,3)
     select '$r', count(*) sites, sum(case when amb then 1 else 0 end) amb_sites,
            round(100.0*sum(case when amb then 1 else 0 end)/count(*),1) amb_pct,
            round(avg(case when amb then n end),1) avg_fanout from s"
  q "select dst_name, count(*) rows, count(distinct src_id) callers from edges where repo='$r' and ambiguous
     group by 1 order by 2 desc limit ${TOP:-8}" | sed 's/^/   /'
done
