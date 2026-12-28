#!/usr/bin/env bash
# Helm 차트 시험: helm lint, 값 조합별 helm template, 렌더링 결과의 규칙(복제본 1, 비루트, 읽기 전용 루트, 프로브, 비밀 값 파일, 볼륨 보존).
# 쿠버네티스 클러스터에 설치하지는 않는다. minikube에 실제로 설치해 본 결과는 yona-v2-wiki/architecture/helm-chart-plan.md에 있다.
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
CHART="$HERE/yona"
fail=0
check() { if [ "$2" = "$3" ]; then echo "  ok   $1"; else echo "  FAIL $1: 기대 [$2] 실제 [$3]"; fail=1; fi; }
echo "== helm lint"
helm lint "$CHART" --set database.url=jdbc:postgresql://db:5432/yona --set database.existingSecret=x >/dev/null 2>&1 && echo "  ok   lint(외부 PostgreSQL)" || { echo "  FAIL lint"; fail=1; }
helm lint "$CHART" --set database.type=h2 >/dev/null 2>&1 && echo "  ok   lint(H2)" || { echo "  FAIL lint h2"; fail=1; }
helm lint "$CHART" >/dev/null 2>&1 && echo "  ok   lint(기본값: 함께 띄우는 PostgreSQL)" || { echo "  FAIL lint 기본값"; fail=1; }
echo "== 필수 값"
out="$(helm template t "$CHART" --set postgresql.enabled=false 2>&1)"; check "PostgreSQL을 끄고 database.url도 없으면 오류" "yes" "$(echo "$out" | grep -q 'database.url is required' && echo yes || echo no)"
echo "== 렌더링 규칙"
render() { helm template yona "$CHART" "$@" 2>&1; }
pg="$(render --set database.url=jdbc:postgresql://db:5432/yona --set database.existingSecret=dbsec --set yona.hostname=git.example.com --set yona.scheme=https --set yona.behindHttpsProxy=true --set ssh.enabled=true --set ssh.publicPort=22 --set ingress.enabled=true)"
python3 - "$pg" <<'PY'
import sys, yaml
docs = [d for d in yaml.safe_load_all(sys.argv[1]) if d]
kinds = {d["kind"] for d in docs}
sts = next(d for d in docs if d["kind"] == "StatefulSet")
c = sts["spec"]["template"]["spec"]["containers"][0]
ps = sts["spec"]["template"]["spec"]
env = {e["name"]: e.get("value") for e in c["env"]}
fail = 0
def check(msg, ok):
    global fail
    print(("  ok   " if ok else "  FAIL ") + msg); fail |= (not ok)
check("StatefulSet, Service(웹, SSH), Ingress가 있다", {"StatefulSet", "Service", "Ingress"} <= kinds and sum(d["kind"] == "Service" for d in docs) == 2)
check("복제본은 1개이다", sts["spec"]["replicas"] == 1)
check("비루트이고 fsGroup을 맞춘다", ps["securityContext"]["runAsNonRoot"] and ps["securityContext"]["fsGroup"] == 10001 and ps["securityContext"]["runAsUser"] == 10001)
check("루트 파일 시스템은 읽기 전용이고 /tmp는 emptyDir이다", c["securityContext"]["readOnlyRootFilesystem"] and any(v["name"] == "tmp" and "emptyDir" in v for v in ps["volumes"]) and any(m["mountPath"] == "/tmp" for m in c["volumeMounts"]))
check("권한 상승을 막고 모든 capability를 뺀다", c["securityContext"]["allowPrivilegeEscalation"] is False and c["securityContext"]["capabilities"]["drop"] == ["ALL"])
check("시작, 생존, 준비 프로브가 상태 확인 주소를 쓴다", c["startupProbe"]["httpGet"]["path"] == "/-_-actuator/health" and c["livenessProbe"]["httpGet"]["path"].endswith("/liveness") and c["readinessProbe"]["httpGet"]["path"].endswith("/readiness"))
check("비밀번호는 Secret 파일을 configtree로 읽는다(환경 변수 아님)", env["SPRING_CONFIG_IMPORT"] == "optional:configtree:/run/secrets/" and "SPRING_DATASOURCE_PASSWORD" not in env
      and any(v["name"] == "db-secret" and v["secret"]["secretName"] == "dbsec" and v["secret"]["items"][0]["path"] == "spring.datasource.password" for v in ps["volumes"]))
