# Yona v2 Wiki 인덱스

규약은 [CLAUDE.md](CLAUDE.md), 변경 이력은 [log.md](log.md)를 본다. v1.6 분석은 `~/yona-convert/yona-v1.6-wiki`를 참조한다.

- [결정 기록](decisions.md): 기술 스택과 정책 결정의 선택지, 권장안과 이유, 결정자
- [이식 로드맵과 진행 상태](roadmap.md): 단계별 진행과 비워 둔 연결 고리
- [2.1 로드맵과 이슈 추적](roadmap-2.1.md): 조직 팀과 서브 조직의 단계별 진행, 찾은 이슈 전부, 결정이 필요한 것

## 아키텍처 (`architecture/`)

- [설정 키 대응표](architecture/configuration-keys.md): `application.*` -> `yona.*`
- [이슈 검색 개선과 검색 엔진 선택 구조(제안)](architecture/search-engine-design.md): GitHub 이슈 #843 검토, 이슈 검색의 두 계통(통합 검색, 이슈 목록 필터), 항목 분리(X-56~X-61), 쓰기 이음새(아웃박스) 설계
- [보안 점검 2026-11-17](architecture/security-review-2026-11.md): 의존성 취약점(OSV)과 코드 패턴 점검, 찾은 것과 고친 것, 남은 결정
- [보안 점검 2026-12-18](architecture/security-review-2026-12.md): 영역 5개 전수 점검, 높음 8, 중간 17, 낮음 다수, 수정 순서 제안
- [Subversion SSH 접근(svn+ssh)](architecture/svn-ssh.md): `ra_svn` 프로토콜을 직접 구현해 내장 SSH 서버로 SVN 체크아웃과 커밋, 사용자별 권한, 지원 명령, 확인 방법
- [v1.6 DB 이관 가이드](architecture/v16-migration-guide.md): v1.6 데이터베이스를 이어받아 v2로 올릴 때의 스키마 변화, 이관 스크립트, 리허설 결과
- [새로 설치하는 v2 설치 가이드](architecture/fresh-install-guide.md): 빈 상태에서 DB 준비, 서버 시작, 관리자 계정 설정, 운영 설정까지의 순서와 직접 확인한 결과
- [컨테이너 이미지 설계](architecture/container-image-plan.md): `deploy/docker`의 Dockerfile, 비루트와 읽기 전용 루트, `ghcr.io` 게시, 시험 결과(D-153)
- [docker compose 배포 설계](architecture/compose-deploy-plan.md): `deploy/compose`의 운영용 구성, 비밀번호 파일, 시험 결과
- [Helm 차트 설계](architecture/helm-chart-plan.md): `deploy/helm/yona`, 복제본 1개 고정, 함께 띄우는 PostgreSQL과 외부 DB, 시험 결과
- [DB 성능 비교](architecture/db-performance-comparison.md): MariaDB, PostgreSQL, Cubrid를 같은 조건으로 잰 읽기와 쓰기 성능, 개선 전후, Cubrid가 느린 이유와 공식 자료, 한계, 재현 방법
- [v1.6 설정 키별 설명](architecture/v16-config-key-reference.md): 이관되는 설정 키의 목적, 기본값, v2에서 읽는 곳, v1.6과 달라진 점, 비밀 키의 용도
- [v1.6과 달라지는 아키텍처 결정](architecture/differences-from-v16.md): 기술 스택 전환과 그 이유, 추가 개발 항목의 의도된 차이 장부 포함(D-32)
- [v1.6 소스 결함 후보 전체 목록](architecture/v16-defect-catalog.md): 5차 검증의 결함 후보 189건과 v2 판정
- [v1.6 위키 9~11차 갱신분의 v2 대조 결과](architecture/v16-sync-9-11.md): 바뀐 127개 페이지의 대조, 고친 항목, 결정 대기, 판정하지 못한 항목
- [v1.6 위키 127쪽 전수 줄 대조](architecture/v16-sync-ledger.md): 장부 2,267줄의 판정 집계, 불일치 92줄의 처리, 판정하지 못한 9줄
- [직접 만든 요청에서만 닿는 차이](architecture/hand-crafted-request-differences.md): A-24에 따라 재현하지 않는 v1.6 동작 목록
- [데이터 교정 스크립트와 알려진 한계](architecture/data-fix-and-known-limits.md): 가져오기에서 NULL이 0이 된 컬럼, 코드 리뷰 스레드의 `prev_commit_id`, 대량 메일의 `mailto:` 길이 한도(R-56-6, R-44-3, R-54-6)
- [기술 스택 결정 기록](architecture/technology-decisions.md): 쿼리 계층, 스키마 관리, 검증 DB, 테스트 스택과 테스트 DB 운영 방식

