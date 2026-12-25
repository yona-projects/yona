#!/usr/bin/env bash
# compose 파일의 구조를 검증한다(docker compose가 없어도 돈다): YAML 문법, latest 태그 금지, 비밀번호를 환경 변수로 두지 않기,
# 프로파일, 상태 확인과 의존 관계, 비밀 값 파일 연결. `docker compose config`를 쓸 수 있으면 그것도 돌린다.
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
python3 - "$HERE" <<'PY'
import sys, re, yaml
d = sys.argv[1]
fail = 0
def check(msg, ok):
    global fail
    print(("  ok   " if ok else "  FAIL ") + msg); fail |= (not ok)
c = yaml.safe_load(open(f"{d}/docker-compose.yml"))
s = c["services"]
check("서비스 yona, postgres, mariadb가 있다", {"yona", "postgres", "mariadb"} <= set(s))
check("이미지에 latest 태그가 없다", all(":latest" not in str(v.get("image", "")) for v in s.values()))
check("yona 이미지는 버전을 필수로 받는다", "YONA_VERSION:?" in s["yona"]["image"])
check("PostgreSQL은 프로파일 없이 기본으로 시작한다", "profiles" not in s["postgres"] and s["postgres"].get("deploy", {}).get("replicas") == "${YONA_POSTGRES_REPLICAS:-1}")
check("MariaDB는 프로파일로 고른다", s["mariadb"]["profiles"] == ["mariadb"])
check("접속 주소의 기본값은 함께 띄우는 PostgreSQL이다", s["yona"]["environment"]["SPRING_DATASOURCE_URL"] == "${YONA_DB_URL:-jdbc:postgresql://postgres:5432/${YONA_DB_NAME:-yona}}")
check("모든 서비스가 restart: unless-stopped", all(v.get("restart") == "unless-stopped" for v in s.values()))
env_text = yaml.dump({k: v.get("environment", {}) for k, v in s.items()})
check("비밀번호를 환경 변수 값으로 쓰지 않는다(파일 경로만)", not re.search(r"PASSWORD: (?!/run/secrets)", env_text))
check("yona는 configtree로 비밀 값 파일을 읽는다", "configtree:/run/secrets/" in s["yona"]["environment"]["SPRING_CONFIG_IMPORT"])
check("비밀 값 파일 이름이 spring.datasource.password이다", s["yona"]["secrets"][0]["target"] == "spring.datasource.password")
check("DB가 건강해진 뒤에 시작한다(선택적 의존)", s["yona"]["depends_on"]["postgres"] == {"condition": "service_healthy", "required": False})
check("모든 서비스에 상태 확인이 있다", all("healthcheck" in v for v in s.values()))
check("yona 데이터와 DB 데이터가 이름 있는 볼륨이다", {"yona-data", "yona-pg-data", "yona-maria-data"} <= set(c["volumes"]))
check("MariaDB는 12.3.3이고 utf8mb4_bin이다", s["mariadb"]["image"] == "mariadb:12.3.3" and "--collation-server=utf8mb4_bin" in s["mariadb"]["command"])
check("비밀 값 파일은 secrets/ 아래이다", all(v["file"].startswith("./secrets/") for v in c["secrets"].values()))
o = yaml.safe_load(open(f"{d}/docker-compose.ssh.yml"))
check("SSH 덧붙임은 내장 서버만 켠다(시스템 sshd 연동 없음)", "relay" not in str(o).lower() and o["services"]["yona"]["environment"]["YONA_SSH_MINA_ENABLED"] == "true")
for n in ("postgres", "mariadb", "h2"):
    e = open(f"{d}/env/{n}.env").read()
    check(f"env/{n}.env에 YONA_VERSION이 있다", "YONA_VERSION=" in e)
    check(f"env/{n}.env가 PostgreSQL을 켜고 끄는 값이 맞다", ({"YONA_POSTGRES_REPLICAS=0"} <= set(e.splitlines()) and "\nYONA_DB_URL=" in e) == (n != "postgres"))
df = open(f"{d}/../docker/Dockerfile").read()
base = re.search(r"^FROM eclipse-temurin:(\d+)-jre", df, re.M)
check("이미지의 Java가 25 이상이다(jar의 클래스 파일이 Java 25용이다)", bool(base) and int(base.group(1)) >= 25)
check("상태 검사가 쓰는 curl을 이미지에 설치한다(Java 25 기본 이미지에는 없다)", re.search(r"apt-get install[^\n]*\bcurl\b", df) is not None)
for n in ("postgres", "mariadb", "h2"):
    e = open(f"{d}/env/{n}.env").read()
    check(f"env/{n}.env가 비루트 컨테이너가 읽을 수 있는 비밀번호 파일 권한을 안내한다", "chmod 700 secrets" in e and "chmod 444 secrets/" in e and "chmod 600" not in e)
sys.exit(fail)
PY
rc=$?
if docker compose version >/dev/null 2>&1; then
  # 실제 해석 결과로 구성별로 시작하는 서비스를 견준다. 작업 폴더의 .env와 secrets/는 건드리지 않는다.
  EMPTY="$(mktemp)"; trap 'rm -f "$EMPTY"' EXIT
  resolved() { ( cd "$HERE" && env -u COMPOSE_PROFILES -u YONA_DB_URL -u YONA_POSTGRES_REPLICAS "${@:2}" docker compose --env-file "$1" config --format json ) | python3 -c '
import json, sys
s = json.load(sys.stdin)["services"]
on = sorted(k for k, v in s.items() if v.get("deploy", {}).get("replicas", 1) != 0)
print(" ".join(on), s["yona"]["environment"]["SPRING_DATASOURCE_URL"])'; }
  expect() { if [ "$2" = "$3" ]; then echo "  ok   $1"; else echo "  FAIL $1: 기대 [$2] 실제 [$3]"; rc=1; fi; }
  expect "버전만 정하면 Yona와 PostgreSQL이 시작한다" "postgres yona jdbc:postgresql://postgres:5432/yona" "$(resolved "$EMPTY" YONA_VERSION=x)"
  expect "env/postgres.env 구성" "postgres yona jdbc:postgresql://postgres:5432/yona" "$(resolved env/postgres.env)"
  expect "env/mariadb.env 구성" "mariadb yona jdbc:mariadb://mariadb:3306/yona" "$(resolved env/mariadb.env)"
  expect "env/h2.env 구성" "yona jdbc:h2:file:/data/db;DB_CLOSE_DELAY=-1" "$(resolved env/h2.env)"
else
  echo "  건너뜀: docker compose가 없어 구성별 해석 결과는 확인하지 않았다"
fi
exit "$rc"
