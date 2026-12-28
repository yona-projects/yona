package dev.yona.domain.site

import dev.yona.domain.audit.AuditRecorder
import dev.yona.domain.audit.auditUser
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.enumeration.UserState
import dev.yona.domain.misc.AttachmentRepository
import dev.yona.domain.misc.AttachmentService
import dev.yona.domain.user.User
import dev.yona.domain.user.UserLookup
import dev.yona.domain.user.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 사이트 관리자가 다른 사용자의 아바타를 다루는 일이다. v1.6 `SiteApp.noAvatarUsers`, `setAttachmentToUserAvatar`(`app/controllers/SiteApp.java:395-431`)에 해당한다. */
@Service
@Transactional
class SiteAvatarService(
    private val users: UserRepository,
    private val userLookup: UserLookup,
    private val attachments: AttachmentRepository,
    private val attachmentService: AttachmentService,
    private val audit: AuditRecorder
) {

    /** 활성 사용자 중 아바타가 없는 사용자를 만든 순서로 찾는다. */
    @Transactional(readOnly = true)
    fun usersWithoutAvatar(): List<User> = users.findWithoutAttachment(UserState.ACTIVE, ResourceType.USER_AVATAR)

    /**
     * 이미지 첨부를 [email] 사용자의 아바타로 옮기고 이전 아바타를 지운다. 첨부가 이미 그 사용자의 아바타이면 그대로 둔다. 이미지가 아니거나 사용자가 없으면 아무것도 하지 않는다.
     *
     * @return 첨부가 있으면 `true`. 없는 번호이면 `false`이다
     */
    fun assign(attachmentId: Long, email: String): Boolean {
        val attachment = attachments.findById(attachmentId).orElse(null) ?: return false
        val target = userLookup.findByEmail(email) ?: return true
        if (attachment.mimeType.orEmpty().split("/")[0].lowercase() != "image") return true
        val userId = requireNotNull(target.id)
        attachmentService.findByContainer(ResourceType.USER_AVATAR, userId).filter { it.id != attachment.id }.forEach { attachmentService.delete(it) }
        attachmentService.moveTo(attachment, ResourceType.USER_AVATAR, userId)
        audit.record(auditUser("site.user_avatar_changed", target, mapOf("attachmentId" to attachmentId)))
        return true
    }
}
