package dev.yona.domain.site

import dev.yona.support.TestDatabase
import dev.yona.support.AbstractIntegrationTest
import dev.yona.support.withOtherCubridUser
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.jdbc.core.JdbcTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.sql.Timestamp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 데이터 내보내기와 가져오기(`DataService`)를 검증한다. 가져오기는 테이블을 비우고 다시 채우므로 이 테스트는 트랜잭션으로 감싸지 않고,
 * 시작할 때 내보낸 파일로 끝날 때 원래 상태를 되돌린다.
 *
 * 원본: `app/data/DataService.java`, `app/data/DefaultExchanger.java`, `app/data/exchangers` 아래 클래스들, `docs/ko/spec/export-and-import.md`.
 */
class DataExchangeTest : AbstractIntegrationTest() {

    @Autowired private lateinit var service: DataService
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Value("\${spring.datasource.url}") private lateinit var url: String

    private val mapper = JsonMapper.builder().build()

    /** `value`는 예약어라 따옴표가 필요하다. */
    private val value = if (dev.yona.support.TestDatabase.current == dev.yona.support.TestDatabase.MARIADB) "`value`" else "\"value\""
    private lateinit var baseline: ByteArray

    @BeforeEach
    fun saveBaseline() { baseline = exportBytes() }

    @AfterEach
    fun restoreBaseline() { service.import(ByteArrayInputStream(baseline)) }

    private fun exportBytes(): ByteArray = ByteArrayOutputStream().also { service.export(it) }.toByteArray()

    private fun exported(): JsonNode = mapper.readTree(exportBytes())

