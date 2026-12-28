package dev.yona.mailbox

/**
 * 받은 메일을 처리하지 못한 이유이다. 메시지는 보낸 사람에게 회신으로 알린다. v1.6 `mailbox.exceptions.MailHandlerException`이다.
 * 트랜잭션 안에서 던져도 그대로 나오고 되돌려지게 검사하지 않는 예외로 둔다. 검사 예외이면 `TransactionTemplate`이 다른 예외로 감싸 이유가 회신에 담기지 않는다.
 */
open class MailHandlerException(message: String) : RuntimeException(message)

/** 메일 보낸 사람에게 그 프로젝트에 리소스를 만들 권한이 없다 (v1.6 `PermissionDenied`). */
class PermissionDenied(message: String) : MailHandlerException(message)

/** 그 프로젝트에서 이슈나 게시판 메뉴를 꺼 두었다. 웹에서도 그 주소가 열리지 않는다. */
class MenuDisabled(message: String) : MailHandlerException(message)

/** 댓글을 달 이슈가 없다 (v1.6 `IssueNotFound`). */
class IssueNotFound(number: Long) : MailHandlerException("Issue $number not found")

/** 댓글을 달 게시글이 없다 (v1.6 `PostingNotFound`). */
class PostingNotFound(number: Long) : MailHandlerException("Posting $number not found")
