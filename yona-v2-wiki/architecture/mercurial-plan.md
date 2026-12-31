---
title: Mercurial(X-7) 설계: Git 접점 조사와 공통화 계획
type: plan
sources: src/main 전수 검색, hg4j 1.1.0 소스, next 브랜치 P3-12와 P3-33
updated: 2026-12-31
---

# Mercurial(X-7) 설계: Git 접점 조사와 공통화 계획

> **상태: 구현 완료(2026-11-06, 9단계 모두).** 그 뒤 hg4j 1.2.0으로 바꾸고(D-146, 2026-12-12) 기본 브랜치와 topic을 더했다(D-147, D-148). 결정은 [decisions.md](../decisions.md) D-86에 있다. 이 항목은 v1.6에 없는 **추가 항목**이다(D-28). v1.6의 기존 동작과 계약은 바꾸지 않고 새 경로만 더한다.

이 문서는 설계와 진행의 기록이다. 1절부터 6절까지는 구현 전의 조사와 제안이고, 7절은 단계를 끝낸 날의 상태이다. **지금과 다른 것**은 다음과 같다.

| 본문 | 지금 |
|---|---|
| hg4j 1.1.x의 클래스(`MergeCommitCommand`, `TreeMergeCommand`, `GraftInMemory`, `PullCommand`, `BundleCommand`, `HgHttpWireServer`, `HgSshWireServer` 등) | hg4j 1.2.0의 `Hg` 핸들 메서드(`merge()`, `squash()`, `treeMerge()`, `graft()`, `pull()`, `fork()`)와 `HgHttpServer`, `HgSshServer`를 쓴다. 자세한 것은 [hg4j-1.2-upgrade.md](hg4j-1.2-upgrade.md)이다 |
| `web/hg/HgHttpController` | `web/hg/HgHttpFilter`가 와이어 프로토콜과 LFS 경로를 함께 받는다 |
| 이름표(bookmark)만 브랜치로 보이고 기본 위치는 `main`, `master`, `@` 순으로 정한다 | 이름 붙은 브랜치 `default`를 기본 브랜치로 고정하고 `default`와 이름표를 함께 브랜치로 보인다(D-147) |
| 보호 규칙은 이름표 이동에만 적용한다 | `default`에 쌓이는 체인지셋에도 적용한다(D-147). topic은 [hg-topics.md](hg-topics.md)를 따른다(D-148, D-150) |
| 온라인 편집은 Git만 한다 | Mercurial도 한다(`ONLINE_EDITING`, `HgOnlineCommit`). Git에만 있는 능력은 `DEFAULT_BRANCH`와 `LFS`(이 서버의 Git LFS)이다 |
| 예약 참조 `refs/yobi`, 예약 이름표 `yobi/pull/<번호>/…` | `refs/yona`, `yona/pull/<번호>/…` |
| `openRepository`, `RepositoryReader`, `RepositoryDiffer`, `RepositoryMerger`(6절의 제안) | `openGitRepository`(Git 전용), `CodeReader`, `CommitReader`, `TextReader`, `RefReader`, `DiffReader`, `PullRequestBackend`(7.2절부터 7.10절) |
| 사이트 데이터 교환의 테이블 52개 | 뒤의 추가 항목으로 늘었다([data-fix-and-known-limits.md](data-fix-and-known-limits.md)). 저장소 디렉터리를 담지 않는 것은 같다 |

## 1. 목적과 범위

`io.github.search5.hg4j`(Pure Java Mercurial)로 프로젝트의 저장소 종류에 Mercurial을 더한다. 선생님이 정하신 순서는 다음과 같다.

1. 먼저 **Git이 프로그램의 어디에 닿는지**를 조사한다.
2. 그 가운데 **Git, Subversion, Mercurial이 공통으로 겪는 처리 과정**을 가려내어 리팩터링 대상으로 삼는다.
3. 구현에 앞서 이 보고서를 검토한다.

로드맵 X-7의 범위(코드 보기, 커밋 이력, 브랜치 개념, HTTP와 SSH 서빙, zip 내려받기, 브랜치 보호와 push 알림, 웹훅, 풀 리퀘스트 병합, GPG 서명)를 기준으로 하되, 아래 8절의 질문에 답이 나온 뒤에 단계를 확정한다.

## 2. 조사 방법

- Git 접점은 `src/main`의 `org.eclipse.jgit` 사용 파일, `openRepository(`, `project.vcs`, `VCS_GIT`, `@IsOnlyGitAvailable`, 템플릿과 JS의 Git 전용 분기를 전수 검색해 모았다.
- Subversion이 이미 두 번째 종류로 들어와 있으므로 그 통합 방식(`SvnCodeBrowser`, `SvnRepositories`, `ProjectVcsService`)을 선례로 읽었다.
- hg4j는 `~/yona-convert/hg4j`(버전 1.1.0, Maven Central 게시, Mercurial 7.2 기준)의 README, CHANGELOG, `api`와 `transport` 패키지를 읽었다.
- `next` 브랜치에 hg4j를 쓴 이전 시도(P3-12, P3-27, P3-33)의 계획서와 구현이 있어 교훈을 가져왔다(5절).
- 이 컴퓨터에는 실제 `hg` 7.2가 설치되어 있어 상호운용 시험에 쓸 수 있다.

## 3. Git이 닿는 곳(조사 결과)

규모는 다음과 같다. JGit을 직접 쓰는 파일은 37개, 저장소를 여는 곳(`openRepository`)은 41곳, 종류를 가르는 비교(`vcs ==`, `VCS_GIT` 등)는 39개 파일 75줄, `@IsOnlyGitAvailable`은 15개 파일 37곳이다. 템플릿 16곳과 JS(`yobi.git.View.js`, `yobi.git.Write.js` 등)에도 Git 전용 분기가 있다.

| 영역 | 주요 위치 | Git 전용 요소 | Subversion의 현재 처리 | hg4j로 가능한가 |
|---|---|---|---|---|
| 저장소 수명(만들기, 지우기, 옮기기, 이름 바꾸기) | `RepositoryService`, `GitRepositories`, `SvnRepositories` | `repo/git/<소유자>/<이름>.git` 베어 저장소 | `repo/svn/<소유자>/<이름>` | 가능. `InitCommand`로 만들고 디렉터리 이동은 같다 |
| 포크, 복제 | `RepositoryService.cloneRepository` | JGit 로컬 복제 | 지원 안 함 | 가능. `CloneCommand`(로컬 pull 방식) |
| 원격 가져오기(프로젝트 가져오기) | `ProjectImportService`, `GitRepositories.cloneRemote` | JGit 원격 복제, 인증 | 지원 안 함 | 가능. HTTP, SSH pull. 인증 제공자가 있다 |
| 코드 보기(폴더, 파일, README, raw) | `CodeBrowserService`, `ProjectReadmeService`, `RepositoryFileReader` | `TreeWalk`, `ObjectId`, 브랜치 이름으로 해석 | `SvnCodeBrowser` | 가능. `ManifestCommand`, `CatCommand`. 폴더 구조는 평평한 매니페스트를 경로로 묶어야 한다 |
| 커밋 이력, 커밋 상세, 부모, 작성자 | `CommitHistoryService`, `CommitInfo` | `RevWalk` | 이미 `CommitInfo`로 중립화됨 | 가능. `LogCommand`(경로, 시작 리비전 지원) |
| 브랜치와 태그 | `BranchService`, `TagService`, `ExternalTagApiController` | `refs/heads`, `refs/tags`, 주석 태그 | 브랜치는 `HEAD` 하나, 태그 없음 | 가능하나 **개념이 다르다**(8절 질문 1) |
| diff, 커밋 변경, 비교 | `DiffService`, `FileDiff`, `V16DiffAlgorithm`, `DiffHtmlRenderer` | JGit `DiffEntry`, `RawText` | `svn-diff.html` 별도 화면 | 가능. `DiffCommand` 또는 **파일 내용 두 벌로 `V16DiffAlgorithm`을 다시 돌리는 방식**(권장, 6.4절) |
| 변경한 줄의 작성자 추정(리뷰어 추천) | `RelatedAuthorsService` | JGit `blame`, `DiffFormatter`, 이름 바꿈 추적 | 해당 없음 | 가능. `AnnotateCommand`와 복사 메타데이터. 코드 보기 화면에 blame은 없다 |
| zip 내려받기 | `CodeBrowserService.exportZip` | JGit archive | `SvnRepositories.exportZip` | 가능. `ArchiveCommand`(zip) |
| HTTP 서빙 | `GitHttpController`, `GitHttpService` | JGit 스마트 HTTP(`UploadPack`, `ReceivePack`) | WebDAV(`SvnDavService`) | 가능. `HgHttpWireServer`(jakarta 서블릿, 훅, `HgWebPermissions`) |
| SSH 서빙 | `GitSshHandler`, `SshVcsHandler`, `SshCommandRunner` | `git-upload-pack`, `git-receive-pack` | 없음(하지 않기로 함) | 가능. `HgSshWireServer`(`hg -R <저장소> serve --stdio`). **처리기 인터페이스가 이미 있다**(D-66 6번) |
| 인가(HTTP 기본 인증, 접근 권한, 시도 횟수 제한) | `GitHttpController.handle`, `SshAccess`, `ProjectCheckStage` | 종류와 무관한 부분이 대부분 | 별도 DAV 인가 | 공통. 컨트롤러에서 종류와 무관한 부분을 뽑아야 한다 |
| 푸시 전 검사(보호 규칙, 서명 검증) | `GitHooks.preReceive`, `Ruleset.pushViolation` | JGit `ReceiveCommand` 형태로 정의됨 | 없음 | 부분 가능. `registerPreTxnChangegroupHook`, `registerPrePushkeyHook`로 같은 일을 할 수 있다 |
| 푸시 뒤 처리(알림, 웹훅, 이슈 참조, PR 검사, 마지막 푸시 시각) | `GitHooks.postReceive`, `PostReceiveJobs` | `ReceiveCommand`, `RevWalk`로 새 커밋을 구한다 | 없음 | 부분 가능. `registerPostChangegroupHook`에서 노드 범위를 얻는다 |
| 풀 리퀘스트(병합 시도, 병합, 스쿼시, 리베이스, 브랜치 삭제와 복원, 변경 목록) | `PullRequestMerger`, `PullRequestChangesService`, `PullRequestBranchService`, `V16RecursiveMerger` | `refs/yobi/pull/<번호>/head, merged` 숨은 ref, JGit RECURSIVE 병합 | Git 전용(`@IsOnlyGitAvailable`) | **가장 어렵다**. 병합 엔진과 디스크 없는 병합 커밋(`TreeMergeCommand`, `GraftInMemory.commit`)은 있으나 숨은 ref와 병합 방식 세 가지의 대응이 필요하다(8절 질문 3) |
| 규칙(브랜치 보호) | `Ruleset`, `RulesetService`, `RulesetController` | 브랜치 이름 패턴, 푸시 종류(생성, 갱신, 삭제, 강제 갱신) | 해당 없음 | 개념 대응이 필요(8절 질문 1) |
| LFS | `LfsSupport`, `ProjectLfsController`, `LfsSshHandler` | 서버 쪽은 이미 VCS 중립(D-79 15번), 포인터 판별만 Git 전용 | 해당 없음 | 가능. hg4j에 `lfs` 패키지와 서버가 있다. 주소 규칙은 실제 `hg`로 확인해야 한다 |
| 위키 | `WikiService`, `WikiRepositories` | 항상 Git(D-60) | 같음 | **바꾸지 않는다**. 프로젝트 종류와 무관 |
| GPG 서명 검증 | `GitHooks.unverifiedCommits`, `gpg-signing.md` | Git 커밋 서명 | 해당 없음 | 별도 판단. hg4j에 `gpg`와 `sign` 명령이 있다. 서명 방식이 Git과 다르다 |
| 프로젝트 생성, 가져오기, 설정 화면 | `ProjectCreateController`(`VcsOption`), `project/create.html`, `importing.html`, `ProjectSettingController` | 종류 선택 목록은 둘뿐, 가져오기는 `vcs = "GIT"` 고정 | 선택 가능 | 선택지와 문구 추가 |
| 저장소 종류 변경(`changeVCS`) | `ProjectVcsService`, `Project.nextVcs()` | **`GIT`와 `Subversion` 둘을 번갈아 바꾼다**(`nextVcs`) | 같음 | 종류가 셋이 되면 "다음"이 의미가 없다. 대상을 고르는 화면이 필요(8절 질문 6) |
| REST API | `ExternalProjectManageApiController`, `ExternalTagApiController`, `ExternalForkApiController`, `ExternalDeployKeyApiController`, `ProjectDocs` | `vcs` 값 검증과 Git 전용 거절 | 같음 | 허용 값, 거절 문구, 문서 갱신 |
| 지표와 감사 | `VcsMetrics` | `vcs` 태그 `git`, `svn` | 같음 | `hg`만 더하면 된다(설계되어 있음) |
| 기타 연결 | `AutoLinkRenderer`(커밋 링크), `MentionListService`, `RelatedAuthorsService`, `NotificationReceivers`, `UpdateCheckService` | 커밋 해시가 Git 객체라는 가정 | 일부 분기 | 해시 해석을 한 곳으로 모아야 한다 |
| 데이터 교환, 마이그레이션 | `DataService`, `DataTables`, `project.vcs` 열 | 열 값 `GIT`, `Subversion` | 같음 | 열 값 추가(스키마 변경 없음). 가져오기와 내보내기 시험 필요 |
| 시험 | 24개 시험 파일이 JGit이나 Git을 쓰고 50개가 Subversion을 다룬다 | | | 종류별 공통 시험을 만들 수 있다(7.6절) |