## 웹 (`web/`)

- [정적 자원, LESS 빌드, 다국어 메시지](web/static-assets-and-i18n.md): `/assets/`, favicon, Less 1.7.5 빌드, Play 메시지 형식
- [최근 방문 기록](domain/recent-visits.md)
- [마일스톤 진행 현황](domain/milestone-status.md)
- [계정 설정과 첨부 올리기](web/account.md): 프로필, 비밀번호, 토큰, 이메일, 첨부
- [이전(Migration) 화면](web/migration.md): GitHub로 옮길 프로젝트 데이터 JSON과 토큰 교환(D-23 접근 기준)
- [Subversion](web/subversion.md): SVNKit 저장소, 코드 브라우저, 이력과 커밋 코멘트, WebDAV(HTTP) 접근
- [Git 태그 화면](web/tags.md): 태그 목록, 삭제, 브랜치 목록에서 태그 제외, 선택 목록 구역(X-18, D-30)
- [풀 리퀘스트의 담당자와 라벨](web/pull-request-assignee-label.md): 담당자 1명(여러 명으로 확장 가능), 라벨, 알림과 웹훅, 목록 필터(X-14, D-34)
- [풀 리퀘스트 리뷰 판정](web/pull-request-review.md): Comment, Approve, Request changes를 하나의 리뷰 모델로 합치고 v1.6 리뷰 완료를 흡수, 병합 조건과 기존 데이터 보정, 리뷰 요청(X-12 D-35, X-27 D-37)
- [이메일 수신(IMAP)](web/mailbox.md): 받은 메일로 이슈와 댓글 만들기, IMAP 연결과 UID 기록, 진단
- [LDAP 인증](web/ldap.md): LDAP 로그인, 로컬 사용자 동기화, 로컬 폴백
- [소셜 로그인(제거됨)](web/social-login.md): v1.6 GitHub, Google OAuth 로그인의 기록. v2에서는 X-48로 제거했다
- [최초 기동 화면](web/welcome.md): `yona.secret`이 기본값일 때 기본 관리자 계정 설정과 재시작 안내
- [데이터 내보내기와 가져오기](subsystems/data-exchange.md): 84개 테이블 JSON(v1.6은 47개), 교체 규칙, DB별 처리
- [사이트 관리](web/site-admin.md): `/sites/userList` 등 사용자 관리와 사이트 관리 틀
- [도움말, 통계](web/help-statistics.md): `/_help`, `/:user/:project/statistics` (`/_UIKit`은 없앴다)
- [검색](web/search.md): `/search`, 조직·프로젝트 범위, 여덟 종류
- [내 이슈](web/my-issues.md): `/user/issues`, 프로젝트를 가리지 않는 이슈 검색
- [사용자 페이지와 내 파일](web/user-page.md): `/:user`(프로필, 이슈·풀 리퀘스트·프로젝트 탭), `/user/files`, `/info/leave`
- [이슈 라벨과 라벨 분류](web/issue-labels.md): 관리 화면, JSON, 분류, 복사, 색 스타일 시트
- [라벨 JSON API](web/label-api.md): 전역 라벨, 분류 검색과 프로젝트 라벨 붙이기, 떼기
- [조직 이슈 목록과 풀 리퀘스트 목록](web/organization-lists.md): 조직 메뉴의 Issue, Pull Request 탭
- [프로젝트 리뷰 목록](web/review-list.md): 프로젝트 메뉴의 Review 탭과 엑셀 내려받기
- [저장소 초기화](web/repository-init.md): `GET /_init`(모든 저장소를 지우고 다시 만드는 v1.6 개발용 경로, 같은 컴퓨터에서만 호출)
- [공용 편집기 부품과 멘션 후보](web/editor-components.md): 편집기, 업로더, 첨부 목록, 멘션 후보, 폼 본문 크기 한도
- [이슈 보기, 다음 상태, 삭제](web/issue-view.md): 보기 화면, 타임라인, 댓글 표시, 다음 상태, 삭제
- [diff 엔진](subsystems/diff.md): 커밋과 저장소 사이의 파일별 차이, 헝크
- [풀 리퀘스트 병합](subsystems/pull-request-merge.md): JGit 병합기, 병합 검사 처리기, 실행기, 이벤트, 알림, 관련 작성자
- [푸시 뒤 일](subsystems/post-receive.md): 이슈 언급 이벤트, 풀 리퀘스트 확인과 삭제, 새 커밋 알림
- [웹훅 전송](subsystems/webhooks.md): 이벤트별 본문, 형식(간단, 슬랙, 구글 챗, 지속적 통합), 스레드, 헤더
- [코드 브라우저](web/code-browser.md): 폴더와 파일 보기, 메타데이터 JSON, 원본, 내려받기
- [저장소 가져오기](web/import.md): `/_import`로 외부 Git 저장소를 가져와 프로젝트 만들기
- [웹훅 설정](web/webhooks.md): 웹훅 목록, 등록, 삭제
- [코드 리뷰 댓글](web/review-comments.md): 커밋과 풀 리퀘스트의 리뷰 댓글, 스레드 열기와 닫기, 삭제, 알림
- [풀 리퀘스트 보기](web/pull-request-view.md): 보기, 상태 조각, 타임라인, 변경 내용, 리뷰
- [풀 리퀘스트 동작](web/pull-request-actions.md): 받아들이기, 닫기와 열기, 수정, 보낸 브랜치 삭제와 복원
- [풀 리퀘스트 만들기](web/pull-request-create.md): 폼, 병합 결과 조각, 만들기, 병합 검사 시작
- [풀 리퀘스트 목록](web/pull-request-list.md): 열림, 닫힘, 보냄 목록, 검색, 최근 푸시 브랜치
- [포크](web/fork.md): 포크 폼, 복제 안내 화면, 복제(저장소 bare 복제)
- [커밋 보기와 비교](web/commit-view.md): 커밋 diff, 코드 리뷰 스레드 표시, 리뷰 카드, 커밋 구독, 두 커밋 비교
- [Git smart-HTTP 서비스](subsystems/git-http.md): 복제, 푸시, Basic 인증(토큰만), 푸시 훅
- [외부 프로젝트, 게시판 REST API](web/external-project-api.md): 프로젝트, 라벨, 마일스톤, 내보내기, 구독자, 글, 글 댓글
- [외부 이슈 REST API](web/external-issue-api.md): 이슈 조회, 등록, 수정, 상태, 댓글, 라벨, 글 가져오기
- [알림 서브시스템](subsystems/notifications.md): 활동 → 알림 이벤트, 수신자, 합치기, 메일 발송(알림 메일, 시스템 메일), 홈 알림 목록, 프로젝트 구독과 알림 설정
- [사용자 메뉴와 사이드바](web/user-menu.md): `usermenuTabContentList`, `sidebar`, `go`, 프로젝트·조직 즐겨찾기
- [게시판](web/board.md): 목록, 보기, 작성(온라인 커밋 포함), 수정, 삭제, 댓글, 조직 게시판
- [이슈 화면 JSON API](web/issue-api.md): 담당자, 공유자, 가중치, 변경 감지, 체크리스트 갱신
- [구독과 이슈 즐겨찾기](web/watch-and-favorite.md): `/watch`, `/unwatch`, `favoriteIssues`
- [이슈 일괄 변경](web/issue-mass-update.md): `POST issues`, 상태·담당자·마일스톤·라벨·마감일·삭제
- [이슈 댓글과 추천](web/issue-comments.md): 댓글 등록, 수정, 삭제, 이슈와 댓글 추천
- [이슈 수정](web/issue-edit.md): 수정 폼, 변경 이력, 초안 게시, 프로젝트 이동
- [이슈 등록](web/issue-create.md): 등록 폼, 등록, 자동 완성 API, 타임라인 이벤트
- [이슈 목록과 검색](web/issue-list.md): 목록, 검색 조건, htmx 조각과 JSON, 엑셀, 일괄 변경 막대
- [마일스톤](web/milestones.md): 목록, 만들기, 수정, 삭제, 열기와 닫기, 보기
- [가입, 인증, 비밀번호 재설정](web/signup-and-password.md)
- [조직](web/organization.md): 생성, 홈, 목록, 설정, 구성원, 삭제, 가입 신청
- [프로젝트 구성원](web/project-members.md): 목록, 추가, 역할, 탈퇴
- [프로젝트 이전과 저장소 종류 변경](web/project-transfer.md)
- [프로젝트 삭제](web/project-delete.md): 삭제 범위와 순서
- [프로젝트 설정](web/project-setting.md): 폼, 저장, 이름 변경, 로고
- [첨부 파일](web/attachments.md): 저장, 내려받기, 권한
- [프로젝트 홈](web/project-home.md): README, 설명 수정, 구성원, 마일스톤 요약
- [마크다운 렌더링](web/markdown.md): marked 4.3.0과 `marked-yona.js`, 정화, 자동 링크, 캐시
- [프로젝트 생성](web/project-create.md): `/projectform`, `POST /projects`, 검증, 표시 이름
- [프로젝트 목록](web/project-list.md): `/projects`, 검색, 쪽 나누기, JSON, `TemplateHelper`
- [프로젝트 검사 애너테이션](web/project-checks.md): `@IsAllowed`, `@IsCreatable`, `@RequiresVcs`, `@GuestProhibit` 등과 URL로 리소스 찾기
- [프로젝트 레이아웃](web/project-layout.md): 프로젝트 틀, 메뉴, 헤더, 프로젝트 안의 오류 화면, `ProjectViewContext`
- [오류 화면](web/error-pages.md): `ErrorViews`, 404/403/400/500, 예외 처리
- [홈 화면](web/home-page.md): 소개, 환영 표, 내 활동 탭, 기본 로그인 페이지, 알림 조회
- [레이아웃과 로그인 화면](web/layout-and-login-page.md): Scala -> Thymeleaf 변환 규칙, 공통 모델, 로그인 화면, `/messages.js`

