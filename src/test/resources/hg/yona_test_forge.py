# 시험 전용 Mercurial 확장이다. `hg forgecommit -m 설명 -u 작성자 파일...`은 지금 커밋과 부모와 내용(매니페스트)이 같으면서 바뀐 파일 목록만 인자로 준 것으로 적은
# 커밋을 만들고 그 노드를 출력한다. 정상 클라이언트는 만들지 않는 커밋을 서버가 어떻게 판정하는지 시험하려는 것이다.
from mercurial import metadata, phases, registrar
from mercurial.node import hex

cmdtable = {}
command = registrar.command(cmdtable)


@command(b'forgecommit', [(b'm', b'message', b'', b''), (b'u', b'user', b'', b'')], b'FILE...')
def forgecommit(ui, repo, *files, **opts):
    current = repo[b'.']
    changes = metadata.ChangingFiles(touched=files)
    with repo.lock(), repo.transaction(b'forgecommit') as tr:
        repo.changelog.delayupdate(tr)
        node = repo.changelog.add(
            current.manifestnode(), changes, opts['message'], tr,
            current.p1().node(), current.p2().node(), opts['user'], b'0 0', {b'branch': b'default'})
        phases.registernew(repo, tr, phases.draft, [repo.changelog.rev(node)])
    ui.write(hex(node))
