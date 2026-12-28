#!/bin/bash
# 모든 비교 시나리오를 알맞은 저장 상태에서 다시 돌려 이전 보고서의 "다름" 건수와 견준다. 하나라도 돌리지 못했으면 "실패"로 적고 종료 코드 1로 끝난다.
#   regress.sh [시나리오 이름 ...]   이름이 없으면 전부 돈다. 보고서는 yona-diff-v2/report-<이름>.md 에 덮어쓴다.
# 서버가 떠 있어야 하며(servers.sh start), 시나리오마다 servers.sh restore 로 상태를 되돌린다.
cd "$(dirname "$0")" || exit 1
. ./env.sh
failed=0
# 비밀 키를 쓰지 못하게 막은 폴더(first3)도 되돌린다
cleanup() { local rc=$?; chmod 755 "$V2D/data/config" 2>/dev/null; (exit "$rc"); finish_with_data2; }
trap cleanup EXIT
fail() { echo "$1: 실패($2)"; failed=1; }
# 포크와 풀 리퀘스트에 쓰는 브랜치를 만든다
prepare_pull_requests() { PYTHONPATH=scenarios python3 harness.py run pr1a --out /dev/null >/dev/null 2>&1 && ./pr1.sh >/dev/null 2>&1; }
# 이름:저장상태:먼저 할 일
PLAN=(
  "anon_basic:base:"
  "pages1:data1:"
  "counts:data1:"
  "repo1:data2:"
  "md1:data2:"
  "forms1:data2:"
  "api1:data2:"
  "site1:data2:"
  "misc1:data2:"
  "bulk1:data2:"
  "hook1:data2:"
  "att1:data2:"
  "org2:data2:"
  "methods1:data2:"
  "review1:data2:pr"
  "pr1:data2:pr"
  "svn1:data3:"
  "life1:data3:"
  "proto1:data3:"
  "mail1:data3:"
  "gap1:data3:pr"
  "rich1:rich:"
  "svnrich1:svnrich:"
)
want=" $* "
for item in "${PLAN[@]}"; do
  IFS=: read -r name state pre <<<"$item"
  [ "$#" -gt 0 ] && [[ "$want" != *" $name "* ]] && continue
  ./servers.sh restore "$state" >/dev/null 2>&1 || { fail "$name" "두 서버를 저장 상태 $state 로 띄우지 못했다"; continue; }
  if [ "$pre" = "pr" ] && ! prepare_pull_requests; then fail "$name" "풀 리퀘스트를 준비하지 못했다"; continue; fi
  run_report "$name" || failed=1
done

# 서버를 특별하게 띄워야 하는 시나리오 묶음. 이름을 정하지 않았거나 묶음의 이름이 들어 있으면 돈다.
run_one() { run_report "$1" || failed=1; }
wants() { [ "$#" -eq 0 ] && return 0; local n; for n in "$@"; do [[ " $WANT " == *" $n "* ]] && return 0; done; return 1; }
WANT="$*"
# 업데이트 확인: 태그가 있는 저장소를 보게 한 서버에서 upd1, 태그를 더한 뒤 upd1b, 저장소를 없앤 뒤 upd1c
if [ "$#" -eq 0 ] || wants upd1 upd1b upd1c; then
  if ./upd.sh init >/dev/null && ./upd.sh on && ./servers.sh restore data2 >/dev/null 2>&1; then
    sleep 6
    run_one upd1
    if ./upd.sh tag v3.0.0; then run_one upd1b; else fail upd1b "태그를 더하지 못했다"; fi
    mv "$WORK/update-tags.git" "$WORK/update-tags.gone"; run_one upd1c; mv "$WORK/update-tags.gone" "$WORK/update-tags.git"
  else
    for name in upd1 upd1b upd1c; do fail "$name" "태그가 있는 저장소를 보는 두 서버를 띄우지 못했다"; done
  fi
  ./upd.sh off
fi
# 최초 설치: first1(설정 화면과 검증), 재시작 뒤 first2, 쓰기 실패 first3
if [ "$#" -eq 0 ] || wants first1 first2; then
  if ./servers.sh restore first >/dev/null 2>&1; then
    run_one first1
    if ./servers.sh restart >/dev/null 2>&1; then run_one first2; else fail first2 "두 서버를 다시 띄우지 못했다"; fi
  else
    for name in first1 first2; do fail "$name" "두 서버를 저장 상태 first 로 띄우지 못했다"; done
  fi
fi
if [ "$#" -eq 0 ] || wants first3; then
  if ./first3.sh >/dev/null 2>&1; then run_one first3; else fail first3 "비밀 키를 쓰지 못하는 두 서버를 띄우지 못했다"; fi
  chmod 755 "$V2D/data/config" 2>/dev/null
fi
exit "$failed"