## 도메인 (`domain/`)

- [프로젝트 조회와 메뉴 개수](domain/project-service.md): `ProjectService`
- [v1.6 스키마와 JPA 엔티티 매핑](domain/schema-mapping.md): 기준 스키마 추출, 3개 DB 검증 테스트, 패키지 구성, 매핑 규칙, v1.6과 달라진 점

## 서브시스템 (`subsystems/`)

- [Git 저장소 서비스](subsystems/git-repository.md): JGit, 저장소 위치와 생성, 삭제
- [초기 데이터 적재](subsystems/initial-data.md): 관리자 계정, 사이트 관리자, 역할 7종
- [접근 제어](subsystems/access-control.md): `@AnonymousCheck`와 리소스별 권한 `AccessControl`
- [인증](subsystems/authentication.md): argon2id 해시와 v1.6 해시의 호환, 로컬 로그인 판정 규칙

## 기타

- [v1.6 결함 재현 목록](refactoring-backlog.md): v1.6의 결함과 v2의 처리(대부분 고쳤다), 남은 개선 후보
- [실제 git·svn 클라이언트 검증 기록](architecture/real-client-verification.md): 한글 경로, 큰 저장소, 인증 흐름을 실제 클라이언트로 확인한 결과
- [architecture/v16-release-differential-test.md](architecture/v16-release-differential-test.md): 공식 v1.16.0을 띄워 v2와 응답을 대조하는 시험의 구성, 정규화, 찾아 고친 것
- [architecture/magpie-integration.md](architecture/magpie-integration.md): Apache Magpie가 요구하는 이슈·PR 계약과 Yona가 제공하는 것의 대조, 빠진 API
- [architecture/next-vs-next2-source-closeness.md](architecture/next-vs-next2-source-closeness.md): next와 next2를 v1.6 소스와 대조한 라우트, 메시지, 정적 자원, 테이블 일치율
- [architecture/v16-remaining-differences.md](architecture/v16-remaining-differences.md): v1.6과 아직 다른 점의 전체 목록. 고칠 수 없는 것, 의도해서 둔 것, v1.6 오류를 v2가 정상 처리하는 것(요청 단위 표), 권한 차이, 메일 수신 차이
- [SSH 접근과 SSH 키, 배포 키 설계](architecture/ssh.md): 설정으로 켜는 내장 SSH 서버(MINA SSHD), 사용자 SSH 키와 배포 키(목록, 추가 두 화면), 인가, 감사와 지표, 복제 주소(X-3, D-66, 구현 완료)
- [2단계 인증 설계](architecture/two-factor.md): 인증 앱(TOTP), 보안 키(WebAuthn), 백업 코드, 알려진 기기, 로그인 입구별 처리, 관리자 강제와 해제(X-2, D-69, 구현 완료)
- [OAuth2 인가 서버](architecture/oauth2-server.md): PKCE, 불투명 토큰, 갱신 토큰 회전과 재사용 탐지, CIMD(SSRF 방어), 승인 화면, 사용자가 만드는 OAuth 앱, 외부 API 접근(X-1, D-71, 구현 완료)
- OIDC 제공자: [oauth2-server.md](architecture/oauth2-server.md)의 "OIDC 제공자" 절(Sign in with Yona, ID 토큰 RS256, `/oauth2/userinfo`, 운영자가 정하는 서명 키, X-40, D-77)
- [MCP 서버](architecture/mcp-server.md): Streamable HTTP(세션 없음), OAuth 토큰만, 토큰 대상 검증(RFC 8707), REST를 같은 길로 부르는 도구, 감사와 지표, 클라이언트 연결 절차 (X-6, D-72)
- [MCP 서버 구현 계획](architecture/mcp-server-plan.md): 계획과 단계 0~6
- [Git LFS 구현 계획](architecture/git-lfs-plan.md): X-8 계획과 결정 질문(D-79)
- [Mercurial 설계(X-7)](architecture/mercurial-plan.md): Git 접점 조사, hg4j가 주는 것, 공통화 리팩터링 계획, 결정 질문(D-86)
- [hg4j 1.2.0 전환](architecture/hg4j-1.2-upgrade.md): 클린룸 재작성판으로의 전환, secret 범위, 훅, 웹 편집, 남은 일(D-146, A-633)
- [Mercurial topic 지원](architecture/hg-topics.md): draft topic 브랜치, non-publishing, `default` 보호 시점(D-148, A-635)
- [Git LFS 서버](architecture/git-lfs.md): X-8 구현 결과(경로, 인증, 저장, 잠금, SSH, 화면)
- [엔터프라이즈 SSO 계획](architecture/enterprise-sso-plan.md): X-16 계획과 결정 질문(D-80)
- [엔터프라이즈 SSO](architecture/enterprise-sso.md): X-16 구현 결과(OIDC, SAML 2, SP 키, SSO 전용 모드, 연결된 계정, Keycloak 확인)
- [회원 가입 허용 설정 명세](architecture/signup-setting.md): D-157 판단 규칙, 저장, 관리 화면, 가입 거절, 감사 기록, 시험
- [Apache Magpie 연동](architecture/magpie-integration-plan.md): X-23 계획, 결정, 구현 결과. 어댑터 문서는 저장소의 `docs/magpie/tools-yona/`에 있다
- [Cubrid·MSSQL 지원](architecture/cubrid-mssql-support.md): X-46 데이터베이스별 차이와 처리, 시험 결과
- [조직 팀 기능 계획](architecture/team-plan.md): X-44 팀, 프로젝트 권한 세 단계(읽기, 쓰기, 관리), 조직의 모든 프로젝트 지정, 팀 멘션과 리뷰 요청. 확정, v2.1.0에서 구현(D-84)
- [팀 기능 단계 0 상세 명세](architecture/team-stage-0.md): 구성원 판정과 이름 확인을 한곳으로 모은다. 바꾸는 곳, 먼저 실패할 시험 9개, Playwright 화면 비교
- [서브 조직 명세](architecture/sub-organization-plan.md): X-66 `/조직/서브조직/프로젝트` 주소, 이름 규칙, 권한 상속, 단계. 명세 확정, X-44 다음에 구현(D-167)
- [인증 구조 표준화 계획](architecture/auth-standardization-plan.md): X-43 비밀번호 처리를 한 곳으로(1단계), 토큰과 쿠키를 제공자와 `RememberMeServices`로(2단계), `formLogin`(3단계). 데이터 형식은 바꾸지 않는다. 2026-11-10 현재 코드에 맞게 갱신, 착수 승인(D-129), 1~3단계 구현 완료(2-4, 2-5 제외)
- [LDAP 서버별 호환성 시험 결과](architecture/ldap-server-compat.md): `SpringLdapDirectory`(D-132)를 OpenLDAP(익명 허용, 익명 차단, 본인 항목만 읽기)와 Apache DS에 붙인 결과. 먼저 검색해 DN을 찾고(D-133) 조회용 계정은 선택. 본인 항목만 읽는 서버도 조회용 계정을 주면 된다. AD와 Apache DS의 익명 차단은 확인하지 못했다
- [GitLab 방식 UI 정보 구조(IA) 제안](architecture/ui-ia-gitlab.md): 맥락(전역, 프로젝트, 조직, 사용자 설정, 사이트 관리)마다 왼쪽 사이드바 하나, 경로와 페이지 머리. 현재 화면 목록과 새 위치 대응표, 단계 계획(D-134, 승인). 골격은 `ui-ia-v2.md`가 대체했다. 주소와 계약은 바꾸지 않는다
- [새 UI의 클라이언트 저장소(IndexedDB) 설계](architecture/ui-client-storage.md): 선생님 지시(D-135)로 새 UI는 IndexedDB를 기본 저장소로 삼는다. 현재 localStorage 사용 현황, 담을 것(초안, 전환기 캐시, 설정, 방문, 검색어)과 담지 않을 것(세션, 토큰, 비밀, 본문), 첫 그림 값만 동기 거울인 하이브리드, `idb`, 시험, 결정 6가지. 구현 전
- [새 UI의 htmx 활용 설계](architecture/ui-htmx-plan.md): 선생님 지시(D-136)로 htmx를 적극 활용한다. 설계할 때는 목록 영역 교체에 한정(D-96)이었다. 셸 이동, 폼(422), 행 갱신, 지연 불러오기, 입력 중 검색, 폴링, 전환기 캐시, 같은 주소 두 가지 응답(`Vary`), 화면 단위 옵트인(swap-safe 문턱), 시험, 결정 8가지. 사이드바 이동만 구현했다(A-473)
- [새 UI의 단축키 설계](architecture/ui-shortcuts.md): 선생님 질문(전역 단축키)에 답해 지금의 단축키 전체(v1.6 전수 조사표 + 현재 화면 확인)를 정리하고 새 UI의 전역, 맥락, 화면 단축키를 설계한다(D-137). v1.6 키 전부 유지, `F`는 전환기 열기, 새 키 `?` `/` `Esc` `[`, 한 글자 단축키 끄기(WCAG 2.1.4), 선언형 수집과 자동 안내, 시험, 결정 8가지. 일부만 구현했다(`[`, 입력 제외 확대, 맥락 키의 사이드바 파생)
- [UI 정보 구조(IA) 재설계 v2](architecture/ui-ia-v2.md): 갱신된 계약에서 골격을 다시 도출한 IA. 빠졌거나 어색한 것 22가지, 맥락별 사이드바, Bootstrap 5 구성 요소 대응, TypeScript 구조와 단계 계획, 결정 31가지(D-138, D-139, 승인. 메뉴 구성은 D-140, D-141이 우선). `ui-ia-gitlab.md`의 골격을 대체한다
- [UI 화면 대응표](architecture/ui-screen-map.md): 템플릿 230개를 새 IA의 맥락, 사이드바 항목, 셸 부품, htmx 후보와 swap-safe 예비 판정, 클라이언트 저장에 한 줄씩 대응시킨 전수표(D-138의 근거)
- [폰, 폴드, 태블릿 전수 검사 체크리스트](architecture/mobile-screen-checklist.md): 화면 131개의 확인 결과와 검사한 폭
- [UI 스크립트 TS 전환 조사](architecture/ui-ts-inventory.md): `esm/` 모듈 88개와 인라인 JS 119블록의 규모, 전역 계약, 라이브러리, 시험 체계, 도구 체인 선택지와 전환 묶음(D-139의 근거)
- [TypeScript 빌드와 새 스크립트의 구성](architecture/ui-ts-build.md): `build-tools/ts`와 Gradle `installTs`, `compileTs`, 원본 `src/main/frontend/ts`, 산출물 위치, 시험 방법, 첫 모듈 `core/config.ts`(D-139, P-1)
- [화면 리팩터링에서 없앤 구성 요소 장부](architecture/ui-removed-elements.md): 새 셸로 화면을 옮길 때 옛 요나 화면의 요소가 새 화면에 없으면 왜 없는지(옮김, 합침, 없앰, 확인 필요)를 적는 장부. 화면을 옮길 때 같은 커밋에서 갱신한다
- [새 셸 사이드바의 구현](architecture/ui-shell-implementation.md): `ShellNav` 순수 판정, `ShellNavs` 창구, 사이드바 조각과 래퍼 패턴(`shell`, `shell-main`), SCSS 번들, 숨기기 모듈, 시험 목록(D-138~D-141)
- [계약 조사 재현과 v1.6 대조 요약](ui-contract/verification/index.md): 발견 사항 221건을 v2와 공식 v1.16.0에 같은 요청으로 재현한 결과(판정별 개수, 고친 것, 선택 대기). 영역별 결과 파일 7개
- [화면 영역별 점검 현황](ui-review-status.md): 선생님과 영역별로 화면을 다듬는 작업의 완료 영역과 남은 영역
- [화면 동작 계약(v2 UI 계약)](ui-contract/index.md): 템플릿 230개의 모든 단추, 링크, 폼, 단축키, 레이아웃, 팝업을 스크립트, 컨트롤러, 권한까지 따라가 정리한 28개 파일. 영역별 파일: [공통 틀](ui-contract/shell.md), [프로젝트](ui-contract/project.md), [이슈](ui-contract/issue.md), [코드 주고받기](ui-contract/pullrequest.md), [코드](ui-contract/code.md), [그룹](ui-contract/organization.md), [사이트 관리](ui-contract/site.md), [게시판](ui-contract/board.md), [위키](ui-contract/wiki.md), [검색](ui-contract/search.md), [사용자와 인증](ui-contract/user.md), [OAuth](ui-contract/oauth.md), [관리자 역할](ui-contract/admin-role.md)
- [v1.6에서 그대로 유지한 결함 목록](architecture/v16-retained-defects.md): 묶여 있던 결함을 한 건씩 나누어(`R-59-3`은 R-59의 (3)번) 현재 코드로 다시 판정한 결과. 331건 중 재현 1, 해결 307, 결함 아님 22, 해당 없음 1(처음 판정은 재현 296). 0절 보안 점검(로그인 없이 저장소가 지워지는 `/_init` 등), 4절 몇 줄이면 고칠 수 있던 결함
- [정상 흐름을 바꾸지 않는 결함 수정 후보](architecture/v16-safe-fix-candidates.md): 재현 결함 중 오류를 정상 처리로, 문구와 링크와 표시의 오타, 화면 스크립트 오류만 추린 104건. 권한, 데이터, 알림, 규칙이 달라지는 것은 뺌. 100건을 고쳤다
- [OAuth2 인증 서버 구현 계획](architecture/oauth2-server-plan.md): 불투명 토큰, 클래식 범위, 인가 서버 엔드포인트, 승인 화면, 앱 등록(계획의 동적 등록은 CIMD로 바뀌었다), 단계 0~8 (X-1, D-71). 구현이 끝나 결과는 `oauth2-server.md`에 있다
- [GPG 커밋 서명 검증 설계](architecture/gpg-signing.md): 공개키 등록(목록, 추가 두 화면), BouncyCastle 검증, Verified 표시, REST, 서명 커밋 필수 규칙(X-4, D-65, 구현 완료)
- [개인용 API 토큰 설계](architecture/api-token.md): Classic 범위 토큰, 해시 저장, 옛 토큰 이관, D-20 대체(X-5, D-36, 구현 완료)
- [일반 REST 1차: 프로젝트 단위 조회](architecture/api-project-reads.md): 프로젝트, 구성원, 담당자 후보, 라벨, 마일스톤, 이슈 목록과 검색(X-19, D-40)
- [규칙 묶음(Ruleset, 브랜치 보호)](architecture/rulesets.md): GitHub 방식 규칙 묶음(병합 조건, 푸시 제한, 바이패스)과 리뷰어 설정 이전(X-32~X-34, D-42~D-46)
- [풀 리퀘스트 병합 방식](architecture/pull-request-merge-methods.md): 병합 커밋, 스쿼시, 리베이스, 프로젝트 설정, 병합 전 가능 여부(X-28, D-41)
- [풀 리퀘스트 REST API](architecture/api-pull-requests.md): 조회와 쓰기, 리뷰와 임시 댓글, 권한과 오류 규칙, 병합 방식 필드 예약(X-15, D-39)
- [세션 경로와 API 경로의 분리](architecture/api-auth-split.md): 세션, 토큰 둘 다 받던 경로를 세션 전용으로 바꾸고 `/api/v1` 토큰 전용 경로를 만든다, v1.6과의 차이 목록(X-5, D-36, 구현 완료)
- [이슈와 게시판 쓰기 REST 추적표](architecture/api-issue-board-write.md): X-29 단계와 엔드포인트별 상태(D-47)
- [조직, 웹훅, 검색, 포크 REST 추적표](architecture/api-org-search-webhook.md): X-30 단계와 엔드포인트별 상태, 범위 대응(D-49)
- [Bootstrap 전환의 전 화면 확인 도구](architecture/bs-migration-harness.md): `e2e/`, 구조 검사, 순회 캡처, 전후 비교(X-38a, D-53)
- [JS 라이브러리 최신 버전 업그레이드 계획](architecture/js-upgrade-plan.md): 현재 버전 표, 단계, 먼저 만들 시험, 위험, 결정 질문과 끝난 묶음의 기록(2026-11-07 계획, D-91)
- [JS 라이브러리 대체 후보 조사](architecture/js-library-alternatives.md): 없어지는 라이브러리의 대체, 유틸리티성 라이브러리의 경량 대체, jquery.tmpl과 underscore(2026-11-07 조사, 그 뒤 정리한 결과 포함)
- [select2 4.1.0 업데이트 계획](architecture/select2-upgrade-plan.md): 3.4.5에서 4.1.0으로 올리는 단계, 달라지는 API와 대응, 위험(D-95, 2026-11-07, 구현 완료)
- [마크다운 편집기 EasyMDE 시험](architecture/markdown-editor-trial.md): 멘션 자동완성 조건에서 At.js 패치 항목 재현 여부와 적용 가능성(쓰지 않기로 했다, D-105)
- [title-input 컴포넌트](architecture/title-input-component.md): 제목 머리말 자동완성을 Lit 요소로 대체(D-102), At.js 규칙과 패치 4건의 반영, 크기, 연동
- [직접 만든 JS를 표준 브라우저 기능으로 바꾸는 검토](architecture/standard-feature-replacement.md): 부품별 판단(S-01~S-14)과 발견한 것, 한 항목씩 진행
- [OpenAPI 문서(Swagger UI)](architecture/openapi-docs.md): `/-_-api/docs`, 구성, 모델 규칙, 구조 시험과 계약 시험(D-50)
- [프로젝트 위키](architecture/project-wiki.md): 저장소 위치, 페이지 규칙, 서비스, 단계(X-17, D-60)
- [마크다운 입력란 GitHub 방식 (현황 보고)](architecture/markdown-input-github-way.md): D-105, D-106의 구현 결과
- [감사 로그](architecture/audit-log.md): X-9 이벤트 목록, 해시 사슬, 보존, 내보내기와 스트리밍(D-62, D-63)
- [관측성](architecture/observability.md): X-10 지표, 추적, 로그를 OTLP로 보내는 구성과 대시보드(D-64)
- [CLI를 위한 서버 REST 보강 추적표](architecture/api-cli-support.md): X-37 단계와 엔드포인트별 상태(D-52)
- [yona CLI와 서버 REST의 대응표](architecture/cli-api-gap.md): X-24 명령별 대응(D-51)
- Bootstrap 이전 점검표: [2에서 3](architecture/bs3-migration-checklist.md), [3에서 4](architecture/bs4-migration-checklist.md), [4에서 5](architecture/bs5-migration-checklist.md)(X-38b~d, D-53)
- [ES 모듈 뼈대](architecture/esm-skeleton.md): `esm/`의 구성과 불러오는 방법(D-122, D-123)
- [표준 기능으로 코드 리팩터링 계획](architecture/standard-refactor-plan.md): 화면 스크립트를 표준 기능과 ES 모듈로 옮긴 순서와 결과(D-123)
- [표준 기능 리팩터링 중 동작이 달라지는 부분](architecture/refactor-deviations.md): 따로 모아 승인받은 차이와 결정(D-124)
- [소규모 lib 파일과 화면별 JS의 현대화 검토](architecture/modern-js-review.md): 조사와 권장 순서(D-122)
- [리뷰 목록 높이 비교](architecture/review-list-height/README.md): 스크립트 계산과 CSS 방식의 비교(D-124)