check("데이터 볼륨 요청 템플릿이 있다(helm uninstall로 지워지지 않는다)", sts["spec"]["volumeClaimTemplates"][0]["metadata"]["name"] == "data" and sts["spec"]["volumeClaimTemplates"][0]["spec"]["resources"]["requests"]["storage"] == "10Gi")
check("HTTPS 프록시 뒤 운영 설정", env["SERVER_FORWARD_HEADERS_STRATEGY"] == "framework" and env["YONA_SCHEME"] == "https" and env["YONA_HOSTNAME"] == "git.example.com")
check("내장 SSH 설정(시스템 sshd 연동은 없다)", env["YONA_SSH_MINA_ENABLED"] == "true" and env["YONA_SSH_PUBLIC_PORT"] == "22" and not any("RELAY" in k for k in env))
check("이미지 태그는 appVersion이고 latest가 아니다", c["image"] == "ghcr.io/yona-projects/yona:2.0.0-rc3")
# 토큰은 /var/run/secrets(=/run/secrets) 아래에 붙는데 그곳은 읽기 전용 비밀번호 볼륨이라 컨테이너가 만들어지지 않는다
check("서비스 계정 토큰을 붙이지 않는다", ps.get("automountServiceAccountToken") is False)
# 배포 이름이 yona이면 YONA_PORT=tcp://... 가 들어와 yona.port 설정으로 읽혀 시작하지 못한다
check("서비스 환경 변수를 넣지 않는다", ps.get("enableServiceLinks") is False)
check("종료 유예 시간이 있다", ps["terminationGracePeriodSeconds"] == 60)
sys.exit(fail)
PY
fail=$((fail | $?))
echo "== H2와 기존 PVC와 차트가 만드는 Secret"
h2="$(render --set database.type=h2)"
check "H2는 Secret 볼륨과 configtree를 쓰지 않는다" "0" "$(echo "$h2" | grep -c 'configtree\|db-secret')"
check "H2 접속 주소는 데이터 폴더의 파일이다" "1" "$(echo "$h2" | grep -c 'jdbc:h2:file:/data/db')"
claim="$(render --set database.type=h2 --set persistence.existingClaim=mypvc)"
check "기존 PVC를 쓰면 volumeClaimTemplates를 만들지 않는다" "0" "$(echo "$claim" | grep -c volumeClaimTemplates)"
check "기존 PVC 이름을 쓴다" "1" "$(echo "$claim" | grep -c 'claimName: mypvc')"
sec="$(render --set database.url=jdbc:postgresql://db/yona --set database.password=pw1)"
check "비밀번호를 주면 차트가 Secret을 만든다" "1" "$(echo "$sec" | grep -c '^kind: Secret')"
nosec="$(render --set database.url=jdbc:postgresql://db/yona --set database.existingSecret=mine)"
check "기존 Secret을 쓰면 차트가 Secret을 만들지 않는다" "0" "$(echo "$nosec" | grep -c '^kind: Secret')"
echo "== 함께 띄우는 PostgreSQL"
out="$(render --set database.type=mariadb)"; check "다른 종류의 DB는 database.url이 없으면 오류" "yes" "$(echo "$out" | grep -q 'database.url is required' && echo yes || echo no)"
check "외부 DB 주소를 주면 PostgreSQL을 띄우지 않는다" "0" "$(echo "$pg" | grep -c 'postgres:16\|yona-postgresql')"
check "H2면 PostgreSQL을 띄우지 않는다" "0" "$(echo "$h2" | grep -c 'postgres:16\|yona-postgresql')"
# helm upgrade --reuse-values는 예전 차트의 값을 그대로 써서 postgresql 항목이 아예 없다
old="$(render --set postgresql=null --set database.url=jdbc:postgresql://db/yona --set database.existingSecret=mine)"
check "postgresql 값이 없는 예전 설치도 --reuse-values로 올릴 수 있다" "1 0" "$(echo "$old" | grep -c '^kind: StatefulSet') $(echo "$old" | grep -c 'yona-postgresql')"
own="$(render --set postgresql.persistence.size=20Gi --set postgresql.persistence.storageClass=fast)"
python3 - "$own" <<'PY'
import sys, yaml
docs = [d for d in yaml.safe_load_all(sys.argv[1]) if d]
get = lambda k, n: next(d for d in docs if d["kind"] == k and d["metadata"]["name"] == n)
fail = 0
def check(msg, ok):
    global fail
    print(("  ok   " if ok else "  FAIL ") + msg); fail |= (not ok)
