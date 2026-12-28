package dev.yona.web

import dev.yona.access.AccessControl
import dev.yona.access.ResourceLookup
import dev.yona.domain.enumeration.Operation
import dev.yona.domain.enumeration.ResourceType
import dev.yona.domain.misc.Attachment
import dev.yona.domain.misc.AttachmentService
import dev.yona.security.CurrentUserProvider
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.text.Normalizer

/**
 * 컨테이너(이슈, 게시글, 마일스톤 등)에 붙은 첨부 목록을 화면과 API가 쓰는 모양으로 만든다.
 * v1.6 `AttachmentApp.getFileList`(`app/controllers/AttachmentApp.java:234-259`)에 해당한다.
 */
@Component
class AttachmentListing(
    private val attachments: AttachmentService,
    private val resources: ResourceLookup,
    private val accessControl: AccessControl,
    private val currentUserProvider: CurrentUserProvider
) {

    private val json = JsonMapper.builder().build()

    /**
     * 컨테이너의 첨부를 번호 순으로 `{"attachments": [{id, mimeType, name, url, size}]}` 모양으로 돌려준다.
     * 읽을 수 없는 첨부가 하나라도 있으면 `null`이다. 이름은 NFC로 정규화한다.
     */
    fun fileList(containerType: ResourceType, containerId: Long): Map<String, List<Map<String, String>>>? {
        val viewer = currentUserProvider.get().user
        val items = attachments.findByContainer(containerType, containerId).map { attachment ->
            if (!accessControl.isAllowed(viewer, resources.attachmentResource(attachment), Operation.READ)) return null
            info(attachment)
        }
        return HashMap<String, List<Map<String, String>>>().also { it["attachments"] = items }
    }

    /** 같은 종류의 컨테이너 여러 개의 [fileList]를 한 번에 조회한다. 키는 컨테이너 번호이다. 첨부가 없으면 빈 목록이고 읽을 수 없는 첨부가 있으면 `null`이다. */
    fun fileLists(containerType: ResourceType, containerIds: Collection<Long>): Map<Long, Map<String, List<Map<String, String>>>?> {
        val viewer = currentUserProvider.get().user
        val found = attachments.findByContainers(containerType, containerIds)
        return containerIds.associateWith { id ->
            val items = found[id].orEmpty()
            if (items.any { !accessControl.isAllowed(viewer, resources.attachmentResource(it), Operation.READ) }) null
            else HashMap<String, List<Map<String, String>>>().also { it["attachments"] = items.map(::info) }
        }
    }

    /**
     * 컨테이너마다 첨부를 번호 순으로 모두 돌려주되, 읽을 수 없는 첨부는 이름과 주소를 숨기고 `unreadable=true`만 담는다.
     * [fileList]는 읽을 수 없는 첨부가 하나라도 있으면 목록 전체가 `null`이라 이전(migration)처럼 읽을 수 있는 첨부까지 빠졌다(R-58-6).
     * 여러 컨테이너를 한 번에 조회하며 키는 컨테이너 번호이다. 첨부가 없는 컨테이너는 담지 않는다.
     */
    fun fileListsMarkingUnreadable(containerType: ResourceType, containerIds: Collection<Long>): Map<Long, List<Map<String, String>>> {
        val viewer = currentUserProvider.get().user
        return attachments.findByContainers(containerType, containerIds).mapValues { (_, files) ->
            files.map { if (accessControl.isAllowed(viewer, resources.attachmentResource(it), Operation.READ)) info(it) else mapOf("unreadable" to "true") }
        }
    }

    /** 컨테이너 번호를 문자열로 받는다. v1.6은 문자열로 조회하므로 숫자가 아니면 붙은 첨부가 없다. */
    fun fileList(containerType: ResourceType, containerId: String): Map<String, List<Map<String, String>>>? {
        val id = containerId.toLongOrNull() ?: return HashMap<String, List<Map<String, String>>>().also { it["attachments"] = emptyList() }
        return fileList(containerType, id)
    }

    /** [fileList]를 JSON 문자열로 돌려준다. 화면의 `data-attachments`에 쓴다. 읽을 수 없는 첨부가 있으면 오류이다. */
    fun fileListJson(containerType: ResourceType, containerId: Long): String =
        toJson(fileList(containerType, containerId))

    /** [fileList]나 [fileLists]가 돌려준 목록의 JSON 문자열이다. 읽을 수 없는 첨부가 있으면(`null`) 오류이다. */
    fun toJson(files: Map<String, List<Map<String, String>>>?): String = json.writeValueAsString(files ?: throw IllegalStateException("읽을 수 없는 첨부가 있습니다."))

    /** v1.6은 `HashMap`이라 JSON 필드 순서가 해시 순서이다. */
    private fun info(attachment: Attachment): Map<String, String> = HashMap<String, String>().also {
        it["id"] = attachment.id.toString(); it["mimeType"] = attachment.mimeType.orEmpty()
        it["name"] = Normalizer.normalize(attachment.name.orEmpty(), Normalizer.Form.NFC)
        it["url"] = "/files/${attachment.id}"; it["size"] = attachment.size.toString()
    }
}
