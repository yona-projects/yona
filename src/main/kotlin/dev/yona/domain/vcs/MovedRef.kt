package dev.yona.domain.vcs

/**
 * 서버가 만드는 커밋(웹 편집, 풀 리퀘스트 병합)이 움직이는 브랜치이다. Mercurial은 이름표에 커밋해도 이름 붙은 브랜치 `default`의 끝이 함께 움직일 수 있어 하나보다 많다.
 *
 * @property ref 브랜치의 전체 이름(`refs/heads/…`)
 * @property type 움직이는 방식이다. 지금 끝의 후손이 아니게 되면 [RefUpdateType.FORCE_UPDATE]이다
 * @property revertsIssueTemplate 지금 끝에 있는 이슈 템플릿의 변경이 새 커밋에는 없어, 파일을 고치지 않고도 템플릿을 되돌리면 `true`이다
 */
data class MovedRef(val ref: String, val type: RefUpdateType, val revertsIssueTemplate: Boolean = false)
