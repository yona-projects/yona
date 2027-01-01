package dev.yona.domain.board

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.user.User
import dev.yona.domain.vcs.VcsCapabilities
import dev.yona.domain.vcs.VcsCapability
import dev.yona.repository.ProjectReadmeService
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * 저장소의 README를 본문으로 보이는 글을 다룬다.
 *
 * 글의 본문은 저장소의 README와 같다. 기본 브랜치의 내용이 바뀌는 곳(푸시와 화면의 커밋 뒤의 처리, 풀 리퀘스트 병합, 기본 브랜치 변경, 서버 시작과 자료 가져오기)에서 [refresh]로 맞추므로, 글을 읽는 쪽은 다른 글과 똑같이
 * 저장된 본문을 읽는다(I-726). v1.6은 글을 볼 때만 저장소를 읽어 검색과 알림에는 옛 본문이 나왔다.
 */
@Component
class ReadmePosts(private val accessControl: AccessControl, private val readme: ProjectReadmeService, private val postings: PostingRepository) {

    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    /** [posting]의 본문이 저장소의 README 파일이면 `true`이다. 본문만 바꾸면 저장소와 어긋나므로 커밋해야 한다. Subversion의 글은 아니다. */
    fun showsRepositoryFile(posting: Posting): Boolean = posting.readme == true && VcsCapabilities.supports(posting.project?.vcs, VcsCapability.README_POSTING)

    /** [projectId]의 README 글의 본문을 저장소의 README로 바꾼다. README 글이 없거나 저장소에서 README를 읽지 못하면 그대로 둔다. 저장된 본문이 하나뿐인 글일 수 있다(I-743). */
    @Transactional
    fun refresh(projectId: Long) {
        val posting = postings.findFirstByProjectIdAndReadmeTrue(projectId)?.takeIf { showsRepositoryFile(it) } ?: return
        readme.readFirstFound(requireNotNull(posting.project))?.let { postings.updateBody(requireNotNull(posting.id), it) }
    }

    /** 모든 README 글을 맞춘다. 한 프로젝트가 실패해도 나머지를 계속한다. */
    fun refreshAll() = postings.findReadmeProjectIds().forEach { id ->
        runCatching { refresh(id) }.onFailure { log.warn("Failed to refresh the README post of project {}", id, it) }
    }

    /** [viewer]가 수정 화면에서 [posting]을 고칠 수 있으면 `true`이다. 저장소의 README를 보이는 글은 고치면 커밋하므로 커밋할 수 있어야 한다(I-710). */
    fun canEdit(viewer: User?, posting: Posting): Boolean = accessControl.isAllowed(viewer, posting.asResource(), Operation.UPDATE) &&
        (!showsRepositoryFile(posting) || accessControl.isProjectResourceCreatable(viewer, requireNotNull(posting.project), ResourceType.COMMIT))

    companion object {
        /** 저장소의 README를 보이는 글의 본문만 바꾸려는 요청에 REST가 답하는 까닭이다. */
        const val BODY_IS_FILE = "The body of a README post is the file in the repository. Commit the file instead"
    }
}