app, db = get("StatefulSet", "yona"), get("StatefulSet", "yona-postgresql")
svc, dbsvc, sec = get("Service", "yona"), get("Service", "yona-postgresql"), get("Secret", "yona-db")
aps, dps = app["spec"]["template"]["spec"], db["spec"]["template"]["spec"]
c = dps["containers"][0]
env = {e["name"]: e.get("value") for e in c["env"]}
aenv = {e["name"]: e.get("value") for e in aps["containers"][0]["env"]}
check("Yona가 차트의 PostgreSQL에 연결한다", aenv["SPRING_DATASOURCE_URL"] == "jdbc:postgresql://yona-postgresql:5432/yona" and aenv["SPRING_DATASOURCE_USERNAME"] == env["POSTGRES_USER"] == "yona" and env["POSTGRES_DB"] == "yona")
labels = db["spec"]["template"]["metadata"]["labels"]
matches = lambda sel, lab: all(lab.get(k) == v for k, v in sel.items())
check("Yona 서비스가 PostgreSQL 파드를 고르지 않는다", not matches(svc["spec"]["selector"], labels))
check("PostgreSQL 서비스는 PostgreSQL 파드만 고른다", matches(dbsvc["spec"]["selector"], labels) and not matches(dbsvc["spec"]["selector"], app["spec"]["template"]["metadata"]["labels"]) and dbsvc["spec"]["type"] == "ClusterIP")
check("PostgreSQL 비밀번호는 환경 변수가 아니라 Secret 파일로 준다", env["POSTGRES_PASSWORD_FILE"].startswith("/run/secrets/") and "POSTGRES_PASSWORD" not in env and any(v.get("secret", {}).get("secretName") == "yona-db" for v in dps["volumes"]))
check("비밀번호를 주지 않으면 무작위로 만든다", len(sec["stringData"]["password"]) >= 32)
check("만든 비밀번호는 helm uninstall 뒤에도 남는다(볼륨의 DB와 짝이다)", sec["metadata"]["annotations"]["helm.sh/resource-policy"] == "keep")
vct = db["spec"]["volumeClaimTemplates"][0]["spec"]
check("PostgreSQL 볼륨의 크기와 종류를 값으로 정한다", vct["resources"]["requests"]["storage"] == "20Gi" and vct["storageClassName"] == "fast")
check("볼륨 최상위의 lost+found를 피해 하위 폴더를 쓴다", env["PGDATA"] == "/var/lib/postgresql/data/pgdata")
check("PostgreSQL도 비루트, 읽기 전용 루트, 권한 상승 금지이다", dps["securityContext"]["runAsNonRoot"] and c["securityContext"]["readOnlyRootFilesystem"] and c["securityContext"]["allowPrivilegeEscalation"] is False and c["securityContext"]["capabilities"]["drop"] == ["ALL"])
check("PostgreSQL 이미지는 compose와 같은 버전이다", c["image"] == "postgres:16")
check("PostgreSQL에 시작, 생존, 준비 프로브가 있다", {"startupProbe", "livenessProbe", "readinessProbe"} <= set(c))
check("PostgreSQL이 준비된 뒤에 Yona를 시작한다", "yona-postgresql" in str(aps["initContainers"][0]["command"]))
# PostgreSQL 이미지에는 10001번 계정의 이름이 없어, 사용자를 주지 않은 pg_isready는 접속하지 않고 끝나 영원히 기다린다
check("준비를 기다리는 명령에 사용자 이름을 준다", " -U " in aps["initContainers"][0]["command"][2])
check("PostgreSQL 파드도 서비스 계정 토큰과 서비스 환경 변수를 넣지 않는다", dps["automountServiceAccountToken"] is False and dps["enableServiceLinks"] is False)
sys.exit(fail)
PY
fail=$((fail | $?))
mine="$(render --set database.existingSecret=mine)"
check "기존 Secret을 주면 PostgreSQL과 Yona가 모두 그것을 쓴다" "2 0" "$(echo "$mine" | grep -c 'secretName: mine') $(echo "$mine" | grep -c '^kind: Secret')"
nopw="$(render --set database.type=mariadb --set database.url=jdbc:mariadb://db/yona)"
check "외부 DB에 비밀번호도 기존 Secret도 주지 않으면 오류" "yes" "$(echo "$nopw" | grep -q 'database.existingSecret or database.password is required' && echo yes || echo no)"
# helm template과 Argo CD는 클러스터의 Secret을 볼 수 없으므로, 차트가 쓰는 이름으로 Secret을 직접 만든 설치도 이름을 알려 주어야 한다
check "오류가 직접 만든 Secret의 이름을 주는 방법을 알려 준다" "yes" "$(echo "$nopw" | grep -q 'database.existingSecret=yona-db' && echo yes || echo no)"
long="$(helm template "$(printf 'a%.0s' $(seq 1 53))" "$CHART" 2>&1)"
check "배포 이름이 길어도 이름이 63자를 넘지 않는다" "0 yes" "$(echo "$long" | grep -E '^  name: ' | awk 'length($2) > 63' | wc -l) $(echo "$long" | grep -q 'kind: StatefulSet' && echo yes || echo no)"
# StatefulSet 컨트롤러는 파드 레이블에 <이름>-<해시 10자>를 넣는다. 이름이 52자를 넘으면 레이블이 63자를 넘어 파드가 만들어지지 않는다
sts_names() { helm template "$1" "$CHART" | python3 -c 'import sys, yaml; print(" ".join(sorted(d["metadata"]["name"] for d in yaml.safe_load_all(sys.stdin) if d and d["kind"] == "StatefulSet")))'; }
for n in 36 45 53; do
  check "배포 이름이 ${n}자여도 StatefulSet의 이름은 52자를 넘지 않고 서로 다르다" "2" "$(sts_names "$(printf 'a%.0s' $(seq 1 "$n"))" | tr ' ' '\n' | awk 'length($1) <= 52' | sort -u | wc -l)"
done
check "짧은 배포 이름의 StatefulSet 이름은 그대로이다" "git-yona git-yona-postgresql" "$(sts_names git)"
check "길이 제한에 걸리지 않는 가장 긴 이름도 그대로이다" "$(printf 'a%.0s' $(seq 1 36))-yona $(printf 'a%.0s' $(seq 1 36))-yona-postgresql" "$(sts_names "$(printf 'a%.0s' $(seq 1 36))")"
echo "== kubectl 클라이언트 검증(서버 없이)"
if command -v kubectl >/dev/null 2>&1; then
  echo "$pg" | kubectl apply --dry-run=client --validate=false -f - >/dev/null 2>&1 && echo "  ok   kubectl apply --dry-run=client" || echo "  건너뜀: kubectl이 클러스터 없이 검증하지 못했다"
fi
[ "$fail" -eq 0 ] && echo "Helm 차트 시험 통과" || echo "Helm 차트 시험 실패"
exit "$fail"
