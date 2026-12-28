# 비교 도구의 셸 스크립트가 함께 쓰는 위치이다. 직접 실행하지 않고 `. env.sh`로 읽는다.
# 작업 폴더(v1.6 릴리스, 두 서버의 데이터, 저장 상태, 보고서가 있는 곳)는 YONA_DIFF_ROOT로 정한다. 주지 않으면 저장소의 상위 폴더이다.
DIFF_HOME=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
REPO=$(cd "$DIFF_HOME/../.." && pwd)
R=${YONA_DIFF_ROOT:-$(dirname "$REPO")}
export YONA_DIFF_ROOT=$R
V16=$R/yona-v1.16-release/yona-1.16.0
V16RUN=$R/yona-v1.16-release/run
V2D=$R/yona-diff-v2
OUT=$V2D
SNAP=$R/yona-diff-snapshots
WORK=$R/yona-diff-work
J8=${YONA_DIFF_JAVA8:-/usr/lib/jvm/java-8-openjdk-amd64}
J25=${YONA_DIFF_JAVA25:-/usr/lib/jvm/java-25-openjdk-amd64}

# 마지막에 만든 v2의 실행 jar이다(버전은 태그에 따라 달라진다). 없으면 빈 글자이다.
app_jar() { ls -t "$REPO"/build/libs/yona-*.jar 2>/dev/null | grep -v -- '-plain\.jar$' | head -1; }

# Gradle 캐시에 있는 jar의 경로이다. 인자는 파일 이름(와일드카드 가능)이며, 여러 버전이면 가장 높은 것을 고른다. 없으면 실패한다.
gradle_jar() {
  local found; found=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2" -name "$1" ! -name '*-sources.jar' 2>/dev/null | sort -V | tail -1)
  [ -n "$found" ] && echo "$found" || { echo "Gradle 캐시에 $1 이 없다. 저장소에서 ./gradlew testClasses 를 먼저 실행한다." >&2; return 1; }
}

# 두 서버를 data2로 되돌리고 바꾼 설정(업데이트 확인 포함)을 비운 뒤 끝낸다. 도중에 멈춰도 서버가 시험 상태로 남지 않게 `trap finish_with_data2 EXIT`로 건다.
finish_with_data2() {
  local rc=$?
  : > "$WORK/cfg.v16"; : > "$WORK/cfg.v2"; rm -f "$WORK/upd.on"
  "$DIFF_HOME/servers.sh" restore data2 >/dev/null 2>&1 || { echo "끝난 뒤 두 서버를 data2로 되돌리지 못했다" >&2; rc=1; }
  exit "$rc"
}
# 까닭을 적고 종료 코드 1로 끝낸다.
die() { echo "실패: $*" >&2; exit 1; }

# 시나리오 하나를 돌리고 "이름: 다름 이전 -> 이후"를 보인다. 이전 보고서는 치워 두므로 실행이 실패하면 옛 값을 새 결과로 읽지 않는다.
#   run_report <시나리오> [보고서 이름=시나리오]     돌리지 못했거나 보고서가 없으면 1을 돌려주고 이전 보고서를 되돌려 놓는다
diff_count() { head -1 "$1" 2>/dev/null | sed -n 's/.*다름 \([0-9]*\).*/\1/p'; }
run_report() {
  local name=$1 report="$OUT/report-${2:-$1}.md" before after flag="" rc
  before=$(diff_count "$report")
  [ -f "$report" ] && mv "$report" "$report.before"
  PYTHONPATH=scenarios python3 harness.py run "$name" --out "$report" --top 30 >/dev/null 2>"$WORK/harness.err"; rc=$?
  if [ "$rc" -ne 0 ] || [ ! -s "$report" ]; then
    [ -f "$report.before" ] && mv "$report.before" "$report"
    echo "${2:-$1}: 실패(종료 코드 $rc) $(tail -1 "$WORK/harness.err")"
    return 1
  fi
  rm -f "$report.before"
  after=$(diff_count "$report"); [ "$before" != "$after" ] && flag="  <-- 달라짐"
  echo "${2:-$1}: 다름 ${before:-?} -> ${after:-?}$flag"
}
