package dev.yona.repository.hg

import io.github.search5.hg4j.api.Hg
import dev.yona.domain.gpgkey.GpgVerificationService
import dev.yona.domain.project.Project
import dev.yona.domain.vcs.RefUpdate
import org.springframework.stereotype.Component

/**
 * 서명 커밋을 요구하는 규칙(`Ruleset.requireSignedCommits`)을 위한 검사이다(X-7 9c, `decisions.md` D-88 3번). 이름표 이동으로 새로 들어오는 체인지셋마다 이름표가 가리킬
 * 새 머리에서 보이는 `.hgsigs`에 Verified 서명이 있어야 한다. 서명은 서명한 커밋의 후손에 담기므로 푸시에 서명 파일을 더하는 커밋을 함께 올려야 하고, 서명 파일만
 * 바꾸는 커밋은 자기 자신을 서명할 수 없어 검사하지 않는다. 서명 검증(등록 키, 작성자 이메일 일치)은 Git과 같은 [GpgVerificationService]가 한다.
 *
 * 새 커밋은 새 머리의 조상에서 옛 머리의 조상과, 서명을 요구하는 다른 브랜치가 이미 가진 체인지셋을 뺀 것이다. 새 머리를 읽지 못하면(같은 푸시로 막 들어온 체인지셋이 아직 보이지
 * 않는 경우) 확인할 수 없으므로 **거절 쪽**(`unverifiable`)으로 둔다.
 */
@Component
class HgSignedCommits(private val repositories: HgRepositories, private val verification: GpgVerificationService) {

    /** 이번 이동이 더하는 체인지셋 가운데 Verified 서명이 아닌 것의 (짧은 번호, 이유 코드) 목록이다. 비어 있으면 모두 통과이다. */
    fun unverified(project: Project, update: RefUpdate): List<Pair<String, String>> =
        repositories.open(requireNotNull(project.owner), requireNotNull(project.name)).use { unverified(project, it, update) }

    /**
     * 이미 연 [hg]로 판정한다. push 훅 안에서는 아직 확정되지 않은 체인지셋이 훅이 건넨 핸들에만 보이므로 이 핸들을 넘긴다.
     */
    fun unverified(project: Project, hg: Hg, update: RefUpdate): List<Pair<String, String>> {
        if (!HgChangesets.exists(hg, update.new)) return listOf(update.new.take(SHORT_ID) to UNVERIFIABLE)
        val self = update.ref.removePrefix(HgRepositories.HEADS)
        // 옛 값과, 서명을 요구하는 다른 브랜치에서 이미 닿는 체인지셋은 이번에 들어온 것이 아니다. 서명을 요구하지 않는 브랜치까지 빼면 거기에 먼저 올려 규칙을 피할 수 있다(A-715)
        val creating = update.old == RefUpdate.NULL_ID
        // 훅이 건넨 [hg]의 `default` 끝은 이번에 올린 체인지셋일 수 있으므로 확정된 저장소에서 읽는다
        val heads = repositories.open(requireNotNull(project.owner), requireNotNull(project.name)).use { HgRevisions.branchHeads(it) }
        val known = buildList {
            if (!creating) add(update.old)
            addAll(heads.filterKeys { name ->
                name != self && !name.startsWith(HgTopics.PREFIX) &&
                    (project.rulesetsFor(HgRepositories.HEADS + name).any { it.requireSignedCommits == true } || (creating && name == HgRepositories.DEFAULT_BRANCH))
            }.values)
        }
        val signatures = HgSignatures.visibleAt(hg, update.new)
        return HgChangesets.range(hg, update.new, known)
            .filterNot { HgSignatures.onlySigns(it.files) }
            .mapNotNull { changeset ->
                val email = HgAuthors.parse(changeset.author).second
                val result = verification.verifyCommit(signatures[changeset.node], email)
                if (result.verified) null else changeset.node.take(SHORT_ID) to result.reason.code
            }
    }

    private companion object {
        const val SHORT_ID = 12

        /** 새 머리를 읽지 못해 서명을 확인할 수 없다는 이유 코드이다. */
        const val UNVERIFIABLE = "unverifiable"
    }
}