### 3.1 한눈에 보이는 구조적 사실

- **저장소 접근은 `RepositoryService`가 문이다.** 그러나 그 문 뒤로 `org.eclipse.jgit.lib.Repository`를 그대로 내어 준다(`openRepository`). 호출한 쪽(41곳)이 JGit 타입을 쓰므로 Mercurial을 더하려면 이 반환형부터 바꿔야 한다.
- **중립화가 이미 된 곳이 있다.** `CommitInfo`, `BranchInfo`, `TagInfo`, 코드 브라우저의 맵 모양은 Git과 Subversion이 같이 쓴다. 이 모양을 Mercurial도 따르면 화면과 JSON 응답이 그대로 쓰인다.
- **SSH 처리기와 LFS는 이미 VCS를 나누어 설계되어 있다.** Mercurial은 같은 자리에 더하면 된다.
- **푸시 훅이 JGit 타입으로 정의되어 있다.** `Ruleset.pushViolation(ReceiveCommand.Type)`, `GitHooks`, `PostReceiveJobs`가 `ReceiveCommand`, `ObjectId`, `RevWalk`를 시그니처에 둔다. 푸시 뒤 처리의 본문(이슈 이벤트, 알림, 웹훅, PR 갱신)은 종류와 무관하지만 입구가 JGit이다.
- **풀 리퀘스트가 Git의 ref 모델에 가장 깊이 묶여 있다.** 숨은 ref(`refs/yobi/pull/...`)와 JGit의 RECURSIVE 병합에 기대고, 풀 리퀘스트 관련 컨트롤러 8개가 `@IsOnlyGitAvailable`이다.

## 4. hg4j가 제공하는 것

**있는 것**(소스에서 확인):

| 필요 | hg4j |
|---|---|
| 저장소 만들기, 열기 | `Hg.init()`, `Hg.open()`, `HgRepository` |
| 읽기 | `CatCommand`, `ManifestCommand`, `LogCommand`(경로와 시작 리비전), `DiffCommand`(리비전 두 개), `AnnotateCommand`, `TagsCommand`, `BranchesCommand`, `BookmarkCommand`, `HeadsCommand`, `ArchiveCommand`(zip 등) |
| 쓰기(서버에서 병합 커밋 만들기) | `TreeMergeCommand`(디스크 없이 3자 병합, `TreeMergeResult`), `GraftInMemory`(작업 디렉터리 없이 접붙이기), `CommitCommand`, `RebaseCommand` |
| 전송 | `PullCommand`, `PushCommand`, `CloneCommand`, HTTP와 SSH 클라이언트 |
| 서빙 | `HgHttpWireServer`(서블릿), `HgSshWireServer`(채널과 무관한 프로토콜), `HgWebPermissions` |
| 훅 | `registerPreChangegroupHook`, `registerPreTxnChangegroupHook`, `registerPostChangegroupHook`, `registerPrePushkeyHook`, `registerPostPushkeyHook`(Git의 pre/post-receive에 해당) |
| 원격 사용자 | `setRemoteUserResolver`(HTTP 인증을 마친 사용자를 넘긴다) |
| 잠금 | 실제 `hg`와 같은 잠금 파일과 순서(`wlock`, 저장소 `lock`)를 써서 **hg4j와 실제 hg가 서로를 막는다** |
| LFS, GPG | `lfs` 패키지(포인터, 서버), `gpg` 패키지와 `sign`, `sigs` 명령 |

**없거나 한계가 있는 것**(CHANGELOG의 알려진 문제와 소스 확인):

- **병합 커밋 공개 진입점은 hg4j 1.1.1에 들어 있다(2026-11-06 구현, 커밋 `a545b7b`, 태그 `v1.1.1`).** 1.1.1의 jar가 Gradle Plugin Portal 저장소(`https://plugins.gradle.org/m2`)에서 내려받아지고 `MergeCommitCommand`와 `MergeCommitResult` 클래스가 들어 있음을 확인했다. **처음 확인한 시점에는 Maven Central에 아직 1.1.0까지만 보였으나, 같은 날 선생님이 알려 주셔서 다시 확인하니 1.1.1 jar와 메타데이터(`release` 1.1.1)가 Central에 올라와 있었다.** 자세한 계약은 4.2절에 있다.
- Mercurial 7.2와 7.2.4만 시험되었고, wire protocol v2, `largefiles`, `upgrade`는 없다.
- `TransportE2EMatrixInteropTest`의 "머리를 만드는 푸시 거절" 시험이 전체 실행에서 가끔 실패한다는 보고가 있다(원인 미상).
- 폴더 트리는 평평한 매니페스트로 주어진다. `TreeWalk.setRecursive(false)`와 `PathFilter`로 한 단계씩 걷는 것은 가능하나 하위 폴더 항목 자체는 내주지 않으므로, 코드 보기용 폴더 목록은 서버가 경로 앞부분으로 묶는다(작은 코드).
- Java 21 필요(hg4j 1.2.0의 클래스 파일 65). 이 프로젝트는 D-151로 Java 25를 쓰므로 그대로 실행된다.

hg4j는 선생님이 직접 관리하시므로 위 한계는 **hg4j에 요청하거나 직접 보완하는 선택지**가 있다. 로드맵에는 "hg4j를 먼저 보완한 뒤 착수"로 적혀 있다. 재확인 결과 보완이 꼭 필요한 것은 **병합 커밋 공개 진입점 하나**이고, 폴더 목록 묶기와 bookmark 변경 처리(`registerPrePushkeyHook`, `registerPostPushkeyHook`가 이미 있다)는 Yona 쪽에서 해결된다.

### 4.1 hg4j 담당 세션이 확인해 준 훅 계약(2026-11-06)

hg4j 담당 세션(`hg-da`)이 소스를 읽고 회신한 내용이다. 푸시 이벤트 중립화(6.3절)의 근거로 쓴다.

| 훅 | context 값 | 비고 |
|---|---|---|
| `postChangegroup` | `repository`, `nodes`(새로 들어온 체인지셋의 40자 hex 목록, 적용된 순서) | 노드 범위가 아니라 **목록**이다. 첫 노드, 마지막 노드, 개수는 목록에서 구한다. bundle1과 bundle2 푸시가 같은 경로라 키가 같다. 저장소 잠금을 놓은 뒤 실행된다. **hg4j 1.1.1에서 고쳐졌다(hg4j 담당 세션 보고, 이 훅의 동작을 내가 직접 실행해 확인하지는 않았다): 새 체인지셋이 하나라도 있을 때만 훅이 불리고 `nodes`에는 새 체인지셋만 담긴다(실제 hg와 같다).** 1.1.0까지는 이미 있는 체인지셋만 담긴 번들을 재푸시해도 훅이 불리고 `nodes`에 기존 노드가 들어왔다. 따라서 **1.1.1 이상을 쓰면 별도 걸러내기가 필요 없다.** |
| `preChangegroup`, `preTxnChangegroup` | 같은 `nodes` | 푸시 전 검사(보호 규칙, 서명)에 쓴다 |
| `prePushkey`, `postPushkey` | `namespace`, `key`, `old`, `new`, `repository` | bookmark 생성은 `old`가 빈 문자열, 삭제는 `new`가 빈 문자열이고 null이 아니다. 값은 노드 hex. pre가 거절하면 구버전 pushkey 명령은 `0\n`, bundle2 파트는 "prepushkey hook failed"로 응답한다. post는 성공했을 때만 불리고 반환값은 무시된다. `namespace`가 `bookmarks`가 아닌 pushkey(phases 등)도 훅은 불리므로 Yona는 `namespace`를 걸러야 한다 |
| SSH | `HgSshWireServer`에 같은 훅 다섯 종류가 있고 같은 `Wire1Commands` 경로로 부른다 | HTTP와 SSH가 같은 변환기를 쓸 수 있다 |

- 폴더 한 단계 걷기는 hg4j에 **없다**. `ManifestWalk`와 `TreeCommand`는 파일 항목 전체를 경로 오름차순으로 평평하게 돌려주므로(treemanifest 하위 폴더도 펼친다) 폴더 목록은 Yona가 경로 앞부분으로 묶는 방식이 맞다.

### 4.2 병합 커밋 공개 진입점 `MergeCommitCommand`(hg4j 1.1.1)

패키지 `io.github.search5.hg4j.api`. `new MergeCommitCommand(HgRepository)` 또는 `Hg.mergeCommit()`.

