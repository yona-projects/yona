package dev.yona.repository.svn

import dev.yona.config.YonaProperties
import dev.yona.domain.project.Project
import dev.yona.domain.user.UserRepository
import dev.yona.io.CharsetDetection
import dev.yona.io.MediaTypes
import dev.yona.repository.CodeAuthors
import dev.yona.security.AvatarService
import dev.yona.util.SiteUrls
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.stereotype.Component
import org.tmatesoft.svn.core.SVNNodeKind

/**
 * Subversion 프로젝트의 코드 브라우저 데이터를 만든다. v1.6 `SVNRepository.getMetaDataFromPath`, `fileAsJson`, `getAvatar`
 * (`app/playRepository/SVNRepository.java:84-190`)에 해당한다.
 *
 * 결과는 Git의 [dev.yona.repository.CodeBrowserService]와 같은 맵 모양이며 화면과 JSON 응답이 함께 쓴다. 폴더 목록과 파일 내용은
 * 지정한 리비전에서 읽고(R-62-2), 폴더 항목의 `commitId`는 리비전 번호이다. 보여 줄 수 있는 크기를 넘는 파일은 내용만 비운다(R-62-8).
 */
@Component
class SvnCodeBrowser(
    private val svn: SvnRepositories,
    private val users: UserRepository,
    private val avatars: AvatarService,
    private val messages: MessageSource,
    private val properties: YonaProperties,
    private val siteUrls: SiteUrls
) {

    /**
     * [path]의 폴더나 파일 정보이다. [revision]은 번호이고 번호가 아니면(`HEAD` 포함) 최신으로 본다. 폴더 목록과 파일 내용도 그 리비전에서 읽는다
     * (v1.6은 경로 종류만 그 리비전으로 판정하고 목록과 내용은 항상 최신에서 읽었다, R-62-2). 경로가 없으면 `null`이다.
     * 폴더는 `{"type": "folder", "data": {이름: {…}}}`, 파일은 `{"type": "file", …}`이다.
     */
    fun metaData(project: Project, revision: String?, path: String, authors: CodeAuthors = CodeAuthors()): Map<String, Any?>? {
        val owner = project.owner.orEmpty()
        val name = project.name.orEmpty()
        val number = revision?.toLongOrNull()
        return when (svn.kindOf(owner, name, path, number)) {
            SVNNodeKind.DIR -> folder(project, path, number, authors)
            SVNNodeKind.FILE -> file(owner, name, path, number, authors)
            else -> null
        }
    }

    private fun folder(project: Project, path: String, revision: Long?, authors: CodeAuthors): Map<String, Any?>? {
        val entries = svn.entries(project.owner.orEmpty(), project.name.orEmpty(), path, revision) ?: return null
        val data = LinkedHashMap<String, Any?>()
        for (entry in entries) {
            val author = entry.author
            val user = authors.find(author, users::findByLoginId)
            val time = entry.date?.time
            data[entry.name] = linkedMapOf(
                "type" to if (entry.directory) "folder" else "file", "msg" to entry.message, "author" to author, "avatar" to authors.avatar(user, null) { avatar(user) },
                "userName" to userName(user), "userLoginId" to user?.loginId.orEmpty(), "createdDate" to time, "commitMessage" to entry.message,
                "commiter" to author, "commitDate" to time, "commitId" to entry.revision,
                "commitUrl" to siteUrls.path("${dev.yona.util.UrlPaths.projectPath(project.owner, project.name)}/commit/${entry.revision}"), "size" to entry.size
            ).withoutMissingDate()
        }
        return linkedMapOf("type" to "folder", "data" to data)
    }

    private fun file(owner: String, name: String, path: String, revision: Long?, authors: CodeAuthors): Map<String, Any?>? {
        val file = svn.file(owner, name, path, revision, properties.codeBrowserMaxFileSize) ?: return null
        // v1.6은 크기를 넘는 파일을 바이너리로 표시했다(R-62-8). Git처럼 바이너리 판정은 그대로 하고, 크기를 넘으면 내용만 비워 "너무 크다" 안내가 나오게 한다
        val binary = dev.yona.io.RawTextBinary.isBinary(file.bytes)
        var data: String? = null
        if (!binary && file.size <= properties.codeBrowserMaxFileSize) data = String(file.bytes, charset(CharsetDetection.detect(file.bytes)))
        val mimeType = MediaTypes.detectRaw(file.bytes, path)
        val user = authors.find(file.author, users::findByLoginId)
        return linkedMapOf(
            "type" to "file", "revisionNo" to file.revision, "commitId" to file.revision, "author" to file.author, "avatar" to authors.avatar(user, null) { avatar(user) }, "userName" to userName(user),
            "userLoginId" to user?.loginId.orEmpty(), "createdDate" to file.date, "commitMessage" to file.message, "commiter" to file.author,
            "size" to file.size, "isBinary" to binary, "mimeType" to mimeType, "data" to data
        ).withoutMissingDate()
    }

    /** 날짜가 없는 리비전이면 날짜 항목을 뺀다. 화면의 스크립트는 `null`을 1970년으로 읽고, 항목이 없으면 날짜를 비운다. */
    private fun LinkedHashMap<String, out Any?>.withoutMissingDate() = apply { if (this["createdDate"] == null) { remove("createdDate"); remove("commitDate") } }

    /** 사용자를 알면 그 아바타를, 모르면 이메일 없는 Gravatar 주소(크기 34)를 쓴다 (v1.6 `getAvatar`). */
    private fun avatar(user: dev.yona.domain.user.User?): String = user?.let { avatars.avatarUrl(it) } ?: avatars.gravatarUrl("", AVATAR_SIZE, dev.yona.security.AvatarService.SVN_DEFAULT_GRAVATAR_IMAGE)

    private fun userName(user: dev.yona.domain.user.User?): String = user?.name ?: messages.getMessage("user.notExists.name", null, LocaleContextHolder.getLocale())

    private companion object {
        const val AVATAR_SIZE = 34
    }
}
