package dev.yona.web.issue

import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.issue.IssueEvent
import dev.yona.domain.issue.IssueLabelService
import dev.yona.domain.issue.MilestoneRepository
import dev.yona.domain.project.Project
import dev.yona.domain.pullrequest.PullRequestRepository
import dev.yona.domain.user.User
import dev.yona.domain.user.UserDisplay
import dev.yona.domain.user.UserRepository
import dev.yona.security.AvatarService
import dev.yona.web.TemplateHelper
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils

/**
 * 이슈 타임라인의 이벤트 한 줄(`li.event`)을 HTML로 만든다. v1.6 `issue/partial_event_timeline.scala.html`에 해당한다.
 * v1.6은 번역 메시지의 인자로 HTML 조각(사용자 링크, 마일스톤 링크 등)을 넘기므로 같은 방식으로 문자열을 만든다.
 * 사용자가 쓴 값(이름, 제목, 라벨 이름과 색)은 모두 이스케이프한다.
 */
@Component
class IssueEventHtml(
    private val users: UserRepository,
    private val milestones: MilestoneRepository,
    private val pullRequests: PullRequestRepository,
    private val labelService: IssueLabelService,
    private val avatars: AvatarService,
    private val helper: TemplateHelper,
    private val messages: MessageSource,
    private val siteUrls: dev.yona.util.SiteUrls,
    private val accessControl: dev.yona.access.AccessControl
) {

    /** 이벤트들이 가리키는 사용자, 마일스톤, 풀 리퀘스트, 라벨이다. 이벤트마다 따로 조회하지 않도록 한 번에 읽어 둔다. */
    class Context internal constructor(
        internal val project: Project, internal val viewer: User?, internal val users: Map<String, User>, internal val avatarUrls: Map<Long, String>, internal val milestones: Map<Long, dev.yona.domain.issue.Milestone>,
        internal val pullRequests: Map<Long, dev.yona.domain.pullrequest.PullRequest>, internal val labels: List<dev.yona.domain.issue.IssueLabel>, internal val places: Map<Long, String>
    )

    /** [project]로 옮겨 와 있는 이슈 하나의 [events](시간 순서)를 [viewer]에게 그릴 준비를 한다. */
    fun context(events: List<IssueEvent>, project: Project, viewer: User?): Context {
        val people = events.filter { it.eventType == EventType.ISSUE_ASSIGNEE_CHANGED || it.eventType == EventType.ISSUE_SHARER_CHANGED }.flatMap { listOf(it.oldValue, it.newValue) } + events.map { it.senderLoginId }
        val found = users.findAllByLoginIdIgnoreCase(people.filterNotNull())
        fun numbers(type: EventType) = events.filter { it.eventType == type }.mapNotNull { it.newValue?.toLongOrNull() }.distinct().chunked(1000)
        // 커밋 번호만 남긴 이벤트는 그때 이슈가 있던 프로젝트의 커밋을 가리킨다. 이동 이벤트를 거꾸로 따라가며 옮기기 전의 프로젝트를 찾는다
        val places = HashMap<Long, String>(); var place: String? = null
        for (event in events.asReversed()) {
            place?.let { places[requireNotNull(event.id)] = it }
            if (event.eventType == EventType.ISSUE_MOVED) place = event.oldValue
        }
        return Context(
            project, viewer, found, avatars.avatarUrls(found.values.toList(), AVATAR_SIZE), numbers(EventType.ISSUE_MILESTONE_CHANGED).flatMap { milestones.findAllById(it) }.associateBy { requireNotNull(it.id) },
            numbers(EventType.ISSUE_REFERRED_FROM_PULL_REQUEST).flatMap { pullRequests.findAllById(it) }.associateBy { requireNotNull(it.id) },
            if (events.none { it.eventType == EventType.ISSUE_LABEL_CHANGED }) emptyList() else labelService.labels(project), places
        )
    }

    /** 서버를 하위 경로에 올린 배포에서도 이벤트 줄의 링크가 접두어를 잃지 않게 한다(shell-F16). Gravatar 같은 외부 주소는 그대로 둔다. */
    private fun path(applicationPath: String): String = if (applicationPath.startsWith("/") && !applicationPath.startsWith("//")) siteUrls.path(applicationPath) else applicationPath

    /**
     * 이벤트를 HTML 한 줄로 만든다. 본문 변경 이벤트와 바뀐 라벨이 없는 라벨 이벤트는 화면에 보이지 않으므로 `null`이다.
     *
     * @param previous 타임라인에서 바로 앞이 이벤트이면 그 이벤트(같은 종류가 이어질 때 제목을 생략한다)
     */
    fun render(event: IssueEvent, previous: IssueEvent?, context: Context): String? {
        if (event.eventType == EventType.ISSUE_BODY_CHANGED) return null
        if (event.eventType == EventType.ISSUE_LABEL_CHANGED && event.oldValue.isNullOrBlank() && event.newValue.isNullOrBlank()) return null
        val project = context.project
        val lang = context.viewer?.lang
        fun link(loginId: String?, name: String) = link(loginId, name, context)
        val sender = event.senderLoginId?.let(context.users::get)
        val senderLink = link(sender?.loginId.orEmpty(), sender?.let { UserDisplay.of(it, lang) } ?: unknownName())
        val senderPure = link(sender?.loginId.orEmpty(), sender?.let { UserDisplay.pureName(it, lang) } ?: unknownName())
        val newValue = event.newValue
        val oldValue = event.oldValue
        val body = when (event.eventType) {
            EventType.ISSUE_STATE_CHANGED ->
                "<span class=\"state ${esc(newValue)}\">${message("issue.state.$newValue")}</span>\n" + message("issue.event.$newValue", senderLink)
            EventType.ISSUE_ASSIGNEE_CHANGED -> {
                val key = when {
                    newValue != null && newValue == sender?.loginId -> "issue.event.assignedToMe"
                    newValue != null -> "issue.event.assigned"
                    else -> "issue.event.unassigned"
                }
                val assigned = newValue?.let(context.users::get)
                "<span class=\"state changed\">${message("issue.state.assigned")}</span>\n" +
                    message(key, senderLink, link(newValue, assigned?.let { UserDisplay.of(it, lang) } ?: unknownName()))
            }
            EventType.ISSUE_MILESTONE_CHANGED ->
                "<span class=\"state milestone-changed\">${message("issue.update.milestone.id")}</span>\n" +
                    message("issue.event.milestone.changed", senderLink, milestoneLink(newValue, context))
            EventType.ISSUE_REFERRED_FROM_COMMIT -> {
                val (owner, name) = context.places[event.id]?.split("/", limit = 2)?.takeIf { it.size == 2 } ?: listOf(project.owner, project.name)
                "<span class=\"state changed\">${message("issue.event.referred.title")}</span>\n" +
                    message("issue.event.referred", senderLink, "<strong>${message("code.commits")} <a href=\"${path("/${esc(owner)}/${esc(name)}/commit/${esc(newValue)}")}\" class=\"link\">@${esc(newValue)}</a></strong>")
            }
            EventType.ISSUE_MOVED -> {
                val (owner, name) = (oldValue.orEmpty().split("/") + listOf("", "")).take(2)
                "<span class=\"state changed\">${message("issue.event.moved.title")}</span>\n" +
                    message("issue.event.moved", senderLink, "<strong><a href=\"${path("/${esc(owner)}/${esc(name)}")}\" class=\"link\">${esc(owner)}/${esc(name)}</a></strong>")
            }
            EventType.ISSUE_REFERRED_FROM_PULL_REQUEST -> {
                val pull = newValue?.toLongOrNull()?.let(context.pullRequests::get)
                val target = pull?.toProject
                "<span class=\"state changed\">${message("issue.event.referred.title")}</span>\n" +
                    message(
                        "issue.event.referred", senderLink,
                        "<strong>${message("pullRequest")}\n-${pull?.number} <a href=\"${path("/${esc(target?.owner)}/${esc(target?.name)}/pullRequest/${pull?.number}")}\" class=\"link\">${esc(pull?.title)}</a></strong>"
                    )
            }
            EventType.ISSUE_SHARER_CHANGED -> sharerChanged(event, previous, senderPure, lang, context)
            EventType.ISSUE_LABEL_CHANGED -> labelChanged(event, previous, senderPure, context)
            else -> "${esc(newValue)} by $senderLink"
        }
        return "<li class=\"event\" id=\"event-${event.id}\">\n$body\n" +
            "<span class=\"date\"><a href=\"#event-${event.id}\">${esc(helper.agoOrDateString(event.created))}</a></span>\n</li>"
    }

    private fun sharerChanged(event: IssueEvent, previous: IssueEvent?, senderPure: String, lang: String?, context: Context): String {
        val adding = isAdding(event)
        val same = previous != null && previous.eventType == event.eventType && ((adding && isAdding(previous)) || (isDeleting(event) && isDeleting(previous)))
        val target = (if (adding) event.newValue else event.oldValue)
        val user = target?.let(context.users::get)
        val targetLink = link(target, user?.let { UserDisplay.pureName(it, lang) } ?: unknownName(), context)
        return if (adding) {
            (if (same) "<span class=\"state\"></span>" else "<span class=\"state sharer-added\">${message("issue.sharer")}</span>") + "\n" +
                message("issue.event.sharer.added", senderPure, targetLink)
        } else {
            (if (same) "<span class=\"state\"></span>" else "<span class=\"state sharer-deleted\">${message("issue.event.sharer.deleted.title")}</span>") + "\n" +
                message("issue.event.sharer.deleted", senderPure, targetLink)
        }
    }

    /** 붙인 라벨과 뗀 라벨을 차례로 그린다. 배타 분류의 라벨을 바꾸면 한 이벤트에 둘 다 들어 있다. */
    private fun labelChanged(event: IssueEvent, previous: IssueEvent?, senderPure: String, context: Context): String {
        val same = previous != null && previous.eventType == event.eventType && ((isAdding(event) && isAdding(previous)) || (isDeleting(event) && isDeleting(previous)))
        val added = if (event.newValue.isNullOrBlank()) null else
            (if (same) "<span class=\"state\"></span>" else "<span class=\"state label-added\">${message("issue.event.label.added.title")}</span>") + "\n" +
                message("issue.event.label.added", senderPure, labelBox(event.newValue, context))
        val deleted = if (event.oldValue.isNullOrBlank()) null else
            (if (same) "<span class=\"state\"></span>" else "<span class=\"state label-deleted\">${message("issue.event.label.deleted.title")}</span>") + "\n" +
                message("issue.event.label.deleted", senderPure, labelBox(event.oldValue, context))
        return listOfNotNull(added, deleted).joinToString("\n<br>\n")
    }

    private fun isAdding(event: IssueEvent) = event.oldValue.isNullOrBlank() && !event.newValue.isNullOrBlank()

    private fun isDeleting(event: IssueEvent) = event.newValue.isNullOrBlank() && !event.oldValue.isNullOrBlank()

    /** `분류 - 이름 #색` 형태의 값을 색 상자로 바꾼다. 형식이 다르거나 라벨이 지워졌으면 이름(또는 값)만 보인다. */
    private fun labelBox(value: String?, context: Context): String {
        val text = value.orEmpty()
        val parts = text.split(" - ")
        if (parts.size != 2) return esc(text)
        val category = parts[0].trim()
        val name = parts[1].split(" #")[0].trim()
        val label = context.labels.firstOrNull { it.category?.name == category && it.name == name }
            ?: return esc(name)
        return "<div class='label issue-label' style='background-color: ${dev.yona.domain.issue.IssueLabelStyles.safeColor(label.color)}'>${esc(name)}</div>"
    }

    /** 마일스톤의 제목과 링크이다. 이슈를 옮겨 다른 프로젝트의 마일스톤이면 링크를 걸지 않고, 그 프로젝트를 읽을 수 없는 사람에게는 제목도 알리지 않는다. */
    private fun milestoneLink(value: String?, context: Context): String {
        val milestone = value?.toLongOrNull()?.takeIf { it != NO_MILESTONE }?.let(context.milestones::get) ?: return "<span class=\"bold\">${message("common.none")}</span>"
        val owner = milestone.project
        if (owner?.id != context.project.id) {
            val readable = owner != null && accessControl.isAllowed(context.viewer, owner.asResource(), Operation.READ)
            return "<span class=\"bold\">${if (readable) esc(milestone.title) else message("milestone")}</span>"
        }
        return "<span class=\"bold font-blue\"><a href=\"${path("/${esc(context.project.owner)}/${esc(context.project.name)}/milestone/${milestone.id}")}\" data-bs-toggle=\"tooltip\" data-bs-placement=\"bottom\" title=\"${message("milestone")}\">${esc(milestone.title)}</a></span>"
    }

    /** 사용자 링크(아바타 + 이름)를 만든다. 로그인 ID가 없으면 `Anonymous`이다. */
    private fun link(loginId: String?, name: String, context: Context): String {
        if (loginId == null) return "Anonymous"
        val avatar = context.users[loginId]?.let { context.avatarUrls[it.id] }.orEmpty()
        return "<a href=\"${path("/${esc(loginId)}")}\" class=\"usf-group\" data-bs-toggle=\"tooltip\" data-bs-placement=\"top\" title=\"${esc(name)}\"><img src=\"${esc(path(avatar))}\" class=\"avatar-wrap small\"></a>\n" +
            "<a href=\"${path("/${esc(loginId)}")}\" class=\"usf-group\" data-bs-toggle=\"tooltip\" data-bs-placement=\"top\" title=\"${esc(loginId)}\">\n<strong>${esc(name)}</strong></a>"
    }

    private fun unknownName(): String = message("user.notExists.name")

    private fun message(key: String, vararg args: String): String =
        messages.getMessage(key, args.takeIf { it.isNotEmpty() }, key, LocaleContextHolder.getLocale()) ?: key

    private fun esc(value: String?): String = HtmlUtils.htmlEscape(value.orEmpty())

    private companion object {
        const val AVATAR_SIZE = 64
        const val NO_MILESTONE = -1L
    }
}
