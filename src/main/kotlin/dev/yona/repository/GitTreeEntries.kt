package dev.yona.repository

import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectLoader
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.treewalk.TreeWalk

/**
 * [entry]가 가리키는 트리 항목의 내용이다. 서브모듈이 가리키는 커밋은 이 저장소에 없으므로 열지 않고 `git diff`처럼 `Subproject commit <번호>` 한 줄을 내용으로
 * 본다.
 */
internal fun Repository.openEntry(entry: TreeWalk): ObjectLoader =
    if (entry.getFileMode(0) == FileMode.GITLINK) ObjectLoader.SmallObject(Constants.OBJ_BLOB, "Subproject commit ${entry.getObjectId(0).name}\n".toByteArray())
    else open(entry.getObjectId(0))