| 설정 | 설명 |
|---|---|
| `setP1(byte[] 또는 String)` | 받는 쪽 머리. 필수 |
| `setP2(byte[] 또는 String)` | 보내는 쪽 머리. 필수 |
| `setBase(...)` | 선택. 기본은 `hg merge`와 같은 공통 조상 |
| `setUser`, `setMessage` | 필수(메시지는 `hg commit`처럼 줄 끝 공백과 앞뒤 빈 줄을 제거) |
| `setDate("<unix초> <오프셋>")` | 선택. 기본은 현재 시각. 형식이 틀리면 `HgValidationException` |
| `setBranch(String)` | 선택. 기본은 p1의 브랜치 |
| `putExtra(키, 값)` | 선택. 키 `branch`는 `IllegalArgumentException` |
| `setAllowAncestorMerge(boolean)` | 기본 `false`. 한쪽이 다른 쪽의 조상이면 기본은 `hg`처럼 "nothing to merge"로 거절하고, `true`이면 Git `--no-ff` 식 병합 체인지셋을 만든다(트리는 후손 쪽, `hg verify` 통과) |
| `call()` → `MergeCommitResult` | `isConflicted()`, `getConflicts()`(정렬된 경로), `getNode()`(20바이트, 충돌이면 null), `getNodeHex()` |

- 충돌은 예외가 아니라 **결과 값**이고 이때 아무것도 쓰지 않는다. 오류는 예외다(`HgValidationException`: 사용자나 메시지 누락, 날짜 형식, p1과 p2가 같음, 조상 관계(허용하지 않은 경우), treemanifest 저장소. `HgRevisionNotFoundException`: 노드 없음. `HgLockException`).
- 잠금은 저장소 잠금(`lockStore`)과 롤백 트랜잭션만 쓰고 `wlock`과 dirstate는 건드리지 않는다. 실패하면 롤백한다.
- 부모 순서는 p1이 받는 쪽, p2가 보내는 쪽이다(실제 `hg`로 확인).
- changelog-v2와 sidedata 저장소에서 changed-files sidedata가 실제 hg와 같게 붙는다.
- **시험:** 같은 두 머리, 사용자, 날짜, 메시지로 실제 `hg`의 merge와 commit이 만든 체인지셋과 hg4j가 만든 체인지셋의 **노드 해시가 같다**(깨끗한 병합, 삭제와 실행권한과 심볼릭 링크 변경, 같은 파일의 다른 줄 편집, 한쪽 이름 바꿈과 다른 파일 변경). 병합 뒤 `hg verify`, `hg update`, `hg push`가 된다. 실제 `hg push`가 트랜잭션을 연 동안 병합이 기다리고, 두 병합이 동시에 실행돼도 저장소가 검증된다.

**한계(Yona 설계에 영향):**
- **병합이 따라가는 것과 못 따라가는 것.** 복사와 이름 바꿈은 `hg merge`처럼 따라간다(한쪽이 이름을 바꾸고 다른 쪽이 옛 이름을 고치면 새 이름에 합치고 복사 기록을 남긴다). 못 따라가는 것은 (1) 폴더 이름 바꿈(이름이 바뀐 폴더에 상대편이 추가한 파일은 충돌로 보고한다, 실제 `hg`는 새 폴더로 옮긴다), (2) 한쪽이 지우고 다른 쪽이 고친 파일(충돌), (3) 파일 단위 병합 도구가 필요한 병합(충돌), (4) `treemanifest` 저장소(거절)이다. LFS 파일은 포인터가 아니라 내용으로 기록한다. `setAllowAncestorMerge(true)`를 주면 한쪽이 다른 쪽의 조상이어도 `git merge --no-ff` 방식의 병합 커밋을 만든다(실제 `hg merge`는 거절한다). 2026-11-06에 hg4j 소스(`MergeCommitCommand`)를 직접 읽어 바로잡았다. 이전 문장은 hg4j 담당 세션의 최초 회신을 갱신하지 않고 옮긴 오류였다.
- 한쪽이 삭제하고 다른 쪽이 수정한 파일은 충돌이다.
- treemanifest 저장소는 거부한다. LFS 대용량 파일은 포인터가 아니라 실제 내용으로 기록한다. 외부 병합 도구는 없고 줄 단위 병합이다.
- **기존 동작 변경:** 이 작업 중 `TreeMergeCommand`의 버그가 고쳐졌다. 한쪽 삭제와 다른 쪽 수정이 겹치면 삭제가 조용히 이기고 수정이 사라졌으나 이제 충돌로 보고한다(실제 hg와 같음). `GraftInMemory`와 `rebase --dry-run`도 같이 바뀌었고 `graft --to` 충돌 안내 문구를 실제 hg와 같게 맞췄다.

### 4.3 Yona 빌드에 hg4j를 더한 결과(2026-11-06 확인)

- `build.gradle.kts`: `implementation("io.github.search5.hg4j:hg4j:1.1.1")`을 더했다. 처음에는 Maven Central에 1.1.1이 없어 Gradle Plugin Portal 저장소를 한정해 더했으나, 선생님이 Central 게시를 알려 주셔서 **그 저장소는 지웠고** `--refresh-dependencies`로 Central 단독 해결을 확인했다. 해결된 jar에 `MergeCommitCommand`, `HgHttpWireServer`, `HgSshWireServer`가 있음을 시험(`Hg4jDependencyTest`)으로 고정했다.
- **버전 충돌을 하나 찾아 고쳤다.** hg4j는 `sshd-core`와 `sshd-common` 2.20.1을 요구하는데, Spring의 버전 관리가 `sshd-core`만 2.15.0으로 고정해 실행 클래스패스에 두 모듈이 서로 다른 버전으로 섞여 올라왔다. 내장 SSH 서버(X-3)가 영향을 받는 구성이라 두 모듈을 hg4j가 시험한 **2.20.1로 맞췄다.** SSH 시험(`dev.yona.ssh.*`) 포함 101건이 통과했고, 전체 H2 시험은 4,589건(건너뜀 2) 실패 0이었다(11분 54초).
- 그 밖의 전이 의존성은 Yona의 기존 선택이 이긴다: `commons-compress` 1.26.1 요구는 1.28.0, BouncyCastle 1.78 요구는 1.82, `slf4j`는 2.0.18. `zstd-jni`와 `jakarta.servlet-api` 6.1.0이 새로 들어온다.
- 단계 0의 남은 일: 실제 `hg` 7.2 상호운용 기준선과, hg4j를 Spring 서블릿 컨테이너에 올릴 때의 `HgHttpWireServer` 연결 방식 확인.

## 5. 이전 시도(`next` 브랜치, P3-12)의 교훈

`next`에는 hg4j를 쓴 구현이 있다(`HgRepository`, `HgController`, `HgAuthorizationFilter`, `HgSshProtocolHandler`, `HgPushHooks`, `HgPostReceiveEventListener`, 병합 시험 등). 이 저장소(`next2`)와 구조가 달라 그대로 옮기지는 못하지만 판단의 근거로 쓴다.

- **브랜치 대응은 bookmark로 정했다.** Mercurial의 named branch는 커밋에 영구히 새겨지는 별개 개념이고 닫을 수만 있고 지울 수 없어서 Git 브랜치와 1:1이 아니다. bookmark는 움직이는 이름표라 Git 브랜치에 가장 가깝다.
- **포크 PR의 흔적은 bookmark로 남기고 병합 뒤 정리했다.**
- **병합은 임시 복제로 시작해 비용 문제가 보였고** 그래서 in-core 병합 커밋(P3-33)을 설계했다.
- **push 알림과 웹훅이 한동안 빠졌다**(2라운드까지 범위 밖). 푸시 뒤 처리의 입구가 Git에 묶여 있었기 때문이다. 이번에는 입구를 먼저 중립화한다.
- **`.git` 접미사 버그**: 프로젝트 이전과 포크의 물리 디렉터리 이동이 종류와 무관하게 `.git`을 붙였다. 이 저장소는 `RepositoryService`가 종류별로 경로를 처리하므로 같은 문제가 없는지 확인 시험을 둔다.
- **인가 필터 세 개가 비슷한 로직을 반복했다.** 이번에는 공통 부분을 먼저 뽑는다.

## 6. 공통 처리 과정과 리팩터링 설계

### 6.1 Git의 처리 과정을 단계로 보면

1. **수명**: 만들기, 지우기, 옮기기, 포크 복제, 가져오기, 종류 변경.
2. **읽기**: 기본 브랜치, 참조 이름, 폴더와 파일, 이력, 커밋, 부모, diff, blame, zip, README.
3. **서빙**: 클라이언트 프로토콜 처리(HTTP, SSH), 앞단에서 인증, 권한, 시도 제한, 감사, 지표.
4. **푸시 전 검사**: 보호 규칙, 서명 확인, 거절 기록.
5. **푸시 뒤 처리**: 새 커밋 목록 구하기, 이슈 참조 이벤트, 알림, 웹훅, 관련 PR 검사, 마지막 푸시 시각, 최근 푸시한 브랜치.
6. **협업**: 풀 리퀘스트(비교, 병합 시도, 병합, 브랜치 정리).

이 가운데 **종류마다 달라야 하는 것은 "저장소를 읽고 쓰는 일"뿐**이고, 서빙의 앞단(3), 푸시 뒤 처리의 본문(5), 협업의 화면과 상태 기록(6)은 같다. 지금은 이 둘이 JGit 타입을 사이에 두고 뒤섞여 있다. 리팩터링의 핵심은 **이 경계에 중립 계약을 세우는 것**이다.

### 6.2 중립 계약(제안)

```kotlin
/** 저장소 종류. DB 열 값은 v1.6과 같은 문자열을 유지한다("GIT", "Subversion"), Mercurial 값은 질문 2 */
enum class VcsType(val columnValue: String) { GIT("GIT"), SUBVERSION("Subversion"), MERCURIAL(/* D-86 질문 2 */) }

/** 종류가 할 수 있는 일의 선언. 화면, 컨트롤러, API가 `vcs ==` 비교 대신 이것을 묻는다 */
data class VcsCapabilities(
    val branches: Boolean, val tags: Boolean, val fork: Boolean, val pullRequests: Boolean,
    val importFromUrl: Boolean, val httpServing: Boolean, val sshServing: Boolean, val lfs: Boolean,
    val readmePosting: Boolean, val deployKeys: Boolean, val protectedRefs: Boolean, val zipDownload: Boolean
)

/** 한 종류의 저장소를 읽고 쓰는 구현. 지금의 Git*, Svn* 클래스가 이 계약을 구현하는 형태로 정리된다 */
interface VcsBackend {
    val type: VcsType
    val capabilities: VcsCapabilities
    fun lifecycle(): RepositoryLifecycle   // create, delete, move, cloneLocal, cloneRemote
    fun reader(project: Project): RepositoryReader  // entries, file, history, commit, refs, archive, blame
    fun differ(project: Project): RepositoryDiffer  // 두 리비전 사이 파일 내용 쌍
    fun merger(project: Project): RepositoryMerger? // 풀 리퀘스트용, 지원하지 않으면 null
}
```

원칙은 다음과 같다.

- **JGit 타입이 `RepositoryService`의 밖으로 새지 않게 한다.** `openRepository(project): Repository`는 없애고, 41곳이 `reader`, `differ`, `merger`를 쓰게 한다. 이미 중립인 `CommitInfo`, `BranchInfo`, `TagInfo`가 반환형의 바탕이다.
- **`vcs ==` 비교(75줄)는 `capabilities`를 묻는 것으로 바꾼다.** `@IsOnlyGitAvailable`은 `@RequiresCapability(PULL_REQUESTS)`처럼 능력을 선언하는 형태로 바꾼다(로드맵 X-7에 기록해 둔 선행 정리). **v1.6에서 Git 전용이던 기능은 Subversion에 계속 거절되어야 하므로 거절 응답은 지금과 같게 한다**(시험으로 고정).
- **모든 변경은 동작을 바꾸지 않는 리팩터링으로 먼저 한다.** Mercurial은 그 위에 더한다.

