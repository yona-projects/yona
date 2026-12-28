#!/bin/bash
# Git 저장소의 PR 숨은 참조 이름을 `refs/yobi/...`에서 `refs/yona/...`로 옮긴다(D-93).
#
# v1.6 저장소에는 풀 리퀘스트가 `refs/yobi/pull/<번호>/head`, `.../merged`를 만들어 두었다. Yona는 `refs/yona/`를 쓰므로
# v1.6에서 이어받은 데이터 디렉터리는 서버를 새 버전으로 띄우기 전에 이 스크립트를 한 번 돌려야 한다.
# 가리키는 커밋은 그대로이고 이름만 바뀐다. 이미 옮겼거나 옛 참조가 없는 저장소는 건드리지 않으므로 몇 번을 돌려도 같은 결과이다.
# 새 버전의 서버가 먼저 만든 `refs/yona/` 참조가 있으면 그것을 지키고 옛 참조만 지운다.
#
# 사용: tools/migrate-git-refs.sh [--dry-run] <데이터 디렉터리>
#   --dry-run  옮길 참조와 지우기만 할 참조를 보여 주기만 하고 바꾸지 않는다.
# 서버를 멈춘 상태에서 돌리기를 권한다. git 명령이 필요하다. 한 저장소가 실패해도 나머지는 계속하고, 하나라도 실패하면 종료 코드 1이다.
set -u

dry=0
if [ "${1:-}" = "--dry-run" ]; then dry=1; shift; fi
data="${1:-}"
if [ -z "$data" ]; then
  echo "사용: $0 [--dry-run] <데이터 디렉터리>" >&2
  exit 2
fi
root="$data/repo/git"
if [ ! -d "$root" ]; then
  echo "저장소 디렉터리가 없다: $root" >&2
  exit 2
fi

moved=0
dropped=0
failed=0
for repo in "$root"/*/*.git; do
  [ -d "$repo" ] || continue
  name="${repo#"$root"/}"
  # 이름은 refname에 공백이 없으므로 "<objectname> <refname>" 줄로 읽는다.
  if ! list="$(git --git-dir="$repo" for-each-ref --format='%(objectname) %(refname)' refs/yobi/)"; then
    echo "$name: 참조를 읽지 못했다" >&2
    failed=$((failed + 1))
    continue
  fi
  [ -n "$list" ] || continue
  mapfile -t refs <<<"$list"
  # 새 이름의 참조가 이미 있으면 그것을 지키고 옛 참조만 지운다. 아래의 `${배열[@]+...}`는 bash 4.4 미만이 `set -u`에서 빈 배열을 오류로 보기 때문이다
  moves=(); drops=()
  for line in "${refs[@]}"; do
    if git --git-dir="$repo" show-ref --verify --quiet "refs/yona/${line#* refs/yobi/}"; then drops+=("$line"); else moves+=("$line"); fi
  done
  if [ "$dry" -eq 1 ]; then
    for line in ${moves[@]+"${moves[@]}"}; do echo "[dry-run] $name: ${line#* } -> refs/yona/${line#* refs/yobi/}"; done
    for line in ${drops[@]+"${drops[@]}"}; do echo "[dry-run] $name: refs/yona/${line#* refs/yobi/} 가 이미 있어 지키고 ${line#* } 만 지운다"; done
    moved=$((moved + ${#moves[@]})); dropped=$((dropped + ${#drops[@]}))
    continue
  fi
  # 한 저장소의 참조 이동은 하나의 트랜잭션으로 한다(모두 옮기거나 모두 그대로 둔다).
  {
    echo start
    # create는 그사이에 새 참조가 생겼으면 실패해 이 저장소의 이동 전체를 물린다
    for line in ${moves[@]+"${moves[@]}"}; do echo "create refs/yona/${line#* refs/yobi/} ${line%% *}"; done
    for line in "${refs[@]}"; do echo "delete ${line#* } ${line%% *}"; done
    echo prepare
    echo commit
  } | git --git-dir="$repo" update-ref --stdin >/dev/null
  if [ $? -eq 0 ]; then
    for line in ${drops[@]+"${drops[@]}"}; do echo "$name: refs/yona/${line#* refs/yobi/} 가 이미 있어 지키고 ${line#* } 만 지웠다"; done
    echo "$name: 참조 ${#moves[@]}개를 옮기고 ${#drops[@]}개를 지웠다"
    moved=$((moved + ${#moves[@]})); dropped=$((dropped + ${#drops[@]}))
  else
    echo "$name: 옮기지 못했다" >&2
    failed=$((failed + 1))
  fi
done

echo "합계: 옮긴 참조 ${moved}개, 지우기만 한 옛 참조 ${dropped}개$([ "$dry" -eq 1 ] && echo ' (dry-run, 바뀐 것 없음)'), 실패한 저장소 ${failed}곳"
[ "$failed" -eq 0 ]
