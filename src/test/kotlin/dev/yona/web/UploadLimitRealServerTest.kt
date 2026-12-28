package dev.yona.web

import dev.yona.domain.enumeration.ProjectScope
import dev.yona.domain.enumeration.RoleType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.apitoken.ApiTokenRepository
import dev.yona.domain.apitoken.ApiTokenService
import dev.yona.domain.apitoken.TokenCreation
import dev.yona.domain.project.Project
import dev.yona.domain.project.ProjectRepository
import dev.yona.domain.project.ProjectUser
import dev.yona.domain.project.ProjectUserRepository
import dev.yona.domain.site.SiteSettingService
import dev.yona.domain.user.RoleRepository
import dev.yona.domain.user.SiteAdmin
import dev.yona.domain.user.SiteAdminRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserRepository
import dev.yona.security.LegacyPasswordHasher
import dev.yona.support.ApiTokenSupport
import dev.yona.support.TestDatabase
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.io.ByteArrayInputStream
import java.io.File
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.util.Base64
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 파일 올리기의 크기 상한(보안 점검 M-16, A-668)을 실제 내장 Tomcat에서 확인한다. MockMvc는 멀티파트 본문을 직접 해석하지 않아 임시 파일이 생기는지 볼 수 없다.
 *
 * 한도는 `maxFileSize`(1MiB)에 폼 여유 1MiB를 더한 2MiB이다. 거절 시험은 본문을 끝내지 않은 채 연결을 열어 두고 Tomcat 임시 폴더에 쌓인 양을 본다. 요청이 끝나면 Tomcat이 임시 파일을
 * 지우기 때문이다. 요청 위조 방지는 운영과 같이 켠다. 보안 필터가 폼의 `_csrf` 값을 읽으며 본문을 먼저 해석하는 경로도 함께 지나가게 하려는 것이다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "yona.csrf-protection=true", "yona.notification-mail-enabled=false", "yona.secret=test-secret", "yona.update.interval=0",
        "yona.data-dir=build/tmp/it-upload-limit", "yona.max-file-size=1048576", "server.tomcat.basedir=build/tmp/it-upload-limit-tomcat"
    ]
)
class UploadLimitRealServerTest {

