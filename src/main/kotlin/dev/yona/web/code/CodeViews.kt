package dev.yona.web.code

/**
 * 파일이 Git LFS 포인터일 때 화면에 더하는 안내이다(X-8, `decisions.md` D-79 10번). [sizeText]는 실제 파일의 크기, [downloadUrl]은 객체를 내려받는 주소이고
 * 서버에 객체가 없으면 `null`이다.
 */
data class LfsFileView(val sizeText: String, val downloadUrl: String?)

/**
 * 코드 브라우저의 브랜치 선택 상자 항목이다. [url]은 고르면 이동할 주소, [label]은 참조 이름(`refs/heads/master`)이다.
 * [group]은 항목이 속한 구역 제목의 메시지 키(`title.branches`, `title.tags`)이고 구역이 없으면 `null`이다(SVN).
 */
data class BranchOption(val url: String, val label: String, val selected: Boolean, val group: String? = null)

/** 선택 상자의 구역 하나이다. [titleKey]가 `null`이면 제목 없이 항목만 나열한다. */
data class BranchGroup(val titleKey: String?, val options: List<BranchOption>)

/** 선택 상자 항목을 [BranchOption.group]이 이어지는 구간별로 묶는다. 입력 순서를 지킨다. 브랜치가 앞, 태그가 뒤에 오는 이름순 목록을 받는다. */
fun List<BranchOption>.toGroups(): List<BranchGroup> {
    val groups = mutableListOf<Pair<String?, MutableList<BranchOption>>>()
    for (option in this) {
        if (groups.lastOrNull()?.first != option.group || groups.isEmpty()) groups += option.group to mutableListOf()
        groups.last().second += option
    }
    return groups.map { (titleKey, options) -> BranchGroup(titleKey, options) }
}

/** 위쪽 이동 경로(breadcrumb)의 한 칸이다. */
data class Crumb(val href: String, val text: String)

/**
 * 폴더 목록의 한 줄이다.
 *
 * @property id `cb-경로이름` 형태의 요소 식별자
 * @property dataPath 코드 브라우저 JS가 쓰는 `data-path`(이 항목의 전체 경로). 목록의 경로([FolderView.listPath])와 비교하므로 인코딩하지 않는다
 * @property href 항목으로 이동할 주소. 폴더에도 `#cb-…` 앵커는 붙지 않는다([CodePageAssembler])
 * @property fileClass 아이콘 클래스(`dynatree-ico-cf` 폴더, `dynatree-ico-c` 파일)
 * @property userHref 작성자 링크. 알 수 없으면 `null`
 * @property author 작성자의 이름이다. 아바타의 대체 글자로 쓴다
 * @property commitUrl 마지막으로 바꾼 커밋의 주소. 모르면 빈 글자이다
 */
data class FolderEntry(
    val id: String, val name: String, val folder: Boolean, val dataPath: String, val href: String, val fileClass: String,
    val userHref: String?, val author: String, val avatarUrl: String?, val commitUrl: String?, val msg: String?, val ago: String
)

/** 한 폴더의 목록이다. [listPath]는 폴더 경로(루트는 빈 값)이고 폴더가 앞, 파일이 뒤에 온다. */
data class FolderView(val listPath: String, val entries: List<FolderEntry>)

/**
 * 파일 보기이다.
 *
 * @property revId 파일 정보의 커밋 번호(브랜치 머리 커밋)
 * @property rawUrl 원본 주소. 리비전 자리는 [revId]이다
 * @property openUrl 브라우저에서 여는 주소. 리비전 자리는 브랜치 이름이고 Subversion은 리비전 번호이다
 * @property lineEnding 줄바꿈 종류 이름(`DOS`, `UNIX`, `UNDEFINED`). 이진 파일이면 빈 값
 * @property commentCount 이 파일에 달린 코드 리뷰 스레드 수
 * @property mode 본문 표시 방식: `image`, `binary`, `tooBig`, `markdown`, `code`
 * @property git Git 프로젝트이면 `true`. Subversion이면 리비전 번호를 `Revision N`으로 보인다
 * @property shortRevId 화면에 보이는 짧은 커밋 번호이다. 저장소 종류의 관례를 따른다(Git 7자, Mercurial 12자. 목록과 같은 길이)
 */
data class FileView(
    val fileName: String, val path: String, val revId: String, val rawUrl: String, val openUrl: String, val historyUrl: String, val commitUrl: String,
    val userHref: String?, val avatarUrl: String?, val author: String, val ago: String, val commitMessage: String, val lineEnding: String,
    val commentCount: Long, val binary: Boolean, val mode: String, val size: Long, val mimeType: String, val data: String?, val renderedMarkdown: String?,
    val editUrl: String?, val maxFileSize: Long, val siteManager: Boolean, val git: Boolean = true, val lfs: LfsFileView? = null, val shortRevId: String = revId.take(7)
) {
    /**
     * 코드 영역(`#showCode`)의 `data-mimeType` 값이다. v1.6 템플릿은 `@files.get("mimeType")`의 JSON 노드를 그대로 찍어 따옴표가 값에 들어간다
     * (`"text/x-java-source"`).
     */
    val mimeTypeJson: String get() = "\"" + mimeType + "\""
}

/** 화면에 순서대로 놓는 항목이다. 폴더이면 [folder], 파일이면 [file]이 있다. */
data class CodeItem(val folder: FolderView?, val file: FileView?)

/** 코드 브라우저 화면 전체의 값이다. */
data class CodePage(
    val showTabs: Boolean, val filesTabUrl: String, val commitsTabUrl: String, val branchesTabUrl: String?, val branches: List<BranchOption>,
    val rootUrl: String, val projectName: String, val crumbs: List<Crumb>, val downloadUrl: String?, val newFileUrl: String?,
    val items: List<CodeItem>, val initialPath: String, val metaInfoUrl: String, val basePathUrl: String
) {
    /** 태그 화면의 주소이다. 브랜치 탭이 있는 Git 프로젝트에만 있다(D-30). */
    val tagsTabUrl: String? get() = branchesTabUrl?.removeSuffix("branches")?.plus("tags")

    /** 브랜치 선택 상자의 구역이다(D-30). */
    val branchGroups: List<BranchGroup> get() = branches.toGroups()

    /** 스크립트 문자열에 그대로 쓰는 프로젝트 이름. v1.6은 Twirl 값을 JS 이스케이프 없이 넣어 HTML 이스케이프로 나온다. */
    val scriptProjectName: String get() = dev.yona.web.TemplateHelper.escapeHtml(projectName)

    /** 스크립트 문자열에 그대로 쓰는 처음 경로(위와 같다). */
    val scriptInitialPath: String get() = dev.yona.web.TemplateHelper.escapeHtml(initialPath)
}