    private fun import(json: String) = service.import(ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)))

    /** Cubrid의 예약어(`role`, `size`)는 직접 쓴 SQL에서 대괄호로 감싸야 한다. 엔티티로 만든 SQL은 `auto_quote_keyword`가 감싼다. */
    private fun q(name: String) = TestDatabase.q(name)

    /**
     * 식별 열 `id`에 값을 직접 넣는다. MSSQL은 `IDENTITY_INSERT`를 켠 같은 배치 안에서만 허용하므로 문장을 켜기와 끄기로 감싼다(식별 열이 아닌 `id`는 그대로 넣는다).
     * 가져오기 시험이 가져오기 전의 행을 번호를 정해 미리 넣어 두는 데 쓴다.
     */
    private fun insertWithId(sql: String, vararg args: Any?) {
        val table = Regex("insert into \\[?(\\w+)", RegexOption.IGNORE_CASE).find(sql)!!.groupValues[1]
        val identity = TestDatabase.current == TestDatabase.MSSQL &&
            jdbc.queryForObject("select count(*) from sys.identity_columns where object_id = object_id(?)", Int::class.java, table)!! > 0
        val wrapped = if (identity) "SET IDENTITY_INSERT $table ON; $sql; SET IDENTITY_INSERT $table OFF" else sql
        // Cubrid의 불리언 열은 smallint라서 불리언 값을 숫자로 넘겨야 한다.
        jdbc.update(wrapped, *args.map { if (it is Boolean && TestDatabase.current == TestDatabase.CUBRID) (if (it) 1 else 0).toShort() else it }.toTypedArray())
    }

    private fun count(table: String): Int = jdbc.queryForObject("select count(*) from $table", Int::class.java)!!

    // --- 내보내기 ---

    @Test
    fun `테이블 이름 순서로 쓰고 시퀀스가 있는 테이블은 시퀀스 필드가 이어진다`() {
        val expected = DataTables.all.flatMap { if (it.hasSequence) listOf(it.name, it.sequenceName) else listOf(it.name) }
        assertEquals(expected, exported().propertyNames().toList())
    }

    @Test
    fun `행은 컬럼 순서대로 소문자 키로 쓰고 사용자 테이블은 열네 개 컬럼이다 (v1_6의 열한 개에 R-56-1의 세 개가 더해졌다)`() {
        val users = exported()["N4USER"]
        assertTrue(users.size() >= 1)
        // 내보내기는 행 순서를 정하지 않는다(v1.6도 같다). PostgreSQL은 고친 행이 뒤로 가므로 admin 행을 이름으로 찾는다
        val admin = users.first { it["login_id"].asString() == "admin" }
        assertEquals(
            listOf("id", "name", "login_id", "password", "password_salt", "email", "remember_me", "created_date", "state", "last_state_modified_date", "lang", "is_guest", "english_name", "token"),
            admin.propertyNames().toList()
        )
    }

    @Test
    fun `시각은 에폭 밀리초이고 NULL은 null이며 불린의 NULL은 false이다`() {
        jdbc.update("insert into organization(name, descr, created) values ('dx-org', null, ?)", Timestamp(1_700_000_000_000L))
        insertWithId("insert into ${q("role")}(id, name, active) values (900, 'dx-role', null)")
        val tree = exported()
        val organization = tree["ORGANIZATION"].first { it["name"].asString() == "dx-org" }
        assertEquals(1_700_000_000_000L, organization["created"].asLong())
        assertTrue(organization["descr"].isNull)
        assertFalse(tree["ROLE"].first { it["id"].asLong() == 900L }["active"].asBoolean())
    }

    @Test
    fun `첨부는 컨테이너 종류를 container_type 키로 쓰고 컨테이너 번호는 문자열이다 (R-56-8, v1_6은 content_type 키였다)`() {
        jdbc.update("insert into attachment(name, hash, container_type, mime_type, ${q("size")}, container_id, created_date) values ('a.txt', 'h1', 'ISSUE_POST', 'text/plain', 5, 7, ?)", Timestamp(1_700_000_000_000L))
        val row = exported()["ATTACHMENT"].first { it["name"].asString() == "a.txt" }
        assertEquals("ISSUE_POST", row["container_type"].asString())
        assertTrue(row["container_id"].isString)
        assertEquals("7", row["container_id"].asString())
        assertTrue(row["created_date"].isNumber)
        assertFalse(row.has("content_type"))
    }

    // --- 가져오기 ---

    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `내보낸 파일을 그대로 가져오면 다음 번호를 복원하지 못했다는 경고가 없다`(output: CapturedOutput) {
        service.import(ByteArrayInputStream(baseline))
        assertEquals(emptyList(), Regex("Failed to restore the sequence of \\w+").findAll(output.out).map { it.value }.toList())
    }

    /**
     * Cubrid의 가져오기는 외래 키를 떼었다가 다시 붙인다. 같은 이름의 테이블(`issue`)이 다른 사용자에게도 있으면 같은 키를 두 번 떼려다 경고를 남겼고,
     * 그 사용자에게만 있는 테이블의 키를 조회하다 `Unknown class`로 가져오기 전체가 실패했다.
     */
    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `읽을 수 있는 다른 사용자의 테이블이 있어도 자기 외래 키만 한 번씩 떼었다 붙인다`(output: CapturedOutput) {
        assumeTrue(TestDatabase.current == TestDatabase.CUBRID, "가져올 때 외래 키를 떼는 DB여야 한다")
        fun keys() = jdbc.queryForObject("select count(*) from db_index where owner_name = upper(user) and is_foreign_key = 'YES'", Int::class.java)!!
        val before = keys()
        withOtherCubridUser(url, mapOf("issue" to "id bigint primary key", "neighbor_only" to "id bigint primary key")) {
            val result = service.import(ByteArrayInputStream(baseline))
            assertEquals(emptyList(), result.failed.toList(), "외래 키를 떼지 못하면 부모 테이블을 비우지 못해 실패한다")
            assertFalse(result.aborted)
        }
        assertFalse("Could not detach the foreign key" in output.out, "자기 외래 키를 두 번 떼려 하지 않는다")
        assertTrue(before > 0)
        assertEquals(before, keys(), "뗀 외래 키를 모두 다시 붙인다")
    }

    @Test
    fun `루트가 객체가 아니면 아무것도 바꾸지 않는다`() {
        jdbc.update("insert into label(name, category) values ('keep', 'c')")
        import("[1, 2, 3]")
        assertEquals(1, count("label"))
    }

    @Test
    fun `파일에 있는 테이블만 비우고 다시 채우며 모르는 필드는 건너뛴다`() {
        jdbc.update("insert into label(name, category) values ('old', 'c')")
        jdbc.update("insert into property(name, $value) values ('MAILBOX_LAST_SEEN_UID', 'keep-me')")
        import("""{"UNKNOWN_TABLE": [{"a": 1}], "LABEL": [{"id": 71, "name": "new", "category": "k"}], "LABEL_SEQ": 80}""")
        assertEquals(listOf("new"), jdbc.queryForList("select name from label", String::class.java))
        assertEquals(1, count("property"))
    }

    @Test
    fun `테이블 값이 배열이 아니면 그 테이블을 비우지 않는다 (R-84, v1_6은 비우기만 했다)`() {
        jdbc.update("insert into label(name, category) values ('keep', 'c')")
        import("""{"LABEL": null, "PROPERTY": "x", "UNKNOWN_TABLE": 5}""")
        assertEquals(listOf("keep"), jdbc.queryForList("select name from label", String::class.java))
    }

    @Test
    fun `가져온 뒤 없는 풀 리퀘스트나 사용자나 라벨을 가리키는 담당자와 라벨 연결 행은 정리한다 (X-14)`() {
        // v1.6 파일에는 이 두 테이블이 없어 풀 리퀘스트를 바꿔 가져오면 옛 연결 행이 엉뚱한 번호를 가리킬 수 있다
        import("""{"PULL_REQUEST_ASSIGNEE": [{"pull_request_id": 999001, "user_id": 999002}], "PULL_REQUEST_ISSUE_LABEL": [{"pull_request_id": 999001, "issue_label_id": 999003}]}""")
        assertEquals(0, count("pull_request_assignee"))
        assertEquals(0, count("pull_request_issue_label"))
    }

    @Test
    fun `가져온 뒤 없는 풀 리퀘스트나 사용자를 가리키는 리뷰 요청 행은 정리하고 내보내기에도 들어간다 (X-27)`() {
        import("""{"PULL_REQUEST_REVIEW_REQUEST": [{"pull_request_id": 999001, "user_id": 999002}]}""")
        assertEquals(0, count("pull_request_review_request"))
        assertEquals(true, "PULL_REQUEST_REVIEW_REQUEST" in exported().propertyNames().toList())
    }

    @Test
    fun `내보내기는 임시 저장 리뷰의 임시 댓글과 임시 스레드를 담지 않는다 (X-26)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        fun thread(id: Int, commit: String) = """{"dtype": "ranged", "id": $id, "project_id": 99999, "author_id": null, "author_login_id": null, "author_name": null, "state": "OPEN", "commit_id": "$commit", "path": "x",
            "start_side": null, "start_line": null, "start_column": null, "end_side": null, "end_line": null, "end_column": null, "pull_request_id": null, "created_date": null, "prev_commit_id": null}"""
        fun comment(id: Int, text: String, thread: Int) = """{"id": $id, "contents": "$text", "created_date": null, "author_id": null, "author_login_id": null, "author_name": null, "thread_id": $thread}"""
        val result = import("""{"COMMENT_THREAD": [${thread(9101, "aaa")}, ${thread(9102, "bbb")}], "REVIEW_COMMENT": [${comment(9201, "공개", 9101)}, ${comment(9202, "임시 답글", 9101)}, ${comment(9203, "임시 스레드의 댓글", 9102)}]}""")
        assertEquals(emptyList<String>(), result.failed, result.toString())
        jdbc.update("update comment_thread set pending_date = current_timestamp where id = 9102")
        jdbc.update("update review_comment set pending_date = current_timestamp where id in (9202, 9203)")
        val node = exported()
        assertEquals(listOf(9101L), node.path("COMMENT_THREAD").values().map { row -> row.path("id").asLong() }.filter { id -> id in 9100..9199 })
        assertEquals(listOf(9201L), node.path("REVIEW_COMMENT").values().map { row -> row.path("id").asLong() }.filter { id -> id in 9200..9299 })
    }

    @Test
    fun `담당자와 라벨 연결 테이블도 내보내고 다시 가져온다 (X-14)`() {
        val names = exported().propertyNames().toList()
        assertEquals(true, "PULL_REQUEST_ASSIGNEE" in names && "PULL_REQUEST_ISSUE_LABEL" in names)
    }

    @Test
    fun `리뷰 테이블도 내보내고 가져오며 시퀀스를 함께 쓴다 (X-12)`() {
        val names = exported().propertyNames().toList()
        assertEquals(true, "PULL_REQUEST_REVIEW" in names && "PULL_REQUEST_REVIEW_SEQ" in names, names.toString())
        assertEquals(true, "is_dismissing_stale_approvals" in DataTables.find("PROJECT")!!.columns.map { it.name })
    }

    @Test
    fun `가져온 뒤 없는 풀 리퀘스트를 가리키는 리뷰 행은 정리한다 (X-12)`() {
        import("""{"PULL_REQUEST_REVIEW": [{"id": 1, "pull_request_id": 999001, "author_id": 1, "author_login_id": "x", "verdict": "APPROVED", "contents": null, "created_date": 1700000000000, "dismissed_date": 0, "dismissed_by_login_id": null, "dismissed_reason": null}]}""")
        assertEquals(0, count("pull_request_review"))
    }

    @Test
    fun `풀 리퀘스트는 있고 리뷰 테이블이 없는 옛 파일을 가져오면 남아 있던 리뷰는 비운다 (X-12)`() {
        // 옛 파일의 풀 리퀘스트 번호는 바뀔 수 있어 남은 리뷰가 엉뚱한 요청에 붙으면 안 된다. 리뷰는 승인 집합에서 다시 만든다(D-35 13번)
        insertWithId("insert into pull_request(id, title) values (?, ?)", 777001L, "옛")
        insertWithId("insert into pull_request_review(id, pull_request_id, author_id, author_login_id, verdict, created_date) values (?, ?, ?, ?, ?, current_timestamp)", 1L, 777001L, 1L, "x", "APPROVED")
        import("""{"PULL_REQUEST": [{"id": 777001, "title": "옛"}]}""")
        assertEquals(0, count("pull_request_review"))
    }

    @Test
    fun `v1_6 파일의 프로젝트 행에는 리뷰 해제 설정 키가 없어도 가져오고 켬으로 채운다 (X-12)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        val table = DataTables.find("PROJECT")!!
        val row = table.columns.filter { it.name !in setOf("is_dismissing_stale_approvals", "allow_merge_commit", "allow_squash_merge", "allow_rebase_merge", "default_merge_method") }.joinToString(", ") { c ->
            val value = when (c.type) {
                DataType.STRING, DataType.CLOB -> "\"v\""
                DataType.BOOLEAN -> "false"
                DataType.STRING_LONG -> "\"1\""
                else -> "1"
            }
            "\"${c.key}\": " + if (c.name == "id") "881001" else value
        }
        import("""{"PROJECT": [{$row}]}""")
        assertEquals(true, jdbc.queryForObject("select is_dismissing_stale_approvals from project where id = 881001", Boolean::class.java))
        assertEquals(false, jdbc.queryForObject("select is_using_reviewer_count from project where id = 881001", Boolean::class.java), "있는 키는 그대로 가져온다")
        // 병합 방식 설정(X-28, D-41)이 없는 v1.6 파일은 병합 커밋만 허용으로 읽는다(v1.6 동작)
        assertEquals(true, jdbc.queryForObject("select allow_merge_commit from project where id = 881001", Boolean::class.java))
        assertEquals(false, jdbc.queryForObject("select allow_squash_merge from project where id = 881001", Boolean::class.java))
        assertEquals(false, jdbc.queryForObject("select allow_rebase_merge from project where id = 881001", Boolean::class.java))
        assertEquals("merge", jdbc.queryForObject("select default_merge_method from project where id = 881001", String::class.java))
    }

    @Test
    fun `가져온 뒤 승인 집합에서 리뷰를 다시 만든다 (X-12, D-35 13번)`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881101L, "bfimp", "보정")
        insertWithId("insert into pull_request(id, title, number, created) values (?, ?, ?, current_timestamp)", 881102L, "옛", 1L)
        jdbc.update("insert into pull_request_reviewers(pull_request_id, user_id) values (?, ?)", 881102L, 881101L)
        import("{}")
        assertEquals(1, jdbc.queryForObject("select count(*) from pull_request_review where pull_request_id = 881102 and author_id = 881101 and verdict = 'APPROVED'", Int::class.java))
        import("{}")
        assertEquals(1, jdbc.queryForObject("select count(*) from pull_request_review where pull_request_id = 881102", Int::class.java), "다시 가져와도 중복이 생기지 않는다")
    }

    @Test
    fun `가져온 풀 리퀘스트의 짧은 브랜치 이름을 전체 이름으로 바꾼다 (I-711)`() {
        insertWithId("insert into pull_request(id, title, number, created, from_branch, to_branch) values (?, ?, ?, current_timestamp, ?, ?)", 881103L, "짧은", 1L, "feature", "main")
        import("{}")
        assertEquals("refs/heads/feature refs/heads/main", jdbc.queryForObject("select concat(from_branch, ' ', to_branch) from pull_request where id = 881103", String::class.java))
    }

    @Test
    fun `이슈 댓글은 v1_6 파일처럼 project_id 키가 없어도 이슈의 프로젝트로 채워 가져온다 (R-130)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        val issue = """{"id": 880001, "title": "t", "body": "b", "created_date": 1700000000000, "num_of_comments": 1, "milestone_id": null, "author_id": 1, "author_login_id": "a", "author_name": "A",
            "state": 1, "project_id": 880002, "assignee_id": null, "number": 1, "updated_date": 1700000000000, "due_date": null}"""
        val comment = """{"id": 880003, "created_date": 1700000000000, "author_id": 1, "author_login_id": "a", "author_name": "A", "issue_id": 880001, "contents": "hello"}"""
        val result = import("""{"ISSUE": [$issue], "ISSUE_COMMENT": [$comment]}""")
        assertEquals(listOf("ISSUE", "ISSUE_COMMENT"), result.imported.filter { it.startsWith("ISSUE") })
        assertTrue(result.failed.none { it == "ISSUE_COMMENT" }, result.failed.toString())
        assertEquals(880002L, jdbc.queryForObject("select project_id from issue_comment where id = 880003", Long::class.java))
    }

    private fun issueRow(id: Long, authorId: String, due: String) =
        """{"id": $id, "title": "t", "body": "b", "created_date": 1700000000000, "num_of_comments": 0, "milestone_id": null, "author_id": $authorId, "author_login_id": "a", "author_name": "A",
            "state": 1, "project_id": 880002, "assignee_id": null, "number": $id, "updated_date": 1700000000000, "due_date": $due}"""

    @Test
    fun `DB에서 NULL이 가능한 정수 컬럼은 표시가 없어도 JSON null이면 NULL로 가져온다 (R-56-6, v1_6은 0이 되었다)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        import("""{"ISSUE": [${issueRow(880011, "null", "null")}]}""")
        assertEquals(null, jdbc.queryForObject("select author_id from issue where id = 880011", Long::class.javaObjectType))
    }

    @Test
    fun `시각은 JSON null일 때만 NULL이고 에폭 0은 그대로 가져온다 (R-56-6, v1_6은 0도 NULL로 바꿨다)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        import("""{"ISSUE": [${issueRow(880012, "1", "null")}, ${issueRow(880013, "1", "0")}]}""")
        assertEquals(null, jdbc.queryForObject("select due_date from issue where id = 880012", java.sql.Timestamp::class.java))
        assertEquals(0L, jdbc.queryForObject("select due_date from issue where id = 880013", java.sql.Timestamp::class.java)!!.time)
    }

    @Test
    fun `사용자와 이슈의 빠졌던 컬럼도 내보낸다 (R-56-1, v1_6 교환기는 다루지 않았다)`() {
        val exported = exported()
        val user = exported["N4USER"].first()
        listOf("is_guest", "english_name", "token").forEach { assertTrue(user.has(it), "N4USER.$it") }
        TestDatabase.assumeOrphanRowsSurviveImport()
        import("""{"ISSUE": [{"id": 880051, "title": "exp", "body": "b", "created_date": 1700000000000, "num_of_comments": 0, "milestone_id": null, "author_id": 1, "author_login_id": "a", "author_name": "A",
            "state": 1, "project_id": 880002, "assignee_id": null, "number": 880051, "updated_date": 1700000000000, "due_date": null, "is_draft": true, "weight": 2}]}""")
        val issue = exported()["ISSUE"].first { it["title"].asString() == "exp" }
        listOf("is_draft", "weight", "parent_id", "updated_by_author_id", "history").forEach { assertTrue(issue.has(it), "ISSUE.$it") }
        assertTrue(issue["is_draft"].asBoolean()); assertEquals(2, issue["weight"].asInt())
    }

    @Test
    fun `사용자와 이슈의 빠졌던 컬럼을 가져오고 옛 v1_6 파일에 없으면 기본값이 된다 (R-56-1)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        fun issue(id: Long, extra: String) = """{"id": $id, "title": "t$id", "body": "b", "created_date": 1700000000000, "num_of_comments": 0, "milestone_id": null, "author_id": 1, "author_login_id": "a", "author_name": "A",
            "state": 1, "project_id": 880002, "assignee_id": null, "number": $id, "updated_date": 1700000000000, "due_date": null$extra}"""
        import("""{"ISSUE": [${issue(880031, "")}, ${issue(880032, ""","is_draft": true, "weight": 3, "parent_id": 880031, "updated_by_author_id": 1, "history": "[]" """)}]}""")
        assertEquals(false, jdbc.queryForObject("select is_draft from issue where id = 880031", Boolean::class.java), "v1.6 파일에 없으면 초안이 아니다")
        assertEquals(0, jdbc.queryForObject("select weight from issue where id = 880031", Int::class.java))
        assertEquals(null, jdbc.queryForObject("select parent_id from issue where id = 880031", Long::class.javaObjectType))
        assertEquals(true, jdbc.queryForObject("select is_draft from issue where id = 880032", Boolean::class.java))
        assertEquals(3, jdbc.queryForObject("select weight from issue where id = 880032", Int::class.java))
        assertEquals(880031L, jdbc.queryForObject("select parent_id from issue where id = 880032", Long::class.java))
        import("""{"N4USER": [{"id": 880041, "name": "n", "login_id": "u880041", "password": "", "password_salt": "", "email": "u880041@x.test", "remember_me": false, "created_date": 1700000000000, "state": "ACTIVE", "last_state_modified_date": null, "lang": "ko-KR"},
            {"id": 880042, "name": "n", "login_id": "u880042", "password": "", "password_salt": "", "email": "u880042@x.test", "remember_me": false, "created_date": 1700000000000, "state": "ACTIVE", "last_state_modified_date": null, "lang": "ko-KR", "is_guest": true, "english_name": "Eng", "token": "tok"}]}""")
        assertEquals(false, jdbc.queryForObject("select is_guest from n4user where id = 880041", Boolean::class.java))
        assertEquals(true, jdbc.queryForObject("select is_guest from n4user where id = 880042", Boolean::class.java))
        assertEquals("Eng", jdbc.queryForObject("select english_name from n4user where id = 880042", String::class.java))
        assertEquals("tok", jdbc.queryForObject("select token from n4user where id = 880042", String::class.java))
    }

    @Test
    fun `v1_6 파일에 is_draft가 없어도 초안 상태의 이슈는 초안으로 가져온다 (v1_6 파일은 초안 표시를 내보내지 않았다)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        fun issue(id: Long, state: Int, extra: String = "") = """{"id": $id, "title": "t$id", "body": "b", "created_date": 1700000000000, "num_of_comments": 0, "milestone_id": null, "author_id": 1, "author_login_id": "a", "author_name": "A",
            "state": $state, "project_id": 880002, "assignee_id": null, "number": $id, "updated_date": 1700000000000, "due_date": null$extra}"""
        // 7은 State.DRAFT이다. v1.6은 초안을 만들 때 isDraft와 state를 함께 정한다(IssueApp.java:614)
        import("""{"ISSUE": [${issue(880051, 7)}, ${issue(880052, 1)}, ${issue(880053, 7, ""","is_draft": false """)}]}""")
        assertEquals(true, jdbc.queryForObject("select is_draft from issue where id = 880051", Boolean::class.java), "초안 상태이고 키가 없으면 초안이다. 아니면 남의 초안이 공개된다")
        assertEquals(false, jdbc.queryForObject("select is_draft from issue where id = 880052", Boolean::class.java), "초안 상태가 아니면 초안이 아니다")
        assertEquals(false, jdbc.queryForObject("select is_draft from issue where id = 880053", Boolean::class.java), "키가 있으면 파일의 값을 그대로 따른다")
    }

    @Test
    fun `즐겨찾기, 웹훅, 감사 같은 사용자 데이터 테이블도 내보내고 가져온다 (R-56-2)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        val json = """{
          "PROJECT": [{"id": 880100, "name": "dxp", "overview": "o", "vcs": "GIT", "siteurl": "s", "owner": "dxo", "created_date": 1700000000000, "last_issue_number": 0, "last_posting_number": 0,
            "original_project_id": null, "last_pushed_date": null, "is_using_reviewer_count": false, "default_reviewer_count": 0, "organization_id": null, "project_scope": "PUBLIC"}],
          "FAVORITE_PROJECT": [{"id": 880101, "project_id": 880100, "user_id": 1, "owner": "dxo", "project_name": "dxp"}],
          "RECENT_PROJECT": [{"id": 880102, "project_id": 880100, "user_id": 1, "owner": "dxo", "project_name": "dxp"}],
          "USER_SETTING": [{"id": 880103, "user_id": 1, "login_default_page": "/"}],
          "TITLE_HEAD": [{"id": 880104, "frequency": 3, "project_id": 880100, "head_keyword": "버그"}],
          "WEBHOOK": [{"id": 880105, "git_push": true, "webhook_type": 1, "created_at": 1700000000000, "project_id": 880100, "secret": "s3cret", "payload_url": "https://example.test/hook"}],
          "WEBHOOK_THREAD": [{"id": 880106, "created_at": 1700000000000, "webhook_id": 880105, "resource_type": "ISSUE_POST", "thread_id": "t1", "resource_id": "9"}],
          "AUDIT_LOG": [{"id": 880107, "actor_type": 0, "outcome": 0, "actor_id": 1, "created_at": 1700000000000, "organization_id": null, "project_id": null, "redacted_at": null, "token_id": null,
            "target_type": "project", "content_hash": "c", "hash": "h2", "ip": "127.0.0.1", "prev_hash": "h1", "request_id": "r", "action": "project.created", "user_agent": "ua", "token_scopes": null,
            "actor_login": "admin", "target_id": "880100", "target_label": "dxo/dxp", "details": "{}"}],
          "AUDIT_CHAIN_HEAD": [{"id": 1, "last_id": 880107, "pruned_through_id": 0, "last_hash": "h2", "pruned_hash": ""}],
          "AUDIT_STREAM_CURSOR": [{"name": "stream1", "failures": 2, "last_error_at": null, "last_id": 5, "last_sent_at": 1700000000000, "last_error": null}]
        }"""
        val result = import(json)
        assertTrue(result.failed.isEmpty(), "실패한 테이블: ${result.failed}")
        val exported = exported()
        fun row(table: String, key: String, value: Long) = exported[table].first { it[key].asLong() == value }
        assertEquals("dxp", row("FAVORITE_PROJECT", "id", 880101)["project_name"].asString())
        assertEquals("/", row("USER_SETTING", "id", 880103)["login_default_page"].asString())
        assertEquals(3, row("TITLE_HEAD", "id", 880104)["frequency"].asInt())
        val hook = row("WEBHOOK", "id", 880105)
        assertEquals("s3cret", hook["secret"].asString(), "웹훅 비밀 값도 내보낸다(백업에는 비밀 값이 있어야 이전한 사이트에서 서명 검증이 이어진다)")
        assertEquals("https://example.test/hook", hook["payload_url"].asString()); assertTrue(hook["git_push"].asBoolean())
        assertEquals("t1", row("WEBHOOK_THREAD", "id", 880106)["thread_id"].asString())
        assertEquals("h2", row("AUDIT_LOG", "id", 880107)["hash"].asString())
        assertEquals("{}", row("AUDIT_LOG", "id", 880107)["details"].asString())
        assertEquals(880107L, row("AUDIT_CHAIN_HEAD", "id", 1)["last_id"].asLong())
        assertEquals(2, exported["AUDIT_STREAM_CURSOR"].first { it["name"].asString() == "stream1" }["failures"].asInt())
    }

    @Test
    fun `부모 테이블은 있고 사용자 데이터 테이블이 없는 v1_6 파일을 가져오면 남아 있던 행을 비운다 (R-56-2)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        val first = """{"PROJECT": [{"id": 880109, "name": "dxz", "overview": "o", "vcs": "GIT", "siteurl": "s", "owner": "dxo", "created_date": 1700000000000, "last_issue_number": 0, "last_posting_number": 0,
            "original_project_id": null, "last_pushed_date": null, "is_using_reviewer_count": false, "default_reviewer_count": 0, "organization_id": null, "project_scope": "PUBLIC"}]}"""
        import(first)
        jdbc.update("insert into favorite_project(project_id, user_id, owner, project_name) values (880109, 1, 'o', 'p')")
        jdbc.update("insert into title_head(project_id, frequency, head_keyword) values (880109, 1, 'k')")
        assertEquals(1, count("favorite_project"))
        import("""{"PROJECT": [{"id": 880110, "name": "dxq", "overview": "o", "vcs": "GIT", "siteurl": "s", "owner": "dxo", "created_date": 1700000000000, "last_issue_number": 0, "last_posting_number": 0,
            "original_project_id": null, "last_pushed_date": null, "is_using_reviewer_count": false, "default_reviewer_count": 0, "organization_id": null, "project_scope": "PUBLIC"}]}""")
        assertEquals(0, count("favorite_project"), "바뀐 프로젝트 번호에 엉뚱하게 붙지 않도록 비운다")
        assertEquals(0, count("title_head"))
    }

    @Test
    fun `빠졌던 컬럼도 내보내고 옛 파일에 없으면 기본값으로 가져온다 (R-56-2)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        val project = """{"id": 880120, "name": "dxr", "overview": "o", "vcs": "GIT", "siteurl": "s", "owner": "dxo", "created_date": 1700000000000, "last_issue_number": 0, "last_posting_number": 0,
            "original_project_id": null, "last_pushed_date": null, "is_using_reviewer_count": false, "default_reviewer_count": 0, "organization_id": null, "project_scope": "PUBLIC"%s}"""
        import("""{"PROJECT": [${project.format("")}, ${project.format(""","is_code_accessible_member_only": true, "previous_name": "old", "previous_owner_login_id": "oo", "previous_name_changed_time": 1700000000000""").replace("880120", "880121").replace("dxr", "dxs")}]}""")
        assertEquals(false, jdbc.queryForObject("select is_code_accessible_member_only from project where id = 880120", Boolean::class.java))
        assertEquals(null, jdbc.queryForObject("select previous_name from project where id = 880120", String::class.java))
        assertEquals(true, jdbc.queryForObject("select is_code_accessible_member_only from project where id = 880121", Boolean::class.java))
        assertEquals("old", jdbc.queryForObject("select previous_name from project where id = 880121", String::class.java))
        assertEquals(1_700_000_000_000L, jdbc.queryForObject("select previous_name_changed_time from project where id = 880121", Long::class.java))
        val exported = exported()["PROJECT"].first { it["id"].asLong() == 880121L }
        listOf("is_code_accessible_member_only", "previous_name", "previous_owner_login_id", "previous_name_changed_time").forEach { assertTrue(exported.has(it), it) }
        // 글 댓글의 project_id는 글의 프로젝트로 채운다(이슈 댓글과 같다). 안 채우면 NOT NULL 위반으로 테이블이 실패했다
        val posting = """{"id": 880130, "title": "p", "body": "b", "created_date": 1700000000000, "num_of_comments": 1, "author_id": 1, "author_login_id": "a", "author_name": "A", "project_id": 880120, "number": 1, "notice": false, "updated_date": 1700000000000, "readme": false}"""
        val comment = """{"id": 880131, "created_date": 1700000000000, "author_id": 1, "author_login_id": "a", "author_name": "A", "posting_id": 880130, "contents": "c"}"""
        val result = import("""{"POSTING": [$posting], "POSTING_COMMENT": [$comment]}""")
        assertTrue(result.failed.isEmpty(), "실패한 테이블: ${result.failed}")
        assertEquals(880120L, jdbc.queryForObject("select project_id from posting_comment where id = 880131", Long::class.java))
    }

    @Test
    fun `첨부의 컨테이너 종류는 container_type 키로 쓰고 옛 content_type 키도 읽는다 (R-56-8)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        fun row(id: Long, key: String) = """{"id": $id, "name": "a$id.txt", "hash": "h$id", "$key": "ISSUE_POST", "mime_type": "text/plain", "size": 1, "container_id": "7", "created_date": 1700000000000}"""
        import("""{"ATTACHMENT": [${row(880021, "container_type")}, ${row(880022, "content_type")}]}""")
        assertEquals(listOf("ISSUE_POST", "ISSUE_POST"), jdbc.queryForList("select container_type from attachment where id in (880021, 880022) order by id", String::class.java))
    }

    @Test
    fun `내보내기는 v1_6과 같이 이슈 댓글에 project_id 키를 쓰지 않는다 (R-130)`() {
        val first = exported()["ISSUE_COMMENT"].firstOrNull()
        if (first != null) assertFalse(first.propertyNames().toList().contains("project_id"), first.propertyNames().toList().toString())
        assertEquals(listOf("id", "created_date", "author_id", "author_login_id", "author_name", "issue_id", "contents", "parent_comment_id"), DataTables.find("ISSUE_COMMENT")!!.columns.filter { it.derivedFrom == null }.map { it.name })
    }

    @Test
    fun `프로젝트 메뉴 설정은 v1_6 파일처럼 wiki 키가 없어도 꺼짐으로 가져온다 (D-61)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        val project = """{"id": 880010, "name": "wk", "owner": "a", "overview": "", "vcs": "GIT", "is_public": true, "created_date": 1700000000000, "last_issue_number": 0, "last_posting_number": 0}"""
        val menu = """{"id": 880011, "project_id": 880010, "code": true, "issue": true, "pull_request": true, "review": true, "milestone": true, "board": true}"""
        val result = import("""{"PROJECT": [$project], "PROJECT_MENU_SETTING": [$menu]}""")
        assertTrue(result.failed.none { it == "PROJECT_MENU_SETTING" }, result.failed.toString())
        assertEquals(false, jdbc.queryForObject("select wiki from project_menu_setting where id = 880011", Boolean::class.java))
    }

    @Test
    fun `프로젝트 메뉴 설정을 내보낼 때 wiki 컬럼이 들어 있다 (D-61)`() {
        assertEquals(listOf("id", "project_id", "code", "issue", "pull_request", "review", "milestone", "board", "wiki"), DataTables.find("PROJECT_MENU_SETTING")!!.columns.map { it.name })
    }

    @Test
    fun `토큰 테이블도 내보내고 가져오며 시퀀스를 함께 쓴다 (X-5)`() {
        val names = exported().propertyNames().toList()
        assertEquals(true, "API_TOKEN" in names && "API_TOKEN_SEQ" in names, names.toString())
    }

    @Test
    fun `가져온 뒤 없는 사용자를 가리키는 토큰 행은 정리한다 (X-5)`() {
        import("""{"API_TOKEN": [{"id": 1, "user_id": 999001, "name": "x", "token_hash": "abc", "token_prefix": "yona", "scopes": "repo", "is_legacy": false, "created_date": 1700000000000, "expires_date": 0, "last_used_date": 0}]}""")
        assertEquals(0, count("api_token"))
    }

    @Test
    fun `사용자는 있고 토큰 테이블이 없는 옛 파일을 가져오면 남아 있던 토큰은 비운다 (X-5)`() {
        // v1.6의 사용자 내보내기에는 `token` 열이 없으므로(옛 파일로 가져오면 토큰을 잃는 것은 v1.6과 같다) 이관할 값도 없다.
        // 옛 파일의 사용자 번호가 바뀔 수 있어 남은 토큰이 엉뚱한 사용자에 붙지 않게 비운다
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881201L, "tkold", "옛")
        insertWithId("insert into api_token(id, user_id, name, token_hash, token_prefix, is_legacy, created_date) values (?, ?, ?, ?, ?, ?, current_timestamp)", 1L, 881201L, "남은", "h", "p", false)
        jdbc.update("insert into api_token_scope(api_token_id, scope) values (?, ?)", 1L, "repo")
        val row = DataTables.find("N4USER")!!.columns.joinToString(", ") { c ->
            val value = when (c.name) {
                "id" -> "881201"
                "login_id" -> "\"tkold\""
                else -> when (c.type) {
                    DataType.STRING, DataType.CLOB -> "\"v${c.name}\""
                    DataType.BOOLEAN -> "false"
                    DataType.STRING_LONG -> "\"1\""
                    else -> "1"
                }
            }
            "\"${c.key}\": $value"
        }
        import("""{"N4USER": [{$row}]}""")
        assertEquals(0, jdbc.queryForObject("select count(*) from api_token", Int::class.java))
        assertEquals(0, jdbc.queryForObject("select count(*) from api_token_scope", Int::class.java), "범위 행도 함께 비운다")
    }

    @Test
    fun `토큰의 범위는 범위당 한 행의 API_TOKEN_SCOPE 테이블로 내보내고 가져온다 (D-126)`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881301L, "tkscope", "범위")
        insertWithId("insert into api_token(id, user_id, name, token_hash, token_prefix, is_legacy, created_date) values (?, ?, ?, ?, ?, ?, current_timestamp)", 881302L, 881301L, "범위 토큰", "hx", "px", false)
        jdbc.update("insert into api_token_scope(api_token_id, scope) values (?, ?)", 881302L, "read:user")
        jdbc.update("insert into api_token_scope(api_token_id, scope) values (?, ?)", 881302L, "repo")
        val tree = exported()
        assertEquals(setOf("read:user", "repo"), tree.get("API_TOKEN_SCOPE").filter { it.get("api_token_id").asLong() == 881302L }.map { it.get("scope").asText() }.toSet())
        assertEquals(false, tree.get("API_TOKEN").any { it.has("scopes") }, "문자열 범위 열은 내보내지 않는다")
        import(ByteArrayOutputStream().also { service.export(it) }.toString(Charsets.UTF_8))
        assertEquals(listOf("read:user", "repo"), jdbc.queryForList("select scope from api_token_scope where api_token_id = 881302 order by scope", String::class.java))
    }

    @Test
    fun `GPG 키 테이블도 내보내고 가져오며 시퀀스를 함께 쓴다 (X-4)`() {
        val names = exported().propertyNames().toList()
        assertEquals(true, "GPG_KEY" in names && "GPG_KEY_SEQ" in names, names.toString())
    }

    @Test
    fun `가져온 뒤 없는 사용자를 가리키는 GPG 키 행은 정리한다 (X-4)`() {
        import("""{"GPG_KEY": [{"id": 1, "user_id": 999001, "parent_id": null, "name": "x", "fingerprint": "AB", "key_id": "CD", "public_key": "k", "emails": "", "can_sign": true, "created_date": 1700000000000, "expires_date": 0}]}""")
        assertEquals(0, count("gpg_key"))
    }

    @Test
    fun `사용자는 있고 GPG 키 테이블이 없는 옛 파일을 가져오면 남아 있던 키는 비운다 (X-4)`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881301L, "gkold", "옛")
        insertWithId("insert into gpg_key(id, user_id, name, fingerprint, key_id, public_key, can_sign, created_date) values (?, ?, ?, ?, ?, ?, ?, current_timestamp)", 1L, 881301L, "남은", "FP1", "KID1", "k", true)
        val row = DataTables.find("N4USER")!!.columns.joinToString(", ") { c ->
            val value = when (c.name) {
                "id" -> "881301"
                "login_id" -> "\"gkold\""
                else -> when (c.type) {
                    DataType.STRING, DataType.CLOB -> "\"v${c.name}\""
                    DataType.BOOLEAN -> "false"
                    DataType.STRING_LONG -> "\"1\""
                    else -> "1"
                }
            }
            "\"${c.key}\": $value"
        }
        import("""{"N4USER": [{$row}]}""")
        assertEquals(0, count("gpg_key"))
    }

    @Test
    fun `하위 키가 있는 GPG 키 행을 내보내고 다시 가져온다 (X-4)`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881302L, "gkrt", "왕복")
        insertWithId("insert into gpg_key(id, user_id, name, fingerprint, key_id, public_key, emails, can_sign, created_date) values (?, ?, ?, ?, ?, ?, ?, ?, current_timestamp)", 11L, 881302L, "주", "FPA", "KIDA", "armored", "a@example.com", true)
        insertWithId("insert into gpg_key(id, user_id, parent_id, fingerprint, key_id, can_sign, created_date) values (?, ?, ?, ?, ?, ?, current_timestamp)", 12L, 881302L, 11L, "FPB", "KIDB", true)
        val bytes = exportBytes()
        jdbc.update("delete from gpg_key where parent_id is not null"); jdbc.update("delete from gpg_key")
        service.import(ByteArrayInputStream(bytes))
        assertEquals(listOf("FPA", "FPB"), jdbc.queryForList("select fingerprint from gpg_key where user_id = 881302 order by id", String::class.java))
        assertEquals(11L, jdbc.queryForObject("select parent_id from gpg_key where id = 12", Long::class.java))
    }

    @Test
    fun `가져온 뒤 없는 사용자와 없는 프로젝트를 가리키는 SSH 키와 배포 키 행은 정리한다 (X-3)`() {
        import("""{"SSH_KEY": [{"id": 1, "user_id": 999002, "name": "x", "fingerprint": "SHA256:a", "key_type": "ssh-ed25519", "public_key": "k", "created_date": 1700000000000}],
            "DEPLOY_KEY": [{"id": 1, "project_id": 999003, "name": "x", "fingerprint": "SHA256:b", "key_type": "ssh-ed25519", "public_key": "k", "read_only": true, "created_date": 1700000000000}]}""")
        assertEquals(0, count("ssh_key")); assertEquals(0, count("deploy_key"))
    }

    @Test
    fun `SSH 키와 배포 키를 내보내고 다시 가져온다 (X-3)`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881303L, "skrt", "왕복")
        insertWithId("insert into project(id, name, owner) values (?, ?, ?)", 881304L, "skrt-project", "skrt")
        insertWithId("insert into ssh_key(id, user_id, name, fingerprint, key_type, public_key, created_date) values (?, ?, ?, ?, ?, ?, current_timestamp)", 21L, 881303L, "노트북", "SHA256:RT1", "ssh-ed25519", "ssh-ed25519 AAAA")
        insertWithId("insert into deploy_key(id, project_id, name, fingerprint, key_type, public_key, read_only, created_date) values (?, ?, ?, ?, ?, ?, ?, current_timestamp)", 22L, 881304L, "배포", "SHA256:RT2", "ssh-ed25519", "ssh-ed25519 BBBB", false)
        val bytes = exportBytes()
        jdbc.update("delete from ssh_key"); jdbc.update("delete from deploy_key")
        service.import(ByteArrayInputStream(bytes))
        assertEquals(listOf("SHA256:RT1"), jdbc.queryForList("select fingerprint from ssh_key where user_id = 881303", String::class.java))
        assertEquals(false, jdbc.queryForObject("select read_only from deploy_key where id = 22", Boolean::class.java))
    }

    @Test
    fun `가져온 뒤 없는 사용자를 가리키는 2단계 인증 행은 정리한다 (X-2)`() {
        import("""{"TWO_FACTOR_CREDENTIAL": [{"id": 1, "user_id": 999011, "type": "TOTP", "name": "x", "secret_encrypted": "v1.a.b", "confirmed": true, "last_used_step": 0, "created_date": 1700000000000, "last_used_date": 0}],
            "TWO_FACTOR_BACKUP_CODE": [{"id": 1, "user_id": 999011, "code_hash": "h", "used_date": 0, "created_date": 1700000000000}],
            "KNOWN_DEVICE": [{"id": 1, "user_id": 999011, "token_hash": "t", "name": "n", "ip": "1.1.1.1", "created_date": 1700000000000, "last_used_date": 0, "expires_date": 1800000000000}]}""")
        assertEquals(0, count("two_factor_credential")); assertEquals(0, count("two_factor_backup_code")); assertEquals(0, count("known_device"))
    }

    @Test
    fun `2단계 인증 데이터를 내보내고 다시 가져온다 (X-2)`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881311L, "tfrt", "왕복")
        insertWithId("insert into two_factor_credential(id, user_id, type, name, secret_encrypted, confirmed, last_used_step, created_date) values (?, ?, ?, ?, ?, ?, ?, current_timestamp)", 31L, 881311L, "TOTP", "TOTP", "v1.iv.ct", true, 55L)
        insertWithId("insert into two_factor_backup_code(id, user_id, code_hash, created_date) values (?, ?, ?, current_timestamp)", 32L, 881311L, "hash1")
        insertWithId("insert into known_device(id, user_id, token_hash, name, ip, created_date, expires_date) values (?, ?, ?, ?, ?, current_timestamp, current_timestamp)", 33L, 881311L, "tok1", "Firefox", "10.0.0.1")
        val bytes = exportBytes()
        jdbc.update("delete from known_device"); jdbc.update("delete from two_factor_backup_code"); jdbc.update("delete from two_factor_credential")
        service.import(ByteArrayInputStream(bytes))
        assertEquals(55L, jdbc.queryForObject("select last_used_step from two_factor_credential where id = 31", Long::class.java))
        assertEquals("hash1", jdbc.queryForObject("select code_hash from two_factor_backup_code where id = 32", String::class.java))
        assertEquals("Firefox", jdbc.queryForObject("select name from known_device where id = 33", String::class.java))
    }

    @Test
    fun `가져온 뒤 없는 사용자가 소유한 OAuth 앱 행은 정리한다 (X-1)`() {
        import("""{"OAUTH_CLIENT": [{"id": 1, "client_id": "yona_app_orphan", "name": "x", "description": "", "home_url": "", "redirect_uris": "https://a.example/cb", "confidential": true, "secret_hash": "h", "allowed_scopes": "read:user", "registration": "USER", "owner_type": "USER", "owner_id": 999021, "created_date": 1700000000000, "updated_date": 0, "fetched_date": 0, "expires_date": 0}]}""")
        assertEquals(0, count("oauth_client"))
    }

    @Test
    fun `OAuth 앱을 내보내고 다시 가져온다 (X-1)`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881411L, "oarnd", "왕복")
        insertWithId("insert into oauth_client(id, client_id, name, redirect_uris, confidential, secret_hash, allowed_scopes, registration, owner_type, owner_id, created_date) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, current_timestamp)", 41L, "yona_app_rt", "왕복 앱", "https://a.example/cb", true, "hash-rt", "read:user", "USER", "USER", 881411L)
        val bytes = exportBytes()
        jdbc.update("delete from oauth_client")
        service.import(ByteArrayInputStream(bytes))
        assertEquals("왕복 앱", jdbc.queryForObject("select name from oauth_client where id = 41", String::class.java))
        assertEquals("hash-rt", jdbc.queryForObject("select secret_hash from oauth_client where id = 41", String::class.java))
    }

    @Test
    fun `사내 로그인 설정(LDAP, OIDC, SAML 2)을 내보내고 다시 가져온다 (X-16, D-82)`() {
        jdbc.update("delete from ldap_settings"); jdbc.update("delete from oidc_sso_settings"); jdbc.update("delete from saml2_sso_settings")
        insertWithId("insert into ldap_settings(id, enabled, protocol, host, port, base_dn, login_property, use_email_base_login, fallback_to_local_login, updated_date) values (1, ?, ?, ?, ?, ?, ?, ?, ?, current_timestamp)", true, "ldaps", "ldap.rt.example", "636", "ou=rt,dc=example", "uid", false, true)
        insertWithId("insert into oidc_sso_settings(id, enabled, display_name, issuer_uri, client_id, client_secret, scopes, auto_create, link_by_email, clock_skew_seconds, discovery_json, updated_date) values (1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, current_timestamp)",
            true, "왕복 OIDC", "https://idp.rt.example", "rt-client", "v1.iv.secret", "openid email", true, true, 90, "{\"issuer\":\"https://idp.rt.example\"}")
        insertWithId("insert into saml2_sso_settings(id, enabled, display_name, idp_entity_id, idp_sso_url, idp_certificates, sp_private_key, sp_certificate, initiate_enabled, sign_requests, clock_skew_seconds, updated_date) values (1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, current_timestamp)",
            true, "왕복 SAML", "https://idp.rt.example/metadata", "https://idp.rt.example/sso", "-----BEGIN CERTIFICATE-----\nAAA\n-----END CERTIFICATE-----", "v1.iv.key", "-----BEGIN CERTIFICATE-----\nBBB\n-----END CERTIFICATE-----", true, false, 45)
        val bytes = exportBytes()
        jdbc.update("delete from ldap_settings"); jdbc.update("delete from oidc_sso_settings"); jdbc.update("delete from saml2_sso_settings")
        service.import(ByteArrayInputStream(bytes))
        assertEquals("ldap.rt.example", jdbc.queryForObject("select host from ldap_settings where id = 1", String::class.java))
        assertEquals("ldaps", jdbc.queryForObject("select protocol from ldap_settings where id = 1", String::class.java))
        assertEquals("v1.iv.secret", jdbc.queryForObject("select client_secret from oidc_sso_settings where id = 1", String::class.java))
        assertEquals(90, jdbc.queryForObject("select clock_skew_seconds from oidc_sso_settings where id = 1", Int::class.java))
        assertEquals("{\"issuer\":\"https://idp.rt.example\"}", jdbc.queryForObject("select discovery_json from oidc_sso_settings where id = 1", String::class.java))
        assertEquals("v1.iv.key", jdbc.queryForObject("select sp_private_key from saml2_sso_settings where id = 1", String::class.java))
        assertEquals("https://idp.rt.example/sso", jdbc.queryForObject("select idp_sso_url from saml2_sso_settings where id = 1", String::class.java))
        jdbc.update("delete from ldap_settings"); jdbc.update("delete from oidc_sso_settings"); jdbc.update("delete from saml2_sso_settings")
    }

    @Test
    fun `사내 로그인 설정 테이블이 없는 옛 파일을 가져와도 지금 설정은 그대로이다 (X-16)`() {
        jdbc.update("delete from ldap_settings")
        insertWithId("insert into ldap_settings(id, enabled, protocol, host, port, base_dn, updated_date) values (1, ?, ?, ?, ?, ?, current_timestamp)", true, "ldap", "keep.example", "389", "dc=keep")
        import("""{"label": [{"id": 73, "name": "old", "category": null}]}""")
        assertEquals("keep.example", jdbc.queryForObject("select host from ldap_settings where id = 1", String::class.java))
        jdbc.update("delete from ldap_settings")
    }

    @Test
    fun `LFS 잠금과 조직 OAuth 정책과 승인을 내보내고 다시 가져온다 (X-8, X-39)`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881511L, "lfsrt", "잠금")
        insertWithId("insert into project(id, name, owner) values (?, ?, ?)", 881512L, "lfsrt", "lfsrt")
        insertWithId("insert into organization(id, name, descr, created) values (?, ?, null, current_timestamp)", 881513L, "orgrt")
        insertWithId("insert into oauth_client(id, client_id, name, redirect_uris, confidential, secret_hash, allowed_scopes, registration, owner_type, owner_id, created_date) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, current_timestamp)", 881514L, "yona_app_lfsrt", "앱", "https://a.example/cb", true, "h", "read:user", "USER", "USER", 881511L)
        insertWithId("insert into lfs_lock(id, project_id, path, path_hash, owner_user_id, ref_name, locked_date) values (?, ?, ?, ?, ?, ?, current_timestamp)", 61L, 881512L, "a/b.psd", "hash-rt-1", 881511L, "refs/heads/master")
        insertWithId("insert into organization_oauth_policy(organization_id, restricted, updated_date, updated_by) values (?, ?, current_timestamp, ?)", 881513L, true, 881511L)
        insertWithId("insert into organization_oauth_approval(id, organization_id, client_row_id, state, decided_by, decided_date) values (?, ?, ?, ?, ?, current_timestamp)", 62L, 881513L, 881514L, "APPROVED", 881511L)
        val bytes = exportBytes()
        jdbc.update("delete from lfs_lock"); jdbc.update("delete from organization_oauth_policy"); jdbc.update("delete from organization_oauth_approval")
        service.import(ByteArrayInputStream(bytes))
        assertEquals("a/b.psd", jdbc.queryForObject("select path from lfs_lock where id = 61", String::class.java))
        assertEquals(true, jdbc.queryForObject("select restricted from organization_oauth_policy where organization_id = 881513", Boolean::class.java))
        assertEquals("APPROVED", jdbc.queryForObject("select state from organization_oauth_approval where id = 62", String::class.java))
    }

    @Test
    fun `가져온 뒤 없는 프로젝트나 조직이나 앱을 가리키는 LFS 잠금과 조직 OAuth 행은 정리한다 (X-8, X-39)`() {
        import("""{"LFS_LOCK": [{"id": 1, "project_id": 999021, "path": "x", "path_hash": "h", "owner_user_id": 999022, "ref_name": null, "locked_date": 1700000000000}],
            "ORGANIZATION_OAUTH_POLICY": [{"organization_id": 999023, "restricted": true, "updated_date": 1700000000000, "updated_by": null}],
            "ORGANIZATION_OAUTH_APPROVAL": [{"id": 1, "organization_id": 999023, "client_row_id": 999024, "state": "APPROVED", "decided_by": null, "decided_date": 1700000000000}]}""")
        assertEquals(0, count("lfs_lock")); assertEquals(0, count("organization_oauth_policy")); assertEquals(0, count("organization_oauth_approval"))
    }

    @Test
    fun `사용자와 조직이 있는 옛 파일을 가져오면 남아 있던 LFS 잠금과 조직 OAuth 행은 비운다 (X-8, X-39)`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881611L, "oldlfs", "옛")
        insertWithId("insert into project(id, name, owner) values (?, ?, ?)", 881612L, "oldlfs", "oldlfs")
        insertWithId("insert into lfs_lock(id, project_id, path, path_hash, owner_user_id, locked_date) values (?, ?, ?, ?, ?, current_timestamp)", 63L, 881612L, "z", "hash-old", 881611L)
        import("""{"N4USER": [{"id": 881611, "login_id": "oldlfs", "name": "옛"}], "PROJECT": [], "ORGANIZATION": []}""")
        assertEquals(0, count("lfs_lock"))
    }

    /** 조직 하나와 그 안의 프로젝트, 사용자, 팀, 팀의 구성원과 권한을 번호를 정해 넣는다. */
    private fun insertTeam(base: Long) {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", base + 1, "team$base", "팀원")
        insertWithId("insert into organization(id, name, descr, created, members_can_create_teams) values (?, ?, null, current_timestamp, ?)", base + 2, "teamorg$base", false)
        insertWithId("insert into project(id, name, owner, organization_id) values (?, ?, ?, ?)", base + 3, "teamp", "teamorg$base", base + 2)
        insertWithId("insert into team(id, organization_id, name, description, all_projects_permission, notifications_enabled, created_date) values (?, ?, ?, ?, ?, ?, current_timestamp)", base + 4, base + 2, "디자인", "설명", "READ", false)
        insertWithId("insert into team_user(id, team_id, user_id, ${q("role")}, created_date) values (?, ?, ?, ?, current_timestamp)", base + 5, base + 4, base + 1, "MAINTAINER")
        insertWithId("insert into team_project(id, team_id, project_id, permission, created_date) values (?, ?, ?, ?, current_timestamp)", base + 6, base + 4, base + 3, "WRITE")
    }

    @Test
    fun `팀과 구성원과 권한과 조직의 설정을 내보내고 다시 가져온다 (X-44)`() {
        insertTeam(882100)
        val bytes = exportBytes()
        for (table in listOf("team_project", "team_user", "team")) jdbc.update("delete from $table")
        jdbc.update("update organization set members_can_create_teams = null where id = 882102")
        assertEquals(listOf(true, true, true), listOf("TEAM", "TEAM_PROJECT", "TEAM_USER").map { it in service.import(ByteArrayInputStream(bytes)).imported })
        assertEquals(mapOf("ORGANIZATION_ID" to 882102L, "NAME" to "디자인", "DESCRIPTION" to "설명", "ALL_PROJECTS_PERMISSION" to "READ"), jdbc.queryForMap("select organization_id, name, description, all_projects_permission from team where id = 882104").mapKeys { it.key.uppercase() }.mapValues { (_, v) -> if (v is Number) v.toLong() else v })
        assertEquals(listOf(false, false), listOf("select notifications_enabled from team where id = 882104", "select members_can_create_teams from organization where id = 882102").map { jdbc.queryForObject(it, Boolean::class.java) })
        assertEquals("MAINTAINER", jdbc.queryForObject("select ${q("role")} from team_user where team_id = 882104 and user_id = 882101", String::class.java))
        assertEquals("WRITE", jdbc.queryForObject("select permission from team_project where team_id = 882104 and project_id = 882103", String::class.java))
    }

    @Test
    fun `열이 더해지기 전의 행은 비어 있을 때의 뜻대로 내보낸다 (I-84)`() {
        insertTeam(882500); val flags = listOf("is_dismissing_stale_approvals", "allow_merge_commit", "allow_squash_merge", "is_code_accessible_member_only")
        jdbc.update("update organization set members_can_create_teams = null where id = 882502"); jdbc.update("update team set notifications_enabled = null where id = 882504"); jdbc.update("update project set ${flags.take(3).joinToString { "$it = null" }} where id = 882503")
        service.import(ByteArrayInputStream(exportBytes()))
        assertEquals(true, jdbc.queryForObject("select members_can_create_teams from organization where id = 882502", Boolean::class.java))
        assertEquals(true, jdbc.queryForObject("select notifications_enabled from team where id = 882504", Boolean::class.java), "I-127")
        assertEquals(listOf(true, true, false, false), flags.map { jdbc.queryForObject("select $it from project where id = 882503", Boolean::class.java) })
    }

    @Test
    fun `팀이 없는 옛 파일을 가져오면 남아 있던 팀을 비우고 조직의 설정은 팀을 만들 수 있음이 된다 (X-44)`() {
        insertTeam(882200)
        import("""{"N4USER": [{"id": 882201, "login_id": "team882200", "name": "팀원"}], "ORGANIZATION": [{"id": 882202, "name": "teamorg882200", "descr": null, "created": 1700000000000}], "PROJECT": []}""")
        assertEquals(listOf(0, 0, 0), listOf("team", "team_user", "team_project").map { count(it) })
        assertEquals(true, jdbc.queryForObject("select members_can_create_teams from organization where id = 882202", Boolean::class.java))
    }

    @Test
    fun `가져온 뒤 없는 조직이나 사용자나 프로젝트를 가리키는 팀의 행은 정리한다 (X-44)`() {
        insertTeam(882300)
        import("""{"TEAM": [{"id": 1, "organization_id": 882302, "name": "ok", "description": null, "all_projects_permission": null, "notifications_enabled": true, "created_date": 1700000000000}, {"id": 2, "organization_id": 999031, "name": "lost", "description": null, "all_projects_permission": null, "notifications_enabled": true, "created_date": 1700000000000}],
            "TEAM_PROJECT": [{"id": 1, "team_id": 1, "project_id": 882303, "permission": "READ", "created_date": 1700000000000}, {"id": 2, "team_id": 1, "project_id": 999032, "permission": "READ", "created_date": 1700000000000}, {"id": 3, "team_id": 2, "project_id": 882303, "permission": "READ", "created_date": 1700000000000}],
            "TEAM_USER": [{"id": 1, "team_id": 1, "user_id": 882301, "role": "MEMBER", "created_date": 1700000000000}, {"id": 2, "team_id": 1, "user_id": 999033, "role": "MEMBER", "created_date": 1700000000000}, {"id": 3, "team_id": 2, "user_id": 882301, "role": "MEMBER", "created_date": 1700000000000}]}""")
        assertEquals(listOf(listOf("1"), listOf("1"), listOf("1")), listOf("team", "team_project", "team_user").map { jdbc.queryForList("select id from $it", String::class.java) })
    }

    @Test
    fun `팀의 리뷰 요청을 내보내고 다시 가져오며 없는 팀이나 풀 리퀘스트를 가리키는 행은 정리한다 (X-44 T6)`() {
        insertTeam(882400); insertWithId("insert into pull_request(id, title, number, to_project_id, from_project_id) values (?, ?, ?, ?, ?)", 882410L, "요청", 1L, 882403L, 882403L)
        fun rows() = jdbc.queryForList("select team_id from pull_request_review_team_request order by team_id", String::class.java)
        jdbc.update("insert into pull_request_review_team_request(pull_request_id, team_id) values (882410, 882404)"); val bytes = exportBytes(); jdbc.update("delete from pull_request_review_team_request")
        assertTrue("PULL_REQUEST_REVIEW_TEAM_REQUEST" in service.import(ByteArrayInputStream(bytes)).imported); assertEquals(listOf("882404"), rows())
        import("""{"PULL_REQUEST_REVIEW_TEAM_REQUEST": [{"pull_request_id": 882410, "team_id": 882404}, {"pull_request_id": 882410, "team_id": 999041}, {"pull_request_id": 999042, "team_id": 882404}]}"""); assertEquals(listOf("882404"), rows())
        import("""{"ORGANIZATION": [{"id": 882402, "name": "teamorg882400", "descr": null, "created": 1700000000000}]}"""); assertEquals(emptyList(), rows(), "팀이 없는 옛 파일")
    }

    @Test
    fun `테이블 이름은 대소문자를 구분하지 않고 찾는다`() {
        import("""{"label": [{"id": 72, "name": "lower", "category": null}]}""")
        assertEquals(listOf("lower"), jdbc.queryForList("select name from label", String::class.java))
    }

    @Test
    fun `JSON null은 DB가 NULL을 허용하는 정수 컬럼에서 NULL이 된다 (R-56-6, v1_6은 표시가 빠진 컬럼에서 0이었다)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        import("""{"MENTION": [{"id": 1, "resource_type": "ISSUE_POST", "resource_id": null, "user_id": null}],
                    "ASSIGNEE": [{"id": 1, "user_id": null, "project_id": null}]}""")
        assertNull(jdbc.queryForObject("select user_id from mention", Long::class.javaObjectType))
        assertNull(jdbc.queryForObject("select resource_id from mention", String::class.java))
        assertNull(jdbc.queryForObject("select user_id from assignee", Long::class.javaObjectType))
        assertNull(jdbc.queryForObject("select project_id from assignee", Long::class.javaObjectType))
    }

    @Test
    fun `시각 null은 NULL이고 불린 null은 false이며 문자열이 아닌 값은 NULL이다 (R-56-6)`() {
        import("""{"ORGANIZATION": [{"id": 5, "name": 123, "descr": "d", "created": null}],
                    "ROLE": [{"id": 905, "name": "r", "active": null}]}""")
        assertNull(jdbc.queryForObject("select created from organization", Timestamp::class.java))
        assertNull(jdbc.queryForObject("select name from organization", String::class.java))
        assertEquals(false, jdbc.queryForObject("select active from ${q("role")} where id = 905", Boolean::class.java))
    }

    @Test
    fun `시퀀스 값을 복원해 다음 행이 그 번호부터 만들어진다`() {
        import("""{"PROPERTY": [{"id": 1, "name": "MAILBOX_LAST_SEEN_UID", "value": "v"}], "PROPERTY_SEQ": 500}""")
        jdbc.update("insert into property(name, $value) values ('MAILBOX_LAST_UID_VALIDITY', 'next')")
        assertTrue(jdbc.queryForObject("select max(id) from property", Long::class.java)!! >= 500L)
    }

    @Test
    fun `행에 컬럼 키가 없으면 그 테이블은 빈 채로 남고 다른 테이블은 계속한다 (v1_6 TRUNCATE는 즉시 확정)`() {
        jdbc.update("insert into label(name, category) values ('stay', 'c')")
        import("""{"LABEL": [{"id": 1, "category": "x"}], "PROPERTY": [{"id": 1, "name": "MAILBOX_LAST_SEEN_UID", "value": "ok"}]}""")
        // 비우기는 이미 확정되었고 행 넣기만 되돌려지므로 이전 행도 남지 않는다 (P-10 결정 5)
        assertEquals(emptyList(), jdbc.queryForList("select name from label", String::class.java))
        assertEquals(listOf("ok"), jdbc.queryForList("select $value from property", String::class.java))
    }

    @Test
    fun `가져오기는 실패한 테이블을 알려 준다`() {
        val result = import("""{"LABEL": [{"id": 1}], "PROPERTY": [{"id": 1, "name": "MAILBOX_LAST_SEEN_UID", "value": "ok"}]}""")
        assertEquals(listOf("LABEL"), result.failed)
        assertEquals(listOf("PROPERTY"), result.imported)
    }

    // --- 왕복 ---

    @Test
    fun `내보낸 파일을 가져오면 모든 테이블이 그대로 돌아온다`() {
        jdbc.update("insert into organization(name, descr, created) values ('rt-org', ?, ?)", "설명", Timestamp(1_700_000_000_000L))
        jdbc.update("insert into label(name, category) values ('rt-label', 'cat')")
        jdbc.update("insert into attachment(name, hash, container_type, mime_type, ${q("size")}, container_id, created_date) values ('rt.txt', 'h2', 'ISSUE_POST', 'text/plain', 5, 7, ?)", Timestamp(1_700_000_000_000L))
        val before = exportBytes()
        jdbc.update("delete from organization"); jdbc.update("delete from label"); jdbc.update("delete from attachment")
        assertEquals(0, count("label"))
        import(String(before, Charsets.UTF_8))
        assertEquals(listOf("rt-label"), jdbc.queryForList("select name from label", String::class.java))
        assertEquals(listOf("설명"), jdbc.queryForList("select descr from organization where name = 'rt-org'", String::class.java))
        assertEquals("7", jdbc.queryForObject("select cast(container_id as varchar(20)) from attachment where name = 'rt.txt'", String::class.java))
        // 정렬하지 않은 조회라 행의 순서는 데이터베이스가 정한다(CUBRID는 다시 넣은 뒤 순서가 달라진다)
        assertEquals(mapper.readTree(before)["N4USER"].toList().sortedBy { it["id"].asLong() }, exported()["N4USER"].toList().sortedBy { it["id"].asLong() })
        assertEquals(mapper.readTree(before).propertyNames().toList(), exported().propertyNames().toList())
    }

    @Test
    fun `Mercurial 프로젝트의 종류 값은 내보내기와 가져오기를 거쳐 그대로 남고 새 테이블은 없다 (X-7 9b)`() {
        TestDatabase.assumeOrphanRowsSurviveImport()
        import("""{"PROJECT": [{"id": 880120, "name": "dxhg", "overview": "o", "vcs": "Mercurial", "siteurl": "s", "owner": "dxo", "created_date": 1700000000000, "last_issue_number": 0, "last_posting_number": 0,
            "original_project_id": null, "last_pushed_date": null, "is_using_reviewer_count": false, "default_reviewer_count": 0, "organization_id": null, "project_scope": "PUBLIC"}]}""")
        // 내보낸 파일에서 같은 값이 나오고, 그 파일을 다시 가져와도 같다
        val row = exported()["PROJECT"].first { it["id"].asLong() == 880120L }
        assertEquals("Mercurial", row["vcs"].asString())
        val again = exportBytes()
        service.import(ByteArrayInputStream(again))
        assertEquals("Mercurial", jdbc.queryForObject("select vcs from project where id = 880120", String::class.java))
        // Mercurial을 위해 더한 테이블은 없다: 내보내기 대상은 그대로 DataTables의 테이블이다
        assertEquals(DataTables.all.map { it.name }.toSet(), exported().propertyNames().asSequence().filter { !it.endsWith("_SEQ") }.toSet())
    }

    @Test
    fun `사용자를 가져오면 남아 있던 SSO와 LDAP 연결, 이메일 확인, 기기 승인을 비운다`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881301L, "ssoold", "옛")
        insertWithId("insert into user_credential(id, user_id, login_id, active, email_validated) values (?, ?, ?, ?, ?)", 881301L, 881301L, "ssoold", true, false)
        insertWithId("insert into linked_account(id, user_credential_id, provider_user_id, provider_key) values (?, ?, ?, ?)", 881301L, 881301L, "https://idp|kim", "oidc")
        insertWithId("insert into linked_account(id, user_credential_id, provider_user_id, provider_key) values (?, ?, ?, ?)", 881302L, 881301L, "kim", "ldap")
        insertWithId("insert into user_verification(id, user_id, login_id, verification_code) values (?, ?, ?, ?)", 881301L, 881301L, "ssoold", "code")
        insertWithId("insert into device_authorization(id, device_code_hash, user_code, status, user_id, interval_seconds) values (?, ?, ?, ?, ?, ?)", 881301L, "hash881301", "ABCD-EFGH", "APPROVED", 881301L, 5)
        jdbc.update("insert into device_authorization_scope(device_authorization_id, scope, ${q("position")}) values (?, ?, ?)", 881301L, "repo", 0)
        // 파일의 881301번은 다른 사이트의 다른 사람이다
        val row = DataTables.find("N4USER")!!.columns.joinToString(", ") { c ->
            val value = when (c.name) {
                "id" -> "881301"
                "login_id" -> "\"someoneelse\""
                else -> when (c.type) {
                    DataType.STRING, DataType.CLOB -> "\"v${c.name}\""
                    DataType.BOOLEAN -> "false"
                    DataType.STRING_LONG -> "\"1\""
                    else -> "1"
                }
            }
            "\"${c.key}\": $value"
        }
        import("""{"N4USER": [{$row}]}""")
        for (table in listOf("linked_account", "user_credential", "user_verification", "device_authorization_scope", "device_authorization")) assertEquals(0, count(table), "$table: 옛 사용자의 연결로 다른 사람에게 로그인되면 안 된다")
    }

    @Test
    fun `파일이 테이블 사이에서 깨지거나 객체가 아니면 도중에 멈췄음을 알린다`() {
        val label = """"LABEL": [{"id": 71, "name": "new", "category": "k"}]"""
        for (broken in listOf("{$label,", "{$label, \"PROPERTY\"", "{$label, ##", "[1, 2]", "")) {
            val result = import(broken)
            assertTrue(result.aborted, "멈췄음을 알려야 한다: $broken")
            assertEquals(emptyList(), result.failed)
        }
        assertFalse(import("{$label}").aborted)
        assertTrue(import("""{"LABEL": [{"id": 71, "name": "a" """).let { it.aborted && it.failed == listOf("LABEL") })
    }

    @Test
    fun `토큰은 있고 범위 테이블이 없는 파일을 가져오면 이 서버에 남아 있던 범위를 새 토큰에 붙이지 않는다`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881401L, "tkleft", "남은")
        insertWithId("insert into api_token(id, user_id, name, token_hash, token_prefix, is_legacy, created_date) values (?, ?, ?, ?, ?, ?, current_timestamp)", 881402L, 881401L, "옛 토큰", "hl", "pl", false)
        jdbc.update("insert into api_token_scope(api_token_id, scope) values (?, ?)", 881402L, "site_admin")
        import("""{"API_TOKEN": [{"id": 881402, "user_id": 881401, "name": "새 토큰", "token_hash": "abc", "token_prefix": "yona", "scopes": "read:user", "is_legacy": false, "created_date": 1700000000000, "expires_date": null, "last_used_date": null}]}""")
        assertEquals("새 토큰", jdbc.queryForObject("select name from api_token where id = 881402", String::class.java))
        assertEquals(0, count("api_token_scope"))
    }

    @Test
    fun `풀 리퀘스트는 있고 연결 테이블이 없는 옛 파일을 가져오면 같은 번호의 담당자와 리뷰 요청과 라벨을 비운다 (X-14, X-27)`() {
        insertWithId("insert into n4user(id, login_id, name) values (?, ?, ?)", 881501L, "prlink", "연결")
        insertWithId("insert into issue_label(id, name) values (?, ?)", 881503L, "라벨")
        insertWithId("insert into pull_request(id, title) values (?, ?)", 881502L, "옛")
        jdbc.update("insert into pull_request_assignee(pull_request_id, user_id) values (881502, 881501)")
        jdbc.update("insert into pull_request_review_request(pull_request_id, user_id) values (881502, 881501)")
        jdbc.update("insert into pull_request_issue_label(pull_request_id, issue_label_id) values (881502, 881503)")
        val exported = exported()
        val row = mapper.writeValueAsString(exported["PULL_REQUEST"].first { it["id"].asLong() == 881502L })
        val result = import("""{"PULL_REQUEST": [$row]}""")
        assertEquals(listOf("PULL_REQUEST"), result.imported)
        for (table in listOf("pull_request_assignee", "pull_request_review_request", "pull_request_issue_label")) assertEquals(0, count(table), table)
    }

    @Test
    fun `파일의 다음 번호가 가져온 가장 큰 번호보다 작아도 새 행의 번호가 겹치지 않는다`() {
        import("""{"LABEL": [{"id": 1200, "name": "big", "category": "c"}], "LABEL_SEQ": 1000}""")
        jdbc.update("insert into label(name, category) values ('next', 'c')")
        assertTrue(jdbc.queryForObject("select id from label where name = 'next'", Long::class.java)!! > 1200L)
    }
}
