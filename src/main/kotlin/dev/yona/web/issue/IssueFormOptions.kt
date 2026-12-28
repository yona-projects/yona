package dev.yona.web.issue

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.issue.IssueLabelService
import dev.yona.domain.issue.IssueListService
import dev.yona.domain.issue.Milestone
import dev.yona.domain.issue.MilestoneService
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.domain.user.UserDisplay
import dev.yona.security.AvatarService
import org.springframework.stereotype.Component

/** 선택 상자에 보일 사용자이다. */
data class UserOption(val id: Long, val name: String, val displayName: String, val loginId: String, val avatarUrl: String)

/** 선택 상자에 보일 마일스톤이다. */
data class MilestoneOption(val id: Long, val title: String, val state: String)

/** 선택 상자에 보일 라벨이다. */
data class LabelOption(val id: Long, val name: String)

/** 분류별로 묶은 라벨이다. */
data class LabelGroupOption(val id: Long, val name: String, val exclusive: Boolean, val labels: List<LabelOption>)

/** 일괄 변경 막대의 선택지이다. */
data class MassUpdate(val assignable: List<UserOption>, val openMilestones: List<MilestoneOption>, val labels: List<LabelGroupOption>, val hasLabels: Boolean)

/** 이슈 목록, 마일스톤 보기 화면이 함께 쓰는 선택지를 만든다. */
@Component
class IssueFormOptions(
    private val listService: IssueListService,
    private val milestoneService: MilestoneService,
    private val labelService: IssueLabelService,
    private val accessControl: AccessControl,
    private val avatars: AvatarService
) {

    /** 일괄 변경 막대의 선택지이다. 담당자 후보, 열린 마일스톤, 라벨이다. */
    fun massUpdate(project: Project, viewer: User?, labels: List<IssueLabel>): MassUpdate {
        val assignable = listService.assignableUsers(project, viewer, accessControl.isSiteManager(viewer)).map {
            UserOption(requireNotNull(it.id), it.name.orEmpty(), UserDisplay.of(it, viewer?.lang), it.loginId.orEmpty(), avatars.avatarUrl(it, 32))
        }
        val open = milestoneService.list(project, State.OPEN, "dueDate", false).map { MilestoneOption(requireNotNull(it.id), it.title.orEmpty(), "OPEN") }
        return MassUpdate(assignable, open, labelGroups(labels), labels.isNotEmpty())
    }

    /**
     * [issue]의 마일스톤으로 [viewer]에게 보일 수 있는 [project]의 마일스톤이다. 이슈 하나만 공유받아 프로젝트를 읽을 수 없는 사람에게는 이슈에 정해진 것만 보인다. 그것까지 빼면 저장할 때
     * 지워진다. 새 이슈이면 [issue]가 `null`이다.
     */
    fun milestones(project: Project, viewer: User?, issue: Issue?): List<Milestone> =
        if (isReadable(project, viewer)) milestoneService.list(project, State.ALL, "dueDate", false) else listOfNotNull(issue?.milestone)

    /** [issue]의 라벨로 [viewer]에게 보일 수 있는 [project]의 라벨이다. [milestones]와 같은 규칙이다. */
    fun labels(project: Project, viewer: User?, issue: Issue?): List<IssueLabel> =
        if (isReadable(project, viewer)) labelService.labels(project) else issue?.labels.orEmpty().sortedBy { it.id }

    private fun isReadable(project: Project, viewer: User?): Boolean = accessControl.isAllowed(viewer, project.asResource(), Operation.READ)

    /** 라벨을 분류별로 묶는다. */
    fun labelGroups(labels: List<IssueLabel>): List<LabelGroupOption> =
        labels.groupBy { requireNotNull(it.category) }.map { (category, items) ->
            LabelGroupOption(requireNotNull(category.id), category.name.orEmpty(), category.isExclusive == true, items.map { LabelOption(requireNotNull(it.id), it.name.orEmpty()) })
        }
}
