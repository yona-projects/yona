package dev.yona.repository

import dev.yona.domain.gpgkey.GpgVerificationService
import dev.yona.domain.project.Project
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.transport.ReceiveCommand
import org.eclipse.jgit.transport.ReceivePack
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import kotlin.test.assertEquals

/** 한 푸시에 같은 참조가 두 번 들어 있으면 모두 거부하는 것을 검증한다. JGit은 이런 푸시를 거부하지 않는다. */
class GitHooksDuplicateRefTest {

    @Test
    fun `같은 참조를 두 번 담은 푸시는 그 명령을 모두 거부한다`() {
        val hooks = GitHooks(mock(PushPolicy::class.java), mock(PushEvents::class.java), mock(GpgVerificationService::class.java))
        fun id(c: Char) = ObjectId.fromString(c.toString().repeat(40))
        val commands = listOf(ReceiveCommand(id('1'), id('2'), "refs/heads/main"), ReceiveCommand(id('1'), id('3'), "refs/heads/main"), ReceiveCommand(id('1'), id('2'), "refs/heads/other"))
        hooks.preReceive(Project(id = 1, owner = "o", name = "p", vcs = "GIT"), null).onPreReceive(mock(ReceivePack::class.java), commands)
        assertEquals(listOf(ReceiveCommand.Result.REJECTED_OTHER_REASON, ReceiveCommand.Result.REJECTED_OTHER_REASON, ReceiveCommand.Result.NOT_ATTEMPTED), commands.map { it.result })
    }
}
