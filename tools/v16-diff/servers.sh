#!/bin/bash
# 비교용 서버 두 대(v1.6 공식 릴리스: 19200, v2: 19300)를 다루는 스크립트이다.
#   servers.sh start|stop|restart       두 서버 시작, 종료, 재시작
#   start, restart, snapshot, restore는 두 서버가 모두 떴을 때만 종료 코드가 0이다
#   servers.sh snapshot <이름>          두 서버의 데이터를 저장 (서버를 멈춘 뒤 저장하고 다시 시작한다)
#   servers.sh restore <이름>           저장해 둔 상태로 되돌린다 (서버를 멈추고, 지금 데이터는 *.discard.* 로 옆에 치운다)
#   servers.sh build                    v2를 다시 빌드한다 (실패하면 종료 코드가 0이 아니다)
#   servers.sh redeploy-v2              v2를 다시 빌드하고, 성공하면 지금 데이터 그대로 v2만 다시 띄운다
#   servers.sh start 는 SMTP 수신기(smtpsink.py, 포트 19225/19325)도 띄워 알림 메일을 yona-diff-work/mails-*.jsonl 에 쌓는다.
# 프로세스는 pid 파일로만 다룬다(pgrep -f 로 찾으면 이 스크립트를 부른 셸까지 종료될 수 있다).
set -u
. "$(dirname "${BASH_SOURCE[0]}")/env.sh"
SINK=$DIFF_HOME/smtpsink.py
start_sinks() {
  mkdir -p "$WORK"
  for pair in "19225:mails-v16.jsonl" "19325:mails-v2.jsonl"; do
    port=${pair%%:*}; file=${pair#*:}
    if [ ! -f "$WORK/sink-$port.pid" ] || ! kill -0 "$(cat "$WORK/sink-$port.pid")" 2>/dev/null; then
      nohup python3 "$SINK" "$port" "$WORK/$file" > "$WORK/sink-$port.log" 2>&1 &
      echo $! > "$WORK/sink-$port.pid"
    fi
  done
  # 웹훅 수신기(HTTP)
  for pair in "19226:hooks-v16.jsonl" "19326:hooks-v2.jsonl"; do
    port=${pair%%:*}; file=${pair#*:}
    if [ ! -f "$WORK/sink-$port.pid" ] || ! kill -0 "$(cat "$WORK/sink-$port.pid")" 2>/dev/null; then
      nohup python3 "$DIFF_HOME/httpsink.py" "$port" "$WORK/$file" > "$WORK/sink-$port.log" 2>&1 &
      echo $! > "$WORK/sink-$port.pid"
    fi
  done
}
stop_sinks() { for port in 19225 19325 19226 19326; do [ -f "$WORK/sink-$port.pid" ] && kill "$(cat "$WORK/sink-$port.pid")" 2>/dev/null; rm -f "$WORK/sink-$port.pid"; done; }

wait_http() { # 주소 이름 프로세스번호. 띄운 프로세스가 죽었으면 그 포트에서 다른 것이 답하더라도 뜬 것으로 보지 않는다
  for i in $(seq 1 80); do
    sleep 3
    kill -0 "$3" 2>/dev/null || { echo "$2 did not start (process $3 ended)"; return 1; }
    c=$(curl -s -o /dev/null -w "%{http_code}" --max-time 4 "$1" 2>/dev/null || true)
    if [ "$c" != "000" ] && [ -n "$c" ]; then echo "$2 up ($c)"; return 0; fi
  done
  echo "$2 did not start"; return 1
}

# 프로세스를 끝낸다. 8초 안에 끝나지 않으면 강제로 끝낸다. 남겨 두면 포트를 쥔 채 새 서버 대신 답한다.
stop_process() { # 프로세스번호
  kill "$1" 2>/dev/null || return 0
  for i in 1 2 3 4 5 6 7 8; do sleep 1; kill -0 "$1" 2>/dev/null || return 0; done
  kill -9 "$1" 2>/dev/null; sleep 1
}
stop_v16() {
  if [ -f "$V16/RUNNING_PID" ]; then
    stop_process "$(cat "$V16/RUNNING_PID")"
    rm -f "$V16/RUNNING_PID"
  fi
}
stop_v2() {
  if [ -f "$V2D/v2.pid" ]; then
    stop_process "$(cat "$V2D/v2.pid")"
    rm -f "$V2D/v2.pid"
  fi
}
# 메일 수신(IMAP) 시험: `imap.sh start`가 $WORK/imap.on을 만들면 두 서버가 가짜 IMAP 서버(v1.6는 143번 포트 전달, v2는 19243번)에 연결한다
# 업데이트 확인 시험: 기본은 태그가 없는 로컬 저장소를 보게 해 외부 사이트의 최신 버전 때문에 결과가 흔들리지 않게 한다.
# `$WORK/upd.on`이 있으면 태그가 있는 저장소(`upd.sh`가 만든다)를 보고 화면 확인도 켠다.
upd_repo() { if [ -f "$WORK/upd.on" ]; then echo "$WORK/update-tags.git"; else echo "$WORK/update-none.git"; fi; }
upd_check() { [ -f "$WORK/upd.on" ] && echo true || echo false; }
imap_flags_v16() { [ -f "$WORK/imap.on" ] && echo "-Dimap.use=true -Dimap.host=127.0.0.1 -Dimap.ssl=false -Dimap.user=yona-in@example.com -Dimap.password=pw -Dimap.address=yona-in@example.com -Dimap.folder=Inbox"; return 0; }
imap_flags_v2() { if [ -f "$WORK/imap.on" ]; then echo "--yona.imap.use=true --yona.imap.host=127.0.0.1 --yona.imap.port=19243 --yona.imap.ssl=false --yona.imap.user=yona-in@example.com --yona.imap.password=pw --yona.imap.address=yona-in@example.com --yona.imap.folder=Inbox"; else echo "--yona.imap.use=false --yona.imap.address=your-yona-email-address@gmail.com --yona.imap.user=your-yona-email-address@gmail.com"; fi; }
start_v16() {
  mkdir -p "$V16RUN"; cd "$V16RUN"
  JAVA_TOOL_OPTIONS="$(cat "$WORK/cfg.jvm" 2>/dev/null)" JAVA_HOME=$J8 PATH=$J8/bin:$PATH nohup ../yona-1.16.0/bin/yona -Dhttp.port=19200 -Dhttp.address=127.0.0.1 -Dapplication.update.check.use=$(upd_check) -Dapplication.update.repositoryUrl=$(upd_repo) -Dapplication.update.notification.initdelay=1s -J-Xmx768m \
    -Dsmtp.host=127.0.0.1 -Dsmtp.port=19225 -Dsmtp.ssl=false -Dsmtp.tls=false -Dsmtp.mock=false -Dsmtp.user=yona.mail -Dsmtp.password=pw -Dsmtp.domain=example.com \
    -Dapplication.notification.bymail.initdelay=1s -Dapplication.notification.bymail.interval=2s -Dapplication.notification.bymail.delay=3s $(imap_flags_v16) ${V16_EXTRA:-} $(cat "$WORK/cfg.v16" 2>/dev/null) > "$V16RUN/run.log" 2>&1 &
  wait_http http://127.0.0.1:19200/ v1.6 $!
}
# 같은 `--키=값`이 여러 번 나오면 스프링은 값을 쉼표로 이어 붙이므로, 설정 시험이 기본 옵션을 바꿀 수 있게 마지막 것만 남긴다
dedupe_args() { tr ' ' '\n' | awk 'NF { split($0, a, "="); k = a[1]; last[k] = NR; line[NR] = $0 } END { for (i = 1; i <= NR; i++) if (line[i] != "") { split(line[i], a, "="); if (last[a[1]] == i) printf "%s ", line[i] } }'; }
start_v2() {
  local jar; jar=$(app_jar); [ -n "$jar" ] || { echo "v2의 jar가 없다. servers.sh build 를 먼저 실행한다." >&2; return 1; }
  mkdir -p "$V2D/data" "$V2D/db"; cd "$V2D"
  V2_ARGS=$(echo "--server.port=19300 --yona.data-dir=$V2D/data --spring.datasource.url=jdbc:h2:file:$V2D/db/yona;DB_CLOSE_DELAY=-1 \
    --yona.social.login-support=github,google --yona.social.github.client-id=id --yona.social.github.client-secret=secret \
    --yona.social.google.client-id=id --yona.social.google.client-secret=secret \
    --yona.update.check=$(upd_check) --yona.update.repository-url=$(upd_repo) --yona.update.init-delay=1s --yona.update.interval=6h --spring.mail.host=127.0.0.1 --spring.mail.port=19325 --spring.mail.username=yona.mail --spring.mail.password=pw --yona.smtp.user=yona.mail --yona.smtp.domain=example.com $(imap_flags_v2) \
    --yona.csrf-protection=false --yona.notification-mail-init-delay=1000 --yona.notification-mail-interval=2000 --yona.notification-mail-delay=3000 ${V2_EXTRA:-} $(cat "$WORK/cfg.v2" 2>/dev/null)" | dedupe_args)
  JAVA_TOOL_OPTIONS="$(cat "$WORK/cfg.jvm" 2>/dev/null)" nohup $J25/bin/java -jar "$jar" $V2_ARGS > "$V2D/boot.log" 2>&1 &
  echo $! > "$V2D/v2.pid"
  wait_http http://127.0.0.1:19300/ v2 "$(cat "$V2D/v2.pid")"
}

# 두 서버를 띄운다. 하나가 뜨지 않아도 다른 하나는 띄우고, 둘 다 떴을 때만 0을 돌려준다.
start_both() { local rc=0; start_sinks; start_v16 || rc=1; start_v2 || rc=1; return "$rc"; }

state_items_v16() { echo "yona.h2.db conf/application.conf repo uploads"; }
state_items_v2() { echo "db data"; }

# 치워 둔 이전 상태(`<이름>.discard.<시각>`)는 되돌릴 일이 생길 때를 위해 가장 최근 것 하나만 남기고 지운다.
# 실제 상태는 `$SNAP`의 tgz에 있으므로 오래된 잔해를 쌓아 둘 까닭이 없다(쌓여서 1.6GB가 된 적이 있다).
prune_discards() { # 경로(접두어)
  ls -d "$1".discard.* 2>/dev/null | sort | head -n -1 | while read -r old; do rm -rf "$old"; done
}

save_state() { # 이름
  mkdir -p "$SNAP/$1"
  (cd "$V16" && tar -czf "$SNAP/$1/v16.tgz" $(for i in $(state_items_v16); do [ -e "$i" ] && echo "$i"; done)) || return 1
  (cd "$V2D" && tar -czf "$SNAP/$1/v2.tgz" $(state_items_v2))
}
# 저장한 상태가 온전한지 본다. 이름을 잘못 적었는데 지금 데이터를 먼저 치우면 두 서버가 빈 데이터로 뜬다.
check_state() { # 이름
  local side
  for side in v16 v2; do
    gzip -t "$SNAP/$1/$side.tgz" 2>/dev/null || { echo "저장 상태 '$1'의 $side.tgz 가 없거나 깨졌다. 있는 상태: $(ls "$SNAP" 2>/dev/null | tr '\n' ' ')" >&2; return 1; }
  done
}
# v2의 실행 jar를 다시 만든다. 실패하면 옛 jar로 넘어가지 않게 실패를 돌려준다.
build_v2() { (cd "$REPO" && ./gradlew bootJar -q); }
restore_state() { # 이름
  local stamp; stamp=$(date +%s)
  for i in $(state_items_v16); do [ -e "$V16/$i" ] && mv "$V16/$i" "$V16/$i.discard.$stamp"; prune_discards "$V16/$i"; done
  rm -f "$V16/yona.lock.db" "$V16/yona.trace.db"
  tar -xzf "$SNAP/$1/v16.tgz" -C "$V16" || return 1
  for i in $(state_items_v2); do [ -e "$V2D/$i" ] && mv "$V2D/$i" "$V2D/$i.discard.$stamp"; prune_discards "$V2D/$i"; done
  tar -xzf "$SNAP/$1/v2.tgz" -C "$V2D"
}

case "${1:-}" in
  start) start_both ;;
  stop) stop_v16; stop_v2; stop_sinks ;;
  restart) stop_v16; stop_v2; start_both ;;
  build) build_v2 ;;
  redeploy-v2) build_v2 && { stop_v2; start_sinks; start_v2; } ;;
  snapshot)
    [ -n "${2:-}" ] || { echo "저장할 이름이 없다. 사용법: $0 snapshot <이름>" >&2; exit 1; }
    stop_v16; stop_v2; save_state "$2"; saved=$?; start_both && exit "$saved" ;;
  restore) check_state "${2:-}" || exit 1; stop_v16; stop_v2; restore_state "$2" || exit 1; : > "$WORK/mails-v16.jsonl"; : > "$WORK/mails-v2.jsonl"; : > "$WORK/hooks-v16.jsonl"; : > "$WORK/hooks-v2.jsonl"; start_both ;;
  *) echo "사용법: $0 start|stop|restart|build|redeploy-v2|snapshot <이름>|restore <이름>"; exit 1 ;;
esac