### 6.3 푸시 이벤트 중립화(핵심 공통 부분)

`GitHooks`와 `PostReceiveJobs`, `Ruleset.pushViolation`의 입구를 다음 값으로 바꾼다.

```kotlin
data class RefUpdate(val ref: String, val old: String?, val new: String?, val type: RefUpdateType) // CREATE, UPDATE, FAST_FORWARD 아님(강제), DELETE
data class PushedCommit(val id: String, val shortId: String, val message: String, val authorName: String, val authorEmail: String, val committerName: String, val committerEmail: String, val time: Date)
```

- Git 쪽은 `ReceiveCommand`를 `RefUpdate`로 옮기는 얇은 변환만 둔다.
- 푸시 뒤 본문(이슈 참조 이벤트, 알림, 웹훅, PR 갱신, 마지막 푸시 시각, 최근 푸시한 브랜치)은 `RefUpdate`와 `PushedCommit`만 받는다. 새 커밋을 구하는 일은 종류별 `reader`가 맡는다.
- **Mercurial의 푸시는 ref 갱신이 아니라 "체인지그룹 도착"이다.** 새 체인지셋 노드 범위와 이름표(bookmark) 변경이 따로 온다(`pushkey`). 변환기는 이 둘을 합쳐 `RefUpdate` 목록을 만든다: 새 머리가 생기면 CREATE나 UPDATE, bookmark의 이동과 삭제는 UPDATE와 DELETE. 이 대응이 8절 질문 1과 이어진다.

### 6.4 diff 중립화

`FileDiff`와 `V16DiffAlgorithm`은 v1.6의 diff 출력과 어긋나지 않도록 정밀하게 맞춘 코드다(A-번호가 다수). hg4j의 `DiffCommand` 출력을 따로 맞추면 두 번째 구현을 유지해야 한다. 제안은 **리비전 두 개의 같은 경로 파일 내용을 읽어 `V16DiffAlgorithm`에 넣는 방식**이다(Subversion도 이 방식으로 맞출 수 있다). 이러면 화면과 줄 단위 코멘트 위치가 종류와 무관하게 같고, 변경 파일 목록(추가, 삭제, 이름 바꿈)만 종류별로 구하면 된다. 이름 바꿈과 복사는 Mercurial이 커밋에 기록하므로(`copy` 메타데이터) 오히려 정확하게 얻을 수 있다.

### 6.5 서빙의 공통 앞단

`GitHttpController.handle`에는 기본 인증, 시도 횟수 제한, 권한 판정, 거절 응답, 지표가 종류와 무관하게 들어 있다. 이 부분을 `VcsServingGate`(가칭)로 뽑고 Git, Mercurial 컨트롤러가 같이 쓴다. SSH는 `SshVcsHandler`가 이미 이 모양이므로 Mercurial 처리기만 더한다.

### 6.6 풀 리퀘스트

공통화가 가장 어려운 곳이다. 계약은 다음 정도로 나눈다.

- `RepositoryMerger.attempt(pr)`: 충돌 여부와 가져올 커밋 목록.
- `RepositoryMerger.merge(pr, method, message)`: 병합 커밋, 스쿼시, 리베이스 중 하나로 반영하고 병합된 커밋 id를 돌려준다.
- 보내는 브랜치의 삭제와 복원, 변경 파일 목록, 이전 코멘트의 유효성 판정은 같은 계약 안에서 종류별 구현.
- **Mercurial 구현은 단계를 나눈다**(질문 3): 처음에는 "병합 커밋" 방식만 지원하고, 스쿼시와 리베이스는 hg4j의 `GraftInMemory`, `RebaseCommand` 상태를 보고 뒤 단계로 둔다.

## 7. 구현 단계 제안(시험 먼저, DB 세 종류)

| 단계 | 내용 | 동작 변화 | 시험 |
|---|---|---|---|
| 0 | hg4j 의존성(`io.github.search5.hg4j:hg4j:1.1.0`)과 JDK 확인, 실제 `hg` 7.2로 상호운용 기준선 만들기(복제, 푸시, 이름표, 서명), hg4j에 요청할 보완 목록 확정 | 없음 | 상호운용 시험 틀 |
| 1 | **공통화 리팩터링 A**: `VcsType`와 `VcsCapabilities` 도입, `vcs ==` 75줄과 `@IsOnlyGitAvailable` 37곳을 능력 질의로 교체 | 없음(거절 응답 동일) | 기존 시험 전체와 종류별 거절 시험 |
| 2 | **공통화 리팩터링 B**: `RepositoryReader`, `RepositoryLifecycle` 도입, `openRepository`가 JGit 타입을 내보내지 않게 하고 읽기 서비스 7곳을 계약 위로 옮김 | 없음 | 기존 시험 전체 |
| 3 | **공통화 리팩터링 C**: 푸시 이벤트 중립화(`RefUpdate`, `PushedCommit`), `Ruleset.pushViolation`, `GitHooks`, `PostReceiveJobs` | 없음 | 푸시 알림, 웹훅, 규칙 시험 |
| 4 | **공통화 리팩터링 D**: diff 내용 기반화, 서빙 앞단 분리, 종류 변경의 대상 선택 | 없음 | diff 시험(출력 바이트 동일), 서빙 시험 |
| 5 | Mercurial 저장소 수명과 읽기(코드 보기, 이력, 이름표, 파일, zip, README) | 새 종류 | 실제 저장소를 만들어 확인 |
| 6 | Mercurial 서빙(HTTP, SSH)과 인가, 푸시 전 검사와 푸시 뒤 처리 | 새 종류 | 실제 `hg clone`, `hg push`로 end-to-end, 알림과 웹훅 확인 |
| 7 | 포크, 가져오기, 프로젝트 생성 화면, REST, 문서, 지표, 감사 | 새 종류 | 화면 Playwright 한 번, REST |
| 8 | 풀 리퀘스트(병합 커밋), 이후 스쿼시와 리베이스 | 새 종류 | 병합 시험, 충돌 시험 |
| 9 | LFS 주소, GPG 서명, 데이터 교환 | 새 종류 | 실제 `hg`와 `git-lfs` 확인 |

1~4단계는 **새 기능 없이 구조만 바꾸므로** 기존 시험이 그대로 통과해야 한다. 이 4단계를 끝내면 Subversion과 Git이 같은 계약을 쓰게 되고, 그 자체로 코드 정리의 성과다. Mercurial 없이 멈춰도 손해가 없다.

### 7.1 1단계 진행 기록(2026-11-06)

**1a 완료(커밋 `8fc5cc4e9`).** `domain/vcs/VcsType.kt`에 `VcsType`(열 값, 능력 집합), `VcsCapability`, `VcsCapabilities.supports(열 값, 능력)`을 두고, `@IsOnlyGitAvailable`(37곳, 15개 파일)을 `@RequiresVcs(능력)`으로 바꿨다. 능력은 기능별로 나누었다: 풀 리퀘스트 컨트롤러 9개는 `PULL_REQUESTS`, 포크는 `FORK`, 브랜치는 `BRANCHES`, 태그는 `TAGS`, 배포 키는 `DEPLOY_KEYS`, LFS는 `LFS`, 규칙은 `PROTECTED_REFS`. 접근 검사의 실행 순서는 어노테이션 종류와 무관한 규칙이라 그대로이고, 400 응답 문구도 같다. 관련 시험 564건 통과.

**1b: 기능 확인용 비교를 능력 질의로 교체.** 웹과 도메인의 `vcs ==` 비교 가운데 "이 종류가 이 기능을 지원하는가"를 묻는 곳을 바꿨다. 능력을 일곱 개 더했다: `DEFAULT_BRANCH`, `README_POSTING`, `ARCHIVE_DOWNLOAD`, `ONLINE_EDITING`, `LINE_COMMENT_THREADS`, `COMMIT_EMAILS`(Git이 가짐), `NUMERIC_REVISIONS`와 `AUTHOR_LOGIN_IDS`(Subversion이 가짐). 템플릿은 `ProjectViewContext.git` 대신 `view.vcs.pullRequests`처럼 이름 있는 속성(`VcsSupport`)을 쓴다. 모르는 `vcs` 값은 이전처럼 아무것도 지원하지 않는다(v1.6의 `"GIT".equals(vcs)`가 거짓인 것과 같다).

**남긴 것(2단계의 몫).** 어느 구현을 부를지 정하는 분기는 기능 질의가 아니라 백엔드 호출이라 1단계에서 바꾸지 않았다: `CodeBrowserController`의 501 분기, `CommitViewController`와 `ReviewCommentController`의 Subversion 분기, `NoheadViews`, `SvnDavService`, `GitHttpController`, `RepositoryUrls`, `ProjectViewContext.cloneUrl`, SSH 처리기 상수, `AutoLinkRenderer`, `VcsMetrics`. 종류 목록을 쓰는 `ProjectCreateController`의 선택지와 `ProjectDocs`, `Project.nextVcs()`는 새 종류가 생기는 5단계와 종류 변경 대상 선택(4단계)에서 함께 바꾼다.

### 7.2 2단계 진행 기록(2026-11-06)

종류별 구현을 `project.vcs` 값으로 고르는 등록부 `VcsBackends`(`repository/VcsBackend.kt`)를 두고, 역할별 계약과 Git, Subversion 구현을 나눴다. 역할별로 따로 등록해서(`@Component`) 새 종류는 구현 빈을 더하기만 하면 되고, 시험에서는 필요한 역할만 묶을 수 있다. 모르는 종류나 구현이 없는 역할은 이전과 같은 `UnsupportedOperationException("지원하지 않는 VCS입니다: …")`이다.

| 단계 | 계약 | Git 구현 | Subversion 구현 | 정면(지표, 조합만 남김) |
|---|---|---|---|---|
| 2a | `RepositoryLifecycle`(만들기, 지우기, 옮기기, 참조 이름, 기본 브랜치, 포크, 가져오기) | `GitLifecycle` | `SvnLifecycle` | `RepositoryService` |
| 2b | `CommitReader`(이력, 커밋, 여러 커밋, 부모) | `GitCommitReader` | `SvnCommitReader` | `CommitHistoryService` |
| 2c | `CodeReader`(비었는지, 폴더와 파일 정보, 중간 폴더, 원본, 큰 파일, zip), `LargeRawFile` | `GitCodeReader` | `SvnCodeReader` | `CodeBrowserService` |
| 2d | `TextReader`(파일 텍스트, README, 게시글용 README) | `GitTextReader` | `SvnTextReader` | `ProjectReadmeService`, `RepositoryFileReader` |
| 2e | `RefReader`(브랜치, 태그 읽기와 쓰기), `RefHead`, `TagAuthor` | `GitRefReader` | 없음(브랜치와 태그가 없는 종류) | `BranchService`, `TagService` |

