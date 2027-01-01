package dev.yona.domain.board

import dev.yona.access.AccessControl
import dev.yona.access.asResource
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.user.User
import dev.yona.domain.vcs.VcsCapabilities
import dev.yona.domain.vcs.VcsCapability
import org.springframework.stereotype.Component

/** 저장소의 README를 본문으로 보이는 글을 누가 어떻게 고치는지 정한다. */
@Component
class ReadmePosts(private val accessControl: AccessControl, private val readme: dev.yona.repository.ProjectReadmeService) {

    /** [posting]의 본문이 저장소의 README 파일이면 `true`이다. 저장된 본문은 보이지 않으므로 그것만 바꾸면 안 된다. Subversion의 글은 아니다. */
    fun showsRepositoryFile(posting: Posting): Boolean = posting.readme == true && VcsCapabilities.supports(posting.project?.vcs, VcsCapability.README_POSTING)

    /** [posting]의 보이는 본문이다. 저장소의 README를 보이는 글이면 지금 저장소에 있는 내용이고, README가 없으면 비어 있다(I-716). */
    fun body(posting: Posting): String? = if (showsRepositoryFile(posting)) readme.readFirstFound(requireNotNull(posting.project)).orEmpty() else posting.body

    /** [viewer]가 수정 화면에서 [posting]을 고칠 수 있으면 `true`이다. 저장소의 README를 보이는 글은 고치면 커밋하므로 커밋할 수 있어야 한다(I-710). */
    fun canEdit(viewer: User?, posting: Posting): Boolean = accessControl.isAllowed(viewer, posting.asResource(), Operation.UPDATE) &&
        (!showsRepositoryFile(posting) || accessControl.isProjectResourceCreatable(viewer, requireNotNull(posting.project), ResourceType.COMMIT))

    companion object {
        /** 저장소의 README를 보이는 글의 본문만 바꾸려는 요청에 REST가 답하는 까닭이다. */
        const val BODY_IS_FILE = "The body of a README post is the file in the repository. Commit the file instead"
    }
}
