package dev.yona.domain.pullrequest

import org.hibernate.annotations.BatchSize
import org.hibernate.annotations.ColumnDefault
import dev.yona.domain.LONG_TEXT
import dev.yona.domain.enumeration.EventType
import dev.yona.domain.enumeration.PullRequestCommitState
import dev.yona.domain.enumeration.State
import dev.yona.domain.issue.IssueLabel
import dev.yona.domain.project.Project
import dev.yona.domain.user.User
import jakarta.persistence.*
import java.util.Date

/** 풀 리퀘스트이다. */
// 바꾼 컬럼만 저장한다. 병합 검사와 병합과 화면의 수정이 서로 다른 트랜잭션에서 같은 요청을 고치므로, 모든 컬럼을 쓰면 먼저 읽은 쪽이 다른 쪽의 상태나 제목을 되돌린다(A-717)
@org.hibernate.annotations.DynamicUpdate
@Entity
@Table(
    name = "pull_request",
    indexes = [
        Index(name = "ix_pull_request_contributor_35", columnList = "contributor_id"),
        Index(name = "ix_pull_request_fromProject_34", columnList = "from_project_id"),
        Index(name = "ix_pull_request_number", columnList = "number"),
        Index(name = "ix_pull_request_receiver_36", columnList = "receiver_id"),
        Index(name = "ix_pull_request_toProject_33", columnList = "to_project_id")
    ]
)
class PullRequest(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    var title: String? = null,
    @Column(length = LONG_TEXT)
    var body: String? = null,
    @ManyToOne @JoinColumn(name = "to_project_id")
    var toProject: Project? = null,
    @ManyToOne @JoinColumn(name = "from_project_id")
    var fromProject: Project? = null,
    @Column(name = "to_branch")
    var toBranch: String? = null,
    @Column(name = "from_branch")
    var fromBranch: String? = null,
    @ManyToOne @JoinColumn(name = "contributor_id")
    var contributor: User? = null,
    @ManyToOne @JoinColumn(name = "receiver_id")
    var receiver: User? = null,
    var created: Date? = null,
    var updated: Date? = null,
    var received: Date? = null,
    var state: State? = null,
    @Column(name = "is_conflict")
    @ColumnDefault("false")
    var isConflict: Boolean? = false,
    /**
     * 리베이스 병합을 할 수 없는 이유이다(추가 개발 항목 X-28, `decisions.md` D-41 7번). `null`이면 할 수 있고(또는 아직 모르고), `conflict`는 커밋을 다시 적용하다
     * 충돌한다는 뜻이며, `merge-commits`는 병합 커밋이 섞여 있다는 뜻이다. 병합 검사가 다시 계산한다.
     */
    @Column(name = "rebase_blocked", length = 13)
    var rebaseBlocked: String? = null,
    /** 끝까지 마친 마지막 병합 검사가 본 보내는 브랜치의 커밋이다. 새 커밋의 저장과 승인 해제가 같은 트랜잭션에서 끝나야 바뀐다(A-714). */
    @Column(name = "checked_commit_id")
    var checkedCommitId: String? = null,
    /** 그 검사가 본 받는 브랜치이다. */
    @Column(name = "checked_to_branch")
    var checkedToBranch: String? = null,
    @Column(name = "is_merging")
    @ColumnDefault("false")
    var isMerging: Boolean? = false,
    @Column(name = "last_commit_id")
    var lastCommitId: String? = null,
    @Column(name = "merged_commit_id_from")
    var mergedCommitIdFrom: String? = null,
    @Column(name = "merged_commit_id_to")
    var mergedCommitIdTo: String? = null,
    var number: Long? = null,
    // v1.6 Ebean은 트랜잭션 밖에서도 컬렉션을 읽을 수 있다. 병합 커밋 메시지(Reviewed-by)가 트랜잭션 밖에서 리뷰어를 읽으므로 즉시 불러온다.
    @ManyToMany(fetch = jakarta.persistence.FetchType.EAGER) @JoinTable(
        name = "pull_request_reviewers",
        joinColumns = [JoinColumn(name = "pull_request_id")],
        inverseJoinColumns = [JoinColumn(name = "user_id")],
        indexes = [
            Index(name = "fk_pull_request_reviewers_n4user_02", columnList = "user_id")
        ]
    )
    var reviewers: MutableSet<User> = mutableSetOf(),
    /**
     * 담당자이다. v1.6에 없는 추가 항목이다(로드맵 X-14, `decisions.md` D-34). 연결 테이블 `pull_request_assignee`에 저장하며 서비스 규칙으로 지금은 1명까지만
     * 받는다([PullRequestAssigneeService.MAX_ASSIGNEES]).
     */
    @ManyToMany @BatchSize(size = 50) @JoinTable(
        name = "pull_request_assignee",
        joinColumns = [JoinColumn(name = "pull_request_id")],
        inverseJoinColumns = [JoinColumn(name = "user_id")],
        indexes = [Index(name = "ix_pull_request_assignee_user", columnList = "user_id")]
    )
    var assignees: MutableSet<User> = mutableSetOf(),
    /** 라벨이다. 받는 프로젝트의 이슈 라벨만 붙는다(D-34). 연결 테이블 `pull_request_issue_label`에 저장한다. */
    @ManyToMany @BatchSize(size = 50) @JoinTable(
        name = "pull_request_issue_label",
        joinColumns = [JoinColumn(name = "pull_request_id")],
        inverseJoinColumns = [JoinColumn(name = "issue_label_id")],
        indexes = [Index(name = "ix_pull_request_issue_label_label", columnList = "issue_label_id")]
    )
    var labels: MutableSet<IssueLabel> = mutableSetOf(),
    /** 리뷰 판정 이력이다(추가 개발 항목 X-12, `decisions.md` D-35). 읽는 용도이며 서비스가 저장하면서 함께 채운다. 정책은 리뷰어별 최신 판정만 쓴다. */
    @OneToMany(mappedBy = "pullRequest") @BatchSize(size = 50)
    var reviewHistory: MutableList<PullRequestReview> = mutableListOf(),
    /**
     * 리뷰를 요청받고 아직 리뷰하지 않은 사람들이다(**대기 중인 요청만** 둔다). v1.6에 없는 추가 항목이다(로드맵 X-27, `decisions.md` D-37).
     * 연결 테이블 `pull_request_review_request`에 저장한다. 현재 승인한 사람 집합인 [reviewers]와는 별개이다.
     */
    @ManyToMany @BatchSize(size = 50) @JoinTable(
        name = "pull_request_review_request",
        joinColumns = [JoinColumn(name = "pull_request_id")],
        inverseJoinColumns = [JoinColumn(name = "user_id")],
        indexes = [Index(name = "ix_pull_request_review_request_user", columnList = "user_id")]
    )
    var reviewRequests: MutableSet<User> = mutableSetOf(),
    /**
     * 리뷰를 요청받고 아직 구성원이 리뷰하지 않은 팀들이다(**대기 중인 요청만** 둔다). v1.6에 없는 추가 항목이다(X-44, `architecture/team-stage-6.md`). [reviewRequests]와 같은 모양의 연결 테이블
     * `pull_request_review_team_request`에 저장한다.
     */
    @ManyToMany @BatchSize(size = 50) @JoinTable(
        name = "pull_request_review_team_request",
        joinColumns = [JoinColumn(name = "pull_request_id")],
        inverseJoinColumns = [JoinColumn(name = "team_id")],
        indexes = [Index(name = "ix_pr_review_team_request_team", columnList = "team_id")]
    )
    var teamReviewRequests: MutableSet<dev.yona.domain.team.Team> = mutableSetOf()
)