- 정면 서비스의 공개 메서드는 그대로라서 화면과 API 호출처 50곳 가까이는 바뀌지 않았다. 지표(`metrics.operation`)도 정면에 남아 있다.
- `TagService.create`의 태그 단 사람이 JGit 타입(`PersonIdent`)이던 것을 종류와 무관한 `TagAuthor`로 바꿨다.
- **`openRepository`를 `openGitRepository`로 이름을 바꿨다.** JGit 저장소를 그대로 돌려주므로 Git 전용 하위 시스템만 쓰고, 종류와 무관한 읽기는 모두 계약을 거친다. 남은 호출 지점은 `GitDependencyGuardTest`가 목록으로 지킨다(온라인 커밋, 푸시 뒤 처리, Git 서빙, diff, 풀 리퀘스트, 자동 링크). 이 목록은 3단계, 4단계와 풀 리퀘스트 단계에서 하나씩 줄인다.
- 시험: 등록부가 종류로 구현을 고르는지, 빈 저장소의 동작이 Git과 Subversion에서 어떻게 다른지(`VcsBackendsTest`), Git 의존 지점이 늘지 않는지(`GitDependencyGuardTest`)를 새로 추가했다.

### 7.3 3단계 진행 기록(2026-11-06)

푸시 전 검사와 푸시 뒤 처리를 JGit 타입에서 떼어 저장소 종류와 무관하게 만들었다.

| 구성 | 위치 | 역할 |
|---|---|---|
| `RefUpdate`, `RefUpdateType`(`CREATE`, `UPDATE`, `FORCE_UPDATE`, `DELETE`), `RefUpdates` | `domain/vcs/RefUpdate.kt` | 푸시로 ref 하나가 바뀐 일. 옛 번호와 새 번호는 40자 16진수이고 없으면 영 40개(`NULL_ID`, Git의 영 번호이자 Mercurial의 null 노드) |
| `GitRefUpdates` | `repository/GitRefUpdates.kt` | JGit `ReceiveCommand` → `RefUpdate` 변환(Git 쪽에 남은 유일한 변환) |
| `PushPolicy` | `repository/PushPolicy.kt` | 푸시 전 검사의 본문: 예약된 `refs/yobi` 거부, 규칙 묶음(삭제, 강제 푸시, 갱신 제한, 풀 리퀘스트 요구), 서명 커밋 요구. 서명 확인할 커밋을 구하는 일은 호출한 쪽이 람다로 넘긴다. 지표와 감사 기록은 종류 이름(`git`, `hg`)으로 남는다 |
| `PushEvents` | `repository/PushEvents.kt` | 푸시 뒤 처리의 본문: 마지막 푸시 시각, 최근 푸시한 브랜치, 새 커밋 작업(`PostReceiveJobs`), 감사 기록(`<종류>.push`, `.force_push`, `.ref_deleted`) |
| `GitHooks` | `repository/GitHooks.kt` | JGit 훅을 위 둘에 연결하는 얇은 어댑터. 서명 확인할 새 커밋을 JGit으로 구하는 일만 한다 |
| `CommitReader.pushedCommits` | `VcsBackend.kt`, `GitCommitReader` | 푸시가 가져온 커밋을 구한다. 푸시가 없는 Subversion은 빈 목록 |

- `Ruleset.pushViolation`이 JGit 타입 대신 `RefUpdateType`을 받는다. 풀 리퀘스트 브랜치 삭제와 브랜치 화면의 삭제 가능 판정도 같은 타입을 쓴다.
- `PostReceiveJobs.afterPush`는 `RefUpdate` 목록을 받고, 새 커밋은 `VcsBackends`의 커밋 읽기 구현에서 구한다. 그래서 `PostReceiveJobs`가 `openGitRepository`를 더는 부르지 않아 `GitDependencyGuardTest` 목록에서 뺐다.
- 감사 기록의 모양은 그대로다. 강제 푸시의 `type`은 Git의 `UPDATE_NONFASTFORWARD` 이름을 유지한다.
- **Mercurial 연결 방법.** Mercurial 서빙(6단계)은 `postChangegroup`의 새 노드 목록과 `pushkey`의 bookmark 이동을 `RefUpdate` 목록으로 바꿔 `PushPolicy`와 `PushEvents`에 넘기기만 하면 된다. 푸시 전 검사는 `preTxnChangegroup`과 `prePushkey` 훅에서 같은 방식으로 부른다.
- 새 시험: `RefUpdateTest`(도우미와 Git 변환), `PushPolicyTest`(`hg` 이름으로 규칙과 서명 검사), `PushEventsTest`(`hg.push` 등 감사 기록, 마지막 푸시 시각, 최근 브랜치). 기존 푸시 시험(`GitHttpTest`, SSH 시험, `PostReceiveJobsTest`, `RulesetTest`)은 새 타입에 맞춰 고쳤다.

### 7.4 4단계 진행 기록(2026-11-06)

**4a: diff.** 바뀐 파일 목록과 파일 내용 읽기를 종류별 계약 `DiffReader`(`VcsBackend.kt`)로 나누고, 글 비교(바뀐 곳, 헝크, 한도)는 종류와 무관한 `DiffService`가 그 목록과 내용만으로 한다.

- 중립 값(`domain/vcs/Diff.kt`): `FileChangeType`(`ADD`, `MODIFY`, `DELETE`, `RENAME`, `COPY`), `FileChange`(변경 종류, 앞뒤 경로, 앞뒤 파일 모드 비트, 내용을 필요할 때 읽는 함수 둘), `DiffSource`(앞뒤 커밋 번호, 변경 목록, 글 비교 알고리즘, 쓴 뒤 닫는다), `ContentTooLargeException`, `TextDiffAlgorithm`.
- `GitDiffReader`가 JGit `DiffFormatter`로 변경 목록과 이름 바꿈, 복사를 구하고 두 저장소를 함께 읽는 판독기(포크 사이 비교)도 갖는다. JGit의 큰 객체 예외는 `ContentTooLargeException`으로 바뀐다.
- `FileDiff`의 변경 종류와 파일 모드가 JGit 타입(`DiffEntry.ChangeType`, `FileMode`)에서 중립 타입(`FileChangeType`, 모드 비트 `Int`)으로 바뀌었다. 파일 모드는 8진수로 보여 준다(`100644`).
- 글 비교(JGit의 `RawText`, `EditList`, 히스토그램, `V16DiffAlgorithm`)는 어느 종류의 파일 내용에도 쓸 수 있는 글 알고리즘이라 그대로 둔다. v1.6 diff 출력과 어긋나지 않게 맞춘 코드를 두 번째로 만들지 않기 위해서이다.
- 시험: `DiffServiceContentTest`(가짜 `DiffReader`로 Git 없이 헝크, 추가와 삭제, 이진, 이름 바꿈, 권한 변경, 큰 파일, 닫기), 기존 `DiffServiceTest`는 실제 Git 저장소로 그대로 통과.
- Subversion은 자체 패치 화면(`svn-diff.html`)을 쓰므로 `DiffReader`가 없다. 리뷰어 추천(`RelatedAuthorsService`)의 JGit 사용은 Git 전용으로 남아 있다.

**4b: HTTP 서빙 앞단.** `VcsServingGate`(`web/access/VcsServingGate.kt`)가 Git 컨트롤러에서 종류와 무관한 부분을 맡는다.

- `enter`: HTTP Basic 자격을 읽고 사용자를 정한다. 형식이 틀리면 400, 같은 주소의 인증 실패가 연달아 막았으면 429.
- `admit`: 토큰 범위(403), 권한(익명 401과 `WWW-Authenticate`, 로그인한 사용자 403과 안내 문구)을 확인한다. 코드를 구성원에게만 여는 프로젝트의 읽기 승격(2026-12-31에 D-168로 화면과 같은 판정으로 바꿨다)과 위키 저장소의 위키 페이지 권한도 여기서 다룬다. 안내 문구에는 요청한 이름을 적고, Git 2.1.0 이전 클라이언트의 문자 집합 규칙(v1.6)은 `charsetByUserAgent`로 켜고 끈다.
- `GitHttpController`는 프로토콜(서비스 이름, 광고, 본문 풀기, 내용 형식)과 위키 이름 규칙만 남았다. Mercurial 컨트롤러는 같은 앞단을 부르고 `charsetByUserAgent = false`로 항상 UTF-8 안내를 낸다.
- 시험: `VcsServingGateTest`(`hg` 이름으로 인증, 토큰 범위, 401과 403, 구성원 전용 코드). `GitHttpTest` 전체가 그대로 통과.
- Subversion WebDAV(`SvnDavService`)는 흐름이 달라 이번에 옮기지 않았다. SSH는 처음부터 `SshVcsHandler`와 `SshAccess`로 종류와 무관하게 나뉘어 있다.

**4c: 종류 변경의 대상 선택.** `ProjectVcsService.targets(project)`가 저장소를 만들 수 있게 등록된 종류에서 지금 종류를 뺀 목록을 주고, `change(project, target)`이 대상을 받는다. 대상을 주지 않으면 v1.6처럼 번갈아 바꾼다(`Project.nextVcs`). 지금 종류이거나 등록되지 않은 종류이면 `IllegalArgumentException`이고 컨트롤러는 400이며 아무것도 바꾸지 않는다. 폼은 `targetVcs` 매개변수를 받는다. 화면은 지금(Git과 Subversion뿐) v1.6 그대로이고, **선택 상자와 문구는 Mercurial이 등록되는 5단계에서 더해** 실제로 보이는 화면을 Playwright로 확인한다.

### 7.5 5단계 진행 기록(2026-11-06): Mercurial 읽기

**전체 9단계 중 5단계(Mercurial 저장소 수명과 읽기) 완료.** 소단계별로 다음을 구현했고, 모두 실제 `hg` 7.2로 저장소를 만들어 확인했다(`HgTestSupport`).

| 소단계 | 구성 | 요점 |
|---|---|---|
| 5a | `VcsType.MERCURIAL`, `HgRepositories`, `HgLifecycle`, `HgRevisions` | 저장소는 `repo/hg/<소유자>/<이름>`. 이름표는 `refs/heads/<이름>`, 태그는 `refs/tags/<이름>`. 리비전 문자열 풀이: 비었거나 `HEAD`, `refs/heads/`, `refs/tags/`, 이름표, 태그, 이름 붙은 브랜치, 40자 노드, `tip`, 숫자, 16진수 접두어 |
| 5b | `HgCommitReader`, `HgChangesets`, `HgAuthors` | 변경 로그에서 필요한 리비전만 읽는다(hg4j `LogCommand`는 매번 전부 읽음). 짧은 번호 12자, 부모 수, 이력의 경로 거르기 |
| 5c | `HgCodeReader`, `HgTextReader` | 폴더 목록은 매니페스트 묶기와 마지막 커밋 찾기, 폴더 건너뛰기(`one/two`). 압축에서 접두어와 `.hg_archival.txt`를 뺀다 |
| 5d | `HgRefReader`, `HgDiffReader` | 이름표를 브랜치로, 태그 읽기, 이름표 삭제. diff는 매니페스트 비교와 복사 기록으로 이름 바꿈과 복사 판정, 포크 사이 비교 |
| 5e | 프로젝트 만들기 선택지, `RepositoryUrls`, `code/nohead-hg`, 종류 변경 선택 상자(`targets`, `texts`), `TAG_MANAGEMENT` | 메시지 5개 언어, API 문서 값에 `Mercurial` 추가 |

