package dev.yona.web.issue

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.Issue
import dev.yona.domain.issue.IssueListService
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import dev.yona.web.project.ProjectViewFactory
import org.springframework.stereotype.Component
import org.springframework.web.servlet.ModelAndView

/** 하위 이슈 선택 상자의 프로젝트 선택지이다. */
data class ProjectOption(val id: Long, val owner: String, val name: String, val logoUrl: String)

/** 하위 이슈 선택 상자의 부모 이슈 선택지이다. */
data class ParentOption(val id: Long, val number: Long, val title: String)

/**
 * 이슈 등록, 수정 폼이 함께 쓰는 선택지와 모델을 만든다. v1.6 `issue/create`, `issue/edit` 템플릿이 템플릿 안에서 하던 조회를 묶었다.
 */
@Component
class IssueFormSupport(
    private val listService: IssueListService,
    private val formOptions: IssueFormOptions,
    private val accessControl: AccessControl,
    private val views: ProjectViewFactory,
    private val issues: dev.yona.domain.issue.IssueRepository
) {

    /** [project]가 이슈 메뉴를 켜 두었는지이다. 끈 프로젝트의 이슈 주소는 404이므로 이슈를 만들거나 옮길 곳으로 고르지 못하게 한다. */
    fun usesIssues(project: Project): Boolean = views.of(project).menuSetting.issue == true

    /**
     * 옮기거나 만들려던 [target]에 권한이 없다고 알리는 화면에 쓸 프로젝트의 화면 정보이다. 번호만으로 고른 [target]을 읽을 수 없으면 그 이름과 설명이 드러나지 않게 [origin]의 것을 쓴다.
     */
    fun refusedView(target: Project, origin: Project, viewer: User?) =
        views.of(if (accessControl.isAllowed(viewer, target.asResource(), Operation.READ)) target else origin)

    /** 이미 정해진 부모 이슈 가운데 [viewer]가 볼 수 없는 것(남의 초안, 읽을 수 없는 프로젝트의 이슈)인지이다. */
    fun isHiddenParent(parent: Issue, viewer: User?): Boolean = !accessControl.isAllowed(viewer, parent.asResource(), Operation.READ)

    /**
     * 폼 화면의 공통 모델을 채운다. 프로젝트를 읽을 수 없는 사람(이슈 하나만 공유받은 사람)에게는 프로젝트의 다른 이슈, 마일스톤, 라벨을 선택지로 보이지 않는다.
     *
     * @param current 수정 중인 이슈. 등록이면 `null`
     * @param parentIssueId 미리 고른 부모 이슈의 번호(PK)
     * @param selectedLabelIds 처음 선택해 둘 라벨
     * @param targetProjectId 옮기거나 만들 곳으로 처음 선택해 둘 프로젝트. `null`이면 [project]
     */
    fun fill(
        mav: ModelAndView, project: Project, viewer: User?, current: Issue?, parentIssueId: Long?, selectedLabelIds: Set<Long> = emptySet(), targetProjectId: Long? = null
    ): ModelAndView {
        val projectView = views.of(project)
        val milestones = formOptions.milestones(project, viewer, current)
        fun milestoneOptions(state: State) = milestones.filter { it.state == state }.map { MilestoneOption(requireNotNull(it.id), it.title.orEmpty(), state.name) }
        val parentOptions = (if (accessControl.isAllowed(viewer, project.asResource(), Operation.READ)) listService.parentCandidates(project, PARENT_CANDIDATE_LIMIT) else emptyList())
            .filter { it.id != current?.id && it.id != parentIssueId }
            .map { ParentOption(requireNotNull(it.id), it.number ?: 0, it.title.orEmpty()) }
        // 부모 이슈 번호는 주소로 받으므로 읽을 수 없는 이슈나 남의 초안이면 고르지 않은 것으로 본다. v1.6은 확인하지 않아 비공개 이슈의 제목이 보였다(A-673)
        val selectedParent = parentIssueId?.let { issues.findById(it).orElse(null) }
            ?.takeUnless { isHiddenParent(it, viewer) }
        return mav
            .addObject("projectView", projectView)
            .addObject("canAssign", accessControl.isProjectResourceCreatable(viewer, project, ResourceType.ISSUE_ASSIGNEE))
            .addObject("canMilestone", projectView.menuSetting.milestone == true && accessControl.isProjectResourceCreatable(viewer, project, ResourceType.ISSUE_MILESTONE))
            .addObject("openMilestones", milestoneOptions(State.OPEN))
            .addObject("closedMilestones", milestoneOptions(State.CLOSED))
            .addObject("hasMilestones", milestones.isNotEmpty())
            .addObject("labelGroups", formOptions.labelGroups(formOptions.labels(project, viewer, current)))
            .addObject("selectedLabelIds", java.util.LinkedHashSet(selectedLabelIds))
            // 즐겨찾기와 최근 방문에 남아 있어도 지금 읽을 수 없거나 이슈 메뉴를 끈 프로젝트는 선택지에서 뺀다. v1.6은 권한을 보지 않았다(A-672)
            .addObject("movableProjects", (viewer?.let { listService.movableProjects(it) } ?: emptyList()).filter { accessControl.isAllowed(viewer, it.asResource(), Operation.READ) && usesIssues(it) }.map {
                ProjectOption(requireNotNull(it.id), it.owner.orEmpty(), it.name.orEmpty(), views.of(it).logoUrl)
            })
            .addObject("parentOptions", parentOptions)
            .addObject("selectedParent", selectedParent?.let { ParentOption(requireNotNull(it.id), it.number ?: 0, it.title.orEmpty()) })
            .addObject("targetProjectId", targetProjectId)
            .addObject("showSubtask", parentIssueId != null || targetProjectId != null || current != null)
            .addObject("logoUrl", projectView.logoUrl)
    }

    private companion object {
        const val PARENT_CANDIDATE_LIMIT = 300
    }
}