/** 풀 리퀘스트에 포함된 커밋이다. */
@Entity
@Table(
    name = "pull_request_commit",
    indexes = [
        Index(name = "ix_pull_request_commit_pullRequest_37", columnList = "pull_request_id")
    ]
)
class PullRequestCommit(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @ManyToOne @JoinColumn(name = "pull_request_id")
    var pullRequest: PullRequest? = null,
    @Column(name = "commit_id")
    var commitId: String? = null,
    @Column(name = "author_date")
    var authorDate: Date? = null,
    var created: Date? = null,
    @Column(name = "commit_message", length = LONG_TEXT)
    var commitMessage: String? = null,
    @Column(name = "commit_short_id")
    var commitShortId: String? = null,
    @Column(name = "author_email")
    var authorEmail: String? = null,
    @Column(length = 7)
    var state: PullRequestCommitState? = null
)

/** 풀 리퀘스트 이벤트 기록이다. */
@Entity
@Table(
    name = "pull_request_event",
    indexes = [
        Index(name = "ix_pull_request_event_pullRequest_38", columnList = "pull_request_id")
    ]
)
class PullRequestEvent(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @Column(name = "sender_login_id")
    var senderLoginId: String? = null,
    @ManyToOne @JoinColumn(name = "pull_request_id")
    var pullRequest: PullRequest? = null,
    @Column(name = "event_type", length = 34)
    var eventType: EventType? = null,
    var created: Date? = null,
    @Column(name = "old_value", length = LONG_TEXT)
    var oldValue: String? = null,
    @Column(name = "new_value", length = LONG_TEXT)
    var newValue: String? = null
)