- Mercurial이 지원하는 능력: `BRANCHES`, `TAGS`, `ARCHIVE_DOWNLOAD`, `COMMIT_EMAILS`, `README_POSTING`. 서빙(6단계), 포크(7단계), 풀 리퀘스트(8단계), LFS와 서명(9단계)은 해당 단계에서 더한다.
- 구현 판단은 `decisions.md` A-378에 11개로 적었다.
- 시험(새로 추가): `HgRepositoriesTest`, `HgCommitReaderTest`, `HgAuthorsTest`, `HgCodeBrowserTest`, `HgTextReaderTest`, `HgRefReaderTest`, `HgDiffReaderTest`, `HgCodeWebTest`, `RepositoryUrlsTest`와 `ProjectCreateTest`, `ProjectChangeVcsTest`, `ExternalTagApiTest`, `VcsTypeTest`의 추가분. 전체 H2 시험(`cleanTest test`)은 4707건이었다(건너뛴 수는 기록이 끊겨 남아 있지 않다).

### 7.6 시험 전략

- 종류별로 같은 시나리오를 도는 **공통 계약 시험**을 만든다(수명, 읽기, 푸시 이벤트). Git, Subversion, Mercurial이 모두 통과해야 한다.
- 서빙은 실제 `hg`(설치됨), 실제 `git`으로 end-to-end 시험한다. 선생님의 기존 방침(실제 클라이언트로 확인)과 같다.
- DB는 H2를 기본, 묶음 점검은 PostgreSQL만(기존 방침). `project.vcs`는 `String` 필드이고 JPA 기본 길이(255)라 값이 늘어도 스키마는 바뀌지 않는다.

### 7.7 6단계 진행 기록(2026-11-06): Mercurial 서빙

| 소단계 | 산출 | 내용 |
|---|---|---|
| 6a | `web/hg/HgHttpController` | `/소유자/이름?cmd=`를 받아 앞단(`VcsServingGate`, 문자 집합 판정 없음)을 거쳐 hg4j `HgHttpWireServer`에 넘긴다. 서블릿의 `[web]` 규칙은 끈다(설정 파일을 고쳐 푸시를 허용하는 일을 막는다). 푸시와 가져오기는 마지막 방문 프로젝트를 갱신한다 |
| 6b | `repository/hg/HgHooks`, `HgPushUpdates` | 이름표 변경(`prepushkey`)마다 `PushPolicy`로 보호 규칙을 따지고 막으면 훅이 `false`를 돌려 푸시가 되돌아간다(체인지셋도 남지 않는다) |
| 6c | 같은 곳 | 요청 하나의 체인지그룹(`changegroup`의 노드)과 이름표 이동(`pushkey`)을 모았다가 요청이 끝난 뒤 한 번에 `PushEvents.afterPush`로 넘긴다. 이름표가 가리키지 않는 새 머리는 그 머리의 이름 붙은 브랜치(`default` 등)를 ref로 올린다. `HgCommitReader.pushedCommits`는 새 머리에서 옛 머리의 조상을 뺀 커밋이다 |
| 6d | `ssh/HgSshHandler` | `hg -R 소유자/이름 serve --stdio`. 복제와 푸시가 같은 명령이라 읽기 권한으로 인가하고(`SshRepositoryRequest.writeOptional`), 쓸 수 없는 접속(`Allowed.writable=false`, 읽기 전용 사용자와 배포 키)은 푸시 훅이 막는다. 거절은 `HgSshWireServer.rejectConnection`. 배포 키와 보호 규칙 능력(`DEPLOY_KEYS`, `PROTECTED_REFS`)을 Mercurial에 더했다 |
| 6e | `RepositoryUrls` | SSH 복제 주소는 `ssh://git@호스트[:포트]/소유자/이름`(scp 형식 없음, 접미어 없음). 감사 기록 `hg.push`, `hg.push_rejected` 확인 |

- 시험: `HgHttpTest`(13건, 실제 `hg clone`, `pull`, `push`, 접근 권한, 보호 이름표, 푸시 뒤 처리, 감사), `HgSshServerTest`(7건, 실제 `ssh`와 `hg`), `HgSshCommandTest`, `HgPushUpdatesTest`, `RepositoryUrlsTest`, `VcsTypeTest`.
- 알려진 한계: (1) HTTP 푸시의 거절 사유는 클라이언트 화면에 보인다(`HgHookAbortException`, 7.11). SSH에서 접근 자체를 거절하는 경우(`rejectConnection`)의 사유는 실제 `hg`가 읽지 못하고 빠르게 실패한다(hg4j의 알려진 한계). (2) 이름표를 움직이지 않는 체인지셋 푸시는 막지 않는다(`decisions.md` A-379). 지금은 `default`에 쌓이는 것이면 보호 규칙을 따진다(D-147). (3) 서명 커밋 요구는 9단계에서 했다.
- 구현 판단은 `decisions.md` A-379에 적었다.

### 7.8 7, 8, 9단계의 소단계(2026-11-06에 정한 계획, 모두 완료)

- **7단계:** 7a 포크(`cloneLocal`, `FORK` 능력), 7b 가져오기(`cloneRemote`), 7c REST와 문서, 7d 지표와 감사.
- **8단계:** 작업량이 가장 큰 단계이다(풀 리퀘스트의 Git 의존 파일이 여럿이고 8a가 이미 도는 Git 코드를 건드린다). 숨은 참조 모델(D-87)과 병합 동작(4.2절)이 정해져 결정이 필요한 위험은 없고, 소단계마다 시험과 커밋으로 확인한다. 8a 초반에 secret 가져오기와 단계 올리기 흐름을 시험으로 먼저 확인한다. 8a 준비(풀 리퀘스트 쪽 Git 의존을 중립 계약으로, 숨은 참조는 D-87: secret 체인지셋과 예약 이름표 `yobi/pull/<번호>/head|merged`), 8b 비교(커밋 목록, diff, 충돌 판정), 8c 병합 커밋(`MergeCommitCommand`, 병합 노드가 실제 `hg`와 같은지 검증, 충돌은 4.2절의 한계 기준), 8d 이벤트와 화면, 8e 스쿼시와 리베이스.
- **hg4j 보완 결과(2026-11-06): `hg-da`가 여섯 건 모두 구현해 커밋했다**(`ca44e39`, `963bc8b`, 배포는 1.1.2 예정). 배포 전까지 `settings.gradle.kts`의 임시 `includeBuild`로 받는다(D-89). 배포된 뒤 `includeBuild` 줄을 지우고 hg4j 버전을 올렸다. 아래는 보낸 요청의 기록이다.
- **hg4j 보완 요청(2026-11-06, 선생님 지시로 `hg-da`에 보냄):** (필수) 스쿼시용 단일 부모 병합 옵션, (필수) 리베이스(`GraftInMemory`)의 구조화된 결과(충돌 여부, 충돌 파일, 새 노드), (권장) 병합과 그래프트의 LFS 포인터 보존, (낮은 우선순위) 푸시 훅의 거절 메시지 전달, (이미 보냄) 서버 저장소용 태그 읽기, (낮은 우선순위, 보냄) `HgHttpWireServer`의 LFS 경로 기준 경로(base path) 설정. 9a는 이 설정이 없어도 요청을 감싸 접두어를 떼는 우회로 진행한다. 8e(스쿼시, 리베이스)는 앞의 두 건에 의존하고 8a부터 8d와 9단계는 의존하지 않는다. 확인한 사실: 병합 커밋은 부모가 secret이면 secret이고 아니면 draft이다(`MergeCommitCommand`), 가져온 체인지셋은 원격의 단계를 그대로 받는다(`FetchCommand`), `HisteditCommand`의 FOLD는 작업 디렉터리 잠금과 dirstate가 필요해 서버 저장소에 쓸 수 없다.
- **9단계:** 9a LFS(hg4j가 이미 처리하는 경로를 컨트롤러가 통과시키는지부터), 9b 데이터 교환, 9c GPG(D-88: 보고 있는 리비전의 `.hgsigs`로 판정, 등록 키와 작성자 이메일 일치, 서명 커밋 필수 규칙은 이번 푸시의 `.hgsigs`로 검사하고 `.hgsigs`만 바꾸는 커밋은 제외).

### 7.9 7단계 진행 기록(2026-11-06): 포크, 가져오기, REST, 지표

| 소단계 | 산출 | 내용 |
|---|---|---|
| 7a | `HgRepositories.cloneLocal`, `FORK` 능력 | 빈 저장소를 만들어 원본에서 `PullCommand`로 가져온다(이름표는 함께, 태그는 `.hgtags`로 오고 원본의 secret 체인지셋은 hg4j가 숨겨 오지 않는다). hg4j `CloneCommand`는 작업 파일을 꺼내므로 쓰지 않는다. (처음에는 가져온 뒤 `.hg/dirstate`를 지워 실제 `hg verify`가 통과하게 했으나, hg4j `PullCommand`가 원본처럼 dirstate를 건드리지 않게 고쳐져서(`c583a0c`) 지우는 코드를 걷었다.) `RepositoryService.cloneRepository`의 Git 고정 검사를 능력 질의와 같은 종류 검사로 바꿨다 |
| 7a 부수 | `HgRevisions.tags` | **hg4j `tags()`가 작업 디렉터리의 `.hgtags`만 읽어 서버 저장소(푸시나 포크로 만든 저장소)에서는 태그가 비어 보이는 결함을 찾았다**(포크 시험에서 발견, 5단계와 6단계 시험은 작업 파일이 있는 저장소여서 놓쳤다). 모든 머리의 `.hgtags`를 읽어 합친다(영 노드는 삭제, 없는 노드는 제외, 로컬 태그는 hg4j 결과). hg4j 담당 세션(`hg-da`)에 보완을 요청했다 |
| 7b | `HgRepositories.cloneRemote`, 가져오기 화면 | `_import`에 저장소 종류 선택 상자(Git 기본, Mercurial)를 두었다. 종류가 없으면 v1.6처럼 Git이다. 오류는 hg4j `HgAuthException`과 `IOException`을 Git과 같은 안내 키로 옮기고, Mercurial을 고르면 제목, 주소 칸 이름, 안내, 오류 문구가 Mercurial을 말한다(`*.hg` 키 6개, 종류를 바꿀 때 스크립트가 문구를 바꾼다) |
| 7c | REST, 문서 | 프로젝트 만들기(`vcs=Mercurial`), 포크, 배포 키, 태그 목록, 사람이 쓴 커밋이 Mercurial에서 도는 것을 시험(`ExternalMercurialApiTest`). 거절 문구와 OpenAPI 설명에서 "Git 프로젝트만"을 "Git과 Mercurial"로 고쳤다 |
| 7d | `RepositoryStorageMetrics` | 저장소 총 용량 지표에 `hg` 합계를 더했다. 감사와 요청 지표의 `hg` 태그는 6단계에서 이미 들어갔다 |

- 시험: `HgRepositoriesTest`(포크, 태그, secret), `ForkTest`(웹 포크), `ImportTest`(가져오기, 종류 오류, 문구), `ExternalMercurialApiTest`, `RepositoryStorageMetricsTest`, `VcsTypeTest`, `MessageParityTest`.
- 구현 판단은 `decisions.md` A-380에 적었다.

