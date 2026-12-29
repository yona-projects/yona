---
title: 설정 키 대응표 (v1.6 application.conf -> v2 yona.*)
type: architecture
sources: [conf/application.conf.default, app/controllers/Application.java:30-45, app/utils/Config.java:44-47]
updated: 2026-12-29
---

# 설정 키 대응표

v1.6은 `conf/application.conf`의 `application.*` 키를 `play.Configuration.root()`로 읽었다. v2는 `dev.yona.config.YonaProperties`(`@ConfigurationProperties("yona")`)로 읽고 `application.yml`에서 `yona.*` 키로 설정한다. 기본값은 v1.6과 같다.

| v1.6 키 | v2 키 | 기본값 | 구현 상태 |
|---|---|---|---|
| `application.siteName` | `yona.site-name` | `Yona` | 사용 중 |
| `application.feedback.url` | `yona.feedback-url` | `https://github.com/yona-projects/yona/issues` | 사용 중 |
| `application.hide.project.listing` | `yona.hide-project-listing` | `false` | 사용 중 |
| `application.send.yona.usage` | `yona.send-yona-usage` | `true` | 사용 중. 태그는 v1.6의 UA에서 GA4로 바꿨다(X-21, `yona.analytics.*`) |
| `application.show.user.email` | `yona.show-user-email` | `true` | 사용 중(투표자 이메일 복사 단추, 사용자 화면의 이메일) |
| `application.navbar.custom.link.name` / `.url` | `yona.navbar-custom-link-name` / `-url` | 빈 문자열 | 사용 중 |
| `application.login.page.loginId.placeholder` | `yona.login-page-login-id-placeholder` | 빈 문자열 | 사용 중 |
| `application.login.page.password.placeholder` | `yona.login-page-password-placeholder` | 빈 문자열 | 사용 중 |
| `-Dyona.data` (JVM 시스템 속성) | `yona.data-dir` (시스템 속성 `yona.data`도 계속 인식) | 빈 문자열(작업 디렉터리) | 사용 중(저장소 위치). D-16 |
| `project.default.scope.when.create` | `yona.project-default-scope` | `public` | 사용 중(프로젝트 생성 폼) |
| `project.default.menus.when.create` | `yona.project-default-menus` | `code, issue, pullRequest, review, milestone, board, wiki`(위키는 v2에서 더한 메뉴이다) | 사용 중(프로젝트 생성 폼) |
| `application.displayPrivateRepositories` | `yona.display-private-repositories` | `false` | 사용 중(프로젝트 목록, 그룹 목록) |
| `application.context` | `yona.application-context` | 빈 문자열 | 사용 중(링크 접두어, README 상대 경로 변환, 그리고 서버의 컨텍스트 경로. `server.servlet.context-path`를 따로 정하지 않았으면 이 값이 컨텍스트 경로가 된다 `ApplicationContextCustomizer`) |
| `application.noreferrer` | `yona.noreferrer` | `true`(v1.6 기본 설정 파일의 값. 코드의 기본값은 `false`이나 설치는 기본 파일에서 출발한다) | 사용 중(마크다운 외부 링크, 알림 메일 링크) |
| `application.hostname` | `yona.hostname` | 빈 문자열(요청의 Host 헤더) | 사용 중(저장소 주소) |
| `application.port` | `yona.port` | 없음 | 사용 중(80이면 주소에서 생략) |
| `application.scheme` | `yona.scheme` | 빈 문자열(`http`; 요청의 https 여부는 보지 않는다. HTTPS 뒤에서는 `https`로 설정) | 사용 중 |
| `application.allowsAnonymousAccess` | `yona.allows-anonymous-access` | `true` | 사용 중 |
| `application.use.social.login.only` | (없음) | - | **제거됨(X-48, D-127)**: 소셜 로그인과 함께 없앴다 |
| `application.maxFileSize` | `yona.max-file-size` | `2147483454` | 사용 중 |
| `signup.require.admin.confirm` | `yona.signup.require-admin-confirm` | `false` | 사용 중 |
| `notification.bymail.enabled` | `yona.notification-mail-enabled` | `true` | 사용 중(알림 메일 스케줄러) |
| `application.notification.bymail.hideAddress` | `yona.notification-mail-hide-address` | `true` | 사용 중 |
| `application.notification.bymail.recipientLimit` | `yona.notification-mail-recipient-limit` | `100`(v1.6 기본 설정 파일의 값. 코드의 기본값 `0`은 제한 없음) | 사용 중 |
| `application.notification.bymail.initdelay` / `.interval` / `.delay` | `yona.notification-mail-init-delay` / `-interval` / `-delay` (밀리초) | `5000` / `60000` / `180000` | 사용 중 |
| `application.notification.keep-time` | `yona.notification-keep-time` (일) | `-1` (지우지 않음) | 사용 중(알림 정리) |
| `application.notification.draft-time` | `yona.notification-draft-time` (밀리초) | `30000` | 사용 중(알림 합치기) |
| (없음, Akka 액터) | `yona.background-async` | `true` | 사용 중(풀 리퀘스트 병합 검사와 푸시 뒤 일을 별개의 스레드에서 실행. 테스트는 끔) |
| `slack.<이벤트 종류>` | `yona.slack.<이벤트 종류>` (예: `yona.slack.NEW_ISSUE`) | 없음 | 사용 중(슬랙 웹훅 첨부의 색) |
| `play-easymail.from.email` / `.name` | `yona.easymail.from-email` / `from-name` | 빈 문자열(smtp 주소) / `yona-no-reply` | 사용 중(가입 안내 메일). A-58 |
| `smtp.user` / `smtp.domain` | `yona.smtp.user` / `yona.smtp.domain` | `yona` / `yona.local`(`application.yml`의 값. 코드의 기본값은 빈 문자열) | 사용 중(보내는 주소). 접속 정보(`smtp.host` 등)는 `spring.mail.*`로 옮겼다 |
| `application.codeBrowser.viewer.maxFileSize` | `yona.code-browser-max-file-size` | `1048576` | 사용 중(코드 브라우저) |
| (v2 신규) | `yona.gravatar.check` | `true` | 사용 중. 끄면 기동 시 Gravatar 접속 검사를 건너뛰고 기본 아바타를 쓴다 |
| (v2 신규) | `yona.analytics.measurement-id` | `G-CKTN17HLPP` | 사용 중(X-21). `yona.send-yona-usage`가 켜져 있고 측정 ID가 있으면 GA4 태그를 낸다 |
| (v2 신규) | `yona.api-token-failure-limit` | `5` | 사용 중(X-5). 같은 주소에서 토큰 인증(외부 API와 MCP의 토큰, Git과 SVN과 Mercurial의 비밀번호 칸에 넣은 토큰, SSH 키)에 연달아 실패하면 막는 횟수이다. 0 이하이면 제한하지 않는다 |
| (v2 신규) | `yona.api-token-block-minutes` | `15` | 사용 중(X-5). 실패 한도를 넘은 주소를 막는 시간(분)이다 |
| (v2 신규) | `yona.api-token-max-days` | `0` | 사용 중(X-5). 새 토큰의 최대 수명(일)이다. 0이면 제한이 없고 "만료 없음"도 고를 수 있다 |
| (v2 삭제) | `yona.git-http-password-auth` | (없음) | 삭제(D-70). Git, SVN의 HTTP 접근은 항상 토큰만 받는다. 설정에 남아 있어도 읽지 않는다 |
| (v2 신규) | `yona.ssh.mina.enabled` | `false` | 사용 중(X-3). 내장 SSH 서버(Apache MINA SSHD)를 켠다. 끄면 포트를 열지 않고 화면과 동작이 v1.6과 같다 |
| (v2 신규) | `yona.two-factor.reset-user` | 비어 있음 | 사용 중(X-2). 로그인 ID를 적고 시작하면 그 사용자의 2단계 인증을 지운다(긴급 해제). 쓴 뒤에는 지운다 |
| (v2 신규) | `yona.oauth2.cimd-allow-private-hosts` | `false` | 사용 중(X-1). CIMD 문서를 가져올 때 공인 주소가 아닌 곳(루프백, 사설)도 허용한다. **개발과 시험 전용**이다. 운영에서 켜면 서버가 내부 자원을 대신 읽게 하는 공격(SSRF)에 열린다 |
| (v2 신규) | `yona.oauth2.oidc.signing-key-file` | (없음, OIDC 꺼짐) | 사용 중(X-40). OIDC 제공자의 ID 토큰 서명 키 파일이다(PKCS#8 PEM의 RSA 개인키, 2048비트 이상). 비워 두면 OIDC가 꺼진다. 정했는데 읽을 수 없으면 서버가 시작하지 않는다. 키의 자동 생성은 추가 논의 항목이다([oauth2-server.md](oauth2-server.md)) |
| (v2 신규) | `spring.ai.mcp.server.*` | `enabled: true`, `protocol: STATELESS`, `name: yona-mcp-server` | 사용 중(X-6). MCP 서버(`/mcp`)를 만드는 Spring AI 스타터의 설정이다. 경로 `/mcp`는 스타터의 기본값이고 `McpAccessFilter`가 같은 경로를 전제하므로 바꾸지 않는다. 사용 여부와 쓰기 도구 허용은 키가 아니라 사이트 관리의 "보안" 화면 설정(`security.mcp-enabled`, `security.mcp-write-enabled`)이다 |
| (v2 신규) | `yona.ssh.mina.port` | `2222` | 사용 중(X-3). SSH 서버가 받는 포트. 0이면 운영체제가 고른다(시험용) |
| (v2 신규) | `yona.ssh.mina.bind-address` | 빈 문자열 | 사용 중(X-3). SSH 서버가 묶이는 주소. 비우면 모든 주소 |
| (v2 신규) | `yona.ssh.mina.host-key-path` | 빈 문자열 | 사용 중(X-3). 호스트 키 파일. 비우면 데이터 디렉터리의 `ssh/ssh_host_ed25519_key`이고 처음 시작할 때 만든다 |
| (v2 신규) | `yona.ssh.user` | `git` | 사용 중(X-3). 접속 사용자 이름. 키로 사용자를 알아내므로 모두 같다 |
| (v2 신규) | `yona.ssh.svn-user` | `svn` | 사용 중(A-625). Subversion 복제 주소(`svn+ssh://svn@...`)의 사용자 이름이고 내장 SSH 서버는 `user`, `hg-user`와 이 이름을 모두 받는다. 비우면 `user`와 같다. 시스템 sshd 중계에서는 OS 계정 이름이다 |
| (v2 신규) | `yona.ssh.hg-user` | `hg` | 사용 중(A-618). Mercurial 복제 주소의 사용자 이름이고 내장 SSH 서버는 `user`와 이 이름을 모두 받는다. 비우면 `user`와 같다. 시스템 sshd 중계에서는 OS 계정 이름이다 |
| (v2 신규) | `yona.ssh.public-port` | `0` | 사용 중(X-3). 복제 주소에 보일 포트. 0이면 실제 포트. 포트 매핑 뒤에서 바깥 포트가 다를 때 쓴다 |
| (v2 신규) | `yona.ssh.relay.enabled` | `false` | 사용 중(X-3b). 시스템 OpenSSH sshd 연동(내부 인증 주소와 유닉스 소켓 중계)을 켠다. 끄면 소켓과 내부 주소가 없다 |
| (v2 신규) | `yona.ssh.relay.socket-path` | 빈 문자열 | 사용 중(X-3b). 중계 소켓 파일. 비우면 `<데이터>/ssh/relay.sock`. 경로 길이 제한(108바이트쯤)이 있다. 훅의 `YONA_SSH_RELAY_SOCKET`과 같아야 한다 |
| (v2 신규) | `yona.initial-admin-password` | 빈 문자열 | 사용 중. 사이트 비밀 키(`yona.secret`)를 미리 정한 배포에서 최초 기동 때 만들 `admin`의 비밀번호. 비우면 24자 무작위 값을 만들어 기동 로그에 한 번 알린다. 비밀 키가 기본값이면 쓰지 않고 최초 기동 화면이 정한다(보안 점검 H-7, A-651) |
| (v2 신규) | `yona.ssh.relay.internal-secret` | 빈 문자열 | 사용 중(X-3b). 훅이 내부 인증 주소를 부를 때 보내는 공유 비밀 값. 비우면 `internal-secret-path` 파일의 값을 쓰고 없으면 만든다 |
| (v2 신규) | `yona.ssh.relay.internal-secret-path` | 빈 문자열 | 사용 중(X-3b). 공유 비밀 값 파일. 비우면 `<데이터>/ssh/internal-secret` |
| (v2 신규) | `yona.git-default-branch` | `main` | 사용 중(X-22). 새 Git 저장소의 `HEAD` 브랜치이다. v1.6은 `master`였다. 다른 이름의 브랜치를 먼저 올리면 그 브랜치가 기본 브랜치가 된다(A-683) |
| `application.use.email.verification` | `yona.use-email-verification` | `false` | 사용 중(가입 이메일 인증, `SignupService`) |
| `application.allowed.sending.mail.domains` | `yona.allowed-sending-mail-domains` | 빈 문자열 | 사용 중(보내는 메일 도메인 제한, `SystemMails`, `NotificationMailSender`) |
| `application.temporaryfiles.keep-up.time` | `yona.temporary-files-keep-up-time` | 1일 | 사용 중(임시 첨부 정리 주기) |
| `application.mailbox.polling.interval` | `yona.mailbox-polling-interval` | 5분 | 사용 중(메일함 확인 주기, `MailboxService`) |
| `application.issue-event.draft-time` | `yona.issue-event-draft-time` | 30초 | 사용 중(같은 이슈 변경 합치기) |
| `application.update.notification.initdelay` | `yona.update.init-delay` | 5초 | 사용 중(업데이트 확인 첫 지연) |
| `application.extras.translation.api` / `.headerKey` / `.headerValue` | `yona.translation-api` / `-header-key` / `-header-value` | 빈 문자열 | 사용 중(번역 API) |
| `signup.require.confirm` | `yona.signup.require-confirm` | `false` | 사용 중(v1.1 호환 옛 키, `signup.require-admin-confirm`이 없을 때만) |
| `data.batch.size` | `yona.data-batch-size` | `100` | 사용 중(데이터 가져오기 묶음 크기, v1.6의 숨은 설정) |
| `parsers.text.maxLength` | `yona.parsers-text-max-length` | `102400` | 사용 중(본문 크기 제한 필터) |
| `protocol` (최상위) | `yona.protocol` | `ldap` | 사용 중(LDAP 프로토콜. **v1.6은 `ldap.protocol`이 아니라 이 키를 읽었다**) |
| `smtp.mock` | `yona.smtp.mock` | `false` | 사용 중(D-145). 켜면 메일 서버가 있어도 메일을 보내지 않고 보낸 것으로 처리하며 debug 로그만 남긴다. **v1.6은 키가 없으면 `true`로 동작했고 기본 설정 파일도 `true`였다.** 이관 변환기는 v1.6 값(없으면 `true`)을 그대로 옮긴다([v16-migration-guide.md](v16-migration-guide.md)) |
| `application.secret` | `yona.secret` | v1.6 설정 예시의 값(정하지 않은 것으로 본다) | 사용 중. 기본값이거나 비어 있으면 최초 기동 화면이 나온다. 그 화면이 정한 값은 `<데이터>/config/secret.properties`에 저장한다 |
| `application.server` | `yona.server` | `Play/2.3` | 사용 중(Subversion 오류 본문의 서버 이름) |
| `application.guest.user.login.id.prefix` | `yona.guest-user-login-id-prefix` | 빈 문자열(게스트 없음) | 사용 중(LDAP 로그인 ID의 접두어로 게스트를 정한다) |
| `application.update.check.use` / `.notification.interval` / `.repositoryUrl` / `.releaseUrlFormat` | `yona.update.check` / `.interval` / `.repository-url` / `.release-url-format` | `true` / 6시간 / `https://github.com/yona-projects/yona` / 그 저장소의 `releases/tag/v%s` | 사용 중(업데이트 확인). `interval`이 0 이하이면 백그라운드 확인을 하지 않는다 |
| `github.allow.migration` / `github.client.id` / `.secret` | `yona.github.allow-migration` / `.client-id` / `.client-secret` | `false` / 안내 문구 / 안내 문구 | 사용 중(이전 화면) |
| `imap.use`, `.host`, `.user`, `.password`, `.domain`, `.address`, `.ssl`, `.folder` | `yona.imap.*`(같은 이름). `yona.imap.port`는 v2에서 더했다 | `use` `false`, `ssl` `true`, `folder` `Inbox`, 나머지는 비어 있음 | 사용 중(메일 수신) |
| `application.use.ldap.login.supoort`(v1.6의 오타 그대로) | `yona.ldap.enabled` | `false` | 사용 중. LDAP 설정을 사이트 관리의 SSO 화면에서 한 번 저장하면 그 뒤로는 화면 값이 이긴다(D-82) |
| `ldap.host`, `.port`, `.baseDN`, `.distinguishedNamePostfix`, `.loginProperty`, `.displayNameProperty`, `.userNameProperty`, `.emailProperty`, `ldap.options.useEmailBaseLogin`, `.fallbackToLocalLogin`, `.englishNameAttributeName` | `yona.ldap.*`(하이픈 표기: `base-dn`, `use-email-base-login` 등) | v1.6 기본 설정 파일의 예시 값 | 사용 중. 화면에서 저장하기 전까지 쓴다. `yona.ldap.protocol`, `.bind-dn`, `.bind-password`(조회용 계정, D-133)는 v2에서 더했다 |
| (v2 신규) | `yona.csrf-protection` | `true` | 사용 중(R-02). 상태를 바꾸는 화면 요청에 요청 위조 방지 토큰을 요구한다. 토큰 전용 API, Git, Mercurial, Subversion, LFS는 대상이 아니다 |
| (v2 신규) | `yona.mailbox-require-sender-authentication` | `true` | 사용 중(R-61-10). 받은 메일의 보낸 사람이 DKIM, SPF, DMARC로 인증된 때만 처리한다 |
| (v2 신규) | `yona.import-allow-local-sources` | `false` | 사용 중(R-46-3). 프로젝트 가져오기가 `file:` 주소와 서버 안의 주소도 받는다. 시험이나 폐쇄망에서만 켠다 |
| (v2 신규) | `yona.import-trust-proxy-dns` | `false` | 사용 중(A-716). Git 가져오기에서 서버가 풀지 못하는 이름을 프록시에 맡긴다. 프록시가 내부 주소를 막아야 안전하다 |
| (v2 신규) | `yona.import-timeout` | 2시간 | 사용 중. Mercurial 저장소 하나를 가져오는 전체 제한 시간이다 |
| (v2 신규) | `yona.import-upload-max-bytes` / `yona.import-upload-expire-hours` | 10GB(바이트로 적는다) / `24` | 사용 중(D-144). 사이트 데이터 가져오기의 이어 올리기 크기 한도와, 끝나지 않은 조각을 두는 시간이다 |
| (v2 신규) | `yona.observability-identity-in-logs` / `-min-free-percent` / `-storage-scan` | `true` / `5` / `false` | 사용 중(X-10, D-64). 로그에 사용자 번호를 넣을지, 데이터 디렉터리의 여유가 이 비율(%)보다 적으면 readiness를 DOWN으로 할지(0이면 보지 않음), 저장소 총 용량을 계산할지이다 |

이 표의 v1.6 키는 `scripts/migrate-v16.sh --v16-conf=<application.conf>`가 v2 키로 자동 변환한다([v16-migration-guide.md](v16-migration-guide.md)). 변환 규칙은 `V16ConfigConverter`에 있고, 이 표에 키를 더하면 변환기도 함께 고친다(시험이 변환 결과의 모든 `yona.*` 키가 `YonaProperties`에 있는지 본다).

v1.6 코드가 읽지 않던 키(`ldap.protocol`, `project.creation.default.menus`)와 Play, Akka의 내부 키는 옮기지 않는다. 없앤 기능의 키(소셜 로그인)도 옮기지 않는다. 변환기는 Play와 Akka의 내부 키는 말없이 버리고, 나머지 옮기지 않은 키와 모르는 키는 알린다.

`application.langs`는 설정 `yona.langs`(쉼표 목록, 기본 `en-US, ko-KR, ja-JP, ru-RU, uz-UZ`)로 읽는다. `Accept-Language`에 가장 알맞은 언어를 고르고 맞는 것이 없으면 첫 번째를 쓰며, 요청 밖의 문구(알림 등)도 첫 번째 언어이다. 처음에는 이 목록을 코드에 고정했으나 v1.6 시험(`PasswordResetAppTest`)이 목록을 `ko-KR` 하나로 줄여 한국어 응답을 기대하는 운영 방식이 있어 2026-10-27에 설정으로 되돌렸다(A-134).

## 기간 설정의 형식과 기본값 (2026-10-27)

v1.6은 기간 설정을 `getMilliseconds`로 읽어 `60s`, `5m`, `6h`, `1d` 같은 문자열과 단위 없는 숫자(밀리초)를 모두 받는다. 기본 설정 파일도 `60s`, `180s`, `30s`, `6h`를 쓴다. v2도 같은 형식을 받는다(`java.time.Duration`, 단위 없는 숫자는 밀리초). 대상은 `notification-mail-init-delay`, `notification-mail-interval`, `notification-mail-delay`, `notification-draft-time`, `issue-event-draft-time`, `mailbox-polling-interval`, `temporary-files-keep-up-time`, `update.init-delay`, `update.interval`이고, v2에서 더한 `import-timeout`도 같은 형식이다. `@Scheduled` 값은 `schedulingDelays` 빈이 밀리초로 바꿔 준다.

설정이 없을 때의 기본값은 v1.6 기본 설정 파일의 값을 따른다(`noreferrer` true, 수신자 제한 100, 업데이트 확인 주기 6시간, 업데이트 확인 저장소 `https://github.com/yona-projects/yona`, `imap.use` 끔, `imap.ssl` 켬, `imap.folder` `Inbox`, LDAP 예시 값). v1.6은 기본 파일을 복사해 쓰는 설치가 표준이기 때문이다(A-136, A-174).

## 감사 로그와 프록시(X-9, D-62)

| 키 | 기본값 | 설명 |
|---|---|---|
| `yona.audit-retention-days` | `365` | 감사 로그 보존 일수. 0이면 영구. 지난 앞부분은 `<데이터>/audit/archive/`로 옮긴 뒤 지운다 |
| `yona.audit-file-enabled` | `true` | 감사 기록을 `<데이터>/audit/audit-<날짜>.jsonl`에도 남길지 |
| `server.forward-headers-strategy` (Spring Boot) | `none` | **리버스 프록시 뒤에서는 `native`나 `framework`로 정한다.** 아니면 감사 기록과 토큰 인증 실패 제한의 IP가 모두 프록시 주소가 된다. 믿을 프록시는 `server.tomcat.remoteip.internal-proxies`로 정한다. 자세한 설명은 [audit-log.md](audit-log.md) |
| `yona.audit-git-retention-days` | `90` | 푸시 감사 이벤트(`git.*`, `hg.*`)의 보존 일수. 지나면 보관 파일로 옮기고 개인정보 필드를 비운다(행은 남는다). 0이면 따로 비우지 않는다 |
| `yona.audit-stream-webhook-url`, `yona.audit-stream-webhook-secret`, `yona.audit-stream-batch-size` | 없음, 없음, `100` | 감사 기록을 웹훅으로 보낸다. 자세한 내용은 [audit-log.md](audit-log.md) |
| `yona.audit-stream-syslog-host`, `-port`, `-protocol`, `-hostname` | 없음, `514`, `udp`, 서버 호스트 이름 | 감사 기록을 syslog(RFC 5424)로 보낸다. 프로토콜은 `udp`, `tcp`, `tls` |

