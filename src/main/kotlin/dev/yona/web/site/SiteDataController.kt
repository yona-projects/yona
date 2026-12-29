package dev.yona.web.site

import dev.yona.domain.audit.AuditEvent
import dev.yona.domain.audit.AuditOutcome
import dev.yona.domain.site.DataImportResult
import dev.yona.domain.site.DataService
import dev.yona.domain.site.SiteAvatarService
import dev.yona.web.RedirectSupport
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.SiteManagerOnly
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.text.SimpleDateFormat
import java.util.Date

/**
 * 사이트 관리의 데이터 화면, 내려받기, 올리기와 아바타 도구이다. v1.6 `SiteApp.data`, `exportData`, `importData`, `noAvatarUsers`,
 * `setAttachmentToUserAvatar`(`app/controllers/SiteApp.java:352-431`)에 해당한다. 사이트 관리자만 쓴다.
 *
 * 올리기는 기존 데이터를 교체하므로 [DataService]의 설명을 본다.
 */
@Controller
// v1.6 SiteApp: @With(SiteManagerAuthAction) 다음 @AnonymousCheck 순서라 익명은 관리자 검사의 403을 먼저 받는다
@SiteManagerOnly
@AnonymousCheck
class SiteDataController(
    private val data: DataService,
    private val tus: dev.yona.domain.site.TusImportStore,
    private val siteAvatars: SiteAvatarService,
    private val audit: dev.yona.domain.audit.AuditRecorder
) {

    private val log = LoggerFactory.getLogger(javaClass)
    private val json = JsonMapper.builder().build()

    @GetMapping("/sites/data")
    fun data(): ModelAndView = ModelAndView("site/data").addObject("title", "title.siteSetting")

    /**
     * DB 전체를 `yona-data-<yyyyMMddHHmm>.json` 파일로 보낸다. 쓰는 동안 오류가 나면 로그를 남기고 예외를 그대로 전해 응답이 중단되게 한다.
     * v1.6은 오류를 로그로만 남겨 잘린 파일이 정상 응답으로 갔다(R-56-5).
     */
    @GetMapping("/sites/export")
    fun export(): ResponseEntity<StreamingResponseBody> {
        // 스트림은 다른 스레드에서 쓰여 요청 문맥(행위자)을 잃으므로 요청 스레드에서 먼저 남긴다
        audit.record(AuditEvent("site.data_exported", targetType = "site", details = mapOf("via" to "web")))
        val filename = "yona-data-" + SimpleDateFormat("yyyyMMddHHmm").format(Date()) + ".json"
        val body = StreamingResponseBody { out ->
            try {
                data.export(out)
            } catch (e: Exception) {
                log.error("Failed to export data", e)
                throw e
            }
        }
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_TYPE, "application/x-download")
            .header("Content-disposition", "attachment; filename=$filename")
            .body(body)
    }

    /**
     * 올린 파일로 DB를 교체한다. `data` 파트가 없거나 다 가져오지 못했으면(실패한 테이블이 있거나, 파일이 도중에 깨지거나 비어 있으면) 데이터 화면으로,
     * 다 가져왔으면 처음 화면으로 이동한다. 첫 토큰부터 JSON이 아니면 400이다(v1.6 `SiteApp.importData`).
     */
    @PostMapping("/sites/import")
    fun import(@RequestParam(name = "data", required = false) file: MultipartFile?, request: HttpServletRequest, response: HttpServletResponse): Any {
        if (file == null) return RedirectSupport.see(request, response, "/sites/data")
        return try {
            val result = file.inputStream.use { data.import(it) }
            imported(result, "web", request, response)
        } catch (e: Exception) {
            importFailed(e, "web")
        }
    }

    /**
     * 데이터 가져오기의 이어 올리기(TUS 규약) 요청을 받는다(X-53, D-144). 만들기(POST), 상태(HEAD), 이어 올리기(PATCH), 취소(DELETE), 설정(OPTIONS)이
     * 모두 [dev.yona.domain.site.TusImportStore.service]로 간다. 사이트 관리자만 쓴다.
     */
    @RequestMapping("/sites/tus", "/sites/tus/**")
    fun tus(request: HttpServletRequest, response: HttpServletResponse) {
        // TUS 서버는 Content-Type이 정확히 application/offset+octet-stream이어야 받는다(아니면 406). 인코딩 필터나 프록시가 charset을 덧붙여도 받도록 뗀다
        val normalized = object : jakarta.servlet.http.HttpServletRequestWrapper(request) {
            // TUS 서버는 올리기 주소를 컨텍스트 경로 없이 안다. 응답의 Location에는 LocationEncodingFilter가 다시 붙인다
            override fun getRequestURI(): String = super.getRequestURI().removePrefix(request.contextPath.orEmpty())

            override fun getHeader(name: String): String? {
                val value = super.getHeader(name)
                return if (name.equals("Content-Type", ignoreCase = true)) value?.substringBefore(';')?.trim() else value
            }
        }
        tus.service.process(normalized, response)
    }

    /**
     * 이어 올리기를 마친 파일로 DB를 교체한다(D-144). 끝나지 않았거나 없는 올리기는 400이다. 가져온 뒤에는 올린 조각을 지우고
     * [import]와 같은 곳으로 이동한다.
     */
    @PostMapping("/sites/import/tus")
    fun importTus(@RequestParam uploadUri: String, request: HttpServletRequest, response: HttpServletResponse): Any {
        if (!uploadUri.startsWith(dev.yona.domain.site.TusImportStore.UPLOAD_URI + "/")) return ErrorViews.badRequest()
        val input = tus.open(uploadUri) ?: return ErrorViews.badRequest()
        return try {
            val result = input.use { data.import(it) }
            imported(result, "web-tus", request, response)
        } catch (e: Exception) {
            importFailed(e, "web-tus")
        } finally {
            tus.delete(uploadUri)
        }
    }

    /**
     * 가져오기를 감사 기록에 남기고 이동한다. v1.6은 일부 테이블이 실패하거나 파일이 도중에 깨져도 처음 화면으로 가서 실패를 로그에만 남겼다.
     * 다 가져오지 못했으면 가져오기 화면으로 돌아가 실패한 테이블과 도중에 멈췄음을 안내한다(R-56-4).
     */
    private fun imported(result: DataImportResult, via: String, request: HttpServletRequest, response: HttpServletResponse): Any {
        audit.record(result.auditEvent(via))
        if (result.complete) return RedirectSupport.see(request, response, "/")
        val flash = linkedMapOf<String, Any>()
        if (result.failed.isNotEmpty()) { flash[RedirectSupport.WARNING] = "site.data.import.failed"; flash["failedTables"] = result.failed.joinToString(", ") }
        if (result.aborted) flash[if (result.failed.isEmpty()) RedirectSupport.WARNING else "aborted"] = "site.data.import.aborted"
        return RedirectSupport.see(request, response, "/sites/data", flash)
    }

    /** 가져오기가 예외로 끝났다. 테이블을 이미 바꾼 뒤일 수 있으므로 실패도 감사 기록에 남긴다. */
    private fun importFailed(e: Exception, via: String): Any {
        log.error("Failed to import data", e)
        audit.record(AuditEvent("site.data_imported", AuditOutcome.FAILURE, targetType = "site", details = mapOf("via" to via, "error" to e.javaClass.simpleName)))
        return ErrorViews.badRequest()
    }

    /** 활성 사용자 중 아바타가 없는 사용자의 `loginId`, `name`, `email` 목록이다. */
    @GetMapping("/sites/noAvatarUsers")
    fun noAvatarUsers(): ResponseEntity<Map<String, Any>> {
        val list = siteAvatars.usersWithoutAvatar()
            .map { linkedMapOf("loginId" to it.loginId.orEmpty(), "name" to it.name.orEmpty(), "email" to it.email.orEmpty()) }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(mapOf("users" to list))
    }

    /**
     * 이미지 첨부를 사용자의 아바타로 옮긴다. 본문은 `{"avatarFileId": 첨부 번호, "email": "사용자 이메일"}`이다. 첨부가 이미지이고 사용자가 있을 때만
     * 이전 아바타를 지우고 옮기며, 그렇지 않아도 `{"status":200,"message":"OK"}`로 답한다. JSON이 아니거나 값이 빠졌으면 400, 없는 첨부이면 404이다.
     */
    @PostMapping("/sites/setAttachmentToUserAvatar")
    fun setAttachmentToUserAvatar(@RequestBody(required = false) body: String?): ResponseEntity<Map<String, Any>> {
        val node: JsonNode? = body?.let { runCatching { json.readTree(it) }.getOrNull() }?.takeIf { it.isObject }
        if (node == null) return answer(HttpStatus.BAD_REQUEST, "Expecting Json data")
        val attachmentId = node.get("avatarFileId")?.let { value -> if (value.isIntegralNumber) value.longValue() else if (value.isString) value.asString().toLongOrNull() else null }
        val email = node.get("email")?.takeIf { it.isString }?.asString()
        if (attachmentId == null || email == null) return answer(HttpStatus.BAD_REQUEST, "avatarFileId and email are required")
        if (!siteAvatars.assign(attachmentId, email)) return answer(HttpStatus.NOT_FOUND, "The attachment does not exist")
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(mapOf("status" to 200, "message" to "OK"))
    }

    private fun answer(status: HttpStatus, message: String): ResponseEntity<Map<String, Any>> =
        ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(mapOf("message" to message))
}
