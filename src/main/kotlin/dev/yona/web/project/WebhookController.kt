package dev.yona.web.project

import dev.yona.access.AccessControl
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.WebhookType
import dev.yona.domain.project.ProjectService
import dev.yona.domain.webhook.WebhookAddress
import dev.yona.domain.webhook.WebhookService
import dev.yona.security.CurrentUserProvider
import dev.yona.util.SiteUrls
import dev.yona.web.RedirectSupport
import dev.yona.web.access.AnonymousCheck
import dev.yona.web.access.IsAllowed
import dev.yona.web.error.ErrorViews
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.servlet.ModelAndView

/** 웹훅 목록의 한 줄이다. */
data class WebhookRow(val id: Long, val payloadUrl: String, val secret: String, val type: String, val gitPush: Boolean, val deleteUrl: String)

/**
 * 프로젝트 웹훅 설정이다. v1.6 `ProjectApp.webhooks`, `newWebhook`, `deleteWebhook`(`app/controllers/ProjectApp.java:1262-1325`)에 해당한다.
 * 모두 프로젝트 수정 권한이 필요하다. 목록 화면은 웹훅 만들기 권한이 있을 때만 등록 폼을 보여 준다.
 *
 * 등록은 보낼 주소(`payloadUrl`, 필수, 2000자 이하, `http`나 `https`), 토큰(`secret`, 250자 이하), 형식(`webhookType`), 푸시 포함 여부(`gitPush`)를 받고 목록으로 303 이동한다.
 * 사이트 관리자가 내부 주소로 가는 웹훅을 막았으면 그런 주소도 거절한다.
 * 입력이 올바르지 않으면 쓰던 폼을 400으로 다시 보이고 항목마다 이유를 적는다. v1.6은 오류를 `{"payloadUrl":[…]}` 모양의 JSON 문자열로 적은 오류 화면을 보여, 사람이 읽기 어렵고 쓴 내용도 잃었다.
 */
