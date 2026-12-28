package dev.yona.web.site

import dev.yona.support.TestDatabase
import dev.yona.support.selectFirst
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.misc.Attachment
import dev.yona.domain.misc.AttachmentRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.AbstractIntegrationTest
import org.jsoup.Jsoup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpSession
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.http.MediaType
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 사이트 관리의 데이터 화면과 내려받기, 올리기(`/sites/data`, `/sites/export`, `/sites/import`), 아바타 없는 사용자 목록과 아바타 지정
 * (`/sites/noAvatarUsers`, `/sites/setAttachmentToUserAvatar`)을 검증한다.
 *
 * 원본: `app/controllers/SiteApp.java:352-431`, `app/views/site/data.scala.html`.
 */
@AutoConfigureMockMvc
@Transactional
class SiteDataTest : AbstractIntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var attachments: AttachmentRepository
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var dataSource: javax.sql.DataSource
    @Autowired private lateinit var auditLogs: dev.yona.domain.audit.AuditLogRepository
    @Autowired private lateinit var entityManagerFactory: jakarta.persistence.EntityManagerFactory

    private var sequence = 0

    /** 테스트 트랜잭션 밖의 새 연결로 읽는다. 가져오기는 다른 연결에서 커밋하므로, 반복 읽기 격리(MariaDB)에서는 테스트 트랜잭션이 그 결과를 보지 못한다. */
    private fun labelNames(): List<String> = dataSource.connection.use { c ->
        c.createStatement().use { st -> st.executeQuery("select name from label").use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toList() } }
    }

    private fun mentionResources(): List<String> = dataSource.connection.use { c ->
        c.createStatement().use { st -> st.executeQuery("select resource_id from mention order by resource_id").use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toList() } }
    }

    @AfterEach
    fun cleanUp() { jdbc.update("delete from label"); jdbc.update("delete from mention where resource_type = 'SD_TEST'") }

    private fun newUser(email: String? = null): User {
        val n = ++sequence
        val salt = LegacyPasswordHasher.generateSalt()
        return users.save(User(loginId = "sd$n", name = "sd$n", email = email ?: "sd$n@example.com", state = UserState.ACTIVE, createdDate = Date(), passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
    }

    private fun login(user: User): MockHttpSession = MockHttpSession().also {
        mockMvc.perform(post("/users/login").session(it).param("loginIdOrEmail", user.loginId!!).param("password", "1234"))
    }

    private fun admin(): MockHttpSession = login(newUser().also { siteAdmins.save(SiteAdmin(admin = it)) })

    // --- 화면 ---

    @Test
    fun `데이터 화면에는 경고 네 줄과 내보내기 링크와 올리기 폼이 있다 (네 번째는 DB 정보만 다룬다는 안내, R-56-7)`() {
        val doc = Jsoup.parse(mockMvc.perform(get("/sites/data").session(admin())).andExpect(status().isOk).andReturn().response.contentAsString)
        assertEquals(4, doc.select(".alert-soft li").size)
        assertTrue(doc.select(".alert-soft li").last()!!.text().contains("database information only"), "DB 정보만 다룬다는 안내가 있어야 한다")
        assertEquals("/sites/export", doc.select(".shell-main a.ybtn-primary").attr("href"))
        val form = doc.selectFirst(".shell-main form")!!
        assertEquals("/sites/import", form.attr("action"))
        assertEquals("multipart/form-data", form.attr("enctype"))
        assertEquals("post", form.attr("method"))
        assertTrue(form.select("input[type=file][name=data]").isNotEmpty())
        assertTrue(form.select("button[type=submit]").isNotEmpty(), "가져오기 단추는 테마 윤곽 단추이다(A-594)")
    }

    @Test
    fun `올리기를 제출하기 전에 교체한다는 확인을 묻는다 (R-56-3, v1_6은 확인 없이 전체 데이터를 교체했다)`() {
        val html = mockMvc.perform(get("/sites/data").session(admin())).andExpect(status().isOk).andReturn().response.contentAsString
        val script = Jsoup.parse(html).select("script").joinToString("\n") { it.data() }.replace("\\/", "/")
        assertTrue(script.contains("site.DataImport"), "올리기 폼에 거는 모듈이어야 한다(확인 창은 모듈이 띄운다, dataimport.test.mjs)")
        assertTrue(script.contains("sites/import/tus") && script.contains("sites/tus"), "TUS 올리기와 가져오기 주소를 넘긴다")
        assertTrue(script.contains("Replace all existing data"), "교체한다는 문구가 확인 창에 들어 있어야 한다")
    }

    @Test
    fun `데이터 화면과 내려받기와 올리기는 사이트 관리자만 쓴다`() {
        val session = login(newUser())
        mockMvc.perform(get("/sites/data").session(session)).andExpect(status().isForbidden)
        mockMvc.perform(get("/sites/export").session(session)).andExpect(status().isForbidden)
        mockMvc.perform(multipart("/sites/import").file(MockMultipartFile("data", "d.json", "application/json", "{}".toByteArray())).session(session)).andExpect(status().isForbidden)
    }

    // --- 내려받기 ---

    @Test
    fun `내려받기는 날짜가 붙은 JSON 파일을 보낸다`() {
        val started = mockMvc.perform(get("/sites/export").session(admin())).andExpect(request().asyncStarted()).andReturn()
        val result = mockMvc.perform(asyncDispatch(started)).andExpect(status().isOk)
            .andExpect(header().string("Content-Type", "application/x-download")).andReturn()
        assertTrue(Regex("attachment; filename=yona-data-\\d{12}\\.json").matches(result.response.getHeader("Content-disposition")!!), result.response.getHeader("Content-disposition"))
        val body = result.response.contentAsString
        assertTrue(body.trimStart().startsWith("{") && body.contains("\"N4USER\""))
    }

    // --- 올리기 ---

    private fun upload(session: MockHttpSession, content: String?) =
        mockMvc.perform(multipart("/sites/import").apply { content?.let { file(MockMultipartFile("data", "data.json", "application/json", it.toByteArray())) } }.session(session))

    @Test
    fun `올리기는 성공하면 처음 화면으로 이동한다`() {
        TestDatabase.assumeOtherConnectionsIgnoreUncommittedRows()
        upload(admin(), """{"LABEL": [{"id": 1, "name": "uploaded", "category": "c"}], "LABEL_SEQ": 10}""").andExpect(status().isSeeOther).andExpect(redirectedUrl("/"))
        assertEquals(listOf("uploaded"), labelNames())
    }

    @Test
    fun `data 파트가 없으면 데이터 화면으로 돌아간다`() {
        upload(admin(), null).andExpect(status().isSeeOther).andExpect(redirectedUrl("/sites/data"))
    }

    @Test
    fun `객체가 아니거나 비었거나 테이블 사이에서 잘린 파일은 가져오다 멈췄음을 안내한다`() {
        TestDatabase.assumeOtherConnectionsIgnoreUncommittedRows()
        for (content in listOf("[1,2]", "", """{"LABEL": [{"id": 1, "name": "cut", "category": "c"}],""")) {
            val result = upload(admin(), content).andExpect(status().isSeeOther).andExpect(redirectedUrl("/sites/data")).andReturn()
            assertEquals("site.data.import.aborted", result.flashMap["warning"], content)
        }
        assertEquals(listOf("cut"), labelNames())
    }

    @Test
    fun `첫 토큰부터 JSON이 아니면 400이다`() {
        upload(admin(), "abc").andExpect(status().isBadRequest)
    }

    private fun seedOld() { upload(admin(), """{"LABEL": [{"id": 1, "name": "old", "category": "c"}]}""").andExpect(redirectedUrl("/")); assertEquals(listOf("old"), labelNames()) }

    // v1.6은 테이블을 TRUNCATE로 비운다. TRUNCATE는 DDL이라 즉시 확정되므로, 행을 넣다 실패해 되돌려도 테이블은 빈 채로 남는다.
    @Test
    fun `파일이 도중에 잘리면 그 테이블의 행 넣기를 되돌리고 처음 화면으로 이동한다`() {
        TestDatabase.assumeOtherConnectionsIgnoreUncommittedRows()
        seedOld()
        // v1.6 DefaultExchanger는 테이블마다 트랜잭션을 잡고 예외를 삼킨다. 실패한 테이블만 되돌리고 302 /이다.
        upload(admin(), """{"LABEL": [{"id": 1, "name": "a", "category": "c"}, {"id": 2, "name": "b"""").andExpect(status().isSeeOther).andExpect(redirectedUrl("/sites/data"))
        assertEquals(emptyList(), labelNames())
        // 되돌린 뒤 자동 커밋으로 바꿀 때 부분 행이 확정되지 않아야 한다(같은 입력을 한 번 더)
        upload(admin(), """{"LABEL": [{"id": 1, "name": "a", "category": "c"}, {"id": 2, "name": "b"""").andExpect(redirectedUrl("/sites/data"))
        assertEquals(emptyList(), labelNames())
    }

    @Test
    fun `파일 중간의 구문 오류도 그 테이블의 행 넣기를 되돌리고 처음 화면으로 이동한다`() {
        TestDatabase.assumeOtherConnectionsIgnoreUncommittedRows()
        seedOld()
        upload(admin(), """{"LABEL": [{"id": 1, "name": "a", "category": "c"}, {"id": ##}]}""").andExpect(status().isSeeOther).andExpect(redirectedUrl("/sites/data"))
        assertEquals(emptyList(), labelNames())
    }

    @Test
    fun `행에 필수 값이 없거나 기본 키가 겹치면 그 테이블은 빈 채로 남는다`() {
        TestDatabase.assumeOtherConnectionsIgnoreUncommittedRows()
        seedOld()
        upload(admin(), """{"LABEL": [{"id": 1}]}""").andExpect(redirectedUrl("/sites/data"))
        assertEquals(emptyList(), labelNames())
        seedOld()
        upload(admin(), """{"LABEL": [{"id": 1, "name": "a", "category": "c"}, {"id": 1, "name": "b", "category": "c"}]}""").andExpect(redirectedUrl("/sites/data"))
        assertEquals(emptyList(), labelNames())
    }

    @Test
    fun `테이블 이름의 값이 배열이 아니면 그 테이블을 비우지 않는다 (R-84, v1_6은 비우기만 했다)`() {
        TestDatabase.assumeOtherConnectionsIgnoreUncommittedRows()
        seedOld()
        upload(admin(), """{"LABEL": 5}""").andExpect(redirectedUrl("/"))
        assertEquals(listOf("old"), labelNames())
    }

    @Test
    fun `앞서 끝낸 테이블은 남고 뒤에서 깨진 테이블은 빈 채로 남는다`() {
        TestDatabase.assumeOtherConnectionsIgnoreUncommittedRows()
        seedOld()
        upload(admin(), """{"MENTION": [{"id": 9001, "resource_type": "SD_TEST", "resource_id": "sd-new", "user_id": null}], "LABEL": [{"id": 1, "name": "x", "category": "c"}, {"id": 2, "name": """").andExpect(redirectedUrl("/sites/data"))
        assertEquals(listOf("sd-new"), mentionResources())
        assertEquals(emptyList(), labelNames())
    }

    @Test
    fun `실패한 테이블이 있으면 가져오기 화면으로 돌아가 실패한 테이블을 안내한다 (R-56-4, v1_6은 처음 화면으로 가고 로그에만 남겼다)`() {
        TestDatabase.assumeOtherConnectionsIgnoreUncommittedRows()
        val result = upload(admin(), """{"LABEL": [{"id": 1}]}""").andExpect(status().isSeeOther).andExpect(redirectedUrl("/sites/data")).andReturn()
        assertEquals("site.data.import.failed", result.flashMap["warning"])
        assertTrue(result.flashMap.values.any { it.toString().contains("LABEL") }, "실패한 테이블 이름이 안내에 들어 있어야 한다: ${result.flashMap}")
    }

    // --- 아바타 없는 사용자 ---

    @Test
    fun `아바타가 없는 활성 사용자를 JSON으로 알려 준다`() {
        val me = admin()
        val withAvatar = newUser(); val without = newUser()
        attachments.save(Attachment(name = "a.png", hash = "hh", containerType = ResourceType.USER_AVATAR, containerId = withAvatar.id!!, mimeType = "image/png", size = 1, createdDate = Date(), ownerLoginId = withAvatar.loginId))
        val body = mockMvc.perform(get("/sites/noAvatarUsers").session(me)).andExpect(status().isOk).andReturn().response.contentAsString
        assertTrue(body.contains("\"loginId\":\"${without.loginId}\""), body)
        assertTrue(!body.contains("\"loginId\":\"${withAvatar.loginId}\""))
        assertTrue(body.startsWith("{\"users\":["))
    }

    @Test
    fun `이미지 첨부를 사용자의 아바타로 지정한다`() {
        val me = admin(); val target = newUser(email = "target-avatar@example.com")
        val old = attachments.save(Attachment(name = "old.png", hash = "old-h", containerType = ResourceType.USER_AVATAR, containerId = target.id!!, mimeType = "image/png", size = 1, createdDate = Date(), ownerLoginId = target.loginId))
        val fresh = attachments.save(Attachment(name = "new.png", hash = "new-h", containerType = ResourceType.ISSUE_POST, containerId = 1, mimeType = "image/png", size = 1, createdDate = Date(), ownerLoginId = target.loginId))
        mockMvc.perform(post("/sites/setAttachmentToUserAvatar").session(me).contentType(MediaType.APPLICATION_JSON).content("""{"avatarFileId": ${fresh.id}, "email": "target-avatar@example.com"}"""))
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value(200)).andExpect(jsonPath("$.message").value("OK"))
        assertEquals(ResourceType.USER_AVATAR, attachments.findById(fresh.id!!).get().containerType)
        assertEquals(target.id, attachments.findById(fresh.id!!).get().containerId)
        assertTrue(!attachments.existsById(old.id!!))
        assertEquals(1, auditLogs.findAll().count { it.action == "site.user_avatar_changed" && it.targetId == target.id.toString() }, "다른 사람의 아바타를 바꾼 일을 남긴다")
    }

    @Test
    fun `이미지가 아니거나 없는 사용자이면 아무것도 하지 않고 성공으로 답한다`() {
        val me = admin(); val target = newUser(email = "target2@example.com")
        val text = attachments.save(Attachment(name = "a.txt", hash = "txt-h", containerType = ResourceType.ISSUE_POST, containerId = 1, mimeType = "text/plain", size = 1, createdDate = Date(), ownerLoginId = target.loginId))
        listOf("""{"avatarFileId": ${text.id}, "email": "target2@example.com"}""", """{"avatarFileId": ${text.id}, "email": "nobody@example.com"}""").forEach {
            mockMvc.perform(post("/sites/setAttachmentToUserAvatar").session(me).contentType(MediaType.APPLICATION_JSON).content(it)).andExpect(status().isOk).andExpect(jsonPath("$.status").value(200))
        }
        assertEquals(ResourceType.ISSUE_POST, attachments.findById(text.id!!).get().containerType)
    }

    @Test
    fun `JSON이 아닌 본문은 400이다`() {
        mockMvc.perform(post("/sites/setAttachmentToUserAvatar").session(admin()).contentType(MediaType.TEXT_PLAIN).content("not json"))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.message").value("Expecting Json data"))
    }

    @Test
    fun `이미 그 사용자의 아바타인 첨부를 다시 지정해도 그대로 두고 성공으로 답한다`() {
        val me = admin(); val target = newUser(email = "again-avatar@example.com")
        val avatar = attachments.save(Attachment(name = "me.png", hash = "again-h", containerType = ResourceType.USER_AVATAR, containerId = target.id!!, mimeType = "image/png", size = 1, createdDate = Date(), ownerLoginId = target.loginId))
        val stale = attachments.save(Attachment(name = "old.png", hash = "stale-h", containerType = ResourceType.USER_AVATAR, containerId = target.id!!, mimeType = "image/png", size = 1, createdDate = Date(), ownerLoginId = target.loginId))
        mockMvc.perform(post("/sites/setAttachmentToUserAvatar").session(me).contentType(MediaType.APPLICATION_JSON).content("""{"avatarFileId": ${avatar.id}, "email": "again-avatar@example.com"}""")).andExpect(status().isOk)
        attachments.flush()
        assertTrue(attachments.existsById(avatar.id!!)); assertTrue(!attachments.existsById(stale.id!!))
    }

    @Test
    fun `아바타 지정에 빠진 값이 있으면 400이고 없는 첨부이면 404이다`() {
        val me = admin()
        fun send(content: String) = mockMvc.perform(post("/sites/setAttachmentToUserAvatar").session(me).contentType(MediaType.APPLICATION_JSON).content(content)).andReturn().response.status
        for (content in listOf("""{"email": "a@b.c"}""", """{"avatarFileId": 1}""", """{"avatarFileId": "x", "email": "a@b.c"}""", """{"avatarFileId": null, "email": null}""")) assertEquals(400, send(content), content)
        assertEquals(404, send("""{"avatarFileId": 987654321, "email": "a@b.c"}"""))
    }

    @Test
    fun `아바타가 없는 사용자 목록은 사용자가 늘어도 질의가 늘지 않는다`() {
        val me = admin()
        fun statements() = dev.yona.support.QueryCounter.count(entityManagerFactory) { mockMvc.perform(get("/sites/noAvatarUsers").session(me)).andExpect(status().isOk) }
        statements(); val before = statements()
        repeat(5) { newUser() }; users.flush()
        assertEquals(before, statements())
    }
}