### 7.10 8단계 진행 기록(2026-11-06): 풀 리퀘스트

| 소단계 | 산출 | 내용 |
|---|---|---|
| 8a | `PullRequestBackend`, `MergeMessages`, `GitPullRequestBackend`, `HgPullRefs` | 병합기(`PullRequestMerger`)를 종류와 무관한 계약으로 분리하고 기존 Git 본문을 `GitPullRequestBackend`로 옮겼다(`PullRequestMerger`는 받는 프로젝트의 `vcs`로 구현을 골라 넘기는 파사드). 값 타입은 40자 노드 문자열과 `MergePerson`이다. 병합 제목과 본문 글은 `MergeMessages`로 공유한다. Git 풀 리퀘스트 관련 시험 338건이 그대로 통과했다. 숨은 참조(D-87)는 `HgPullRefs`: 가져온 체인지셋을 secret으로 두고 예약 이름표 `yobi/pull/<번호>/head`, `merged`로 가리킨다. 예약 이름표는 브랜치 목록과 이름 풀이에서 빠지고 푸시는 `refs/yobi/…`로 보아 거부한다 |
| 8b | `HgPullRequestBackend.attempt`, `HgCommitReader.range` | 병합 가능 여부는 저장소를 쓰지 않는 hg4j `TreeMergeCommand`로 계산한다. 가져올 커밋은 보내는 머리에서 받는 머리의 조상을 뺀 것이다 |
| 8c | 같은 곳 `update`, `merge(MERGE)` | `MergeCommitCommand`로 부모 둘짜리 병합 체인지셋을 만든다(Git `--no-ff`처럼 조상 관계여도 만든다). 요청이 있는 동안은 secret이고, 받아들이면 공개로 올리고 받는 이름표를 옮긴다. 같은 두 부모면 병합 결과를 다시 쓴다 |
| 8e | 같은 곳 `merge(SQUASH, REBASE)`, `rebaseBlocked` | 스쿼시는 `MergeCommitCommand.setSquash(true)`(부모가 받는 머리 하나, 작성자는 요청자), 리베이스는 `GraftInMemory.execute()`(작성자, 날짜, 메시지는 그대로). 리베이스 막힘 이유는 병합 체인지셋이 섞였으면 `merge-commits`, 한 체인지셋이라도 충돌하면 `conflict`(dry-run). hg4j 1.1.2의 새 기능이다(D-89) |
| 8d | `PullRequestBranchService`, `PullRequestChangesService`, `PULL_REQUESTS` 능력 | 두 서비스를 종류와 무관한 계약(`RefReader.createBranch` 추가, `CommitReader`, `CodeReader`)으로 바꿔 Git 직접 호출을 걷었다(`GitDependencyGuardTest` 허용 목록에서 둘을 뺐다). 능력을 켜서 만들기, 보기, 변경 보기, 받아들이기, 보내는 브랜치 삭제와 복원이 Mercurial에서 돈다 |

- **가져오기는 번들로 한다(`HgPullRefs.transfer`).** hg4j `PullCommand`는 실제 `hg pull`처럼 보내는 쪽의 이름표를 받는 저장소에 반영해, 받는 저장소의 `main`이 병합 전에 저절로 앞서 나가고 포크의 다른 이름표가 들어온다(시험으로 재현). `BundleCommand`(`--base`는 받는 저장소가 가진 가장 최근의 조상)와 `UnbundleCommand`는 체인지셋만 옮긴다(hg4j 담당 세션이 알려 준 원본 hg의 방식).
- 시험: `HgPullRefsTest`(8), `HgPullRequestMergerTest`(16), `HgPullRequestServicesTest`(4), `HgPullRequestWebTest`(5), `Hg4jDependencyTest`, 그리고 Git 풀 리퀘스트 관련 시험 전체가 안전망이다.
- 알려진 한계: (1) 병합 알림 수신자 가운데 "변경한 줄의 작성자 추정"은 Git(JGit blame)만 한다. (2) 병합은 폴더 이름 바꿈, 한쪽 삭제와 다른 쪽 수정, 파일 단위 병합 도구가 필요한 경우를 충돌로 본다(4.2절). (3) 풀 리퀘스트를 닫아도 secret 체인지셋은 남는다(D-87). (4) 가져오는 동안 같은 받는 저장소의 다른 풀 리퀘스트 병합은 저장소 단위 잠금으로 기다린다.
- 구현 판단은 `decisions.md` A-381에 적었다.

### 7.11 9단계 진행 기록(2026-11-06): LFS, 데이터 교환, GPG

| 소단계 | 산출 | 내용 |
|---|---|---|
| 9a LFS | `HgRepositories.enableLfs`, `HgHttpFilter`, `HgLfsStore`, `project/lfs-hg.html` | D-90: hg4j 내장 LFS. 저장소를 만들 때 `.hg/hgrc`에 `[extensions] lfs =`와 `[experimental] lfs.disableusercache = true`를 쓴다(사용자 캐시를 끄는 까닭: hg4j 서버가 객체 존재를 캐시도 보는데 캐시는 컴퓨터의 모든 저장소가 공유해 프로젝트 사이에 본문이 새고, 올린 본문이 저장소 안에 들어가지 않는다). HTTP 필터가 LFS 경로(`/소유자/이름/.git/info/lfs/objects/batch`, `.hg/lfs/objects/<oid>`)도 맡아 `HgHttpWireServer.setBasePath`로 넘기고 인가는 다른 요청과 같다(객체 `PUT`만 쓰기, 실제 hg와 같다). 프로젝트 설정의 LFS 화면은 새 능력 `LFS_SCREEN`으로 같은 주소 `/setting/lfs`를 Git(Git LFS 화면)과 Mercurial(사용량, LFS 파일 목록, 클라이언트 설정 안내, 용량 제한과 잠금은 없음)이 나눈다 |
| 9b 데이터 교환 | (코드 변경 없음) | 사이트의 내보내기와 가져오기는 DB 테이블 52개만 다루고 저장소 디렉터리는 원래 포함하지 않는다. Mercurial은 새 테이블이 없고 `project.vcs` 값(`Mercurial`)이 그대로 오간다(시험으로 확인). 문서의 "포함하지 않는 것"에 `repo/hg`를 더했다 |
| 9c GPG | `HgSignatures`, `HgSignedCommits`, `HgCommitReader`, `HgHooks` | D-88: `.hgsigs`(보고 있는 리비전에서 보이는 것)를 읽어 `CommitInfo.signature`를 채우면 Git의 화면, REST, 판정이 그대로 Verified를 보인다(서명 원문은 `노드\n`, 서명한 키가 등록 키이고 이메일이 작성자와 같을 때 Verified). 서명 커밋 필수 규칙은 이름표 이동에서 새 커밋마다 새 머리의 `.hgsigs`로 검사하고 서명 파일만 바꾸는 커밋은 제외한다 |

- **hg4j에서 찾아 고친 결함:** (1) 최상위 `data/`, `meta/` 폴더 아래 파일의 필로그를 못 찾음(`encodeFname`, hg4j `9a7560a`로 수정, 회귀 시험 `HgReservedFolderNamesTest`), (2) LFS 배치 응답의 `href`에 기준 경로가 빠짐(`9ae3eeb`로 수정).
- **우회를 hg4j 정식 기능으로 바꿈(2026-11-06, 위의 7.11):** 태그 읽기는 `TagsCommand.setReadFromHeads(true)`(Yona가 직접 모든 머리의 `.hgtags`를 읽던 코드를 지움), 풀 리퀘스트의 번들 범위는 `BundleCommand.setDestination`(받는 저장소가 가진 가장 최근의 조상을 Yona가 직접 계산하던 코드를 지움), 푸시 거절 사유는 `HgHookAbortException`(클라이언트 화면에 `abort: protected branch: …`가 보인다, 이전에는 사유 없이 `prepushkey hook failed`였다). 이어서 포크와 가져오기 뒤 `dirstate` 삭제도 걷었다(hg4j `PullCommand`가 원본 hg처럼 dirstate를 건드리지 않게 고쳐졌다, `c583a0c`. `CloneCommand.setUpdate(false)`는 `hg clone -U`). 남긴 것: LFS 사용자 캐시 끄기(원본 hg와 같은 동작이라 설정으로 한다).
- **hg4j 보완(해결, `dd32851`):** 번들2 푸시에서 이름표 이동 훅(`prepushkey`)이 변경 그룹을 적용하기 **전에** 불려 같은 푸시로 들어온 체인지셋을 읽을 수 없었다(원본 hg는 같은 트랜잭션에서 뒤에 부른다). hg4j가 훅을 변경 그룹 적용 뒤에 부르게 고쳐서 Yona의 훅은 변경 로그를 그대로 읽는다(캐시를 비우는 우회는 필요 없었다). 그 결과 이름표 이동 종류(빨리감기와 강제)를 정확히 판정하고(진짜 강제 푸시는 막고 일반 갱신은 통과, 시험으로 확인), 서명 커밋 필수 규칙이 새 커밋을 읽어 판정한다(서명한 커밋과 서명을 담은 `.hgsigs` 커밋을 함께 올리면 허용, 서명 없는 푸시는 거절). 새 머리를 읽지 못할 때만 `unverifiable`로 거절하는 안전장치는 남겼다.
- 알려진 한계: 한 노드에 서명이 여럿이면 앞의 것만 본다. 서명 판정은 보고 있는 리비전에 따라 달라진다(커밋 하나를 볼 때는 기본 위치 머리, 이력은 그 리비전, D-88 1번).
- 구현 판단은 `decisions.md` A-382에 적었다.

### 7.12 LFS 수명 주기 보완(2026-11-07): 포크와 풀 리퀘스트

Git LFS는 본문이 저장소 밖이라 포크가 원본의 본문을 빌려 읽는다(`LfsLifecycleTest`). Mercurial은 본문이 저장소 안(`.hg/store/lfs`)에 있어서 체인지셋을 가져오는 일(`pull`, `bundle`)이 포인터만 옮기므로, 포크와 풀 리퀘스트 가져오기가 본문을 함께 옮겨야 한다. 이 점을 D-90을 정할 때 Git과 비교하지 않았다가 시험으로 찾았다(A-383).

| 작업 | 동작 |
|---|---|
| 포크 | 본문을 먼저 옮기고(`HgLfsBlobs.copyAll`) 체인지셋을 가져온다. 같은 디스크이면 하드 링크라서 원본을 지워도 포크의 본문이 남는다. |
| 풀 리퀘스트 가져오기 | 받는 저장소에 없는 체인지셋이 가리키는 본문만 옮긴다. 번들은 `NONE_V3`이다. |
| 개명, 이전, 삭제 | 저장소 디렉터리와 함께 움직이거나 지워진다. |

hg4j 쪽 원인과 수정: 로컬 경로 소스가 bundle2를 광고하지 않아 cg1 변경그룹으로 가면서 외부 저장(EXTSTORED) 플래그가 사라져 노드 해시가 어긋났다. 수정본 jar를 임시로 쓰다가 Central 1.1.3이 공개된 뒤 걷었다(아래 "hg4j 1.1.3 전환"). 시험은 `HgLfsLifecycleTest` 5건이다.

