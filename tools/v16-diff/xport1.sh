#!/bin/bash
# 이전 경로 시험: v1.6의 내보내기 파일을 v2로 가져와, 가져온 v2의 화면이 원래 v1.6의 화면과 같은지 본다(v1.6 -> v2 이전).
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
XPORT_SAME=1 run_report pages1 xport1-pages1 || exit 1
head -1 "$OUT/report-pages1.md"
