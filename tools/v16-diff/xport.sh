#!/bin/bash
# 내보내기/가져오기 상호 시험을 처음부터 끝까지 돌린다. 한 단계라도 하지 못하면 종료 코드 1로 끝난다.
cd "$(dirname "$0")" || exit 1
. ./env.sh
trap finish_with_data2 EXIT
./servers.sh restore data1 >/dev/null 2>&1 || die "두 서버를 data1로 띄우지 못했다"
python3 xport.py export || die "내보내지 못했다"
./servers.sh restore base >/dev/null 2>&1 || die "두 서버를 base로 띄우지 못했다"
python3 xport.py cross || die "가져오지 못했다"
sleep 5
XPORT_SWAP=1 run_report pages1 xport-pages1 || exit 1
echo "(기준: 가져오지 않은 data1에서의 pages1 다름 건수는 report-pages1.md 첫 줄)"; head -1 "$OUT/report-pages1.md"