### 7.13 사이트 LFS 설정과의 연동(2026-11-07)

Git LFS의 사이트 설정 세 가지 중 Mercurial에는 **끄기만** 적용한다(A-384). 원본 hg의 `lfs` 확장에 서버 쪽 대응 설정이 `experimental.lfs.serve`(끄기)뿐이고, 객체 최대 크기와 저장소 용량 한도는 없기 때문이다.

| 사이트 설정 | Git LFS | Mercurial LFS |
|---|---|---|
| 사용 끄기 | batch 거절(404) | LFS 경로를 처리하지 않음(404), 와이어 프로토콜은 영향 없음 |
| 객체 최대 크기 | 적용 | 적용하지 않음(원본에 없음) |
| 프로젝트 용량 한도 | 적용 | 적용하지 않음(원본에 없음) |

시험: `HgHttpTest`의 "사이트의 LFS를 끄면 …" (끄면 batch와 객체 경로가 404, 복제는 되고, 다시 켜면 처리).

### 7.14 Git LFS 기능과의 대조(2026-11-07)

hg4j 세션이 Git LFS 15개 기능을 원본 hg 7.2.4 `lfs` 확장과 hg4j에 대조했다(A-385). 원본에 있는 것(batch, 기본 전송, 포인터 검증, 이미 있는 객체 건너뛰기, 손상 거절, 권한 구분, 오류 응답, 끄기, LFS 파일 목록)은 모두 hg4j에 있고, 원본에 없는 것은 선생님 지시로 Mercurial에 만들지 않는다.

| 만들지 않는 것 | 이유 |
|---|---|
| tus 재개 업로드, 파일 잠금 API | 원본 `lfs`에 없음(basic 전송만) |
| SSH `git-lfs-authenticate` | 원본에 없음(`lfs.url`을 따로 지정) |
| 객체 최대 크기, 프로젝트 용량 한도 | 원본에 없음 |
| 저장소 LFS 가비지 정리, 크기 합계 API | 원본 밖(hg4j 세션 확인) |

코드 화면의 LFS 안내와 내려받기는 만들지 않는다: Mercurial의 파일 읽기는 LFS 본문을 풀어서 돌려주어 코드 화면과 rawcode가 이미 실제 본문을 보여 주기 때문이다(`HgLfsCodeBrowserTest`, A-385).

### 7.15 지원 누락 점검 보완(2026-11-07)

Playwright 확인 중 사이트 LFS 화면의 이름과 사용량 집계 누락을 찾았고, 코드를 훑어 Git에만 있던 것을 더 찾아 Mercurial에도 만들었다. 결정은 `decisions.md` A-386부터 A-389이다.

| 항목 | 동작 | 시험 |
|---|---|---|
| 사이트 LFS 화면 | 이름을 "LFS"로 바꾸고 사용량에 Mercurial 저장소 안의 본문을 합산 | `SiteLfsTest` |
| 마크다운 커밋 번호 링크 | `SHA`, `@SHA`를 12자 링크로(북마크 이름은 링크하지 않음) | `AutoLinkRendererTest` |
| 줄 코멘트 스레드 | 파일 보기와 커밋 이력의 댓글 수, 커밋 보기의 스레드 | `HgCodeWebTest` |
| 태그 만들기와 지우기 | 임시 작업 사본에서 `.hgtags` 체인지셋을 만들어 서버로 가져옴 | `HgRefReaderTest`, `ExternalTagApiTest`, `TagsTest` |

이때 Git에 있고 Mercurial에 없는 능력은 온라인 편집(v1.6도 Git 전용), 기본 브랜치 설정(이름 순서로 정함, A-378), LFS 능력(Mercurial은 hg4j 내장 LFS, D-90)이었다. 온라인 편집은 hg4j 1.2.0으로 바꾸면서 더했고, 기본 브랜치는 `default`로 고정했다(D-147).

## 8. 결정이 필요한 질문

[decisions.md](../decisions.md) D-86에 같은 내용을 권장안과 이유와 함께 올렸고 2026-11-06에 권장안대로 정해졌다. 7번은 뒤에 9단계에서 구현했다(D-88).

1. **브랜치 개념을 무엇으로 대응할까.** 선택지: (A) bookmark를 "브랜치"로 보이고 named branch는 보이지 않는다. (B) named branch를 "브랜치"로 보인다. (C) 둘 다 보이고 종류를 표시한다. 권장은 (A)이다. 이유: bookmark는 Git 브랜치처럼 이동하고 지울 수 있어 보호 규칙, PR, 삭제와 복원이 그대로 맞고, `next`에서도 같은 결론이었다. 대신 `default` named branch를 쓰는 기존 Mercurial 사용자는 bookmark를 새로 써야 한다. 이 경우 기본 브랜치는 `default` 위의 bookmark(예: `main`)로 두는지도 정해야 한다.
2. **`project.vcs` 열에 넣을 값.** v1.6은 `"GIT"`, `"Subversion"`이다. 선택지: `"Mercurial"`(Subversion과 같은 표기), `"MERCURIAL"`(`next`와 같다). 권장은 `"Mercurial"`이다. 이유: v1.6이 Git 외에는 고유명사 표기를 써서 기존 데이터와 화면 문구가 어긋나지 않는다. `next`의 값(`MERCURIAL`)으로 이미 만든 데이터는 없다(이 저장소에는 Mercurial이 없었다).
3. **풀 리퀘스트 범위.** 선택지: (A) 병합 커밋부터 시작하고 스쿼시와 리베이스는 뒤로 미룬다. (B) 처음부터 세 방식 전부. (C) Mercurial은 풀 리퀘스트를 지원하지 않는다. 권장은 (A)이다. 이유: 병합 커밋은 hg4j 안에 구현이 있고 공개 진입점만 없으므로(4절), 병합 커밋 하나를 먼저 확실히 만들고 스쿼시와 리베이스(`RebaseCommand`와 `GraftInMemory`)는 같은 위에서 확장하는 편이 안전하다. (C)는 X-7의 범위에 어긋난다.
4. **hg4j 의존 방식.** 선택지: (A) Maven Central의 `1.1.0`을 쓴다. (B) 형제 디렉터리를 `includeBuild`로 붙여 개발 중인 소스를 쓴다. 권장은 (A)이다. 이유: 재현 가능한 빌드이고 CI, 다른 개발자의 환경이 단순하다. hg4j를 같이 고칠 때만 임시로 (B)를 쓴다.
5. **hg4j 보완을 먼저 할지.** 로드맵은 "hg4j를 먼저 보완한 뒤 착수"로 적혀 있다. 이번 조사로 확인한 보완 요청은 병합 커밋의 공개 진입점 하나(내부 구현은 `GraftInMemory.commit`에 있다)이다. 폴더 목록 묶기와 bookmark 변경 처리는 Yona 쪽에서 해결되므로 요청하지 않는다. 1~4단계는 hg4j와 무관하게 먼저 할 수 있으므로 **권장은 1~4단계를 지금 시작하고 hg4j 보완은 5단계 전에 마치는 것**이다.
6. **종류 변경(`changeVCS`)의 대상 선택.** v1.6은 Git과 Subversion을 번갈아 바꾼다. 종류가 셋이 되면 (A) 대상을 고르는 선택 상자를 더한다. (B) 순환(`GIT`, `Subversion`, `Mercurial`)으로 둔다. 권장은 (A)이다. 이유: 순환은 원하는 종류로 가려면 여러 번 바꾸어 저장소를 계속 지우고 만들게 된다. 또 v1.6의 두 종류 사이 동작(Git과 Subversion을 번갈아)은 그대로 유지한다.
7. **Mercurial의 GPG 서명.** 이번 범위에 넣을지. 권장은 **9단계 뒤로 미룬다**이다. 이유: 서명 방식이 Git과 달라(`.hgsigs` 파일에 서명을 커밋) 검증 흐름(푸시 전 `unverifiedCommits`)을 따로 설계해야 한다.

## 9. 위험과 주의

- **리팩터링의 폭이 크다.** 37개 파일, 41곳의 저장소 열기, 75줄의 비교를 바꾸므로 한 번에 하지 않고 1~4단계로 나눠 각 단계마다 H2 전체와 PostgreSQL 관련 시험을 돌린다. v1.6 동일성이 원칙이므로 응답 바이트와 거절 응답을 시험으로 고정한다.
- **중립 계약이 최소 공통분모로 얇아질 위험.** 능력 선언으로 종류별 차이를 드러내고, 계약에 없는 기능은 억지로 맞추지 않는다.
- **hg4j 성숙도.** 7.2만 시험되었고 일부 불안정한 시험이 있다. 상호운용 시험으로 먼저 확인하고, 문제는 hg4j에 되돌려 보낸다.
- **병합 판정이 실제 `hg`와 다른 자리가 있다.** 폴더 이름 바꿈은 따라가지 못해 이름이 바뀐 폴더에 상대편이 파일을 추가한 풀 리퀘스트가 충돌로 나오고, 한쪽이 지운 파일을 다른 쪽이 고친 경우와 파일 단위 병합 도구가 필요한 경우도 충돌이다(4.2절). 파일 이름 바꿈과 복사는 따라간다. 풀 리퀘스트 화면에서 충돌 안내와 함께 "로컬에서 `hg merge`로 해결"하라고 안내하는 쪽이 맞다. 병합 비용 문제는 디스크 없는 병합 진입점으로 해소되었다.
- **이름과 해시 표기.** Mercurial의 짧은 해시는 12자, 리비전 번호는 로컬 번호라 공유되지 않는다. 화면과 API는 전체 40자 노드 해시를 기준으로 하고 링크와 자동 링크(`AutoLinkRenderer`)는 40자와 12자 두 길이를 받도록 한다.
- **데이터 위치.** `repo/hg/<소유자>/<이름>`(Subversion의 `repo/svn`과 같은 방식). 위키는 계속 Git이다.
- **프로젝트 이전과 이름 바꾸기.** 종류별 경로를 `RepositoryService`가 계속 맡도록 하고, `next`에서 나온 `.git` 접미사 문제를 확인하는 시험을 둔다.

## 10. 다음 일

모두 끝났다. 아래는 보고서를 올릴 때 적은 것이다.

1. 선생님이 이 보고서를 검토하고 D-86의 7개 질문에 답한다.
2. 답에 따라 단계와 일정을 확정하고 로드맵 X-7을 갱신한다.
3. 1단계(능력 선언)부터 시험 먼저로 시작한다.

## hg4j 1.1.3 전환(2026-11-10)

- hg4j 1.1.3이 Maven Central에 공개되어(`hg4j-1.1.3.jar` 확인) `build.gradle.kts`의 임시 `files("…/hg4j-snapshot/hg4j-1.1.3-SNAPSHOT.jar")` 줄을 지우고 버전을 `1.1.3`으로 올렸다. 1.1.3에는 LFS 가져오기 수정(로컬 경로 소스의 bundle2 광고, lfs requirement), `setLfsServing`, `TagCommand` 정렬이 들어 있다.
- 확인: Mercurial 저장소(`repository.hg.*`), HTTP(`web.hg.*`), SSH(`HgSshServerTest`), 풀 리퀘스트 병합(`HgPullRequestMergerTest`), LFS(`web.lfs.*`) 시험이 모두 통과했다(3분 48초).

