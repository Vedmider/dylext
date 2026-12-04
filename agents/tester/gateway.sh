#!/bin/bash
# dylext-gateway lifecycle for the agents: up | down | status | logs.
# The gateway is the SINGLE INGRESS (:18070) in front of Dylext (/mcp) and Sestacon (/api).
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
GW="${GATEWAY_REPO:-$(cd "$HERE/../../.." && pwd)/dylext-gateway}"   # default: dylext-gateway next to dylext
JAR="$GW/target/dylext-gateway-1.0.0.jar"
LOG=/tmp/dylext-gateway.log
PORT=18070
ENV="$HERE/../../env.sh"
MATCH='[d]ylext-gateway-.*\.jar|[t]ester-dylext-gateway-run\.jar'   # any version; bracket trick never matches this script's own cmdline

case "${1:-}" in
  up)
    if pgrep -f "$MATCH" >/dev/null 2>&1; then echo "already up http://localhost:$PORT"; exit 0; fi
    [ -f "$JAR" ] || ( cd "$GW" && { [ -f "$ENV" ] && source "$ENV"; } ; mvn -B -q -DskipTests package )
    [ -f "$ENV" ] && source "$ENV"
    # run a copy: a later `mvn package` rewrites target/*.jar and breaks lazy class loading in the running JVM
    RUN_JAR=/tmp/tester-dylext-gateway-run.jar; cp "$JAR" "$RUN_JAR"
    nohup java -jar "$RUN_JAR" >"$LOG" 2>&1 </dev/null & disown
    for _ in $(seq 1 30); do
      curl -s -m3 http://localhost:$PORT/actuator/health 2>/dev/null | grep -q UP && {
        echo "UP http://localhost:$PORT (pid $(pgrep -f "$MATCH" | head -1))"; exit 0; }
      sleep 1
    done
    echo "gateway failed to come up; see $LOG"; exit 1 ;;
  down)    pkill -9 -f "$MATCH" 2>/dev/null; echo down ;;
  status)  curl -s -m3 http://localhost:$PORT/actuator/health 2>/dev/null || echo "down" ;;
  logs)    tail -n 40 "$LOG" 2>/dev/null ;;
  *)       echo "usage: $0 {up|down|status|logs}"; exit 2 ;;
esac
