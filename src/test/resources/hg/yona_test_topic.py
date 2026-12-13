# 시험 전용 Mercurial 확장이다. `--config yonatest.topic=이름`으로 커밋하면 changeset extra에 topic을 적는다.
# hg-evolve의 topic 확장이 없는 컴퓨터에서도 topic 커밋을 만들어 서버 동작을 시험하려는 것이며 다른 동작은 바꾸지 않는다.


def reposetup(ui, repo):
    if not repo.local():
        return

    class topicrepo(repo.__class__):
        def commit(self, *args, **kwargs):
            topic = self.ui.config(b'yonatest', b'topic')
            if topic:
                extra = dict(kwargs.get('extra') or {})
                extra[b'topic'] = topic
                kwargs['extra'] = extra
            return super(topicrepo, self).commit(*args, **kwargs)

    repo.__class__ = topicrepo
