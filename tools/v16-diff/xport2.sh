#!/bin/bash
# (v2 서버는 servers.sh가 요청 위조 방지를 끄고 띄운다.)
# 이전 경로 시험(저장소 포함): v1.6의 내보내기 파일과 **저장소 디렉터리**를 깨끗한 v2에 옮기고, 가져온 v2의 화면이 v1.6의 화면과 같은지 본다(v1.6 -> v2 이전).
# xport1.sh와 다른 점: v2를 기본 상태(base)로 되돌린 뒤 v1.6의 repo/git, repo/svn을 v2 데이터 디렉터리로 복사한다(저장소가 없어서 생기던 500을 가른다).
cd "$(dirname "$0")" || exit 1
. ./env.sh
trap finish_with_data2 EXIT
./servers.sh restore data1 >/dev/null 2>&1 || die "두 서버를 data1로 띄우지 못했다"
python3 - <<'PY'
import requests
from diffenv import WORK
b="http://127.0.0.1:19200"
s=requests.Session(); s.post(b+"/users/login",data={"loginIdOrEmail":"admin","password":"admin1234"})
r=s.get(b+"/sites/export"); r.raise_for_status()
open(WORK+"/export-v1.6.json","wb").write(r.content)
PY
[ $? -eq 0 ] || die "v1.6에서 내보내지 못했다"
./servers.sh stop >/dev/null 2>&1
stamp=$(date +%s)
for i in db data; do [ -e "$V2D/$i" ] && mv "$V2D/$i" "$V2D/$i.discard.$stamp"; done
tar -xzf "$SNAP/base/v2.tgz" -C "$V2D" || die "v2의 base 상태를 풀지 못했다"
# 저장소 옮기기: v1.6의 repo/git, repo/svn을 v2의 같은 위치로 복사한다
mkdir -p "$V2D/data/repo"
for kind in git svn; do [ -d "$V16/repo/$kind" ] && rm -rf "$V2D/data/repo/$kind" && cp -a "$V16/repo/$kind" "$V2D/data/repo/$kind"; done
echo "저장소 복사: $(ls "$V2D/data/repo/git" | tr '\n' ' ')"
./servers.sh start >/dev/null 2>&1 || die "두 서버를 띄우지 못했다"
python3 - <<'PY'
import requests
from diffenv import WORK
b="http://127.0.0.1:19300"
s=requests.Session(); r0=s.post(b+"/users/login",data={"loginIdOrEmail":"admin","password":"admin1234"},allow_redirects=False)
data=open(WORK+"/export-v1.6.json","rb").read()
r=s.post(b+"/sites/import",files={"data":("d.json",data,"application/json")},allow_redirects=False)
print("v1.6의 파일을 v2에 가져오기:", r.status_code, r.headers.get("Location"))
r.raise_for_status()
PY
[ $? -eq 0 ] || die "v2로 가져오지 못했다"
sleep 3
XPORT_SAME=1 run_report pages1 xport2-pages1 || exit 1
echo "(기준: 가져오지 않은 data1에서의 pages1)"; head -1 "$OUT/report-pages1.md"