@Controller
@AnonymousCheck
class WebhookController(
    private val projectService: ProjectService,
    private val webhooks: WebhookService,
    private val views: ProjectViewFactory,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider,
    private val siteUrls: SiteUrls,
    private val siteSettings: dev.yona.domain.site.SiteSettingService
) {

    @GetMapping("/{user}/{project}/webhooks")
    @IsAllowed(Operation.UPDATE)
    @Transactional(readOnly = true)
    fun list(@PathVariable("user") owner: String, @PathVariable("project") name: String): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val base = siteUrls.path(dev.yona.util.UrlPaths.projectPath(project.owner, project.name))
        return ModelAndView("project/webhooks")
            .addObject("title", "project.webhook")
            .addObject("projectView", views.of(project))
            .addObject("creatable", accessControl.isProjectResourceCreatable(currentUserProvider.get().user, project, ResourceType.WEBHOOK))
            .addObject("newUrl", "$base/webhooks/new")
            .addObject("webhooks", webhooks.list(project).map {
                WebhookRow(requireNotNull(it.id), it.payloadUrl.orEmpty(), it.secret.orEmpty(), (it.webhookType ?: WebhookType.SIMPLE).name, it.gitPush == true, "$base/webhooks/${it.id}")
            })
    }

    /** 새 웹후크 등록 화면이다(목록과 따로 화면, 결정 A-545). 웹후크를 만들 권한이 없으면 403이다. */
    @GetMapping("/{user}/{project}/webhooks/new")
    @IsAllowed(Operation.UPDATE)
    @Transactional(readOnly = true)
    fun newForm(@PathVariable("user") owner: String, @PathVariable("project") name: String): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        if (!accessControl.isProjectResourceCreatable(currentUserProvider.get().user, project, ResourceType.WEBHOOK)) return ErrorViews.forbidden()
        return formView(project, WebhookForm(), emptyMap())
    }

    /** 등록 폼이다. [errors]는 항목 이름마다 보일 메시지 키이다. */
    private fun formView(project: dev.yona.domain.project.Project, form: WebhookForm, errors: Map<String, String>): ModelAndView {
        val base = siteUrls.path(dev.yona.util.UrlPaths.projectPath(project.owner, project.name))
        return ModelAndView("project/webhook-new")
            .addObject("form", form)
            .addObject("errors", errors)
            .addObject("title", "project.webhook.new")
            .addObject("projectView", views.of(project))
            .addObject("action", "$base/webhooks")
            .addObject("listUrl", "$base/webhooks")
            .addObject("webhookTypeOptions", WEBHOOK_TYPE_OPTIONS)
    }

    @PostMapping("/{user}/{project}/webhooks")
    @IsAllowed(Operation.UPDATE)
    @Transactional
    fun create(@PathVariable("user") owner: String, @PathVariable("project") name: String, request: HttpServletRequest, response: HttpServletResponse): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        val payloadUrl = request.getParameter("payloadUrl")
        val secret = request.getParameter("secret")
        val errors = linkedMapOf<String, String>()
        if (payloadUrl.isNullOrEmpty()) errors["payloadUrl"] = "project.webhook.payloadUrl.empty"
        else if (payloadUrl.length > MAX_URL) errors["payloadUrl"] = "project.webhook.payloadUrl.tooLong"
        else if (!WebhookAddress.isValid(payloadUrl)) errors["payloadUrl"] = "project.webhook.payloadUrl.invalid"
        else if (siteSettings.webhookBlockInternal() && WebhookAddress.isInternal(payloadUrl)) errors["payloadUrl"] = "project.webhook.payloadUrl.internal"
        if (secret != null && secret.length > MAX_SECRET) errors["secret"] = "project.webhook.secret.tooLong"
        val type = request.getParameter("webhookType")?.let { value -> WebhookType.entries.firstOrNull { it.name == value } ?: run { errors["webhookType"] = "error.validation"; null } }
        // 체크박스는 켜면 값(`on`)이 오고 끄면 아예 오지 않는다 (v1.6 폼 묶기의 불리언 변환).
        val gitPush = request.getParameter("gitPush")?.lowercase() in TRUE_VALUES
        if (errors.isNotEmpty()) {
            return formView(project, WebhookForm(payloadUrl.orEmpty(), secret.orEmpty(), (type ?: WebhookType.SIMPLE).name, gitPush), errors).also { it.status = org.springframework.http.HttpStatus.BAD_REQUEST }
        }
        webhooks.create(project, requireNotNull(payloadUrl), secret, gitPush, type)
        return RedirectSupport.see(request, response, siteUrls.path("${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/webhooks"))
    }

    @DeleteMapping("/{user}/{project}/webhooks/{id}")
    @IsAllowed(Operation.UPDATE)
    @Transactional
    fun delete(@PathVariable("user") owner: String, @PathVariable("project") name: String, @PathVariable id: Long): Any {
        val project = projectService.findByOwnerAndProjectName(owner, name) ?: return ErrorViews.notFound()
        return if (webhooks.delete(project, id)) ResponseEntity.ok().build<Void>() else ErrorViews.notFound()
    }

    private companion object {
        const val MAX_URL = 2000
        const val MAX_SECRET = 250
        val TRUE_VALUES = setOf("true", "on", "yes", "1")
    }
}

/** 웹후크 등록 폼에 채울 값이다. 처음 열 때는 기본값이고, 검증에 걸려 다시 그릴 때는 사용자가 쓴 값이다. */
data class WebhookForm(val payloadUrl: String = "", val secret: String = "", val webhookType: String = WebhookType.SIMPLE.name, val gitPush: Boolean = false)

/**
 * 웹후크 등록 폼의 형식 선택지이다. [value]는 `webhookType` 요청 값이고 [nameKey], [descKey]는 이름과 설명의 메시지 키이다.
 * 설명은 실제로 받아 본 발송 결과를 적은 것이다(결정 A-544).
 */
data class WebhookTypeOption(val value: String, val nameKey: String, val descKey: String)

private val WEBHOOK_TYPE_OPTIONS = listOf(
    WebhookTypeOption("SIMPLE", "project.webhook.type.simple", "project.webhook.type.simple.desc"),
    WebhookTypeOption("DETAIL_SLACK", "project.webhook.type.slack", "project.webhook.type.slack.desc"),
    WebhookTypeOption("DETAIL_HANGOUT_CHAT", "project.webhook.type.hangout", "project.webhook.type.hangout.desc"),
    WebhookTypeOption("JSON", "project.webhook.type.json", "project.webhook.type.json.desc")
)
