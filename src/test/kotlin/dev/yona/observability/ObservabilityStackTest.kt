package dev.yona.observability

import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 개발용 관측 스택(`observability/`)의 설정이 서버의 기본값과 맞고, 만든 대시보드와 알림 규칙이 뜻대로 동작하는지 확인한다. */
class ObservabilityStackTest {

    private val root = File("observability")
    private fun dashboards(): Map<String, JsonNode> = File(root, "grafana/dashboards").listFiles()!!.filter { it.extension == "json" }.associate { it.nameWithoutExtension to JsonMapper.shared().readTree(it) }

    @Suppress("UNCHECKED_CAST")
    private fun rules(): Map<String, String> {
        val document = Yaml().load<Map<String, Any>>(File(root, "grafana/provisioning/alerting/alert-rules.yaml").readText())
        return (document["groups"] as List<Map<String, Any>>).flatMap { it["rules"] as List<Map<String, Any>> }.associate { rule -> rule["uid"] as String to ((rule["data"] as List<Map<String, Any>>).first()["model"] as Map<String, Any>)["expr"] as String }
    }

    @Test
    fun `대시보드의 패널은 서로 겹치지 않는다`() {
        val overlaps = dashboards().flatMap { (name, board) ->
            val panels = board["panels"].toList().map { p -> p["title"].asString() to listOf("x", "y", "w", "h").map { p["gridPos"][it].asInt() } }
            panels.flatMapIndexed { i, (title, a) -> panels.drop(i + 1).filter { (_, b) -> a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && a[1] < b[1] + b[3] && b[1] < a[1] + a[3] }.map { "$name: $title / ${it.first}" } }
        }
        assertEquals(emptyList(), overlaps)
    }

    @Test
    fun `5xx가 한 번도 없으면 비율 패널은 데이터 없음이 아니라 0이다`() {
        val panel = dashboards().getValue("yona-system")["panels"].toList().first { it["title"].asString() == "HTTP 5xx 비율" }
        assertTrue("or vector(0)" in panel["targets"][0]["expr"].asString(), panel["targets"][0]["expr"].asString())
    }

    @Test
    fun `한 번도 성공하지 않은 작업은 서버가 켜진 시간으로 멈춤을 판단한다`() {
        val stalled = rules().filterKeys { it.startsWith("yona-job-stalled-") }; assertEquals(9, stalled.size)
        // 주기를 식에 쓰는 두 작업은 괄호로 묶은 뒤에 주기를 빼므로 식의 끝을 다음 시험이 확인하고, 나머지는 여기에서 끝까지 확인한다
        val fallback = "or process_uptime_milliseconds\\{[^}]*} / 1000 and on \\(job, instance\\) yona_job_last_success_seconds\\{[^}]*} == 0"
        val (periodic, fixed) = stalled.entries.partition { "yona_job_period_seconds" in it.value }; assertEquals(7, fixed.size)
        fixed.forEach { (uid, expr) -> assertTrue(Regex("$fallback$").containsMatchIn(expr), "$uid: $expr") }
        periodic.forEach { (uid, expr) -> assertTrue(Regex("$fallback\\) - ").containsMatchIn(expr), "$uid: $expr") }
    }

    @Test
    fun `주기를 설정으로 정하는 작업은 내보낸 주기만큼 기다린 뒤에 멈춘 것으로 본다`() {
        val stalled = rules().filterKeys { it.startsWith("yona-job-stalled-") }
        for (task in listOf("notification_mail", "temporary_files_cleanup")) {
            val expr = stalled.getValue("yona-job-stalled-" + task.replace('_', '-'))
            assertTrue(Regex("^\\(.*\\) - on \\(job, instance\\) 2 \\* yona_job_period_seconds\\{[^}]*task=\"$task\"}$").containsMatchIn(expr), expr)
        }
        assertEquals(2, stalled.values.count { "yona_job_period_seconds" in it })
    }

    @Test
    fun `작업 정지 알림의 문구는 이름의 받침과 관계없이 조사가 맞는다`() {
        val summaries = Regex("summary: \"([^\"]*조용히 멈췄거나[^\"]*)\"").findAll(File(root, "grafana/provisioning/alerting/alert-rules.yaml").readText()).map { it.groupValues[1] }.toList()
        assertEquals(9, summaries.size)
        summaries.forEach { assertTrue(Regex(" 작업\\([a-z_]+\\)이 ").containsMatchIn(it), it) }
    }

    @Test
    fun `상태 확인 주소의 기본 포트는 서버의 기본 포트이다`() {
        val compose = Yaml().load<Map<String, Map<String, Map<String, Any>>>>(File(root, "docker-compose.yml").readText())
        assertEquals("\${YONA_HEALTH_URL:-http://host.docker.internal:8080/-_-actuator/health}", (compose.getValue("services").getValue("alloy")["environment"] as Map<*, *>)["YONA_HEALTH_URL"])
    }

    /** Grafana의 비밀번호가 `admin`으로 정해져 있고 나머지는 인증이 없으므로 다른 컴퓨터에 열지 않는다. */
    @Test
    fun `포트는 따로 정하지 않으면 이 컴퓨터에서만 열린다`() {
        val services = Yaml().load<Map<String, Map<String, Map<String, Any>>>>(File(root, "docker-compose.yml").readText()).getValue("services")
        val ports = services.values.flatMap { it["ports"] as? List<*> ?: emptyList<Any>() }.map { it.toString() }
        assertEquals(6, ports.size)
        ports.forEach { assertTrue(it.startsWith("\${YONA_OBS_BIND:-127.0.0.1}:"), it) }
    }

    @Test
    fun `이미지는 판을 정해 쓴다`() {
        val services = Yaml().load<Map<String, Map<String, Map<String, Any>>>>(File(root, "docker-compose.yml").readText()).getValue("services")
        services.forEach { (name, service) -> assertTrue(Regex(":v?\\d+\\.\\d+\\.\\d+$").containsMatchIn(service["image"].toString()), "$name: ${service["image"]}") }
    }
}
