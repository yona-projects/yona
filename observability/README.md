# Yona 관측 스택 (개발용)

Yona가 OTLP로 보내는 지표, 추적, 로그를 Grafana 스택에서 보는 설정이다. 설명과 결정은 `yona-v2-wiki/architecture/observability.md`와 `decisions.md`(D-64)에 있다.

```
docker compose -f observability/docker-compose.yml up -d     # Grafana http://localhost:23000 (admin / admin)
OTEL_EXPORTER_OTLP_ENDPOINT=http://localhost:24318 java -jar yona.jar
```

포트는 이 컴퓨터에서만 열린다. Grafana의 비밀번호가 정해져 있고 나머지에는 인증이 없기 때문이다. 다른 컴퓨터나 컨테이너에서 접속해야 하면 `YONA_OBS_BIND=0.0.0.0`(또는 열 주소)을 주고 띄우되, 믿는 네트워크에서만 쓴다.

대시보드와 알림 규칙을 고치려면 `tools/generate_grafana.py`를 고친 뒤 `python3 observability/tools/generate_grafana.py`를 실행한다.
