package dev.yona.repository

import org.eclipse.jgit.errors.AmbiguousObjectException
import org.eclipse.jgit.errors.IncorrectObjectTypeException
import org.eclipse.jgit.errors.MissingObjectException
import org.eclipse.jgit.errors.RevisionSyntaxException
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk

/** 주소와 API로 받은 리비전 글을 Git 저장소의 객체로 푼다. */
internal object GitRevisions {

    /**
     * [revision]이 가리키는 커밋이다. 그런 것이 없거나, 커밋이 아닌 객체(트리, 블롭과 그것을 가리키는 태그)이거나, 여러 객체와 겹치는 짧은 번호이거나, 리비전
     * 식이 잘못되었으면 `null`이다.
     */
    fun commit(repository: Repository, walk: RevWalk, revision: String): RevCommit? =
        absentIfUnresolvable { repository.resolve(revision)?.let { walk.parseCommit(it) } }

    /** [read]가 객체를 찾지 못하거나 종류가 달라 낸 예외를 "없음"(`null`)으로 바꾼다. 저장소를 읽지 못한 오류는 그대로 던진다. */
    inline fun <T> absentIfUnresolvable(read: () -> T?): T? = try {
        read()
    } catch (e: MissingObjectException) {
        null
    } catch (e: IncorrectObjectTypeException) {
        null
    } catch (e: AmbiguousObjectException) {
        null
    } catch (e: RevisionSyntaxException) {
        null
    }
}