    companion object {
        private const val MIB = 1024 * 1024
        private const val LIMIT = 2L * MIB
        private const val BOUNDARY = "xBOUNDARYx"

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) {
            TestDatabase.current.register(registry)
            registry.add("spring.jpa.hibernate.ddl-auto") { "create-drop" }
            registry.add("spring.datasource.hikari.maximum-pool-size") { "3" }
            registry.add("spring.datasource.hikari.minimum-idle") { "0" }
        }
    }

    @LocalServerPort private var port: Int = 0
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var siteAdmins: SiteAdminRepository
    @Autowired private lateinit var projects: ProjectRepository
    @Autowired private lateinit var projectUsers: ProjectUserRepository
    @Autowired private lateinit var roles: RoleRepository
    @Autowired private lateinit var apiTokens: ApiTokenService
    @Autowired private lateinit var tokenRepository: ApiTokenRepository
    @Autowired private lateinit var settings: SiteSettingService
    @Autowired private lateinit var jdbc: JdbcTemplate

    private val http = HttpClient.newHttpClient()

    /** 로그인한 브라우저이다. [cookies]는 `Cookie` 헤더의 값이고 [csrf]는 위조 방지 값이다. */
    private class Browser(val cookies: String, val csrf: String)

    private fun user(admin: Boolean = false): User {
        val id = "ul${System.nanoTime()}"; val salt = LegacyPasswordHasher.generateSalt()
        val saved = users.save(User(loginId = id, name = id, email = "$id@example.com", state = UserState.ACTIVE, createdDate = Date(), passwordSalt = salt, password = LegacyPasswordHasher.hash("1234", salt)))
        if (admin) siteAdmins.save(SiteAdmin(admin = saved))
        return saved
    }

    private fun cookiesOf(response: HttpResponse<*>) =
        response.headers().allValues("Set-Cookie").map { it.substringBefore(';') }.associate { it.substringBefore('=') to it.substringAfter('=') }.filterValues { it.isNotEmpty() }

    private fun login(user: User): Browser {
        val first = cookiesOf(http.send(HttpRequest.newBuilder(URI.create("http://localhost:$port/users/loginform")).build(), HttpResponse.BodyHandlers.discarding()))
        val csrf = first.getValue("XSRF-TOKEN")
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port/users/login")).header("Content-Type", "application/x-www-form-urlencoded")
            .header("Cookie", "XSRF-TOKEN=$csrf").header("X-XSRF-TOKEN", csrf)
            .POST(HttpRequest.BodyPublishers.ofString("loginIdOrEmail=${user.loginId}&password=1234")).build()
        val cookies = first + cookiesOf(http.send(request, HttpResponse.BodyHandlers.discarding()))
        assertTrue("JSESSIONID" in cookies, "로그인하지 못했다: $cookies")
        return Browser(cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }, cookies.getValue("XSRF-TOKEN"))
    }

    private fun part(field: String, bytes: ByteArray, type: String = "application/octet-stream"): ByteArray =
        "--$BOUNDARY\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"f-${System.nanoTime()}.bin\"\r\nContent-Type: $type\r\n\r\n".toByteArray() + bytes

    private val end = "\r\n--$BOUNDARY--\r\n".toByteArray()

    /** 끝까지 보내는 요청이다. [chunked]이면 길이를 알리지 않는다. */
    private fun send(path: String, body: ByteArray, headers: Map<String, String>, chunked: Boolean = false, method: String = "POST"): HttpResponse<String> {
        val publisher = if (chunked) HttpRequest.BodyPublishers.ofInputStream { ByteArrayInputStream(body) } else HttpRequest.BodyPublishers.ofByteArray(body)
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).version(HttpClient.Version.HTTP_1_1).method(method, publisher).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        return http.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private fun multipartHeaders(browser: Browser?, type: String = "multipart/form-data; boundary=$BOUNDARY") = buildMap {
        put("Content-Type", type)
        browser?.let { put("Cookie", it.cookies); put("X-XSRF-TOKEN", it.csrf) }
    }

    private fun temporaryBytes(): Long = File("build/tmp/it-upload-limit-tomcat").walkTopDown().filter { it.isFile && it.name.startsWith("upload_") }.sumOf { it.length() }

    /**
     * [megabytes]MiB의 파일 항목을 보내되 본문을 끝내지 않는다. 그동안 임시 폴더에 쌓인 가장 큰 양과 응답의 상태 코드(응답이 오지 않으면 `null`)를 돌려준다.
     */
    private fun flood(path: String, headers: Map<String, String>, megabytes: Int = 8, chunked: Boolean = true, method: String = "POST"): Pair<Long, Int?> {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 200
            val out = socket.getOutputStream()
            val head = StringBuilder("$method $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n")
            headers.forEach { (k, v) -> head.append("$k: $v\r\n") }
            head.append(if (chunked) "Transfer-Encoding: chunked\r\n\r\n" else "Content-Length: ${megabytes.toLong() * MIB + 4096}\r\n\r\n")
            var peak = 0L
            runCatching {
                out.write(head.toString().toByteArray())
                fun write(bytes: ByteArray) { if (chunked) out.write("${bytes.size.toString(16)}\r\n".toByteArray()); out.write(bytes); if (chunked) out.write("\r\n".toByteArray()); out.flush() }
                write(part("filePath", ByteArray(0)))
                val block = ByteArray(MIB / 4) { 'a'.code.toByte() }
                // 서버가 먼저 거절하면 더 보내지 않는다. 계속 보내면 연결이 초기화되어 응답을 읽지 못한다
                repeat(megabytes * 4) { if (socket.getInputStream().available() > 0) return@runCatching; write(block); peak = maxOf(peak, temporaryBytes()); Thread.sleep(2) }
            }
            var status: Int? = null
            val deadline = System.currentTimeMillis() + 3000
            while (status == null && System.currentTimeMillis() < deadline) {
                peak = maxOf(peak, temporaryBytes())
                val line = runCatching { socket.getInputStream().bufferedReader().readLine() }
                if (line.exceptionOrNull() is java.net.SocketTimeoutException) continue
                status = line.getOrNull()?.split(" ")?.getOrNull(1)?.toIntOrNull()
                break
            }
            return peak to status
        }
    }

    // --- 거절 ---

    @Test
    fun `로그인하지 않은 요청의 큰 멀티파트는 길이를 알리지 않아도 디스크에 쌓이지 않는다`() {
        for (path in listOf("/files", "/", "/-_-api/v1/files", "/users/login", "/sso/oidc/callback/x", "/oauth2/token")) {
            val (peak, _) = flood(path, multipartHeaders(null))
            assertTrue(peak <= MIB, "$path: 임시 파일 ${peak}바이트")
        }
    }

    @Test
    fun `로그인하지 않은 요청은 길이를 알려도 작은 폼만 받는다`() {
        val (peak, status) = flood("/files", multipartHeaders(null), megabytes = 1, chunked = false)
        assertTrue(peak <= MIB, "임시 파일 ${peak}바이트")
        assertEquals(413, status)
    }

    @Test
    fun `로그인한 사용자의 길이를 모르는 멀티파트는 한도에서 끊고 413으로 답한다`() {
        val browser = login(user())
        val (peak, status) = flood("/files", multipartHeaders(browser))
        assertTrue(peak <= LIMIT, "임시 파일 ${peak}바이트")
        assertEquals(413, status)
    }

    @Test
    fun `종류가 form-data가 아니거나 해석할 수 없는 multipart에도 한도를 적용한다`() {
        val browser = login(user())
        for (type in listOf("multipart/mixed; boundary=$BOUNDARY", "Multipart/Form-Data; boundary=$BOUNDARY; x=a b", "multipart/form-data; boundary=a b")) {
            for (chunked in listOf(true, false)) {
                val (peak, status) = flood("/files", multipartHeaders(browser, type), chunked = chunked)
                assertTrue(peak <= LIMIT, "$type(chunked=$chunked): 임시 파일 ${peak}바이트")
                if (!chunked) assertEquals(413, status, type)
            }
        }
    }

    @Test
    fun `읽기 메서드로 보낸 큰 멀티파트도 디스크에 쌓이지 않는다`() {
        assertTrue(flood("/files", multipartHeaders(null), method = "GET").first <= MIB)
        assertTrue(flood("/files", multipartHeaders(login(user())), method = "DELETE").first <= LIMIT)
    }

    @Test
    fun `데이터 올리기 주소는 사이트 관리자가 아니면 본문을 받지 않는다`() {
        val member = user(); val browser = login(member)
        val token = (apiTokens.create(member, "ul", setOf("repo"), null) as TokenCreation.Created).value
        for (path in listOf("/sites/import", "/sites/import;x=1", "/sites/%69mport", "/-_-api/v1/admin/import")) {
            for ((name, headers) in listOf("익명" to multipartHeaders(null), "일반 사용자" to multipartHeaders(browser), "일반 사용자의 토큰" to multipartHeaders(null) + ("Authorization" to "token $token"))) {
                for (chunked in listOf(true, false)) {
                    val (peak, _) = flood(path, headers, chunked = chunked)
                    assertTrue(peak <= LIMIT, "$path($name, chunked=$chunked): 임시 파일 ${peak}바이트")
                }
            }
        }
        val (peak, status) = flood("/sites/import", multipartHeaders(browser))
        assertEquals(0L, peak)
        assertEquals(403, status)
    }

    // --- 정상 요청 ---

    @Test
    fun `한도 안의 첨부는 길이를 알리든 알리지 않든 올라간다`() {
        val browser = login(user())
        for (chunked in listOf(false, true)) {
            val content = ByteArray(MIB - 10) { (it % 97 + (if (chunked) 1 else 0)).toByte() }
            val response = send("/files", part("filePath", content) + end, multipartHeaders(browser), chunked)
            assertEquals(201, response.statusCode(), "chunked=$chunked ${response.body().take(200)}")
            assertTrue(response.body().contains("\"size\":\"${content.size}\""), response.body())
        }
    }

    @Test
    fun `토큰으로 올리는 첨부도 올라간다`() {
        val token = (apiTokens.create(user(), "ul", setOf("repo"), null) as TokenCreation.Created).value
        for (chunked in listOf(false, true)) {
            val response = send("/-_-api/v1/files", part("filePath", ByteArray(MIB - 10) { (it % 89 + (if (chunked) 1 else 0)).toByte() }) + end, multipartHeaders(null) + ("Authorization" to "token $token"), chunked)
            assertEquals(201, response.statusCode(), response.body().take(200))
        }
    }

    @Test
    fun `로그인하지 않은 작은 멀티파트 폼은 값을 읽는다`() {
        val member = user()
        val csrf = cookiesOf(http.send(HttpRequest.newBuilder(URI.create("http://localhost:$port/users/loginform")).build(), HttpResponse.BodyHandlers.discarding())).getValue("XSRF-TOKEN")
        fun field(name: String, value: String) = "--$BOUNDARY\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n"
        val body = field("loginIdOrEmail", member.loginId!!) + field("password", "1234") + field("_csrf", csrf) + "--$BOUNDARY--\r\n"
        val response = send("/users/login", body.toByteArray(), mapOf("Content-Type" to "multipart/form-data; boundary=$BOUNDARY", "Cookie" to "XSRF-TOKEN=$csrf"))
        assertEquals(303, response.statusCode(), response.body().take(300))
        assertTrue(cookiesOf(response).containsKey("JSESSIONID"), response.headers().toString())
    }

    /** 가져오기 파일이다. 라벨 표 하나만 바꾸고, 뒤에 공백을 붙여 한도(2MiB)를 넘긴다. */
    private fun importFile(label: String): ByteArray = ("""{"LABEL": [{"id": 1, "name": "$label", "category": "c"}], "LABEL_SEQ": 10""" + " ".repeat(3 * MIB) + "}").toByteArray()

    private fun labelNames() = jdbc.queryForList("select name from label", String::class.java)

    @Test
    fun `사이트 관리자는 한도를 넘는 데이터 파일을 올릴 수 있다`() {
        val admin = user(admin = true); val browser = login(admin)
        for (chunked in listOf(false, true)) {
            val response = send("/sites/import", part("data", importFile("web-$chunked")) + end, multipartHeaders(browser), chunked)
            assertEquals(303, response.statusCode(), response.body().take(300))
            assertEquals(listOf("web-$chunked"), labelNames())
        }
        val token = "ul-admin-${System.nanoTime()}".also { ApiTokenSupport.grant(tokenRepository, admin, it, setOf("site_admin")) }
        val response = send("/-_-api/v1/admin/import", part("data", importFile("api")) + end, multipartHeaders(null) + ("Authorization" to "token $token"))
        assertEquals(200, response.statusCode(), response.body().take(300))
        assertEquals(listOf("api"), labelNames())
    }

    @Test
    fun `데이터 가져오기의 이어 올리기는 한도를 넘는 파일도 받는다`() {
        val browser = login(user(admin = true)); val body = importFile("tus")
        val common = mapOf("Cookie" to browser.cookies, "X-XSRF-TOKEN" to browser.csrf, "Tus-Resumable" to "1.0.0")
        val created = send("/sites/tus", ByteArray(0), common + ("Upload-Length" to body.size.toString()))
        assertEquals(201, created.statusCode(), created.body().take(300))
        val path = URI(created.headers().firstValue("Location").get()).path
        val half = body.size / 2
        val octets = common + ("Content-Type" to "application/offset+octet-stream")
        assertEquals(204, send(path, body.copyOfRange(0, half), octets + ("Upload-Offset" to "0"), method = "PATCH").statusCode())
        assertEquals(204, send(path, body.copyOfRange(half, body.size), octets + ("Upload-Offset" to half.toString()), chunked = true, method = "PATCH").statusCode())
        val imported = send("/sites/import/tus", "uploadUri=$path".toByteArray(), common - "Tus-Resumable" + ("Content-Type" to "application/x-www-form-urlencoded"))
        assertEquals(303, imported.statusCode(), imported.body().take(300))
        assertEquals(listOf("tus"), labelNames())
    }

    @Test
    fun `LFS 객체는 첨부 한도를 넘어도 올라간다`() {
        settings.setLfsEnabled(true)
        val member = user()
        val project = projects.save(Project(owner = member.loginId, name = "lfs", vcs = "GIT", projectScope = ProjectScope.PRIVATE, createdDate = Date()))
        projectUsers.save(ProjectUser(user = member, project = project, role = roles.findById(RoleType.MEMBER.id).get()))
        val token = (apiTokens.create(member, "ul", setOf("repo"), null) as TokenCreation.Created).value
        val basic = "Basic " + Base64.getEncoder().encodeToString("${member.loginId}:$token".toByteArray())
        for (chunked in listOf(false, true)) {
            val data = ByteArray(3 * MIB) { (it % 101 + (if (chunked) 1 else 0)).toByte() }
            val oid = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
            val response = send("/${member.loginId}/lfs.git/info/lfs/objects/$oid", data, mapOf("Authorization" to basic, "Content-Type" to "application/octet-stream"), chunked, "PUT")
            assertEquals(200, response.statusCode(), response.body().take(300))
        }
    }
}
