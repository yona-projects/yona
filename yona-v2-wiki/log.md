# Yona v2 Wiki 로그

## [2026-10-22] build | 프로젝트 골격 생성
- 브랜치 `next2`(v1.6 기점)에 Gradle(Kotlin DSL), Spring Boot 4.1.1, Kotlin 2.4.10, JDK 21 toolchain 골격을 만들었다.
- TDD: `YonaApplicationTests`가 `@SpringBootConfiguration` 부재로 실패(RED)한 뒤 `YonaApplication` 추가로 통과(GREEN)했다.
- `docker-compose.yml`에 PostgreSQL 16(25432)과 mailpit(SMTP 21025, UI 28025)을 구성했다.

## [2026-10-22] build | Spring Boot 4.1.1로 상향
- 선생님 지시로 Spring Boot를 3.5.16에서 4.1.1로 올렸다. `starter-web`은 `starter-webmvc`로 바뀌었고, 테스트용으로 `starter-webmvc-test`, `starter-data-jpa-test`를 추가했다.

## [2026-10-22] ingest | v1.6 스키마와 엔티티 61개 매핑
- 기준 스키마를 추출해 `src/test/resources/schema/`에 저장했다(테이블 61, 컬럼 365).
- TDD: 테이블, 컬럼, NULL 허용, 유니크, 외래 키 삭제 규칙 테스트 6건을 먼저 실패(RED)시킨 뒤 엔티티로 통과(GREEN)시켰다.
- 기록: [domain/schema-mapping.md](domain/schema-mapping.md)

## [2026-10-22] ingest | 초기 데이터 적재
- TDD: `InitialDataLoaderTest` 3건이 컴파일 단계에서 실패(RED)한 뒤 `InitialDataLoader`로 통과(GREEN)했다.
- 처음에는 `ApplicationRunner`가 같은 클래스의 `@Transactional` 메서드를 직접 호출해 `TransactionRequiredException`이 발생했고, 별도 빈으로 분리해 해결했다.
- 전체 테스트: 10건 통과. 기록: [subsystems/initial-data.md](subsystems/initial-data.md)

## [2026-10-22] build | AGENTS.md를 저장소 루트로 이동
- 내려받은 `AGENTS.md`를 저장소 루트에 두고 `CLAUDE.md`(`@AGENTS.md`)로 불러오게 해 전역 지침으로 취급한다.

## [2026-10-22] ingest | 스키마 검증 강화와 PostgreSQL, MariaDB 검증
- 선생님 지시로 비교 항목에 컬럼 타입과 문자열 길이, 인덱스(이름, 컬럼 순서, 유니크)를 추가하고 PostgreSQL 16, MariaDB 10.11에서도 같은 테스트를 실행한다.
- TDD: H2에서 인덱스 228건, 타입 24건, enum 값 제한 위반이 먼저 실패(RED)했다. 인덱스 선언은 기준 파일에서 생성해 엔티티에 반영했다.
- 발견 사항: Hibernate 7은 enum에 CHECK 제약을 만들고 변환기로도 막을 수 없어, 스키마 생성 직전에 제거하는 통합기(`EnumCheckConstraintRemover`)를 추가했다. PostgreSQL과 H2에서는 인덱스 이름이 스키마 전체에서 유일해야 해서 댓글 테이블의 인덱스 두 개 이름을 바꿨다.
- 결과: `./gradlew test`가 H2, PostgreSQL, MariaDB 각각에서 10건 통과.
- 기술 스택 결정(쿼리 계층, 스키마 관리, 검증 DB, 테스트 스택)을 [architecture/technology-decisions.md](architecture/technology-decisions.md)에 기록했다.

## [2026-10-22] query | enum 컬럼의 DB 제약 여부
- 질문: enum 값이 자유 입력인지에 따라 DB 제약 여부가 갈리는가. 근거는 `1.sql:19,43-45`, `20.sql`, `MilestoneApp.java:72`, `ProjectApp.java:834`, `UserApi.java:379`.
- 결론: 닫힌 집합이지만 v1.6이 의도적으로 제약을 제거했으므로 유지한다. 템플릿 엔진은 Thymeleaf로 확정되었다. 기록: [architecture/technology-decisions.md](architecture/technology-decisions.md)

## [2026-10-22] ingest | 로컬 로그인 판정과 패스워드 해시
- TDD: `LegacyPasswordHasherTest` 5건, `LocalAuthenticatorTest` 9건을 먼저 실패(RED)시킨 뒤 `LegacyPasswordHasher`, `UserRepository`, `LocalAuthenticator`로 통과(GREEN)시켰다.
- 해시는 실제 Shiro 1.13.0과 교차 검증한다. 초기 관리자 해시는 평문을 재현할 수 없음을 확인했다(원인은 [subsystems/authentication.md](subsystems/authentication.md)).
- 결과: `./gradlew test`가 H2, PostgreSQL, MariaDB 각각에서 25건 통과.

## [2026-10-22] ingest | 정적 자원, LESS 빌드, 다국어 메시지
- TDD: `StaticAssetsTest` 6건과 `MessagesTest` 6건 중 11건이 먼저 실패(RED)했고, `public/` 복사, 메시지 파일 복사와 설정, `WebConfig`로 통과했다. CSS 2건은 v1.6이 LESS를 빌드 시점에 컴파일한다는 사실을 발견해 Gradle `compileLess`를 추가하며 통과(GREEN)했다.
- 결정: LESS 빌드 방식을 선생님께 여쭈어 "Gradle 빌드에서 lessc 실행"으로 확정했다.
- 결과: `./gradlew test`가 H2, PostgreSQL, MariaDB 각각에서 37건 통과.
- 기록: [web/static-assets-and-i18n.md](web/static-assets-and-i18n.md)

## [2026-10-22] ingest | 로그인, 로그아웃, 현재 사용자 식별
- TDD: `HttpPreferenceTest` 7건과 `LoginControllerTest` 21건을 먼저 실패(RED, 컴파일)시킨 뒤 구현해 통과(GREEN)시켰다. 판정 결과에 `LockedAfterAuthentication`을 추가하면서 `LocalAuthenticatorTest`를 함께 고쳤다.
- v1.6 코드를 읽다 확인한 결함 5건을 [refactoring-backlog.md](refactoring-backlog.md)에 올렸다(R-02~R-06). R-03은 재현하지 않고 홈으로 보내므로 선생님 확인이 필요하다.
- 결정: 보안 기반(Spring Security)과 레이아웃 방식(Thymeleaf 기본 프래그먼트)을 선생님께 여쭈어 확정했다.
- 결과: `./gradlew test`가 H2, PostgreSQL, MariaDB 각각에서 65건 통과.
- 기록: [subsystems/authentication.md](subsystems/authentication.md)

## [2026-10-22] query | 초기 관리자 패스워드의 평문
- 질문: 솔트의 바이트 배열을 v1.6에서 찾을 수 있는가. 확인한 근거: 저장소 이력 `f4166b38c`(`conf/initial-data.yml`, `UserApp.java`).
- 결론: 평문은 `admin00`이고 문자열 솔트로 재현된다. 앞선 "재현 불가" 판단은 틀렸으며 [subsystems/authentication.md](subsystems/authentication.md)를 정정했다. R-03은 승인되었다.

## [2026-10-22] ingest | 레이아웃, 로그인 화면, 브라우저용 메시지
- TDD: `JsMessagesTest` 7건과 `LoginFormPageTest` 17건(총 24건 이상)을 먼저 실패(RED)시킨 뒤 구현했다. 구현 중 마주친 문제를 모두 [web/layout-and-login-page.md](web/layout-and-login-page.md)에 규칙으로 남겼다(`arraySplit`의 문자 집합 구분자, 중복 `class` 속성, JS 인라인의 `/` 이스케이프 등).
- 앱을 실제로 기동해 정적 자원 25개의 200 응답과 로그인/실패 흐름을 확인했다. `admin / admin00`이 동작한다.
- 결과: `./gradlew test`가 H2, PostgreSQL, MariaDB 각각에서 91건 통과.

## [2026-10-22] lint | 화면 캡처 도구 규칙
- 선생님 지시로 화면 캡처와 브라우저 화면 검증은 Playwright로만 하도록 `AGENTS.md`와 `yona-v2-wiki/CLAUDE.md`에 명시했다.

## [2026-10-22] ingest | 익명 접근 검사
- TDD: `AnonymousCheckTest` 6건과 `AnonymousCheckClosedSiteTest` 2건을 먼저 실패(RED, 컴파일)시킨 뒤 `@AnonymousCheck`와 인터셉터로 통과(GREEN)시켰다.
- 기록: [subsystems/access-control.md](subsystems/access-control.md)

## [2026-10-22] ingest | 홈 화면 (1단계)
- 선생님이 "의존 방향 순으로 진행, 결정이 필요하면 물어볼 것"이라고 하셨다. 순서: 1) 홈 소개와 틀, 2) AccessControl과 프로젝트·조직, 3) 이슈·게시판·마일스톤, 4) 알림과 로그인 사용자용 홈, 5) 코드 저장소와 풀 리퀘스트.
- TDD: `HomePageTest` 14건과 `NotificationEventQueryTest` 3건을 먼저 실패(RED, 컴파일)시킨 뒤 구현했다. 마지막 두 번의 실패는 테스트에 적은 영어 문구 추측(`Features`, `Unlimited Projects`)이 틀린 것이어서 메시지 파일의 실제 값으로 바로잡았다.
- 결과: `./gradlew test`가 H2, PostgreSQL, MariaDB 각각에서 116건 통과.
- 기록: [web/home-page.md](web/home-page.md)

## [2026-10-22] ingest | AccessControl (2단계 a)
- 선생님이 VCS 범위(Git 먼저, SVN은 마지막)와 비동기 처리(Spring 이벤트 + @Async/@Scheduled)를 정해 주셨다([architecture/technology-decisions.md](architecture/technology-decisions.md)).
- TDD: `AccessControlTest` 38건과 `AccessControlClosedSiteTest` 1건을 먼저 실패(RED, 컴파일)시킨 뒤 구현했다. 4건은 테스트가 v1.6에서도 오류가 나는 입력(존재하지 않는 이슈 번호, 전역 컨테이너)을 쓴 것이었다. v1.6 동작을 그대로 재현하도록 테스트를 바로잡고 결함으로 기록했다(R-08~R-10).
- 기록: [subsystems/access-control.md](subsystems/access-control.md)

## [2026-10-22] ingest | 오류 화면 (2단계 b의 기반)
- TDD: `ErrorPagesTest` 8건을 먼저 실패(RED, 컴파일)시킨 뒤 `ErrorViews`, `GlobalErrorHandler`, 템플릿 4개로 구현했다. 예외 처리기로 그린 화면에는 `@ControllerAdvice`의 `@ModelAttribute`가 적용되지 않아 공통 모델 생성을 `LayoutModelFactory`로 분리했다.
- 결과: `./gradlew test`가 H2, PostgreSQL, MariaDB 각각에서 163건 통과.
- 기록: [web/error-pages.md](web/error-pages.md)

## [2026-10-22] ingest | ProjectService (2단계 b-1)
- TDD: `ProjectServiceTest` 14건을 먼저 실패(RED, 컴파일)시킨 뒤 `ProjectService`와 저장소 쿼리로 통과(GREEN)시켰다.
- 기록: [domain/project-service.md](domain/project-service.md)

## [2026-10-22] lint | 로드맵 정리
- 지금까지의 진행과 남은 단계를 [roadmap.md](roadmap.md)에 정리했다. 앞 단계에서 일부러 비워 둔 연결 고리 목록도 포함한다.

## [2026-10-22] lint | 결정 기록 정비
- 선생님 지시로 기술 스택과 정책 결정을 추적할 수 있도록 [decisions.md](decisions.md)를 만들었다. 지금까지의 결정 14건(D-01~D-14), 정책 6건(P-01~P-06), 에이전트가 단독으로 정한 판단 11건(A-01~A-11)을 선택지와 권장 이유와 함께 정리했다.

## [2026-10-22] lint | v1.6 화면은 캡처하지 않는다
- 선생님 지시: v1.6 화면은 여러 문제로 캡처할 수 없으니 새 화면만 캡처한다. `AGENTS.md`, [decisions.md](decisions.md) P-04, [roadmap.md](roadmap.md), 메모리를 갱신했다.

## [2026-10-22] ingest | 프로젝트 레이아웃 (2단계 b-2)
- TDD: `ProjectLayoutTest` 29건과 `ProjectErrorPagesTest` 7건을 먼저 실패(RED, 컴파일)시킨 뒤 `ProjectViewContext`, `RepositoryUrls`, 템플릿 6개로 구현했다. 테스트에 적은 영어 문구 두 곳이 실제 메시지(`This Project`)와 달라 바로잡았다.
- v1.6 결함 1건(R-11, 단축키 Q)을 재현해 기록했다.
- 결과: `./gradlew test`가 H2, PostgreSQL, MariaDB 각각에서 213건 통과.
- 기록: [web/project-layout.md](web/project-layout.md)

## [2026-10-22] ingest | 프로젝트 검사 애너테이션 (2단계 b-3)
- TDD: `ProjectChecksTest` 26건을 먼저 실패(RED, 컴파일)시킨 뒤 애너테이션 7종, `ProjectCheckInterceptor`, `ProjectResourceLocator`로 구현했다. 실패 두 건은 구현 문제가 아니었다. 하나는 테스트가 일반 멤버의 프로젝트 수정을 허용된다고 잘못 가정한 것(v1.6 규칙은 매니저만)이었고, 다른 하나는 예외 처리기가 화면이 채운 `flashMessages`를 덮어쓴 구현 결함이어서 고쳤다.
- v1.6 위키와 코드가 달라 코드를 따른 곳 1건(A-13)을 [decisions.md](decisions.md)에 기록했다.
- 기록: [web/project-checks.md](web/project-checks.md)

## [2026-10-22] query | Git 처리 방식과 데이터 디렉터리
- 선생님께 두 가지를 여쭈어 둘 다 권장안으로 확정하셨다: D-15(JGit 7.x 프로세스 내 사용), D-16(`yona.data-dir` + `-Dyona.data`). 권장 이유는 [decisions.md](decisions.md)에 기록했다.

## [2026-10-22] ingest | Git 저장소 서비스 (2단계 b-4)
- TDD: `GitRepositoryServiceTest` 9건과 `DataDirectoryTest` 4건을 먼저 실패(RED, 컴파일)시킨 뒤 구현해 한 번에 통과시켰다. 결정 D-15, D-16에 따라 JGit 7.8.0을 도입했다.
- 기록: [subsystems/git-repository.md](subsystems/git-repository.md)

## [2026-10-22] ingest | 프로젝트 목록 (2단계 b-5a)
- TDD: `TemplateHelperTest` 11건, `ProjectListTest` 20건 등을 먼저 실패(RED, 컴파일)시킨 뒤 `TemplateHelper`, `ProjectListService`, 컨트롤러, 템플릿으로 구현했다. 비공개 표시 테스트는 v1.6의 `||` 조건 때문에 흐린 항목이 실행되지 않는다는 점을 확인하고 실제 동작에 맞게 바로잡았다.
- 모든 화면 테스트가 하나의 트랜잭션 안에서 도는 탓에 지연 로딩 실수를 놓칠 수 있음을 발견해, 커밋된 데이터를 그리는 `CommittedDataRenderTest`를 추가했다.
- 기록: [web/project-list.md](web/project-list.md)

## [2026-10-22] ingest | 프로젝트 생성 (2단계 b-5b)
- TDD: `ProjectCreateTest` 20건을 먼저 실패(RED, 컴파일)시킨 뒤 구현했다. 마지막 두 실패 중 하나는 `vcs` 없이 제출한 테스트 입력 오류(v1.6도 500)였고, 다른 하나는 템플릿이 null 소유자를 `null` 문자열로 출력한 구현 결함이어서 고쳤다.
- 구현 중 판단한 것 3건(A-15~A-17)을 [decisions.md](decisions.md)에 기록했다. v1.6 결함 R-13을 재현했다.
- 기록: [web/project-create.md](web/project-create.md)

## [2026-10-22] query | 마크다운 라이브러리 조사
- 선생님이 다른 추천 라이브러리를 조사해 달라고 하셔서 commonmark-java, flexmark, JetBrains markdown, GraalJS+marked.js를 비교했다. 선생님이 권장안 (a)를 확정하셨다: D-17.

## [2026-10-22] ingest | 마크다운 렌더러
- TDD: 기준 구현(`MarkedReference`)을 먼저 만들고 차이 테스트로 RED를 확인한 뒤 `MarkdownRenderer`를 구현했다. 처음 4건이 달랐고(제목 앵커 3, 작업 목록 1) v1.6이 커스터마이즈된 marked.js를 쓴다는 사실을 발견해 후처리로 맞췄다. 기록: [web/markdown.md](web/markdown.md)

## [2026-10-22] ingest | 프로젝트 홈 (2단계 b-5c-1)
- 선생님이 렌더 결과 캐시는 두라고 정정하셔서 `RenderedMarkdownCache`(A-18)를 추가했다.
- TDD: README 서비스 7건, 마일스톤 현황 8건, 방문 기록 5건, 링크 변환 9건, 홈 통합 31건을 먼저 쓰고 구현했다. 홈 테스트는 처음에 31건 전부 실패(RED)했고 구현 뒤 6건이 남았는데 5건은 테스트 기대값 오류(레이아웃이 제목을 `|:|`로 나눈다는 점을 놓침)였고 1건은 마크다운 응답에 문자셋이 없는 실제 결함이었다.
- v1.6 결함 R-14(README 상대 경로 변환)를 재현했다. 기록: [web/project-home.md](web/project-home.md)

## [2026-10-22] ingest | 마크다운 프로젝트 문맥 (2단계 b-5c-2)
- TDD: 링크 후처리 7건, 자동 링크 16건, 이슈 링크 변환 8건, 파이프라인과 캐시 7건을 먼저 쓰고 구현했다.
- v1.6의 캐시 동작(적중 시 이전 결과 반환 후 갱신, 일반 렌더링과 키 공유)과 자동 링크 결함을 재현하고 R-15, R-16으로 기록했다. 기록: [web/markdown.md](web/markdown.md)

## [2026-10-22] ingest | 첨부 파일 핵심 (2단계 b-5c-3a)
- 프로젝트 설정의 로고 업로드에 필요해 첨부 저장과 내려받기를 먼저 이식했다. TDD: 서비스 12건, 컨트롤러 13건을 먼저 쓰고 구현했다. 기록: [web/attachments.md](web/attachments.md)

## [2026-10-22] ingest | 프로젝트 설정 (2단계 b-5c-3b)
- TDD: `ProjectSettingTest` 34건을 먼저 쓰고(컴파일 오류 후 RED) 구현했다. 구현 중 알게 된 점: `th:with`에 `${}` 없이 쓰면 문자열 그대로 들어간다, 보안 필터가 감싼 요청은 `MultipartHttpServletRequest`로 형변환할 수 없어 `@RequestParam MultipartFile`을 쓴다.
- v1.6의 mass assignment는 재현하지 않고 A-24로 기록했다. 기록: [web/project-setting.md](web/project-setting.md)

## [2026-10-22] ingest | 구성원 관리와 프로젝트 삭제 (2단계 b-5c-3c, 3d)
- TDD: 구성원 28건, 삭제 서비스 5건, 삭제 화면 8건을 먼저 쓰고 구현했다. 삭제 서비스는 v1.6 외래 키 그래프에서 프로젝트로부터 닿는 37개 테이블을 모두 처리하는지 구조 테스트로 확인한다.
- 알림 이벤트는 Spring 이벤트로 발행만 한다(A-25). 기록: [web/project-members.md](web/project-members.md), [web/project-delete.md](web/project-delete.md)

## [2026-10-22] decision | A-24 확정
- 설정 저장의 mass assignment는 재현하지 않기로 선생님이 확정하셨다. 원칙: 화면을 쓰는 사용자에게 정상인 동작은 v1.6과 같게, 요청 조작으로만 가능한 보안 허점은 유지하지 않는다.

## [2026-10-22] ingest | 프로젝트 이전과 저장소 종류 변경 (2단계 b-5c-3e)
- TDD: 이전 20건, 저장소 종류 변경 7건을 먼저 쓰고 구현했다. 이전 이력 기록은 설정과 공유하려고 `Project`로 옮겼다. 수락할 때 처리한 요청 행 자신이 지워지는 v1.6 동작을 재현했다. 기록: [web/project-transfer.md](web/project-transfer.md)

## [2026-10-22] ingest | 조직과 가입 신청 (2단계 c)
- TDD: 로그인 ID 규칙 5건, 조직 생성 8건, 홈과 목록 20건, 설정 13건, 구성원 삭제 탈퇴 27건, 가입 신청 9건을 먼저 쓰고 구현했다.
- v1.6 결함 R-19(탈퇴 조건이 거꾸로, 대소문자만 바꾸는 이름 변경 거부)를 재현했다. 요청 조작으로만 가능한 입력은 받지 않았다(A-29). 기록: [web/organization.md](web/organization.md)

## [2026-10-22] ingest | 가입과 비밀번호 재설정 (2단계 d-1, d-2)
- TDD: 가입 17건과 설정 변형 5건, 비밀번호 재설정 12건을 먼저 쓰고 구현했다. 메일은 이벤트로 발행만 한다(A-30).
- 구현 중 발견: `POST /{user}` 매핑이 생기며 `/favicon.ico` 자원 처리기가 405로 막혀 컨트롤러로 바꿨다. 기록: [web/signup-and-password.md](web/signup-and-password.md)

## [2026-10-22] ingest | 계정 설정과 첨부 올리기 (2단계 d-3)
- TDD: 계정 설정 23건, 이메일 14건, 첨부 올리기 16건을 먼저 쓰고 구현했다. 알림 탭은 알림 서브시스템에서 만든다.
- v1.6 결함 R-20(임시 첨부 정리 조건), R-21(아바타 크기)를 재현했다. 기록: [web/account.md](web/account.md)

## [2026-10-22] ingest | 사용자 검색 API (2단계 d-4a)
- TDD: 6건. 구성원 화면의 자동 완성 주소가 `/users`가 아니라 `/-_-api/v1/users`여야 해서 두 템플릿을 고쳤다. 기본 로그인 페이지 지정은 홈 컨트롤러에 이미 있어 중복 매핑을 제거했다.
- 사용자 페이지는 이슈와 풀 리퀘스트 목록에 의존하므로 해당 단계 뒤로 미룬다(로드맵 2d-4b).

## [2026-10-22] ingest | 이슈 라벨과 분류 (3단계 a)
- TDD: `IssueLabelTest` 31건. 관리 화면, 라벨 JSON, PJAX 목록, 만들기, 수정, 삭제, 분류 CRUD, 복사, 색 스타일 시트와 ETag.
- v1.6 결함 R-22(3자리 색)를 재현했고 A-33(게시글 연결 정리), A-34(타 프로젝트 분류 거부)를 기록했다.

## [2026-10-22] ingest | 공용 편집기 부품과 마일스톤 (3단계 b)
- TDD: `MentionListTest` 13건, `TextBodyLimitFilterTest` 3건, `MilestoneTest` 30건. 편집기, 업로더, 마크다운 도움말 조각과 `AttachmentListing`, `PostAttachments`를 옮겼다.
- v1.6 결함 R-23(멀티파트가 아니면 임시 첨부가 옮겨지지 않음)을 재현했고 A-35(멘션 후보 읽기 권한), A-36(폼 본문 한도 설정), A-37(정렬 항목 제한)을 기록했다.
- 마일스톤 보기 화면의 이슈 탭은 이슈 화면(3c)을 옮길 때 채운다.

## [2026-10-23] ingest | 이슈 목록과 검색 (3단계 c-1)
- TDD: `IssueSearchServiceTest` 18건(세 DB), `IssueListTest` 20건, `IssueExcelTest` 3건, 마일스톤 보기의 이슈 영역 2건. 제목 머리말 도우미(`TemplateHelper.headerWordsHtml` 등)와 `UserDisplay.pureName`을 추가했다.
- A-38(머리말 이스케이프), A-39(jxl), A-40(정렬 기준 제한), A-41(잘못된 조건은 400)을 기록했다.

## [2026-10-23] ingest | 이슈 등록 (3단계 c-2a)
- TDD: `IssueSearchServiceTest` 18건 외에 `TitleHeadServiceTest` 4건, `MentionServiceTest` 6건, `IssueEventServiceTest` 6건, `IssueServiceTest` 9건, `IssueCreateTest` 21건, `IssueFormApiTest` 8건.
- MariaDB에서 이슈 댓글을 id로 읽을 때 조인 표가 61개를 넘는 문제가 드러나 `hibernate.max_fetch_depth: 2`를 적용했다(A-43). A-42를 기록했다.

## [2026-10-23] ingest | 이슈 보기, 다음 상태, 삭제 (3단계 c-2b)
- TDD: `IssueViewTest` 38건, `IssueActionsTest` 8건, `IssueServiceTest`에 상태 전환과 삭제 6건. 공용 댓글 템플릿 조각(`common/comment-*`, `child-comments`, `partial-history`, `attachment-file`)과 이벤트 HTML 생성기를 옮겼다.
- Thymeleaf에서 `th:replace`가 `th:if`보다 먼저 처리되는 문제를 발견해 3c-1의 목록 템플릿까지 포함해 17곳을 중첩 블록으로 고쳤다.
- R-24(삭제해도 멘션 기록 유지), R-25(추천자 대화상자에서 현재 사용자 제외)를 재현했다.

## [2026-10-23] ingest | 이슈 수정 (3단계 c-2c)
- TDD: `IssueEditTest` 17건, `IssueServiceTest`에 수정 12건. v1.6의 `diff_match_patch`를 그대로 가져와 변경 이력을 만든다(A-44). A-45, A-46을 기록했다.

## [2026-10-23] ingest | 이슈 댓글과 추천 (3단계 c-3a)
- TDD: `IssueCommentTest` 22건. R-26(댓글 삭제 시 멘션 기록 유지)을 재현했다.

## [2026-10-23] ingest | 이슈 일괄 변경 (3단계 c-3b)
- TDD: `IssueMassUpdateTest` 10건. 세 DB 1020건 통과.

## [2026-10-23] ingest | 구독과 이슈 즐겨찾기 (3단계 c-3c-1)
- TDD: `WatchAndFavoriteTest` 8건.

## [2026-10-23] ingest | 이슈 화면 JSON API (3단계 c-3c-2)
- TDD: `IssueApiTest` 22건. `ApiUserNodes` 분리(A-48), `IssueJson`. 세 DB 1050건 통과.

## [2026-10-23] ingest | 게시판과 온라인 커밋 (3단계 d)
- TDD: BoardListTest 14, BoardViewTest 15, BoardWriteTest 31, BoardCommentTest 17, OrganizationBoardTest 10, OnlineCommitTest 8, LineEndingTest 5. 세 DB 1150건 통과.
- R-27(줄바꿈 변환), R-28(정렬 링크 라벨), R-29(라벨 변경 시 머리말 개수), A-49~A-52. A-50은 선생님 확인 대기.

## [2026-10-23] ingest | 사용자 메뉴, 수신자 미리 보기, 화면 검증 (2d-5, 3단계 마무리)
- Playwright 화면 검증으로 이슈, 게시판, 마일스톤, 라벨 화면 11곳을 캡처하고 상호작용을 점검했다. 타임리프 JS 인라인 뒤 `+`가 지워지는 오류를 고치고 `currentUser.pureName`을 도입했다.
- TDD: `UserMenuTest` 16, `FavoriteApiTest` 5, `NotificationReceiversTest` 7, `IssueApiTest` +3. 세 DB 1183건 통과.
- R-30, R-31, A-53~A-55.

## [2026-10-23] ingest | 번역 API, 알림 비동기 결정 (D-18)
- 선생님이 A-50을 위키에 기록하라고 하셨고 외부 REST API 작업을 빼먹지 말라고 하셨다. 알림 메일은 v1.6처럼 비동기 스케줄러로 보낸다(D-18).

## [2026-10-23] ingest | 알림 이벤트 생성 (4단계 a)
- TDD: NotificationEventsTest 11, NotificationListenerTest 11, NotificationMemberRequestTest 4. A-56, A-57. 외부 REST API 작업은 4단계 뒤로 미루고 이슈 외부 API 테스트와 서비스는 보관했다.

## [2026-10-23] ingest | 알림 메일 발송, 홈 알림 목록, 프로젝트 구독과 알림 설정 (4단계 b~d)
- TDD: MailDiffTest 6, NotificationMessagesTest 9, NotificationMergerTest 4, MailRecipientsTest 5, MailHtmlTest 6, NotificationMailSenderTest 8, NotificationMailSchedulerTest 4, SystemMailsTest 5, NotificationCleanerTest 2, NotificationListTest 8, ProjectWatchTest 10. A-58~A-61, R-32~R-35.
- 프로젝트 구독(watch/unwatch/toggle)과 구독자 목록이 v2에 없던 것을 이 단계에서 채웠다.

## [2026-10-23] ingest | 외부 이슈 REST API (3e)
- TDD: ExternalIssueApiTest 16. A-63, A-64. EventType.descr를 descrKey로 바로잡았다(v1.6 getDescr는 번역 문구).

## [2026-10-23] ingest | 외부 프로젝트, 게시판 REST API (3e 마무리)
- TDD: ExternalProjectApiTest 12, ExternalBoardApiTest 4. A-65, R-36, R-37. 3e 완료. 마이그레이션 화면(MigrationApp)은 별도 항목으로 남았다.

## [2026-10-23] ingest | Git smart-HTTP 서비스 (5단계 5a-1)
- TDD: GitHttpTest 10(실제 JGit 클라이언트). A-66. 5단계를 5a~5f로 나눴다.

## [2026-10-23] ingest | 코드 브라우저 (5단계 5b-1)
- TDD: CodeBrowserServiceTest 11, CodeBrowserWebTest 14. A-67~A-70, R-38, R-39. jgit.archive 의존성 추가, MediaTypes와 UrlPaths 공용화.

## [2026-10-23] ingest | 브랜치 목록, 기본 브랜치, 삭제 (5단계 5b-2)
- TDD: BranchesTest 7.

## [2026-10-23] ingest | 커밋 이력 (5단계 5b-3)
- TDD: CommitHistoryTest 6. A-71, R-40. 커밋 보기와 비교는 diff 엔진과 함께 5c-0으로 옮겼다.

## [2026-10-23] ingest | diff 엔진 (5단계 5c-0a)
- TDD: DiffServiceTest 9.

## [2026-10-23] ingest | 커밋 보기와 비교 (5단계 5c-0b)
- TDD: DiffHtmlRendererTest 6, CommitViewTest 6. A-72, R-41. 스레드 표시는 읽기 전용이고 등록과 상태 변경은 5d에서 한다.

## [2026-10-23] ingest | 포크 (5단계 5c-1)
- TDD: ForkTest 12. A-73.

## [2026-10-23] ingest | 풀 리퀘스트 목록 (5단계 5c-2)
- TDD: PullRequestListTest 12. A-74.

## [2026-10-23] ingest | 풀 리퀘스트 만들기 (5단계 5c-3)
- TDD: PullRequestMergerTest 8, PullRequestCreateTest 14. A-75, R-42. `UserLookup`으로 커밋 작성자 조회를 v1.6 규칙(대표, 보조, 대소문자 무시)으로 바로잡았다.

## [2026-10-23] ingest | 풀 리퀘스트 보기와 동작 (5단계 5c-4, 5c-5)
- TDD: PullRequestViewTest 13, PullRequestActionTest 10. A-76~A-78, R-43. 풀 리퀘스트 댓글(5c-6)은 5d로 옮겼다.

## [2026-10-23] ingest | 코드 리뷰 댓글과 푸시 뒤 일 (5단계 5d)
- TDD: ReviewCommentTest 9, PostReceiveJobsTest 4. A-79, A-80, R-44. 실행기 이름을 `BackgroundJobRunner`, 설정 키를 `yona.background-async`로 일반화했다.

## [2026-10-23] ingest | 웹훅 (5단계 5e)
- TDD: WebhookSettingsTest 6, WebhookDispatchTest 7. A-81, A-82, R-45.

## [2026-10-23] ingest | 저장소 가져오기 (5단계 5f)
- TDD: ImportTest 7. A-83, R-46. 5단계 완료.

## [2026-10-23] lint | 5단계 화면 검증(Playwright)
- H2 인메모리 서버를 띄우고 로그인, 프로젝트 만들기, 실제 `git push`(HTTP), 코드 보기와 이력과 브랜치, 커밋 보기와 댓글, 비교, 포크, 풀 리퀘스트 만들기와 보기와 변경과 받아들이기, 웹훅 등록, 가져오기 폼을 새 v2 화면으로 확인했다.
- 발견해 고친 결함: 데이터 디렉터리를 지정하지 않으면 저장소가 `/repo/git`(파일 시스템 루트)에 만들어짐(`File(\"\")`를 부모로 쓴 탓, `.`로 수정), 저장소가 없는 프로젝트를 복제하려 하면 잘린 응답이 나가던 문제(404로 수정). 스크립트 오류는 R-47(v1.6 그대로).

## [2026-10-23] lint | 스키마 대조에 기본값, 자동 증가, ON UPDATE 추가
- `V16SchemaTest`에 세 항목을 추가해 세 DB에서 비교했다. 기본값 24개가 비어 있었고 외래 키 4개의 `ON UPDATE CASCADE`가 빠져 있어 엔티티를 고쳤다(A-85). 자동 증가 51개는 처음부터 일치했다.

## [2026-10-25] ingest | 사용자 페이지와 내 파일 (2단계 2d-4b)
- TDD: UserPageTest 17, UserFilesTest 8, UserLeaveTest 3, TemplateHelperTest 3 추가. `/user/issues`(내 이슈)가 로드맵에서 빠져 있음을 발견해 2d-4c로 추가했다. A-86, R-48.
- 알림 메일의 리소스 주소 변환(`resourceUrl`)을 `ResourceUrls`로 꺼내 내 파일의 위치 열과 함께 쓴다.
- Playwright로 새 화면 3곳을 확인했다.

## [2026-10-25] ingest | 내 이슈 (2단계 2d-4c)
- TDD: MyIssuesTest 20. `IssueSearchService`에 프로젝트를 가리지 않는 검색(`searchAll`, `countAll`, `countMentionedOpenIssues`)을 더했다. R-49.

## [2026-10-25] ingest | 검색 (6단계 6a)
- TDD: SearchTest 28, SearchSnippetsTest 7. `SearchService`(JPQL)와 `SearchRowAssembler`, 범위별 결과 화면 세 가지. A-87, R-50.

## [2026-10-25] ingest | 도움말, 통계, UI 견본 (6단계 6b)
- TDD: HelpAndStatisticsTest 6. A-88, R-51.

## [2026-10-25] ingest | 사이트 관리: 틀과 사용자 관리 (6단계 6c-1)
- TDD: SiteUserManagementTest 21, TemplateHelperTest 3 추가. `@SiteManagerOnly`, `SiteUserService`, `socialDate`. A-89, R-52. 사용자 페이지의 BLOCKED 배지가 삭제된 사용자에게도 붙도록 고쳤다(v1.6 `isLocked`).

## [2026-10-25] ingest | 사이트 관리: 프로젝트, 게시글, 이슈 목록 (6단계 6c-2)
- TDD: SiteContentListsTest 12. `SiteContentService`, `SiteContentController`. R-53.

## [2026-10-25] ingest | 사이트 관리: 메일 쓰기와 대량 메일 (6단계 6c-3)
- TDD: SiteMailTest 13. `SiteMailService`, `SiteMailController`. A-90, R-54.

## [2026-10-25] ingest | 사이트 관리: 업데이트 확인과 진단 (6단계 6c-4)
- TDD: SemverTest 5, UpdateCheckServiceTest 8, DiagnosticServiceTest 3, SiteUpdateAndDiagnosticTest 10. `build.gradle.kts`에 `buildInfo()` 추가. A-91, R-55. 이슈 목록 작성자 이름을 v1.6처럼 표시 이름으로 고쳤다.

## [2026-10-25] ingest | 데이터 내보내기와 가져오기 (6단계 6d)
- TDD: DataTablesTest 4, DataExchangeTest 13, SiteDataTest 13. `DataTables`(47개 테이블 명세), `DataService`, `SiteDataController`. A-92, R-56. H2, PostgreSQL, MariaDB에서 모두 확인.

## [2026-10-25] ingest | 최초 기동 화면 (6단계 6e)
- TDD: SiteSecretTest 11. `SiteSecret`, `SiteSecretInterceptor`, `FakeController`, 템플릿 `welcome/secret`, `welcome/restart`. D-22(선생님: B안), A-93, R-57. 새 서버로 기본 설정 기동, 입력, 재시작, 새 비밀번호 로그인까지 확인.


## [2026-10-25] ingest | 이전(Migration) 화면 (6단계 6f)
- TDD: MigrationExportTest 14, MigrationPageTest 5. `MigrationService`, `MigrationController`, `GithubTokenClient`, 템플릿 `migration/home`. D-23(접근 기준), A-94, R-58.

## [2026-10-25] ingest | 소셜 로그인 (7단계 7a)
- TDD: SocialAccountServiceTest 16, SocialAccountPolicyTest 3, SocialProviderTest 7, SocialLoginTest 26. `SocialAccountService`, `OAuth2SocialProvider`, `SocialProviders`, `SocialSession`, `SocialLoginController`, 템플릿 `restricted`. D-24, A-95, R-59.

## [2026-10-25] ingest | LDAP 인증, 소셜 전용 모드 (7단계 7b)
- TDD: JndiLdapDirectoryTest 8, LdapAuthServiceTest 11, LdapEmailLoginTest 4, LdapLoginTest 3, SocialLoginOnlyTest 2. `JndiLdapDirectory`, `LdapAuthService`, `LocalAuthenticator`(LDAP 분기, `authenticateBasic`), `LoginController`. D-24, A-96, R-60.

## [2026-10-25] ingest | 이메일 수신 (7단계 7c)
- TDD: MailParsingTest 14, MailResourceCreatorTest 11, MailHandlerTest 20, MailHandlerMultiProjectTest 1, MailboxServiceTest 13. `EmailAddressWithDetail`, `MessageIds`, `MailContent`, `MailResourceCreator`, `MailHandler`, `MailboxService`, `MailboxStarter`, `MailboxDiagnostic`, `NotificationExclusions`, `PropertyService`. D-25, A-97, R-61, T-4.

## [2026-10-25] ingest | Subversion (8단계 8a~8d)
- TDD: SvnRepositoriesTest 11, SvnRepositoryServiceTest 6, SvnCodeBrowserTest 10, SvnCodeBrowserWebTest 9, SvnReadmeTest 5, SvnHistoryWebTest 6, SvnCommitViewWebTest 15, SvnDavTest 8(실제 SVNKit HTTP 클라이언트). `SvnRepositories`, `SvnCodeBrowser`, `CommitCommentService`, `JavaxServletBridge`, `SvnDavService`, `SvnDavFilter`. D-13, D-26, A-98, R-62.

## [2026-10-25] ingest | 동등성 점검 9a: 라우트 대조와 라벨 JSON API
- `RouteParityTest`로 v1.6 `conf/routes`와 v2 요청 매핑을 대조해 누락 17건을 찾았다(리뷰 목록, 조직 이슈와 PR 목록, 라벨 API 5건, 코드 메타데이터 AJAX 2건, 별칭 4건). 선생님 지시로 누락 항목은 위키에 v1.6 동작을 먼저 적고 구현한다.
- 라벨 API 5건을 먼저 이식했다: `LabelApiController`, `LabelService`, `LabelApiTest` 20건, [web/label-api.md](web/label-api.md). A-99, R-63.
- 조직 이슈 목록과 풀 리퀘스트 목록 3건을 이식했다(위키를 먼저 쓰고 테스트 22건을 먼저 쓴 뒤 구현). `OrganizationListController`, `OrganizationListAssembler`, `IssueSearchService.searchIn/countIn`, `PullRequestSearchCondition.organizationProjectIds`. [web/organization-lists.md](web/organization-lists.md). A-100, R-64.
- 리뷰 목록과 엑셀을 이식했다(위키 먼저, 테스트 15건 먼저). `ReviewListController`, `ReviewSearchService`, `ReviewExcelExporter`, 템플릿 `reviewthread/list`. [web/review-list.md](web/review-list.md). A-101, R-65.
- 코드 메타데이터 AJAX 두 경로는 `{*path}` 패턴이 끝 슬래시 형태를 이미 처리하고 있어 대조 규칙의 오탐으로 판명했다(테스트 추가). 홈 화면 별칭 3건을 이식했다([web/home-page.md](web/home-page.md)).
- `/_init`은 선생님이 v1.6 그대로 재현하라고 결정하셨다(D-27, R-66). `RepositoryInitController`, `RepositoryInitTest` 5건, [web/repository-init.md](web/repository-init.md). 라우트 대조(9a) 완료.

## [2026-10-25] lint | 동등성 점검 9b: 메시지 키 대조
- `MessageParityTest` 2건. 5개 언어 번들 키가 v1.6과 같고 템플릿이 참조하는 키가 모두 있다. 이슈 엑셀의 `common.comment.created`는 v1.6 번들에도 없어 머리글에 키 이름이 나온다(R-67).

## [2026-10-25] ingest | 프로젝트 홈의 이력, 대시보드 탭 (동등성 점검 9d에서 발견)
- 템플릿 대응 점검에서 `partial_history`, `partial_dashboard*`가 v2에 없음을 발견했다. 프로젝트 홈의 탭 링크는 있었지만 내용이 비어 있었다(같은 라우트에서 `tabId`로 갈리는 동작이라 9a 라우트 대조로는 드러나지 않는다).
- 위키([web/project-home.md](web/project-home.md))에 v1.6 동작을 먼저 적고 `ProjectHomeTabsTest` 16건을 먼저 쓴 뒤 구현했다. `ProjectHistoryService`, `ProjectDashboardService`, `ProjectHomeTabsAssembler`, 템플릿 `project/partial-history`, `partial-dashboard`. A-102, R-68.
- 컴파일된 v1.6 역방향 라우터(`legacy-yona/target/.../routes_reverseRouting.scala`)로 `issues(…, "open")`가 `?state=open`을 만든다는 것을 확인해, 이전에 "열리지 않는 주소"로 적은 R-49(4)를 바로잡고 내 이슈, 사용자 페이지, 조직 목록의 라벨 링크를 고쳤다.

## [2026-10-25] lint | 동등성 점검 9c~9e
- 9c: `V16SchemaTest`가 이미 스키마를 대조하고 있어 새 작업이 없다.
- 9d: v1.6 템플릿의 CSS 클래스와 id를 v2와 대조해 조직용 403 화면(`error/forbidden-organization`, `OrganizationSettingTest`, `OrganizationMemberTest`)과 로그인 화면의 이메일 인증 안내(`LoginEmailVerificationHelpTest`)를 이식했다. `public` 723개 파일과 LESS 20개는 v1.6과 같다. 호출이 없는 v1.6 템플릿 11개는 이식하지 않는다.
- 9e: 요청 매개변수와 액션 이름을 대조했고, 라우트 대조에 가려졌던 포괄 라우트(끝 슬래시 제거 이동)를 `GlobalErrorHandler`에 구현했다(`TrailingSlashRedirectTest` 6건, A-103).

## [2026-10-25] verify | 새 화면의 브라우저 조작 점검
- 선생님 지적: 지금까지는 목록 표시 위주로 검증했다. 서버 요청과 응답 계약은 상태 코드별로 여러 건 검증되고 있음을 라우트 대조로 확인했다. 비어 있던 곳은 화면의 자바스크립트 조작이었다.
- Playwright로 실제 조작을 확인했다(실제 git push 데이터 사용): 조직 이슈 목록(쪽 이동, 열림/닫힘 탭, 정렬, 검색어, 빠른 검색, 프로젝트 선택기, 2단 보기 저장/유지/패널), 라벨 편집기(추가, 새 범주 확인창, 중복 방지, 이름 수정, 범주 수정, 삭제 확인, 새로고침 후 유지, 이슈 폼 노출, labels.css), 리뷰 목록(탭, 검색, 빠른 검색, 정렬, 엑셀), 프로젝트 홈 이력/대시보드 탭, 조직 풀 리퀘스트 목록(검색, 닫힘 탭). 모두 정상이다.
- 발견: v1.6에서 물려받은 스크립트 오류 1건을 R-69로 기록했다.
- 이어서 이슈(댓글 수정·삭제, 추천, 체크리스트, 담당자, 마일스톤, 우선순위, 폼 작성·삭제, 독점 라벨), 마일스톤(수명 주기), 게시판(작성, 댓글, 체크리스트, 수정, 삭제), 풀 리퀘스트(수정, 닫기, 다시 열기, 병합 후 저장소 확인, 브랜치 삭제·복구)를 브라우저로 확인했다.
- 결함 1건: 변경 화면에서 줄에 단 리뷰 댓글이 모두 "어긋남"(outdated)으로 분류되고 줄 사이에 나오지 않았다. 폼이 본문에도 담아 보내는 `commitId`를 컨트롤러가 읽었기 때문이다. v1.6은 쿼리 문자열만 읽는다. 테스트가 `isOutdated` 경로를 전혀 다루지 않아 놓쳤다. 테스트 2건을 추가하고 고쳤다. v1.6 스크립트 오류 2건은 R-70, R-71로 기록했다.
- 남은 화면까지 브라우저로 확인했다(모두 정상): 풀 리퀘스트 변경 화면의 줄 댓글, 답글, 스레드 닫기, 병합 후 저장소 확인, 브랜치 삭제와 복구, 충돌 있는 풀 리퀘스트(확인창, 병합 버튼 비활성), 포크(비동기 대기 화면 후 자동 이동), 프로젝트 설정(개요, 메뉴 끄기, 비공개), 멤버 추가·역할·삭제, 프로젝트 이전 요청과 삭제, 조직 설정과 멤버 관리, 사이트 관리(사용자 게스트·잠금·관리자 승격·비밀번호 초기화·삭제, 프로젝트 삭제, 글·이슈 목록, 데이터 내보내기), 사용자 설정(프로필, 이메일, 비밀번호 오류, 토큰 재생성, 알림 스위치), 가입·로그아웃·로그인 실패, 이슈 일괄 수정(상태, 담당자, 전체 선택), 하위 이슈 진행률, 댓글 추천, 이슈 공유, 감시 토글, 첨부 올리기와 내려받기, 코드 탭(폴더, 파일, README, raw, zip, 이력, 커밋, 브랜치), 프로젝트 생성 폼, 사용자 홈 탭.
- 확인하면서 얻은 v1.6 동작(기대와 달랐던 것): 존재하지 않는 프로젝트는 모든 경로에서 403이다(`error.forbidden.or.notfound`). 풀 리퀘스트 개요에는 댓글 입력창이 없고 줄 댓글은 변경 화면에서만 단다. 충돌이 있는 풀 리퀘스트는 확인창을 거쳐 보낼 수 있으나 병합 버튼은 비활성이다. 새 범주를 만들 때는 복수/단일 선택 확인창이 먼저 뜬다. 마일스톤 상태 값은 `OPEN`, `CLOSED` 대문자이다.
- 관찰(분류하지 않음): 조직 멤버 역할을 한 번 바꿀 때 `member/:id/edit` 요청이 두 번 나갔다. 스크립트가 v1.6과 같고 바인딩 수도 프로젝트 화면과 같아 앱 코드 문제로 보지 않는다.

## [2026-10-25] verify | 메일, 나머지 화면, 사이트 크롤
- mailpit(`docker run axllent/mailpit`, SMTP 21025, 웹 28025)을 띄워 메일을 확인했다: 비밀번호 재설정(메일의 링크로 새 비밀번호를 정하고 로그인), 이메일 검증과 대표 이메일 지정, 사이트 메일, 알림 메일(새 이슈, 댓글, 새 글. 지연 180초 뒤 발송되며 받는 사람은 숨은참조). 사이트 메일 화면의 "Mailer has not been configured" 경고는 v1.6과 같이 host, user, password 셋이 모두 있어야 사라진다.
- 추가로 확인한 화면(모두 정상): 프로젝트 가입 요청과 수락, 탈퇴, 풀 리퀘스트 승인과 취소(승인 수에 따른 병합 버튼), 브랜치 목록·기본 지정·삭제, 웹훅(push 포함 여부, 이슈 이벤트, 헤더), 프로젝트 가져오기(git URL), 마크다운 미리보기, 멘션 자동완성, 개요 인라인 수정, 즐겨찾기 별, 통계(v1.6도 "Under Construction"), 비교 화면, 내 파일, 직접 이슈 만들기.
- 결함 1건(수정): 프로젝트가 있는 조직의 홈이 `LazyInitializationException`(`Project.labels`)으로 열리지 않았다. 템플릿이 트랜잭션 밖에서 지연 로딩 연관을 읽었기 때문이다. `CommittedDataRenderTest`에 조직 홈, 이슈, 풀 리퀘스트, 게시판 목록 테스트를 추가해 재현하고 `OrganizationService.labelsOf`로 고쳤다.
- 같은 유형이 더 없는지 풍부한 데이터(조직, 라벨, 마일스톤, 이슈, 게시글, 풀 리퀘스트, 리뷰)를 만들어 관리자, 프로젝트 멤버, 비로그인으로 링크를 따라 510페이지를 크롤했다. 500과 서버 예외는 없었다.
- v1.6과 같아서 결함이 아닌 것: 가입 수락 알림(`MEMBER_ENROLL_ACCEPT`)의 "알 수 없는 알림 이벤트" 경고는 v1.6 `getMessage`의 기본 분기와 같다. POST 전용 주소를 GET으로 열면 포괄 라우트 때문에 404이다.
- 브라우저로 확인하지 못한 것: 소셜 로그인(외부 IdP 필요), LDAP 인증, IMAP 메일 수신(mailpit은 SMTP만 받는다). 이 셋은 테스트로만 검증된다.

## [2026-10-25] verify | LDAP, IMAP (컨테이너)
- OpenLDAP(`osixia/openldap:1.5.0`, 포트 10389)와 GreenMail(`greenmail/standalone`, SMTP 3025, IMAP 3143)을 띄워 확인했다. 컨테이너는 `docker run`으로 띄웠다(이 환경에는 `docker compose`가 없다).
- LDAP: 바인드 주체는 `<userNameProperty>=<입력한 이름>,<postfix>`이고 검색은 `<loginProperty>=<입력한 이름>`이라 DN의 이름과 로그인 속성 값이 같아야 한다(예: `cn=hong`, `uid=hong`). 사용자 생성(이름, 이메일), 틀린 비밀번호 거부, LDAP를 켜면 로컬 관리자도 `fallbackToLocalLogin` 없이는 로그인할 수 없음을 확인했다. 이메일을 입력하면 이메일 자체를 바인드 주체로 쓰므로(AD용) OpenLDAP에서는 거부된다(v1.6과 같다). OpenLDAP 기본 접근 규칙은 일반 사용자가 검색 기준 항목을 읽지 못하게 해서 `No Such Object`가 되므로 사용자 읽기 권한이 필요하다.
- IMAP: 새 메일로 이슈 만들기, `In-Reply-To`로 댓글, 주소 세부(`소유자/프로젝트/종류/번호`, 종류는 `issue_post` 같은 `ResourceType.resource` 값)로 댓글, `help` 회신, 모르는 보낸 사람 무시, 없는 프로젝트 오류 회신, HTML 본문과 `cid:` 인라인 이미지(`/files/번호`)와 첨부 저장을 확인했다. 오류 회신의 "Hello, null"은 보낸 사람 표시 이름이 없을 때 v1.6도 같다.
- 결함 1건(수정): 알림 메일에 `Reply-To`가 없었다. v1.6은 수신 주소가 있으면 `수신주소+소유자/프로젝트/종류/번호@도메인`을 `Reply-To`로 달아 메일의 회신이 곧 댓글이 되고, 본문 안내도 회신 문구(`notification.replyOrLinkToViewHtml`)가 된다. v2는 KDoc에 "7단계에서 더한다"고만 적고 더하지 않아 알림 메일에 답장해도 `To`에 세부가 없어 댓글이 되지 않았다. `MailboxAddress`(수신 주소와 `Reply-To` 계산, `MailHandler`와 공용)와 테스트 8건을 더했다.
- `fallbackToLocalLogin`: LDAP가 켜져 있고 서버가 올라와 있으면 LDAP 사용자는 LDAP로, 로컬 관리자는 로컬 비밀번호로 로그인되고 틀린 비밀번호는 거부된다. LDAP 서버를 내려도 로컬 관리자가 로그인된다. LDAP 로그인에 성공하면 로컬 사용자의 비밀번호를 같은 값으로 맞추므로(v1.6 `authenticateWithLdap`) LDAP가 내려가도 마지막으로 쓴 LDAP 비밀번호로 로그인된다.
- 소셜 로그인: 지원 제공자는 GitHub와 Google 두 가지이다(`yona.social.login-support`). 가짜 OAuth 서버(인증, 토큰, 사용자 정보 주소를 설정으로 바꿔)로 인증 화면 이동, 코드를 토큰으로 교환(`Authorization: Bearer`로 사용자 정보 읽기), 가입(로그인 ID는 이메일 앞부분), 재로그인에 사용자 중복 없음, 로그아웃, 거절 안내를 확인했다. 이메일이 없는 계정은 `/logout`을 거쳐 홈에서 안내 알림(`app.warn.cannot.access.email.information`)을 보인다.

## [2026-10-25] verify | 남은 화면 2차 점검
- 이슈 수정 폼(제목, 본문, 마일스톤, 담당자, 라벨, 마감일), 다른 프로젝트로 이동(주소가 대상 프로젝트로 이동), 초안 저장, 아바타(업로드 후 자르기 대화상자에서 저장), 프로젝트 로고, 첨부 업로드·다운로드·삭제와 내 파일 목록, 알림 목록(항목 클릭 시 해당 댓글로 이동, `More`는 `/notification?from=&limit=`), 도움말 링크(`/info`는 v1.6에도 있는 죽은 링크), 감시자 목록, 비교 화면, 데이터 내보내기 후 가져오기 왕복(프로젝트 수와 관리자 로그인 유지), 단체 메일(v1.6은 주소 목록만 받아 `mailto:`로 메일 프로그램을 연다), 조직 삭제, 커밋별 변경 화면, 보낸 요청 목록, 저장소 종류 변경 화면, 최근 푸시한 브랜치 안내(포크 화면에서 보이고 닫으면 기록이 지워진다. 원본 화면에서는 원본에 풀 리퀘스트를 만들 권한이 있는 사용자에게만 보인다)를 확인했다. 모두 정상이다.
- 네 가지 언어와 영어로 37개 화면을 훑어 번역되지 않은 키를 찾았다. 노출된 키는 `notification.type.issue.sharer.changed`(v1.6 번들에 영어, 일본어, 우즈베크어 값이 없다)와 설정 이름(`spring.mail.username` 등, 의도된 표시)뿐이다.
- 결함 1건(v1.6과 같아 재현, 기록): 러시아어 `project.you.are.watching`의 `{-}` 때문에 러시아어로 보면 프로젝트 화면마다 500이 난다(R-72). 고칠지 선생님 결정을 기다린다.
- 조직 구성원이 탈퇴 버튼을 볼 수 없는 것은 R-19(관리자가 한 명뿐이면 일반 구성원은 탈퇴 불가)로 이미 기록된 v1.6 동작이다.

## [2026-10-25] verify | 기존 v1.6 DB 이전과 이전 화면
- v1.6 evolutions로 만든 MariaDB(컨테이너 `yona-v16db`, 포트 35500)에 v2를 붙여 읽기, 쓰기, 디스크(저장소, 첨부), 이전 화면을 확인했다. 요약은 [architecture/differences-from-v16.md](architecture/differences-from-v16.md)의 "기존 v1.6 설치 위에서 쓰기"에 있다.
- 새로 기록한 것: A-104(중복 인덱스 2개, `webhook_type` 폭), R-58(7)(첨부 링크 `//files/번호`). 새 테스트: `EnumOrdinalParityTest`.
- 결정 대기: R-58(1)(토큰 교환이 폼만 해석)을 고치면 이전 화면이 실제 GitHub에서 동작한다. v1.6은 같은 요청 헤더로 JSON 응답을 받아 이 화면이 동작하지 않았을 가능성이 크다.


## [2026-10-26] fix | v1.6 불일치 점검 결과 1차 반영
- P-07(선생님): 외부 API 작성자 대체를 익명 사용자로, 권한 확인 순서는 v2 유지(R-73), 댓글 상태 전환은 부모를 열지 않도록 v1.6에 맞췄다. 테스트 추가: `ExternalIssueApiTest`, `IssueCommentTest`.

## [2026-10-26] fix | 화면에서 닿는 v1.6 불일치 반영 (P-08)
- 반영: 재설정 메일 실패 안내(U-24), 멘션 후보 순서(P-13, P-14), attachLabel category(P-27, R-63 정정), newWebhook 오류 화면(P-30), massUpdate 삭제 알림(I-09), referCommentId 파생 이슈 댓글(I-15, I-26), getFileList 403 Content-Type(B-17).
- 기록만: 직접 만든 요청 항목 20건은 [hand-crafted-request-differences.md](architecture/hand-crafted-request-differences.md), changeVCS 롤백(P-20)은 R-74.
- 이번에 다루지 않음: REST 쪽 항목(updateIssue* 부수 효과, issueWatchers 기본 구독자, findAssignableUsers, translate, newLabel isExclusive, accept/isMerging, editPullRequest, CompareApp, BranchApp 빈 저장소).

## [2026-10-26] fix | REST 쪽 v1.6 불일치 반영
- 반영: 이슈 구독자 기본값(담당자, 추천자), 외부 이슈 API 수정, 상태, 라벨의 save() 부수 효과(R-77), 비로그인 assignableUsers, 번역 응답 없음 "null"(R-75).
- 기록만: newLabel, translate 오류, editPullRequest, CompareApp, BranchApp은 hand-crafted-request-differences.md, accept 고착은 R-76.

## [2026-10-26] fix | 5차 검증 결과의 v2 대조와 반영
- 대조: 보안 13, 데이터 10, 풀 리퀘스트·알림 14, 기타 18개 항목을 v2 소스와 대조했다.
- 코드 반영: 프로젝트 삭제 시 이슈, 게시글, 댓글의 첨부와 알림 이벤트 삭제(R-18 정정), 풀 리퀘스트 재오픈 시 최근 푸시 브랜치 기록 삭제, 지속적 통합 웹훅의 빈 커밋 푸시 전송, 임시 업로드 정리 기준을 오늘 0시로(R-20 정정).
- 기록: R-78~R-85, 직접 만든 요청 항목 9건 추가, A-16 정정, R-55(4) 정정, project-delete.md 정정.
- 브라우저 확인: `yobi.project.New.js` TypeError가 v2 화면에서 재현됨(R-78).

## [2026-10-26] fix | R-74, R-76, R-82를 v1.6 상태로 (P-09)
- 선생님 결정에 따라 `changeVCS` 실패 시 중간 상태, `accept`의 병합 중 표시 고착, REST 프로젝트 생성의 SITEMANAGER 행 2개를 재현했다. A-76은 폐기했다.

## [2026-10-26] lint | 결함 후보 189건 문서화
- 5차 검증 보고서에 흩어져 있던 v1.6 결함 후보를 항목별로 다시 판정해 `architecture/v16-defect-catalog.md`에 모았다(★ 105건이 새 기록). R-86(첨부 MIME 감지), R-87(목록 포인터)을 올렸고 R-10 줄 인용을 정정했다.

## [2026-10-26] fix | v1.6 위키 9~11차 갱신분의 v2 대조와 반영
- 배경: 로컬 v1.6 위키를 GitHub(`search5/yona-v1.6-wiki`)의 최신으로 갱신했다(갱신 전 상태는 `wiki-backup-20261026-2235.tar.gz`). 5차 검증 전 백업과 현재 위키의 차이 127개 페이지를 에이전트 18개가 v1.6 소스를 직접 읽고 v2와 대조했고, 후보를 다른 에이전트 6개가 다시 확정했다.
- 코드 반영: 29줄([architecture/v16-sync-9-11.md](architecture/v16-sync-9-11.md)). 사용자 언어 요청별 갱신, 삭제된 사용자의 세션 무효화, 번호 카운터 보정, 내보내기 `authors`, 웹훅 `site_admin`, 마일스톤 `due_on`, 검색 마일스톤 정렬, 초안 게시와 이동, 일괄 마일스톤 없음, 조직 게시판 제목, 최근 방문 번호, 리뷰 메일 `References`, 시스템 메일 주소, 브랜치 단추 권한, 로그인 사용자의 403 알림, 커밋 이력 더 보기, 코드 리뷰 화면 3건, SVN 코드 화면, 내 이슈 하위 이슈, 빠른 검색, `L` 단축키, 라벨 선택, 가져오기 화면, 사이트 목록 아바타, 이슈 색인 상자, 서버 시작 시 풀 리퀘스트 정리.
- 기록: A-105~A-110, R-88~R-90, P-10(결정 대기 2건), hand-crafted-request-differences.md.
- 한계: JS 서술, 스키마 표, 내부 구현 서술은 대조하지 않았고 그룹마다 점검한 주장 수가 달라 놓친 불일치가 있을 수 있다. 판정하지 못한 항목은 같은 문서에 적었다.


## [2026-10-26] fix | 결정 대기 두 항목을 v1.6으로 반영
- 선생님이 두 결정을 모두 v1.6으로 정하셨다. Git/SVN Basic 인증은 `BasicAuthResolver`로 세션을 만들고 틀린 자격이면 쿠키 사용자로 되돌아가며, 가져오기 API는 시각을 생략하면 NULL로 저장한다. 근거는 P-10. 두 경우 모두 화면은 오류 없이 그려지는 것을 테스트로 확인했다.


## [2026-10-27] fix | 위키 갱신 후 v1.6 대조의 S2·S3 항목 반영
- 접근 로그(`AccessLogFilter`, `logback-spring.xml`), 엑셀 링크 재조립(`QueryLinks`), `X-Requested-With` 비교(`AjaxRequests`), 경로 끝 슬래시(`UrlPaths.encodeEach`), 사이트 주소 스킴(`SiteUrls.scheme`), 상대 시각(`MomentRelativeTime`), 최근 N일의 자정 기준, 닫힌 이슈의 마감 문구, 메일 diff의 `'`를 v1.6에 맞췄다.
- JGit diff 위치와 병합 판정은 `V16DiffAlgorithm`, `V16RecursiveMerger`로, 파일 종류 감지는 Tika 1.2 표와 `V16MimeDetector`로 맞췄다. 근거와 판단은 A-111~A-115, R-91~R-95. R-17의 8192는 65536으로 바로잡았고 포크 문서의 하드 링크 서술은 bare 복제로 고쳤다.

## [2026-10-27] fix | 127쪽 전수 줄 대조와 불일치 92줄 처리
- 장부 2,267줄에 모두 판정을 붙였다(누락 0). 불일치 92줄은 원인별로 모두 v1.6에 맞췄고, v1.6 위키 오류 36줄은 정정했으며, 직접 만든 요청 차이 51줄은 hand-crafted 문서에 보강했다. 결과는 [v16-sync-ledger.md](architecture/v16-sync-ledger.md).
- 결정 A-116~A-124, 결함 R-96~R-104, P-10 결정 8~10(정정 알림 1건, 확인 대기 2건)을 적었다. R-28의 전제는 Twirl 바이트코드 확인으로 바로잡았다.

## [2026-10-27] fix | 검증, 오류 응답, 메일, 부수 효과, 라이브러리 축 전수 대조의 불일치 처리
- 입력 검증 6개 조각, 오류 응답, 메일 본문, 부수 효과 6개 조각, JGit·SVNKit·jsoup·humanize 등 라이브러리 실행 비교에서 나온 불일치를 v1.6에 맞췄다. 한글 이름의 `Location` 헤더와 JSON 이동 주소 인코딩(A-139), 와일드카드 경로 이중 디코딩(A-140), `/code` 이동 303(A-138), SVN 한글 경로 WebDAV(A-137), 압축 파일 시각(A-141), jsoup 줄바꿈(A-142), 버전 파서와 Basic Base64(A-143, A-144), 공백 판정(A-145).
- 이슈를 `update()`로 저장하는 경로(추천, 가중치, 상태, 댓글, 라벨 삭제)의 댓글 수 재계산과 멘션 맞춤(R-111), 제목 머리말 순서(R-112, A-46 되돌림), 게시와 이동의 웹훅 두 번(R-113, A-105 되돌림), 외부 API 알림 보낸 사람, 가져오기 시 알림 이벤트 보존, 리뷰 댓글의 선택 첨부 이동, 게시판 첨부 누락 안내, 프로젝트 삭제 시 구독 기록, README 해제 저장, 사이트 관리자 행의 구성원 판정, 프로필 이메일 형식과 서버 캐시 갱신, `isEmailExist`의 JSON 본문 요구(R-110), 마일스톤 경고 우선순위, 조직 목록 와일드카드, 알림 링크(커밋 이력, 한글 인코딩)와 승인 알림, 보조 이메일 확인 메일의 서버 기본 언어.
- 실행으로 확정하지 못한 항목은 현재 판단을 유지하고 A-146, H-36~H-39에 적었다.

## [2026-10-27] decision | 추가 개발 항목 12개 확정 (D-28)
- `next` 브랜치에만 있는 OAuth2 Authorization Server, 2단계 인증, SSH 공개키, GPG 서명 검증, 개인용 API 토큰, MCP 서버, Mercurial, Git LFS, 감사 로그, OpenTelemetry와 병합 시 이슈 자동 닫기를 `roadmap.md`의 추가 개발 항목(X-1~X-11)으로 올렸다. 착수 순서는 미정이다.

## [2026-10-27] decision | 추가 개발 항목에 풀 리퀘스트 관련 4개 보충 (D-28)
- `next`에만 있는 풀 리퀘스트 기능을 X-12(리뷰 판정), X-13(브랜치 보호), X-14(담당자, 라벨), X-15(REST API)로 올렸다. 총 15개이다.

## [2026-10-27] decision | `next` 고유 기능 전수 조사 후 추가 개발 항목을 X-24까지 보충 (D-28)
- `next`의 P3 티켓 73건, 새 테이블 17개, v1.6에 없는 라우트, 의존성, README를 대조해 고유 기능을 모았다. X-16~X-24(SSO, 위키, 태그, REST API와 Swagger, 프런트엔드 현대화, 사용 현황 집계, 기본 브랜치 main, CLI, CI/Actions와 SPA 분리)를 추가하고 X-2, X-7, X-10의 범위를 보충했다.

## [2026-10-27] audit | v1.6 라우트 306개를 실제 스프링 매핑으로 다시 대조 (`RouteCoverageTest`)
- 소스에서 어노테이션 경로를 정규식으로 뽑으면 `{*path}`, 선택적 끝 슬래시, 필터가 받는 `/svn`, 클래스 단위 경로 때문에 누락이 크게 보인다(289 대 302). 정규식 대신 실제로 뜬 스프링의 핸들러 매핑에 v1.6 요청 306개를 하나씩 넣어 어떤 핸들러가 받는지 확인했다(`src/test/kotlin/dev/yona/web/RouteCoverageTest.kt`, 입력은 `src/test/resources/v16/routes.tsv`).
- 결과: 304개는 의도한 컨트롤러가 받는다(표를 눈으로 대조했고 `build/route-coverage.tsv`에 남는다). 매핑이 없는 2개는 `GET /*paths`(`GlobalErrorHandler`가 끝 슬래시를 떼어 이동)와 `POST /!svn-fake/sevice/`(v1.6도 404)이며 시험으로 고정했다. 정적 자원 핸들러는 모든 경로에 맞으므로 `/assets/`가 아니면 일치로 세지 않는다.
- 기존 `audit/RouteParityTest`는 같은 방식으로 `RequestMappingHandlerMapping`을 읽는다. 이번 시험은 요청을 실제로 넣어 `consumes`, `{*path}`까지 확인한다.

## [2026-10-27] verify | 실제 git·svn 클라이언트로 한글 경로, 큰 저장소, 인증 흐름 검증
- v2를 실제로 띄워 `git`, `svn`으로 확인했다([architecture/real-client-verification.md](architecture/real-client-verification.md)). 한글 프로젝트의 SVN 커밋 거부(A-148), 확장자에 따른 HTML 내용 형식 오류(A-150), 50MB 초과 Git 파일 500(A-149, R-115), 압축 파일 이름 헤더 소실(A-147)을 고쳤다.

## [2026-10-27] build | 공식 v1.16.0 실행 비교로 찾은 불일치를 고침
- 공식 릴리스를 띄워 같은 요청을 v2에 보내 비교하는 도구(`tools/v16-diff/`)를 만들고, 익명, 데이터 생성, 모든 사용자 화면 1200건, git 저장소 화면 366건, 마크다운, 폼과 권한 행렬 시나리오를 돌렸다([architecture/v16-release-differential-test.md](architecture/v16-release-differential-test.md)).
- 마크다운 변환기를 `marked.js` + Nashorn으로 바꾸고(A-154), jsoup, OWASP를 v1.6 버전에 맞췄다(A-155). 소스만 읽고 적었던 R-48, R-110, A-72, A-146의 설명을 정정했다.

## [2026-10-28] fix | 풀 리퀘스트 화면을 공식 v1.16.0과 대조해 고침
- `pr1` 시나리오(포크에서 원본으로 풀 리퀘스트 만들기, 보기, 댓글, 리뷰, 닫기, 병합)를 돌려 불일치를 줄였다. 받아들이기가 500이던 `reviewers` 지연 로딩, 병합 검사가 가끔 건너뛰어지던 커밋 전 시작, 댓글 뒤 이동 주소, 병합 결과 조각의 빈 속성, 익명 사용자의 "내 이름" 스크립트, 빈 댓글 오류 화면의 활성 메뉴, 받은 사람 아바타를 고쳤다(A-160).
- 남은 차이: 모델 식별자(포크 프로젝트 번호), 병합 커밋 해시(시각 포함), 홈 스트림 번호, 제목 없는 요청의 v1.6 500.
- 토큰 API(`api1`)를 대조해 익명 `defultLoginPage`(R-07 정정), 토큰만으로 요청할 때 "U" 단축키가 없는 점, 관리자 API 403의 Cache-Control을 맞췄다(A-161). 즐겨찾기 이슈 500(R-117)과 잘못된 입력의 500(R-118)을 기록했다.
- Subversion 화면(`svn1`)을 대조해 폴더 항목 순서, 끝 슬래시 이동, 폴더 안 링크 인코딩, 비교 화면 템플릿 주소, 복제 주소, `/svn` 응답 헤더를 고쳤다(A-162). 오래된 `BranchesTest` 기대값도 바로잡았다.
- 사이트 관리(`site1`)를 대조해 폼 오류와 대량 메일 대상의 해시 순서를 같게 했다(A-163).
- 정적 자원(`/assets`, `/favicon.ico`)을 공식 v1.16.0과 맞췄다. 캐시 헤더, ETag, 304, 404 본문, 확장자별 내용 형식, LESS 소스 맵과 `.less` 원본 제공(A-164).
- 알림 메일 비교 도구(`smtpsink.py`, `mailcompare.py`)를 만들어 두 서버가 보내는 메일을 짝지어 대조한다. 메일의 MIME 구조가 `mixed > alternative`가 되도록 `multipart/related` 겹을 없앴다. 이슈, 글, 댓글, 풀 리퀘스트 메일은 같아졌고 남은 차이는 v1.6의 번호 할당 순서(Ebean 시퀀스 블록)가 "이전 댓글"을 바꾸는 경우뿐이다. 시나리오가 라벨을 만들 때 폼 필드 이름(`categoryName`, `labelName`, `labelColor`)이 틀려 라벨이 한 번도 만들어지지 않았던 점도 바로잡아 데이터 상태를 다시 만들었다.
- 이름 바꾸기, 이전, 삭제(`life1`)를 대조해 커밋 이력 화면이 주소가 아니라 프로젝트의 실제 이름으로 링크를 만들도록 고쳤다. 이전 요청이 쿼리 `owner`를 읽는 점을 시나리오가 틀리게 보내고 있던 것도 바로잡았다. 남은 차이: JGit 버전 문자열(`agent=JGit/…`), v1.6의 프로젝트 이름 캐시가 새로 고침 전까지 중간 이름에 응답하는 일.

- 언어별 `/messages.js`를 공식 릴리스와 키와 값 단위로 대조하는 도구(`msgcompare.py`)로 일본어 `pullRequest.event.commit`(릴리스는 `commited`), 러시아어와 우즈베크어 메시지의 알 수 없는 역슬래시 이스케이프(Play는 역슬래시를 남긴다)를 맞췄다. 남은 한 키(`error.tooLargeText.admin`)는 설정 이름이 달라지는 의도한 차이이다.
- 웹훅 요청(`hook1`와 풀 리퀘스트, 푸시 웹훅)을 HTTP 수신기로 받아 대조해 `Content-Type`에 `; charset=utf-8`이 붙도록 맞췄다. 본문 33건은 같다. 남은 차이는 `Authorization: token <값> `의 끝 공백(JDK HttpClient가 지운다)뿐이다. Git과 Subversion 인증 행렬(`proto1`)로 `Authorization` 헤더를 v1.6처럼 방식 이름 없이 읽도록 고쳤다(R-119).
- 이슈 40여 개, 글 30여 개, 검색, 정렬, 쪽 나누기를 담은 `bulk1`로 대조해 공지 권한 검사, 글 목록 정렬 링크, 라벨 순서 세 곳을 고쳤다(A-165). v1.6(Ebean, H2)의 시퀀스 번호가 20개 묶음 단위로 뒤섞여 나오는 탓에 같은 값으로 정렬한 항목의 순서(`numOfComments` 동점 등)는 재현할 수 없다. 대조 도구의 사용자 번호 치환을 값이 번호 모양일 때로 좁혔다.


- 코드 리뷰 대조(`review1`: 범위 코멘트, 스레드 열기와 닫기, 목록 필터, 엑셀, 멘션)로 스레드 중복 렌더링, 풀 리퀘스트 변경 화면의 파일 단위 스레드 조각, 빈 커밋 코멘트 오류 메뉴를 고쳤다(A-166). 남은 차이는 v1.6 id 블록 순서에서 나오는 번호 정규화 차이, 엑셀 날짜 바이트, `reviews?state=` 잘못된 값의 500 대 400 정책(R-118)이다.

- 조직 소유 프로젝트와 한글 이름 프로젝트를 여러 역할로 대조(`org2`)해 이름이 인코딩되지 않고 나가는 곳을 템플릿 40여 곳과 코틀린 50여 곳에서 고쳤다(A-167). 한글 링크 점검 테스트(`KoreanNameLinksTest`), 개요가 없는 조직 프로젝트 항목의 검색 값(`null` 글자), 웹훅과 알림 메일의 한글 주소도 v1.6과 같다. 남은 차이는 잘못된 역할 번호 처리(R-120), 마일스톤 목록의 `labels.css` 위치(A-151)뿐이다.

- 첨부 파일 대조(`att1`: 올리기 30여 종, 받기, 조건부 요청, 목록, 이슈와 댓글과 글에 붙이기, 지우기)로 올리기 명의, 파일 이름, 날짜(0시), JSON 필드 순서, 내용 형식, 컨테이너 번호, 끝 슬래시, `OPTIONS`, 404의 `Cache-Control`을 고쳤다(A-168, A-31 철회). 남은 차이는 v1.6 번호 묶음 순서에서 나오는 번호, 내 파일 목록의 같은 날짜 정렬, 멀티파트가 아닌 요청의 500(R-121)이다.

- 모든 v1.6 라우트에 지원하지 않는 요청 방식과 HEAD, OPTIONS를 보내 대조하는 `methods1`(2800여 건)로 숫자가 아닌 경로 변수의 400, 404의 `Cache-Control`, HEAD의 끝 슬래시 이동을 고쳤다(A-169). 알림 순서는 규칙을 찾지 못해 이전 방식으로 두었다. 남은 차이 49건 중 32건은 `POST /:user`의 잘못된 입력(R-118), 나머지는 HEAD와 라우트 없는 방식의 알림 순서(R-122)이다.

- 실제 git과 svn 클라이언트 대조(`clients.py`, 53건)로 큰 푸시가 v2에서만 413이던 문제(A-120 철회), `Accept-Language: ko`가 영어로 풀리던 문제, svn 잠금이 400이던 문제를 고쳤다(A-170). 지금은 53건 모두 같다.

- 두 번째 실제 클라이언트 대조(`clients2.py`, 163건)로 svn switch가 클라이언트 단언 실패로 멈추던 위치 구간 경로를 고쳤다(A-171). 공개 범위 x 사용자 읽기와 쓰기 행렬은 모두 같다.

- 익명 요청 대조에서 남은 차이(사이드바 `hash`, 익명 즐겨찾기 이슈, 로그아웃과 `restricted`, 소셜 인증 머리글, 라벨 JSON 내용 형식, 익명 이름 언어)를 고쳤다(A-172). 이전에 "HEAD 차이"로 적은 것은 잘못으로 R-122를 정정했다.

- 메일 수신(IMAP) 대조와 조직 소유 한글 프로젝트의 풀 리퀘스트 대조를 했다. 사용자 화면의 포크 원본 링크 인코딩을 고쳤고(A-167 보강), 메일 수신의 남은 차이는 R-124에 기록했다.

- 권한·동작 차이(D) 네 가지를 v1.6대로 되돌렸다(A-173): 멘션 목록 권한 검사 제거, 프로젝트 조회 캐시, 구성원 역할 바꾸기 입력, 이슈 일괄 변경 입력. 해당 시나리오(forms1, org2, life1, pages1)에서 차이가 사라졌다.

- 남은 검증 축을 라우트 전수 요청(`coverage.py`), 정적 자원 전수(`assets.py`), 업데이트 확인, 최초 설치 흐름으로 넓혔다. 라우트는 306개 모두 한 번 이상 요청했고, 정적 자원은 755개의 본문이 모두 같다. 고친 것: `%2F` 주소(A-175), 커밋 코멘트 삭제의 머리글(A-176), 안내의 다음 요청 전달(A-177), 정적 자원 7개(A-178), 비밀 키 설정 흐름(A-179), 기본 설정값(A-174).

- 변칙 요청(`weird.py` 151건), 설정 24종(`cfg.sh`), LDAP(`ldap.sh`), 소셜 로그인(`social.sh`, 40건), 로그인 유지(`remember.py`), 풍부한 git·svn 저장소(`rich1`, `svnrich1`), 특수 문자(`specials1`)를 대조했다. 고친 것: 언어 한정(A-180), 변칙 요청 처리(A-181), 소셜 실패 응답(A-182), 검색 이스케이프(A-183), 코드 보기 이스케이프(A-184), 잠긴 로그인 이동 등(A-185). 남은 차이는 G-31 ~ G-37에 기록했다.

- 내보내기·가져오기 교차(`xport.sh`, `xport1.sh`)와 예약 작업(`sched.sh`)을 대조했다. v1.6의 내보내기 파일을 v2로 가져와도 화면이 대부분 같다. 릴리스 H2 번들의 기본 라벨 154개는 v2에 없다(G-32).

- 대조로 찾아 고친 불일치를 `decisions.md`와 이 로그에서 다시 세어 `v16-release-differential-test.md`에 집계했다(공식 v1.16.0 실행 대조 40건 결정, 번호를 붙인 수정 86건 이상). 앞서 건수를 추정으로 답했던 것을 기록으로 바로잡았다.

- 동등성 점검 단계를 종료했다(`v16-release-differential-test.md`의 "동등성 점검 종료 판정"). 이후는 회귀 점검만 한다. 다음 단계는 D-28 추가 개발 항목이며 D-29(Magpie 연동)의 선택이 필요하다.

## [2026-10-28] ingest | Apache Magpie 연동 분석
- Magpie 문서(tracker, change-request, pr-management 계약)를 읽고 Yona의 이슈·PR REST와 대조해 `architecture/magpie-integration.md`에 정리했다. D-29에 PR 쪽 현황을 덧붙였다.
- Magpie 연동을 선생님 지시로 구현 없이 보류했다(로드맵 X-23). 필요한 API가 X-5, X-12, X-15, X-19와 겹친다는 점을 `magpie-integration.md` 4절과 D-29에 덧붙였다.

## [2026-10-28] query | next와 next2의 v1.6 소스 근접도
- 라우트, 메시지, 정적 자원, 테이블을 v1.6과 소스 수준으로 대조해 `architecture/next-vs-next2-source-closeness.md`에 정리했다. 모든 항목에서 next2가 더 가깝다(라우트 95% 대 64%).

## [2026-10-28] implement | 로드맵 X-21 사용 현황 집계, X-22 기본 브랜치 main
- X-21: `next`의 GA4 `gtag` 조각을 가져왔다(설치 ID는 선생님 지시로 뺐다). 선생님 지시로 별도 스위치 없이 v1.6의 `yona.send-yona-usage`를 유지하고 UA 태그를 GA4로 교체했다(A-186). 측정 ID는 `yona.analytics.measurement-id`이다.
- X-22: `next` 기준으로 새 Git 저장소의 `HEAD`를 `yona.git-default-branch`(기본 `main`)로 고정했다(A-187). 설정 키는 `architecture/configuration-keys.md`에 적었다.
- 로드맵의 X-23 번호가 Magpie와 CLI에 겹쳐 있어 CLI를 X-24, CI/Actions를 X-25로 바로잡았다.
- X-21 후속: 2단 보기 측정을 유지하기로 하고, 토글 이벤트에도 화면 종류(`screen`)를 싣도록 했다. `next`의 화면 분류(`org`, `pulls`)와 예약어가 v1.6 경로와 달라 v1.6 `conf/routes` 기준으로 고쳤다. 스크립트 문법과 경로별 전송값은 node로 모의 실행해 확인했다(소유자·프로젝트 이름은 전송되지 않는다).
- X-21 후속: 2단 보기를 켠 채 목록 제목을 눌러 오른쪽 창에 여는 경우를 `two_column_open`으로 집계하도록 했다(문서 수준 클릭 위임, `yona.twoColumnMode.js`는 v1.6 그대로). node 모의 실행으로 켜짐일 때만 한 건 나가는 것을 확인했다.

## [2026-10-29] implement | 로드맵 X-11 풀 리퀘스트 병합 때 이슈 자동 닫기
- `PullRequestWorkflow.accept`가 병합을 마친 뒤 `PullRequestIssueCloser`가 제목, 본문, 커밋 메시지에서 `closes/fixes/resolves #번호`(활용형 포함)를 찾아 받는 프로젝트의 열림 이슈를 닫는다(A-188). 타임라인 이벤트와 알림은 수동으로 닫을 때와 같다.
- `next`의 정규식은 `fixes`, `fixed`를 알아보지 못하는 결함이 있어 바로잡았다. 충돌로 병합하지 못하면 이슈는 닫지 않는다.

## [2026-10-29] decision | D-30 Git 태그 기능(X-18) 설계 결정
- 현재 화면을 캡처해 브랜치 화면이 태그를 섞어 보여 주고 삭제, 열기는 이미 되며 메시지와 종류는 안 보임을 확인했다. 슬래시가 든 태그 이름도 확인했다. 선생님이 태그 전용 화면, 브랜치 화면에서 태그 제외, 선택 목록 구역 나누기(브랜치, 태그, 원격)를 포함한 여섯 가지를 정하셨다(D-30). 구현은 아직 하지 않았다.
- 이어서 정한 것: 브랜치 목록 함수가 `refs/heads`만 돌려주게 해 풀 리퀘스트 목록의 태그와 원격 참조도 함께 뺀다(2번). 푸시로 `refs/remotes/*`를 만들 수 있음을 v2와 v1.6에서 확인했고, 원격 참조는 서버 개념이 아니라 선택 목록의 원격 구역도 만들지 않는다. 그 밖의 참조 푸시 거부는 X-13 후보로만 기록한다(7번).
- 로드맵 X-7(Mercurial)의 선행 정리로 `@IsOnlyGitAvailable`과 VCS 분기를 "지원 VCS 선언" 방식으로 바꾸는 일을 기록했다. X-18은 D-30 기준으로 범위를 다시 썼다.

## [2026-10-29] implement | 로드맵 X-18 Git 태그 화면 (D-30)
- 브랜치 목록 함수가 `refs/heads`만 돌려주게 했다(브랜치 화면, 풀 리퀘스트 출발·도착 목록, 커밋이 아닌 대상을 가리키는 태그의 500 제거). 코드 화면과 커밋 이력 선택 목록을 "브랜치", "태그" 구역으로 나눴다(원격 참조 제외). 전용 태그 화면(`GET /:user/:project/tags`)과 삭제(`DELETE /:user/:project/tags/:tag`, 확인창)를 추가하고 코드, 커밋, 브랜치 화면 탭에 "태그"를 더했다. 새 메시지 키는 `title.tags`, `code.tags.*`(5개 언어). 위키는 `web/tags.md`에 적었다.
- MockMvc는 `%252F`를 실서버처럼 한 번 풀어 주지 않아 시험은 서버가 한 번 푼 형태(`%2F`)로 요청한다. 실서버(v1.6, v2)에서는 `%252F` 형태의 슬래시 태그 주소가 200임을 확인했다.

## [2026-10-29] decision | D-31 브랜치 삭제 확인창
- 선생님 지시로 브랜치 화면의 삭제 단추에 태그 화면과 같은 확인창(`data-confirm`, 캡처 단계 `confirm()`)을 더했다. 새 메시지 키 `code.branches.deleteConfirm`(5개 언어)은 `MessageParityTest`의 추가 키 목록에 올렸다. 기존 화면의 확인 모달 방식(정적 모달, 모달 재사용, `$yobi.ajaxConfirm`)은 확인만 하고 통일하지 않았다.
- D-30 용어: `주석 태그`, `경량 태그` 표현을 유지하기로 했다(선생님). 주석 태그의 커밋 이력 500(P3-40)은 v2와 v1.6 모두 재현되지 않음을 실측했다. 커밋이 아닌 태그는 R-128로 기록했고 태그 화면은 그 이름을 링크 없이 보인다.

## [2026-10-29] decision | D-32 회귀 실행 방침과 의도된 차이 장부
- 선생님이 동등성 대조 도구(`regress.sh`)는 요청할 때만 돌리고, 추가 개발 항목의 차이는 장부로 관리하라고 정하셨다(D-32). 전체 회귀를 시작했다가 첫 시나리오(`anon_basic` 2 -> 36)에서 중단했고 보고서는 보관본으로 복구했다.
- `architecture/differences-from-v16.md`에 "추가 개발 항목으로 생긴 의도된 차이 (장부)" 표를 만들고 X-21(GA4), X-22(기본 브랜치), X-11(이슈 자동 닫기), X-18(태그 화면), 브랜치 삭제 확인창을 등록했다.

## [2026-10-29] cleanup | D-33 정리 항목 정리
- 선생님 지시로 마크다운 비교용 잔재(`MarkedReference`, `MarkedReferenceTest`, `MarkdownDifferenceTest`, commonmark와 GraalJS 의존성)를 삭제했다. `FaviconController`는 중복이 아니라 남겼다. `yona-v1.16-release` 폴더는 제외했다.
- 확인창 방식(브라우저 기본 `confirm()`) 유지(D-31), 로드맵 X-13 후보(밖의 참조 푸시 거부)는 보류(D-30 7번)로 기록했다.
- D-33 후속: "도우미 폴더"는 선생님도 모르신다고 하셔서 조사 없이 보류로 기록했다(삭제하지 않음).

## [2026-10-29] decision | D-34 풀 리퀘스트의 담당자와 라벨(X-14) 설계
- 담당자의 뜻을 GitHub과 비교해 정리하고(공식 문서: 최대 10명, 지정 대상), 1명에서 여러 명으로 키울 수 있게 처음부터 연결 테이블로 두기로 했다. 선생님이 스키마 시험 허용 목록, 내보내기와 가져오기에 새 테이블 포함, 삭제 연쇄를 정하셨다. 나머지는 권장안으로 기록하고 확인을 기다린다. 구현은 아직 하지 않았다.
- D-34 보강: 선생님이 새 담당자 알림, 화면 배치 X(나란히), 풀 리퀘스트 목록 필터(담당자, 라벨), 라벨은 받는 프로젝트의 것만을 정하셨다. "조직 구성원은 지정만 되고 지정하지는 못한다"는 제 설명이 확인하지 않은 추측이고 틀렸음을 v1.6, v2 권한 코드로 확인해 정정했다. 구현은 아직 하지 않았다.
- D-34 보강: 이슈 담당자 후보 규칙(`findUsersByProjectAndOrganization`)을 확인해 11번에 풀어 적었다. 라벨 변경은 v1.6 이슈도 `receivers = null`이고 웹훅이 없어 타임라인만으로 확정했고(12), 담당자 변경은 웹훅을 보내기로 했다(13). 제 앞선 설명 하나(라벨 변경 알림)를 정정했다. 구현은 아직 하지 않았다.

## [2026-10-29] implement | 로드맵 X-14 풀 리퀘스트의 담당자와 라벨 (D-34)
- 연결 테이블 2개(`pull_request_assignee`, `pull_request_issue_label`)로 담당자(1명까지, 한도 상수)와 라벨을 저장하고, 서비스, 타임라인 이벤트 2종, 담당자 변경의 알림과 웹훅(라벨 변경은 타임라인만), 보기 화면의 선택과 요청 2개, 목록의 칩과 아바타와 필터를 구현했다. 삭제 연쇄(풀 리퀘스트, 프로젝트, 사용자, 라벨), 내보내기와 가져오기 49개 테이블, 스키마 시험의 의도한 추가 목록을 반영했다.
- 구현 중 정한 세부 판단은 A-189~A-194에 적었다. 기록은 `web/pull-request-assignee-label.md`, 의도된 차이 장부는 `architecture/differences-from-v16.md`이다.

## [2026-10-29] decision | D-34 후속 14~16 (구현 후 검토)
- 선생님이 구현 결과를 보고 담당자와 라벨 선택을 이슈와 같은 Ajax 방식으로 바꾸고(14), 조직 목록, 대시보드, 사용자 화면의 풀 리퀘스트 줄에도 라벨과 담당자를 보이며(15), 선택 부분의 모양을 다듬으라고 하셨다(16, 방식 미정). A-190, A-193을 처음 판단으로 표시하고 A-192는 GitHub 문서에 제한이 없어 유지로 적었다. 구현은 하지 않았고 문서만 고쳤다.
- D-34 검토(17, 18): 밝은 라벨의 타임라인 글자색 결함 확인, 메일과 알림 설정과 권한과 좁은 화면 확인, 목록 쿼리 수 측정(94, 109건, 묶어 읽기 시 66, 81건). 16번은 이슈와 같은 2단(A)으로 확정, 범위 밖 항목은 REST 외 버림. 조직 이슈 목록은 칩과 아바타와 빠른 필터만 있고 고급 필터가 없음을 확인해 15번에 적었다. 문서만 수정했다.
- D-34 보강: 선생님 "깃허브 기준으로" 지시에 따라 GitHub 공식 문서(필터 문서, 풀 리퀘스트 만들기 문서)를 확인해 15번(필터는 프로젝트 목록만, 나머지 목록은 표시만), 15-1(내게 할당됨, 담당자 없음 선택지), 18번(생성 폼 지정은 버림 유지), 19번(`@BatchSize`)을 정리했다. 문서만 수정했다.

## [2026-10-29] build | X-14 후속(D-34 14~17, 15-1, 19, 20) 구현
풀 리퀘스트 담당자와 라벨 선택을 이슈 화면과 같은 Ajax와 2단 구성으로 바꾸고, 조직 목록, 대시보드, 사용자 탭에 라벨 칩과 담당자 아바타를 더했다. 담당자 필터에 "내게 할당됨", "담당자 없음"을 더하고 생성 폼에서도 지정하게 했다. `@BatchSize(50)`을 적용했다.

## [2026-10-29] query | X-12 리뷰 판정 설계 확정(D-35)
GitHub 공식 문서와 v1.6 동작을 대조해 D-35를 확정했다(작성자 승인 금지, 관리자 우회, 기존 데이터 보정과 영향 통지, 새 테이블과 내보내기). 검토 중 v1.6이 새 커밋에 리뷰어를 이미 비우는 것을 찾아 5번을 바로잡았다. 상세는 web/pull-request-review.md.

## [2026-10-29] ingest | 로드맵 X-26, X-27 추가
선생님 지시로 줄 단위 댓글 묶음과 임시 저장 리뷰(X-26), 리뷰 요청과 다시 요청(X-27)을 추가 개발 항목에 올렸다. 둘 다 X-12(D-35) 이후이다.

## [2026-10-29] build | X-12 풀 리퀘스트 리뷰 판정 구현(D-35)
저장, 보정, 서비스 규칙, 웹 계약과 화면, 프로젝트 설정, 알림과 웹훅을 TDD로 구현했다. 구현 중 정한 세부 판단은 A-195~A-202에 적었고 댓글 판정의 승인 거둠(A-195)은 선생님 확인이 필요하다.

## [2026-10-29] query | X-5 개인용 API 토큰 설계 제안(D-36)
선생님 방향(모든 토큰이 권한 확인, D-20 대체, Classic 설계 필요)에 맞춰 Classic 범위 토큰, 해시 저장, 레거시 토큰 이관, 인증과 권한 규칙, 화면을 설계안으로 정리했다. 구현 전이고 결정 필요 5건이 남았다.

## [2026-10-29] query | X-5 범위, 만료, 로그인 발급 재조사
GitHub 문서로 Classic 범위(굵은 묶음), 만료(권장, 기본 30일, 1년 미사용 삭제, 50개)를 확인하고 로그인 발급 API는 화면이 쓰지 않으며 GitHub이 없앤 기능임을 확인했다. D-36과 api-token.md를 갱신했다.

## [2026-10-29] query | X-5 로그인 토큰 재확인과 범위 대응표
로그인 발급 API의 정확한 동작(세션 로그인, 토큰 덮어쓰기, 호출처 없음), GitHub의 비밀번호 API 인증 제거 시점(2020-11-13, Git은 2021-08-13)을 확인했고, 이전 화면이 Yona 토큰을 쓴다는 앞선 서술을 바로잡았다. GitHub 범위를 Yona 자원, 연산, 공개 범위와 지금 있는 API에 대응시킨 표를 api-token.md에 더했다.

## [2026-10-29] query | X-5 로그인 토큰의 이상한 점
선생님 지적에 따라 로그인 발급 API를 다시 보고 토큰이 밀리초 시각의 SHA-256이라 추측 가능한 점, 응답 문구로 사용자 존재가 드러나는 점 등을 api-token.md에 기록했다. 처리 방침은 확인 대기.

## [2026-10-29] query | X-5 토큰의 Git, SVN 사용과 옛 토큰 이관 방침
선생님 방침에 따라 Classic 토큰을 Git, SVN HTTP 비밀번호 대신과 OpenAPI 인증 양쪽에 쓰고, 이관한 옛 토큰은 현재 그대로(API 전용), 새로 만드는 토큰은 임의 값으로 안전하게 만들며, 옛 URL은 호환용으로 남기고 나중에 제거하기로 설계를 갱신했다.

## [2026-10-29] query | X-5 구현 전 면밀 검토
비밀번호 인증을 (나)로 확정하고 인증 필터, 계정 서비스, 보안 설정을 다시 읽어 구현 전 점검 목록 15건과 정정(v2 설정 화면은 이미 임의 값 토큰을 만든다, 느슨한 헤더 분석, 잠긴 사용자의 토큰 인증, 프록시 뒤 실패 제한의 주소 판별)을 api-token.md에 적었다.

## [2026-10-29] query | X-5 토큰 허용 경로 명단 방침 확정
토큰이 모든 경로에서 인정되던 v1.6 동작을 명단 밖 거부(401)로 바꾸기로 확정하고 api-token.md, D-36, 의도된 차이 장부에 적었다.

## [2026-10-29] build | X-5 1단계 구현과 세션, 토큰 경로 분리
토큰 저장, 이관, 내보내기와 가져오기, 스키마를 구현했다. 구현 중 v1.6 사용자 내보내기에 token 열이 없음을 확인해 문서를 바로잡았다. 선생님 지시로 세션과 토큰을 둘 다 받는 경로를 없애고, /-_-api 접두사에 세션 전용 웹 AJAX가 섞여 있음을 확인해 허용 목록을 엔드포인트 단위로 정했다.

## [2026-10-29] query | 세션 경로와 API 경로 분리 설계
선생님 지시로 세션, 토큰 둘 다 받던 경로를 기존 주소 세션 전용 + /api/v1 토큰 전용으로 나누는 설계를 architecture/api-auth-split.md에 정리했다. v1.6과 달라지는 차이 목록과 결정 필요 3건을 적었다.

## [2026-10-29] query | 세션, API 이름 공간 확정
선생님 지시로 /-_-api/v1은 토큰 전용, 세션을 처리하던 24개 웹 AJAX와 세션 사본은 /-_-ajax/v1로 옮기고 /api/v1은 나중에 별칭으로 걸기로 설계를 바꿨다. 이전 /api/v1 안은 철회했다.

## [2026-10-29] query | 세션 AJAX는 일반 웹 경로 이름으로, 이중 경로는 토큰 전용으로
선생님 지시로 웹 화면 AJAX 24개를 일반 웹 경로 이름으로 옮기고, 세션과 토큰을 둘 다 받던 16개는 웹 화면이 부르지 않았으므로 세션 주소 없이 토큰 전용으로 두기로 했다. /-_-ajax/v1 안은 철회했다.

## [2026-10-29] build | X-5 개인용 API 토큰 구현
저장소와 이관, 네임스페이스 인증, 범위 표, 실패 차단, 웹 AJAX 이동, Git과 SVN의 토큰 비밀번호 인증, 설정의 토큰 화면(목록, 만들기, 달력 만료, 한 번만 보이는 값, 삭제)을 구현했다. 판단은 decisions.md A-206부터 A-211에 있다.

## [2026-10-29] build | X-5 토큰 화면 개선
목록, 만들기, 편집 화면으로 나누고 GitHub처럼 카드 형태로 다시 만들었다. 편집(이름, 범위)과 다시 만들기(새 값, 만료)를 추가했다(A-212).

## [2026-10-29] build | X-27 풀 리퀘스트 리뷰 요청 구현
연결 테이블, 서비스(요청, 취소, 다시 요청, 후보 검색), 알림과 웹훅, 개요의 리뷰어 칸, 목록 필터를 구현했다. 결정은 D-37, 세부 판단은 A-213부터 A-219이다.

## [2026-10-29] query | X-26 임시 저장 리뷰의 저장 방식
임시 댓글을 같은 테이블에 두고 기본으로 숨기는 (A)안으로 정했다. 동시 제출이 수천에서 수만 명 규모라 새 테이블에 복사하는 (B)안은 쓰기가 늘어나기 때문이다(D-38).

## [2026-10-29] build | X-26 임시 저장 리뷰 구현
임시 줄 댓글을 같은 테이블에 두고 기본으로 숨기는 방식으로 구현했다. 달기, 본인에게만 보이기, 지우기와 버리기, 리뷰 제출로 한꺼번에 공개하기, 알림 하나로 묶기를 포함한다. 결정은 D-38, 세부 판단은 A-220부터 A-226이다.

## [2026-10-29] build | X-26 후속: 리뷰 댓글 고치기와 파일 단위 임시 저장
선생님 지시(세 가지 모두 GitHub 기준)로 리뷰 댓글 고치기(제출 전후, 수정됨 표시)와 파일 단위 댓글의 임시 저장을 더하고, 임시 스레드는 열린 스레드 수에 세지 않기로 확인했다(D-38 7~9, A-227~A-229).

## [2026-10-29] fix | X-26 후속 정정
선생님 지적으로 변경 화면 아래 "변경 전체 댓글" 입력란의 임시 저장 단추를 되돌렸다(GitHub의 파일 댓글이 아니다). 고치기용 원문 입력란이 화면에 보이던 것을 숨겼다(D-38 9번 정정).

## [2026-10-29] query | X-15 풀 리퀘스트 REST의 방향과 병합 방식(X-28)
경로는 /-_-api/v1, 응답은 Yona 자체 모양, 병합 방식은 별도 항목 X-28(GitHub 세 가지, 프로젝트 설정)으로 올리고 REST에는 method 필드를 예약하기로 했다(D-39).

## [2026-10-29] build | X-15 풀 리퀘스트 REST API 구현
조회, 쓰기, 리뷰와 임시 댓글을 /-_-api/v1 토큰 전용 경로에 Yona 자체 JSON 모양으로 구현했다. 병합 방식 필드는 예약했다(D-39, A-230부터 A-233).

## [2026-10-29] build | X-15 후속: 풀 리퀘스트 만들기와 고치기, 첨부
선생님 확인으로 풀 리퀘스트 만들기(POST)와 고치기(PATCH)와 첨부(temporaryUploadFiles)를 REST에 더했다(A-234, A-235).

## [2026-10-29] build | X-15 후속: 리뷰어와 담당자 후보 조회
외부 도구가 로그인 ID를 알 수 있도록 풀 리퀘스트 단위의 후보 조회 두 가지를 더했다(A-236).

## [2026-10-29] query | X-19 일반 REST를 세 차례로 나눔
1차는 빠진 조회 API로 하고 이슈 쓰기와 게시판은 X-29, 조직과 검색과 웹훅은 X-30, OpenAPI는 X-31로 로드맵에 올렸다(D-40).

## [2026-10-29] build | X-19 일반 REST 1차 구현
프로젝트, 구성원, 담당자 후보, 라벨, 마일스톤, 이슈 목록과 검색 조회를 구현했다(D-40, A-237, A-238).

## [2026-10-29] query | X-28 병합 방식 설계 확정
GitHub의 세 가지 방식을 프로젝트 설정으로 허용하고 방식별 가능 여부를 병합 전에 보여 주기로 했다(D-41).

## [2026-10-29] build | X-28 풀 리퀘스트 병합 방식 구현
스쿼시와 리베이스 병합, 프로젝트 설정, 방식별 가능 여부(rebase_blocked), 화면 선택과 REST 확장을 구현했다(D-41, A-239부터 A-243).

## [2026-10-29] build | X-32 브랜치 보호 규칙 구현
리뷰어 수 강제를 빼고 브랜치별 보호 규칙으로 바꿨다(D-42, A-245부터 A-248).

## [2026-10-30] build | X-32 프로젝트 전체 기본 리뷰어 수 복원과 브랜치 보호 화면 개선
리뷰어 수 설정을 보호 규칙이 없는 브랜치의 기본 규칙으로 되살리고, 보호 규칙을 표 형태 카드로 바꿨다(D-43, A-249).

## [2026-10-30] build | X-32 브랜치별 규칙을 설정 폼의 리뷰어 영역으로 합침
별도 카드를 없애고 규칙 줄을 설정 폼 입력칸으로 바꿔 저장 단추 하나로 저장한다(D-44, A-250).

## [2026-10-30] build | X-33 GitHub 방식 브랜치 보호로 이행
병합 조건, 리뷰어 설정 이전, 규칙 편집 화면, 푸시 검사와 삭제 제한을 구현하고 리뷰어 사용과 리뷰어 수를 무력화했다(D-45, A-251, A-252).

## [2026-10-30] build | X-34 규칙 묶음 구조로 전환
브랜치 보호를 GitHub의 규칙 묶음(이름, 적용 상태, 바이패스, 대상, 규칙, 합산, 목록과 편집 화면)으로 바꾸고 ◐ 항목의 완성은 X-35로 미뤘다(D-46, A-253부터 A-255).

## [2026-10-30] query | X-29 범위 확정과 추적표
이슈와 게시판 쓰기 REST를 네 단계(a 이슈 수정, b 게시판, c 라벨과 마일스톤, d 이슈 고유 기능)로 나누고 엔드포인트 추적표를 만들었다(D-47).

## [2026-10-30] build | X-29a 이슈 쓰기 REST 1단계
이슈 부분 수정, 삭제, 댓글 목록과 수정과 삭제, 라벨, 담당자 REST를 구현하고 외부 이슈 API의 권한 확인 누락을 D-36 4번대로 보정했다(D-47, A-261).

## [2026-10-30] build | X-36 삭제 권한 제한
이슈, 게시글, 댓글의 삭제를 작성자와 관리자만 하도록 `AccessControl`에서 한 번에 바꾸고(웹, REST, 일괄 삭제, 화면 단추), 수정은 GitHub처럼 구성원에게 유지했다(D-48, A-262).

## [2026-10-30] build | X-29b 게시판 REST
게시글 목록과 한 건, 부분 수정, 삭제, 댓글 목록과 수정과 삭제, 라벨 더하기와 떼기를 토큰 전용 REST로 구현했다. 삭제는 작성자와 관리자만, 수정은 구성원도 한다(D-47, D-48, A-264).

## [2026-10-30] build | X-29c 라벨과 마일스톤 관리 REST
라벨과 마일스톤의 고치기와 지우기를 토큰 전용 REST로 구현했다. 테스트를 먼저 써 6개 실패를 확인한 뒤 구현했다(D-47, A-265).

## [2026-10-30] build | X-29d 이슈의 Yona 고유 쓰기 REST
공유자(조회, 더하기, 빼기), 가중치, 지켜보기와 해제를 토큰 전용 REST로 구현했다. 테스트를 먼저 써 5개 실패를 확인한 뒤 구현했고 X-29 상위 항목이 모두 끝났다(D-47, A-266).

## [2026-10-30] query | X-30 범위 확정과 추적표
조직, 웹훅, 검색, 포크를 네 단계로 나누고 쓰기까지 열며 GitHub 전용 범위를 쓰기로 했다. 사용자 상태는 이미 있어 뺐다(D-49, A-267).

## [2026-10-30] build | X-30a 조직 REST
내 조직과 조직 한 건, 구성원 목록과 더하기와 역할 변경과 빼기, 조직 만들기와 설정과 삭제를 `read:org`, `write:org`, `admin:org` 범위의 토큰 REST로 구현했다. 테스트를 먼저 써 8개 실패를 확인한 뒤 구현했다(D-49, A-268).

## [2026-10-30] build | X-30b 웹훅 REST
프로젝트 웹훅의 목록, 만들기, 삭제를 `read:repo_hook`, `write:repo_hook`, `admin:repo_hook` 범위의 토큰 REST로 구현했다. 테스트를 먼저 써 5개 실패를 확인한 뒤 구현했다(D-49, A-269).

## [2026-10-30] build | X-30c 검색 REST
사이트 전체, 조직, 프로젝트 범위의 검색을 토큰 REST로 구현했다. 테스트를 먼저 써 6개 실패를 확인한 뒤(구현 파일을 치워 확인) 구현했다(D-49, A-270).

## [2026-10-30] build | X-30d 포크 REST
`POST .../projects/{projectName}/forks`로 사용자나 조직을 대상으로 포크를 만든다. 테스트를 먼저 써 5개 실패를 확인한 뒤 구현했고 X-30 상위 항목이 모두 끝났다(D-49, A-271).

## [2026-10-30] query | 로드맵 갱신
X-30(조직, 웹훅, 검색, 포크 REST) 완료와 검증(H2 2964개, PostgreSQL 24개)을 반영하고, X-31을 착수 가능으로, 오래된 X-13(브랜치 보호)을 규칙 묶음(X-32부터 X-34)이 대체했음을 표시했다.

## [2026-10-30] build | X-31 OpenAPI 문서
`/-_-api/v1` 100개 동작을 springdoc으로 문서화하고(화면 `/-_-api/docs`) 구조 시험과 모든 REST 시험에 거는 계약 시험을 더했다. 계약 시험이 문서 오류를 여럿 찾았고, springdoc이 끌어온 Jackson 2가 실제 서버의 화면을 끊는 회귀(타임리프 인라인 직렬화가 응답을 비워 커밋)를 일으켜 고쳤다(D-50, A-272, A-273).

## [2026-10-30] query | yona CLI(X-24) 현황 확인
`../yona-cli`에 약 9,300줄이 이미 있고 이전 구현의 `/api/v1`을 대상으로 한다. 클라이언트를 `/-_-api/v1`에 맞추기로 했다(D-51).

## [2026-10-30] query | CLI를 위한 서버 보강 계획
D-51의 대응표에서 서버에 REST가 없던 CLI 명령을 서버에 만들고, 기기 인증(Device Flow)과 Git 자격 증명 연동을 더하기로 했다. 단계를 X-37a~k로 나눴다(D-52).

## [2026-10-30] build | X-37a 프로젝트 만들기, 설정, 삭제 REST
일반 사용자가 토큰으로 프로젝트를 만들고(`POST /user/projects`, `POST /orgs/{org}/projects`), 관리자가 설정을 바꾸고(`PATCH`) 지우는(`DELETE`) REST를 구현했다. 테스트를 먼저 써 9개 실패를 확인한 뒤 구현했다(D-52, A-274).

## [2026-10-30] build | X-37b 프로젝트 구성원 REST
구성원 더하기, 역할 바꾸기, 빼기(본인이면 나가기)를 토큰 REST로 구현했다. 테스트를 먼저 써 5개 실패를 확인한 뒤 구현했다(D-52, A-275).

## [2026-10-30] build | X-37c Git 태그 REST
태그 목록, 만들기(경량과 주석), 지우기를 토큰 REST로 구현했다. 테스트를 먼저 써 6개 실패를 확인한 뒤 구현했다(D-52, A-276).

## [2026-10-30] build | X-37d 이슈 옮기기 REST
`POST .../issues/{n}/transfer`로 이슈를 다른 프로젝트로 옮긴다. 테스트를 먼저 써 3개 실패를 확인한 뒤 구현했다(D-52, A-277).

## [2026-10-30] build | X-37e 사용자 현황 REST
`GET /user/status`(담당 이슈와 풀 리퀘스트, 리뷰 요청, 멘션, 최근 알림)와 내 이슈의 `commented`, `shared` 필터를 구현했다. 테스트를 먼저 써 3개 실패를 확인한 뒤 구현했다(D-52, A-278).

## [2026-10-30] build | X-37f 풀 리퀘스트 검색 REST
사이트 전체 풀 리퀘스트 검색(`GET /search/pullrequests`)과 프로젝트 목록 조건(`q`, `author`, `assignee`, `reviewRequested`, `labelIds`)을 구현했다. 테스트를 먼저 써 3개 실패를 확인한 뒤 구현했다(D-52, A-279).

## [2026-10-30] build | X-37g 사이트 백업 REST
`GET /admin/export`와 `POST /admin/import`를 구현했다. 테스트를 먼저 써 4개 실패를 확인한 뒤 구현했고, 토큰 인증과 비동기 스트림의 충돌을 시험으로 발견해 동기 쓰기로 바꿨다(D-52, A-280).

## [2026-10-30] build | X-37i 기기 인증(Device Flow)
`device_authorization` 테이블, 코드 발급과 토큰 교환 REST, 웹 승인 화면(`/users/device`)을 구현했다. 시험(REST 9개, 화면 7개)을 먼저 쓰고 컴파일 실패와 404, 403으로 Red를 확인한 뒤 구현했다(D-52, A-281).

## [2026-10-30] verify | X-37 서버 단계와 기기 인증의 종단 검증
- 전체 H2 시험 3019개 중 스키마 시험 4개가 새 테이블 `device_authorization`을 의도한 추가 목록에 올리지 않아 실패했고, 목록과 컬럼 시험을 더해 고쳤다. X-37a~i의 시험 69개는 PostgreSQL에서도 통과했다.
- 실제 서버(부트 jar, H2 파일 DB, 격리한 포트)에서 종단 시험을 했다: CLI `auth login`(기기 인증) → Playwright로 승인 화면에서 승인 → 토큰이 `~/.config`에 로그인 ID와 함께 저장 → Git 전역 설정에 자격 증명 도우미 등록 → `POST /user/projects`로 비공개 저장소 만들기 → 토큰만으로 `git clone`과 `git push` 성공(익명 접근은 401). 승인 화면의 캡처(코드 입력, 확인)를 확인했다.

## [2026-10-30] build | X-37j CLI 전환 완료와 실서버 종단 시험에서 찾은 결함 둘
- `../yona-cli`의 모든 클라이언트와 명령을 `/-_-api/v1`에 맞췄다(커밋 4b4a601~9bd8ba0). `pr reviewer`는 GitHub 방식 `pr edit --add-reviewer/--remove-reviewer`로 바꿨다(서버 변경 없음, D-52). 위키 명령은 서버에 위키가 없어 옛 경로를 그대로 두었다(X-17 이후).
- 실서버(부트 jar)에서 CLI 명령을 돌려 서버 결함 둘을 찾아 고쳤다. (1) `POST .../merge`가 병합은 하고 응답 조립에서 지연 로딩 예외로 500: 병합 메서드에 트랜잭션이 없어서였고(R-76) 시험 트랜잭션이 가렸다. 읽기 전용 트랜잭션에서 응답을 만들고, 시험은 데이터를 확정해 트랜잭션 없이 호출한다. (2) 문서는 404를 JSON으로 약속하는데 X-37의 프로젝트 수정, 삭제, 구성원, 이슈 옮기기가 웹 오류 화면(HTML)을 돌려줬다. JSON `{"message"}`로 고쳤다.

## [2026-10-30] decision | D-53 Bootstrap 2에서 5로 전면 전환
선생님이 Bootstrap 5 전환을 요청하셨다. 직접 전환(권장했던 안)과 단계별 상향(2→3→4→5)을 비교했고, 안내서가 있는 만큼 안정적이라는 선생님의 지적을 받아들여 단계별로 정했다. 핵심 화면만 확인하면 놓친다는 지적에 따라 0단계로 전 화면 확인 도구를 먼저 만든다. 로드맵 X-38a~f(D-53).

## [2026-10-30] verify | X-37 전체 H2 시험
전체 H2 시험 3026개가 모두 통과했다(실패 0). 기준 태그 `pre-bs5`를 이 상태에 남긴다(D-53).

## [2026-10-30] build | X-38a 전 화면 확인 도구
구조 검사 시험(낡은 표기 20종의 기준 대조), 고정 데이터 심기, 화면 목록 121개(역할별), 전 화면 순회 캡처와 상호작용 점검, 전후 비교 도구를 만들었다. 기준 순회 `pre-bs5`는 121/121 통과이다(알려진 v1.6 JS 오류 1건은 `compare` 화면의 `reading 'top'`). 같은 조건으로 두 번 돌려 결과가 같음을 확인했고(113/121 두 번, 새 문제 0), 판정 기준을 고쳐(팝오버는 data-trigger에 맞춰 올려 두기, 툴팁은 재시도) 8건이 사라졌다. 기준 캡처 외의 시험 순회(try*)는 지웠다(D-53).

## [2026-10-30] build | X-38b Bootstrap 2.3.1에서 3.4.1로
공식 이전 안내서를 기준으로 템플릿의 그리드(`span*`, `row-fluid`, `offset*`), 모달 구조(`.modal-dialog`/`.modal-content`, `.hide` 제거), 알림, 라벨, 진행 막대, 폼, 목록, 표 이름을 바꾸고 BS3 CSS와 JS를 들였다. JS 번들 재생성 스크립트(`build-tools/minify-js.sh`)가 기존 `yona-layout.js`와 `yona-lib.js`를 바이트 단위로 똑같이 만드는 것을 확인한 뒤 `yona-common.js`에 BS3 JS와 BS2 typeahead(A-284)를 넣었다.
마크업만으로는 BS3의 기본 스타일 차이(박스 모델, 제목, 내비게이션, 표, 그리드 간격)로 화면이 달라져 호환 층(A-285)을 만들었고, 두 빌드의 계산된 스타일을 대조하는 도구(`style-diff`)로 원인을 하나씩 찾아 고쳤다(요소 위치가 바뀐 비율 34%에서 5% 아래로). 새 버전 알림 띠가 순회마다 28px씩 달라지는 비결정 요인을 찾아 서버를 `--yona.update.interval=0`으로 띄우게 했다(A-286). v1.6 구조를 확인하는 화면 시험 약 20개의 선택자를 새 클래스 이름에 맞췄다.
결과: 전 화면 순회 121/121, 상호작용 점검(모달, 탭, 드롭다운, 팝오버) 기준과 같음, 기준 대비 새 문제 0, 캡처 평균 차이 0.7%.
전체 H2 시험 3027개 통과(실패 0). 태그 `bs3`을 남긴다.

## [2026-10-30] build | X-38c 1구간: 자체 스타일 LESS에서 SCSS로
변환 스크립트로 LESS 21개 파일(약 1만 6천 줄)을 SCSS로 옮기고, LESS 컴파일 결과와 SCSS 컴파일 결과를 규칙 단위로 대조해 같음을 확인했다(A-287). 빌드는 dart-sass로 바꾸고 `build-tools/less`를 지웠다(쓰이지 않는 LESS 도구, 이력에 남아 있다). 스타일 소스 주소는 `scss/font`로 바뀌었다(A-288). 전 화면 순회 121/121, BS3 빌드와 픽셀 차이 0. 체크포인트 태그 `scss`.

## [2026-10-31] build | X-38c 2~3구간: Bootstrap 4 도입과 안내서 대응 (진행 중)
BS4.6.2 SCSS를 들이고(`vendor/bootstrap`) 변수로 BS2 값을 맞췄다(`_bs-variables.scss`). 안내서대로 라벨→배지, 탭→`nav-item`/`nav-link`, 드롭다운→`dropdown-item`, `help-block`→`form-text`, `well`→`card`, `.checkbox`/`.radio`→`form-check`, 진행 막대→`bg-*`, `col-md`→`col-lg`, `pull-*`→`float-*`로 템플릿과 JS를 바꿨다. `affix`는 자체 `yona.Affix.js`로 대체했다(A-291). 두 빌드의 계산된 스타일을 대조해 이동 요소를 1,901개에서 150개로 줄였다.
중간에 호환 층에 규칙을 더해 수치만 맞추고 있다는 선생님 지적을 받아(A-293), 탭과 드롭다운의 BS2 규칙 72개를 지우고 BS4 변수와 자체 SCSS로 되돌렸다(A-290). 호환 층은 2,199줄에서 1,746줄이 되었다. (정정: 이 줄에 적었던 "전체 시험 통과"는 시험을 실제로 다시 돌린 결과가 아니었다. 결과 요약 도구가 4시간 전의 결과 파일을 합산했다. 다시 돌린 실제 결과는 3027개 중 51개 실패였고, 아래 "시험과 순회 점검" 항목에서 다룬다.) 남은 일: 폼 가로 배치(`form-horizontal`), `help-inline`, `hide`, 단추 그룹, 표, 그리드 호환 규칙의 마크업 전환, 상호작용 순회와 태그 `bs4`.

## [2026-10-31] test | X-38c 점검에서 찾은 문제와 고친 것
시험을 다시 돌려 51개 실패를 얻었고(3027개 중), 순회 점검으로 드롭다운 100건이 열리지 않는 문제를 찾았다.
- **실제 버그**: 라벨→배지 변환 스크립트가 `th:class`의 타임리프 표현식 안 변수 이름(`label.category`)까지 바꿔서 프로젝트 목록과 조직 화면이 오류로 그려지지 않았다(2개 템플릿). 표현식 부분을 변환 전 커밋과 대조하는 확인으로 다른 곳에 없음을 확인했다.
- 자체 SCSS가 옛 이름에 기대어 조용히 죽은 규칙: `.open > .flat`(드롭다운 열림), `.alert-error`, `.control-label`, `.img-rounded`, `.popover-content`/`.popover-title`, `.tooltip.in`, `.modal-backdrop.fade.in`. 새 이름(`.show`, `.alert-danger`, `.col-form-label`, `.avatar-wrap.rounded`, `.popover-body`/`.popover-header`)으로 고쳤다.
- BS4 탭은 `.nav` 밖의 목록에서 활성 표시를 옮기지 못한다. 자체 `yona.Tabs.js`로 `ul.nav-subtab`과 `ul.lst-stacked`의 `li`에 `active`를 옮긴다. 사이드바 스크립트는 `li`가 아니라 링크에 `active`를 준다. `typeahead` 메뉴 항목에는 `dropdown-item`을 붙였다.
- 시험은 새 마크업 기준으로 고쳤다(`li.active a`→`a.nav-link.active` 등). `LegacyBootstrapLintTest`에 BS4 단계 패턴(`label`, `col-md`, `help-block`/`help-inline`/`control-label`, `radio`/`checkbox-inline`, `progress-bar-*`)을 더하고 완료 단계를 4로 올렸으며, 표현식(`${...}`) 안의 낱말은 세지 않게 했다.

## [2026-10-31] build | X-38c 완료: Bootstrap 4 (태그 bs4)
Bootstrap 4.6.2로 전환을 마쳤다. 안내서대로 마크업을 바꾼 항목: 라벨→배지, 탭→`nav-item`/`nav-link`, 드롭다운→`dropdown-item`, `help-block`→`form-text`, `help-inline`→유틸리티, `well`→`card`, 체크박스·라디오→`form-check`, 진행 막대→`bg-*`, 브레드크럼→`breadcrumb-item`, `control-label`→`col-form-label`, `col-md`→`col-lg`, `pull-*`→`float-*`, `.in`→`.show`. `affix`는 자체 `yona.Affix.js`로, `.nav` 밖의 탭 목록은 `yona.Tabs.js`로 대체했다. 탭과 드롭다운과 브레드크럼은 BS4 CSS와 변수(`_bs-variables.scss`)를 쓴다.
확인: 상호작용 순회 121/121(모달, 탭, 드롭다운, 툴팁, 팝오버), 기준(`pre-bs5`) 대비 새 문제 0, 캡처 평균 차이 0.3%, 계산된 스타일로 본 이동 요소 1,901개에서 29개로(남은 것은 flex 표기와 1px 폭). 전체 시험 3027개 통과(결과 파일 316개가 모두 이 실행에서 만들어진 것임을 시각으로 확인했다).
호환 층은 2,199줄에서 1,129줄로 줄었다. 남은 규칙: 단추 그룹, 표, 알림, 그리드(BS4 flex 열을 끄고 BS2 유동 폭을 쓴다), 요소 기본값. 이 부분은 의존 장부에 이유와 함께 적었고 BS5에서 정한다.

## [2026-10-31] build | X-38d, X-38e 완료: Bootstrap 5 (태그 bs5)
Bootstrap 5.3.8로 전환했다(A-295). 안내서 항목을 마크업과 JS에 적용했다: `data-toggle`→`data-bs-toggle` 등(BS 위젯에 한정, 서버가 만드는 HTML 문자열 포함), `float-*`→`float-start/end`, `pl-*`→`ps-*`, `badge-*`→`bg-*`, `badge-pill`→`rounded-pill`, `text-muted`→`text-body-secondary`, `close`→`btn-close`, `form-group` 폐지(자체 `form-field`), 위젯 호출(`modal`, `popover`, `tab`, `tooltip`)을 `bootstrap.*` API로, 반복되는 팝오버와 탭은 `$yobi.showPopover`, `hidePopover`, `showTab`로 모았다. BS5의 새 기본 모양(모든 `.row` 자식의 폭 100%, 직접 그리는 체크박스, 표 칸 배경과 아래 선, 단추 그룹 겹침, `hr` 투명도, `legend` 떠다님, `.form-text` 크기)은 변수와 자체 규칙으로 BS2 모양에 맞췄다.
확인: 상호작용 순회 121/121(기준 대비 새 문제 0), 캡처 평균 차이 0.1%(최대 1.7%), 계산된 스타일로 본 이동 요소 24개, 전체 시험 3027개 통과(결과 파일 316개가 모두 이 실행에서 만들어진 것임을 시각으로 확인). `LegacyBootstrapLintTest`는 5단계 패턴이 모두 0이고 완료 단계를 5로 올렸다.
순회에서 찾은 것: BS5의 jQuery 플러그인은 `DOMContentLoaded`에서 등록되어 사이트의 `$(function(){...})`가 먼저 실행되면 `.popover()`가 없다(초기화는 `bootstrap.*`를 직접 부른다), 드롭다운 열림 표시가 부모가 아니라 메뉴와 토글의 `.show`다, 서버가 만드는 마크다운과 이벤트 HTML에 옛 속성이 남아 있었다.
남은 일(X-38f): 호환 층(약 1090줄)을 걷어낼지 정하는 일과 옛 BS 자원 정리. 선생님 확인 후 진행한다.

## [2026-10-31] build | X-38f 1차: 옛 자원 정리와 affix 일부 sticky 전환
선생님 확인을 받아 `bootstrap/fonts`, `bootstrap/images`, `less-1.3.0.min.js`를 지웠다(참조 없음 확인). `bootstrap-switch.js`와 `bootstrap-better-typeahead.js`는 알림 설정 화면과 자동완성에서 쓰여 남겼다. 이슈·게시글 우측 정보창과 관리자 막대는 `position: sticky`로 옮겼다(A-296). 스크롤 위치별 측정(`e2e/scrollcmp.mjs`)에서 위치와 크기가 기준과 같았고 정보창 고정 폭 9px 차이만 있다. 일괄 수정 막대와 코드 리뷰 상자는 `yona.affix`를 유지했다.
확인: 순회 121/121, 기준 대비 새 문제 0, 캡처 최대 차이 1.7%(가장 큰 곳 `project-fork-new`), 전체 시험 3031개 통과(결과 파일 317개 모두 이번 실행에서 생성). 호환 층 단계 이관은 D-54로 결정했다.

## [2026-10-31] build | X-38f 완료: 호환 층 이관 (D-54)
`_bs3-compat.scss`(2,199줄)를 영역별로 이관해 지웠다: `_search-form`, `_alerts`(+알림·배지 변수), `_tables`, `_buttons`, `_grid`(열 폭을 변수와 `@for`로), `_bs-overrides`, `_base`(요소 기본값), 본문과 제목은 BS5 변수와 `--bs-body-line-height`. 이관마다 직전 커밋과 전 화면 `style-diff`가 같을 때만 커밋했고, 같지 않으면 규칙을 되살렸다(`legend small`, `blockquote p/small`, `h* small`, `li` 줄 높이, `strong` bolder). 이관 중 `sticky` 변경이 모든 `.issue-info`에 `overflow`를 주어 104개 요소가 밀리는 회귀를 만들었던 것을 찾아 `sticky-top` 클래스 기준으로 고쳤다.
확인: 전체 시험 3031개 통과(결과 파일 317개 모두 이번 실행 것), 상호작용 순회 121/121, 기준(`pre-bs5`) 대비 새 문제 0, 캡처 평균 차이 0.2%(최대 1.7%, `project-fork-new`), 계산된 스타일 비교 이동 요소 34개(모두 이전부터 있던 `flex` 표기와 1px 폭).
후속: X-38g(글자 크기와 줄 높이의 상대 단위화), X-38h(`border-box`와 flex 그리드), X-38i(디자인 현대화)를 D-55로 승인받았다(X-38i는 컴포넌트별로 다시 여쭙는다).

## [2026-10-31] build | X-38g, X-38h-1 완료: rem 글자 크기와 줄 높이, 전역 border-box (D-55, A-298, A-299)
X-38g: `font-size` 334곳과 `line-height` 141곳, 변수 9개를 `px/16`의 `rem`으로 옮겼다. 처음 계획한 비율 방식은 상위 요소가 정한 줄 높이(30, 34, 40px)를 하위 요소가 상속받아 쓰던 곳을 덮어써 5,092개 요소가 달라져 버렸다(A-298). 기본 설정에서 `style-diff` 차이 0, 루트 20px에서 13px 본문이 16.25px, 줄 높이 25px로 함께 커진다(`e2e/scalecheck.mjs`). `RelativeUnitsTest`로 px 재도입을 막는다.
X-38h-1: 전역 `border-box`만 바꾸면 요소 24,411개 중 11,489개(47%)가 달라졌다(큰 차이의 예: 풀 리퀘스트 화면 8.3%). `e2e/bbpatch.mjs`로 84건을 `calc(원래 값 + 여백)`으로 고치고, 요소마다 여백이 달라 값을 정할 수 없는 규칙과 외부 위젯(select2, pikaday, jquery.elevator)은 그 규칙에만 `content-box`를 두었다(A-299). 11,489 → 5,752 → 3,248 → 1,915 → 1,535 → 881 → 336 → 76 → 34로 줄었다(두 번 잘못된 측정을 했다: 이전 상태의 jar로 잰 34개, 보정이 역효과를 낸 diff 모드).
확인: 기준(`pre-bs5`) 대비 계산된 스타일 이동 요소 34개(직전 커밋과 화면별로 같음), 전체 시험 3033개 통과(결과 파일 318개 모두 이번 실행 것), 상호작용 순회 121/121(약 27분)에서 새 문제 0, 캡처 평균 차이 0.2%(최대 1.7%).
다음: X-38h-2(float 그리드를 flex 그리드로).

## [2026-10-31] build | X-38h-2 완료: float 그리드를 flex로 (D-55, A-300)
열을 가진 `.row`(열 174개)는 `:has()`로 flex 컨테이너가 되었고 열의 폭과 간격은 BS2 값 그대로이다. `.row`가 아닌 부모 아래의 고정 그리드 열 43개는 일괄 CSS 규칙이 실패해(자식이 섞여 폭이 줄고 줄이 바뀜) 부모 29곳의 마크업에 BS5 유틸리티를 붙였다. JS가 보이고 숨기는 `subtask-wrap`은 `!important`인 d-flex가 숨김을 덮어 안쪽 flex 래퍼를 두었다. 열 폭의 합이 12를 넘는 사용자 목록 행은 `row-float` 표식으로 float을 유지했다.
선생님 지시("레이아웃 부작용 고쳐")로 v1.6 float의 부작용(float만 가진 `dd`가 높이 0으로 접혀 이슈 작성과 수정 화면의 하위 이슈 줄이 겹쳐 흐름)은 되돌리지 않고 고쳤다. 그 아래 내용이 89px 내려가는 것이 의도한 차이이다.
확인: 계산된 스타일 이동 요소 54개(기준 34개 + 의도한 차이와 2px 이내 차이), 전체 시험 3035개 통과(결과 파일 319개 모두 이번 실행 것), 상호작용 순회 121/121(14:29~14:56)에서 새 문제 0, 캡처 평균 차이 0.2%(최대 1.7%).
다음: X-38i(BS2 고유 모양의 현대화)는 컴포넌트별로 전후 캡처를 보여 드리고 선생님이 고르신다.


## [2026-10-31] X-38 후속: yona.Affix.js 제거(A-301)
선생님 지시("sticky만")로 남아 있던 `yona.affix` 사용처 두 곳(코드 리뷰 상자, 일괄 수정 막대 줄)을 CSS `position: sticky`로 옮기고 `yona.Affix.js`와 `.affix` 규칙을 지웠다. 막대는 높이 0인 float 묶음이라 감싼 `.filter-wrap`에 붙였다. 스크롤 위치별 비교에서 정지 위치와 정지 전 크기가 기준과 같았다. 자체 SCSS 삭제 후보와 X-23은 선생님 확인을 기다린다.

선생님 요청으로 A-301의 일괄 수정 막대 줄이 붙은 동안 v1.6처럼 위아래 여백 15px과 아래 선을 갖게 했다(`stuck` 클래스). 스크롤 확인에서 아래 목록 위치가 밀리지 않았다.

## [2026-10-31] X-38i-1 단추 현대화(D-56, A-302)
선생님이 "BS2의 고유 효과를 유지하라는 뜻이 아니라 새 버전의 고유 효과를 쓰라는 뜻"이라고 바로잡으셔서 D-56을 기록하고, 단추부터 BS2 모양(그라데이션, 글자 그림자, 직접 만든 드롭다운 단추)을 지우고 BS5 `btn-outline-secondary`, `btn-light`, `btn-success`를 쓰게 했다. 전후 캡처는 `e2e/shots/x38i-*-before|after.png`.

## [2026-10-31] X-38i-2 폼 컨트롤 현대화(D-56, A-303, A-304)
선생님이 "나머지도 BS5 요소 기본 규칙으로"라고 하셔서 입력창, 글상자, 선택 상자, 체크박스, 라디오 220곳에 BS5 클래스를 달고 `_base.scss`의 BS2 폼 요소 기본값과 글자 입력창 `content-box` 예외를 지웠다. 전체 순회 121개 화면에서 새 JS 오류가 없었고, 줄지어 있던 입력창 몇 곳은 `d-flex gap-2`로 고쳤다.

## [2026-10-31] X-38i-3 알림, 배지, 표, 탭 현대화(D-56, A-305)
`_alerts.scss`, `_tables.scss`와 BS2 컴포넌트 변수, 탭 규칙을 지우고 BS5 기본 모양을 쓰게 했다. 탭 아래 여백은 `mb-3`으로 옮겼다. 테마 색은 그대로 두었다.

## [2026-10-31] X-38i-5 BS5 반응형 그리드 전환(D-57, A-308)
선생님이 "그리드까지 BS5 반응형으로"를 고르셔서 자체 그리드 SCSS와 940px 컨테이너를 지우고 BS5의 `.row`, `.col-lg-N`을 쓰게 했다. 열 233개의 부모를 정리하고, 열 폭을 덮어쓰던 자체 규칙을 지웠다. 열이 줄바꿈되는 곳을 찾는 `gridcheck.mjs`를 만들었다.

## [2026-10-31] X-38i 마무리 정리(A-309)
선생님 지시로 입력창의 퍼센트 폭 보정을 지우고, 사용처가 0인 BS2 잔재 SCSS 7종을 지웠다. 처음 "쓰이지 않는다"고 보고했던 `.card`와 `.nbtn`은 실제로 쓰여 남겼고 그 오보는 A-309에 정정해 기록했다. select2 4.x는 보류, 테마 색은 결정 대기이다.

## [2026-10-31] X-38i 테마 색 BS5 기본 전환(D-58, A-310)
선생님이 BS2 색과 BS5 색의 전후 캡처를 보시고 "BS5 기본 색으로 모두 변경"을 고르셨다. 테마 색 변수와 자체 SCSS의 직접 색 값을 BS5 팔레트로 옮겼다.

## [2026-11-01] X-38i 입력창 폭 조정(D-59)
비밀번호 변경과 포크 만들기의 입력창을 BS5 폭 클래스로 줄였다. 로그인과 가입의 퍼센트 폭은 그대로 둔다.

## [2026-11-01] R-130 가져오기에서 이슈 댓글 테이블 실패 개선
선생님 승인으로 `ISSUE_COMMENT`를 가져올 때 `project_id`를 이슈에서 채우게 했다. 내보내기는 v1.6과 같다. 시험은 `DataExchangeTest`(가져오기, 내보내기 모양).

## [2026-11-01] X-17 프로젝트 위키 보류
구현 순서, git clone과 push 허용 여부, 읽기와 쓰기 권한을 여쭈었고 선생님이 세 질문 모두 "일단 중지"로 답하셨다. 착수하지 않는다. 다시 시작할 때 이 세 가지를 먼저 정한다(권장안: REST 먼저 화면은 이어서, 웹과 REST만, 읽기는 프로젝트 읽기 권한과 쓰기는 프로젝트 쓰기 권한).

## [2026-11-01] X-17 프로젝트 위키 재개와 범위 결정(D-60)
선생님이 계획을 요청하셨다. GitHub 문서, Gitea 소스, Yona 위키 화면을 조사해 범위(Forgejo 수준 기능, GitHub 모양 화면, 하위 경로 제외, 두 리비전 비교 포함, 백업 별도)를 확정했다. 단계: W0 결정 기록, W1 저장소 계층, W2 서비스, W3 REST, W4 화면, W5 CLI, W6 검증과 문서, W7 git clone과 push.

## [2026-11-01] X-17 W1 위키 저장소 계층
선생님이 저장소 위치를 코드 저장소 옆 `<이름>.wiki.git`, 주소를 Forgejo 방식으로 정하셨다(D-60 8, 9번). `WikiRepositories`, `RepositoryService`(이동, 삭제 연동), `ProjectNameRules`의 `.wiki` 끝맺음 금지를 시험 먼저 만들었다. 시험: `WikiRepositoriesTest` 14건, `ProjectNameRulesTest` 3건, 저장소 패키지 전체 118건 통과(전체 시험은 W2 뒤에 돌린다). 결정 A-311.

## [2026-11-01] X-17 W2 위키 서비스
`WikiService`(목록, 검색, 조회, 만들기, 고치기와 이름 바꾸기, 지우기, 이력, diff, 비교, 사이드바와 푸터)를 구현했다. 시험 `WikiServiceTest` 26건 통과. 문서는 [architecture/project-wiki.md](architecture/project-wiki.md), 판단은 A-312. 다음은 W3(REST).

## [2026-11-01] X-17 W3 위키 REST
`ExternalWikiApiController`(목록과 검색, 한 건, 만들기, 고치기와 이름 바꾸기, 지우기, 이력, diff와 비교), 범위 표, OpenAPI 태그 "위키"와 스키마를 시험 먼저 만들었다. 시험: `ExternalWikiApiTest` 17건, OpenAPI 5건, API와 보안과 감사 패키지 342건 통과. 쓰기는 `WIKI_PAGE`의 `UPDATE`(구성원)이다. 계약은 [architecture/project-wiki.md](architecture/project-wiki.md). 다음은 W4(화면).

## [2026-11-01] X-17 W4 위키 화면
`WikiViewController`와 템플릿 6장(`wiki/shell`, `view`, `empty`, `edit`, `history`, `compare`), 프로젝트 메뉴의 `Wiki` 탭, 메시지 31개(5개 언어), `_wiki.scss`, 확인 도구의 위키 화면과 고정 데이터를 시험 먼저 만들었다. 시험: `WikiViewTest` 20건, 메뉴 시험 3건 갱신, 전체 3,136건 통과. Playwright로 홈, 편집, 이력, 비교 화면을 확인했다(선생님께 캡처 전달). 문서는 [architecture/project-wiki.md](architecture/project-wiki.md). 다음은 W5(CLI).

## [2026-11-01] X-17 W5 위키 CLI
`../yona-cli`의 위키 명령 8개를 서버 위키 REST에 맞췄다(경로, 응답 모양, `PATCH`, `--revision`, 하위 경로 제거). 시험은 CLI 저장소에서 먼저 새 계약으로 고쳐 쓰고 구현했다(`go test ./...` 통과, `gofmt`와 `vet` 깨끗). README 갱신. 다음은 W6(검증과 문서)와 W7(git clone과 push).

## [2026-11-01] X-17 W7 위키 git clone과 push
`GitHttpController.handleWiki`, `GitHttpService.advertiseWiki`와 `rpcWiki`, `WikiRepositories.openForHttp`, `RepositoryUrls.wikiUrlFor`, 사이드바의 `Clone this wiki locally` 상자를 시험 먼저 만들었다. 시험: `WikiGitHttpTest` 12건(JGit 복제와 푸시), `WikiViewTest`의 복제 주소, 메시지 2개(5개 언어). 결정 A-313. W6(전 화면 순회 비교와 전체 시험)이 남았다.

## [2026-11-01] X-17 W6 검증과 마무리
전체 시험 3,149건 통과. 전 화면 순회 `wiki-menu` 132/132 통과, 이전 기준 대비 새 문제 0, 새 화면 11. 복제 주소 상자의 글자를 줄였다. X-17 완료.

## [2026-11-01] 위키 보강 결정(D-61)
선생님이 `[[Page]]` 링크, 첨부 파일, 이름 바꾸기를 따라가는 이력, 위키 켜기와 끄기를 요청하셨다. 켜기와 끄기는 프로젝트 설정(새 프로젝트 켜짐, 기존 프로젝트 꺼짐, 끄면 내용 보존), 첨부는 위키 저장소의 `uploads/`로 정하셨다. 순서: 켜기와 끄기, 이력, `[[Page]]`, 첨부.

## [2026-11-01] 위키 켜기와 끄기(D-61 1단계)
`project_menu_setting.wiki` 컬럼, 설정과 생성과 가져오기 폼의 체크 상자, 메뉴 탭 조건, 화면과 REST와 git의 404 차단, 포크와 REST 생성의 기본값, 사이트 내보내기와 가져오기를 시험 먼저 만들었다. 새 프로젝트는 켜짐, 기존은 꺼짐. 시험: `WikiToggleTest` 5건 등.

## [2026-11-01] 위키 이름 바꾸기를 따라가는 이력(D-61 2단계)
`WikiService.history`, `diff`, `compare`가 이름 바꾸기를 따라간다(`FollowFilter`와 `RenameCallback`). 시험 6건을 먼저 더했고 결정 A-314에 반복자의 미리 읽기를 기록했다.

## [2026-11-01] 위키 `[[Page]]` 링크(D-61 3단계)
`WikiLinks`(`expand`, `rewriteHtml`)를 시험 먼저 만들고 본문, 사이드바, 푸터 렌더링에 연결했다. 시험 `WikiLinksTest` 14건, `WikiViewTest` 3건. 상대 링크가 위키 첫 화면에서 깨지던 문제도 함께 고쳤다.

## [2026-11-01] 위키 첨부 파일(D-61 4단계)
서비스(`upload`, `file`), 웹(`_upload`, `_uploads`, 편집 화면의 파일 선택), REST(`wiki/files`), OpenAPI와 범위 표, 메시지 5개(5개 언어), CLI(`wiki attach`, `wiki file`)를 시험 먼저 만들었다. 결정 A-315. 다음은 전체 시험과 화면 확인이다.

## [2026-11-01] 위키 보강(D-61) 마무리
전체 시험 3,199건 통과(스키마 시험의 의도한 추가 컬럼에 `project_menu_setting.wiki` 등록). 확인 도구의 시드가 위키를 켜고 `[[링크]]`와 이미지 첨부를 심는다. Playwright로 홈(링크와 이미지), 편집(파일 첨부), 복제 주소 상자를 확인했다.

## [2026-11-01] X-9 감사 로그 착수(D-62)
부착 지점을 조사하고(경계: 인증과 인가 거부, 서비스: 도메인 변경, 사이트 관리) 여섯 가지 권장안을 선생님이 수용하셨다. 단계: A1 결정과 설계, A2 핵심(기록기, 해시 사슬), A3 경계 이벤트, A4 계정과 토큰, A5 도메인 변경과 사이트 관리, A6 조회와 내보내기, A7 보존, A8 구조 시험과 마무리.

## [2026-11-01] X-9 A2 감사 로그 핵심
`AuditLog`, `AuditChainHead`, `AuditHash`, `AuditDetails`, `AuditRecorder`, `AuditVerifier`, `AuditFileSink`를 시험 먼저 만들었다(20건). 결정 A-316. 테이블 2개를 스키마 시험의 의도한 추가 목록에 올렸다.

## [2026-11-01] X-9 A3 경계 이벤트
`AuditBoundary`(로그인 성공과 실패, 로그아웃, 토큰과 git 인증 실패, 차단), `AccessDeniedAuditFilter`(403), `ApiScopeInterceptor`의 범위 거부를 시험 먼저 연결했다(14건). 같은 요청의 상태 변경 기록이 사슬을 쥔 채 경계 이벤트를 남기면 교착하는 문제를 시험으로 재현하고 바깥이 끝난 뒤로 미루는 방식으로 고쳤다.

## [2026-11-01] X-9 A4 계정과 토큰 이벤트
가입, 비밀번호 변경과 재설정, 이메일, 프로필, API 토큰, 기기 인증 이벤트를 시험 먼저 연결했다(14건). 시험 트랜잭션이 쥔 사슬 잠금을 별도 트랜잭션 정리가 기다려 멈추는 문제는 정리를 없애 해결했다(기록이 롤백으로 사라진다).

## [2026-11-01] X-9 A5 도메인 변경과 사이트 관리 이벤트
프로젝트(만들기, 포크, 지우기, 설정 전후, 이전, VCS 변경, 구성원과 역할, 규칙 묶음, 웹훅), 조직, 사이트 관리(관리자 권한, 사용자 상태와 삭제, 게스트 모드, 데이터 내보내기와 가져오기) 이벤트를 시험 먼저 연결했다(22건). 시험 환경의 파일 쓰기를 껐다.

## [2026-11-01] X-9 A6 조회와 내보내기
`AuditQueryService`(필터, 범위, 쪽, 스트림), `AuditExporter`(CSV, JSON 줄, JSON), 사이트와 조직과 사용자 화면, REST 4개와 무결성 검증을 시험 먼저 만들었다(35건). 메시지 36개(5개 언어). 결정 A-317.

## [2026-11-01] X-9 A7 보존과 A8 구조 시험
`AuditRetention`(앞부분만 보관 파일로 옮긴 뒤 지움, 사슬 끝에 지운 해시를 남김)과 6시간 주기의 스케줄러를 시험 먼저 만들었다(10건). `AuditCoverageTest`(변경 메서드의 기록, 이벤트 표의 문서화, 비밀 값 이름 금지)가 문서에서 빠진 `audit.purged`를 바로 찾아냈다. 결정 A-318.

## [2026-11-01] X-9 마무리 점검
전체 시험 3,316건 통과(실패 0). Playwright로 사이트, 조직, 사용자 감사 화면을 확인했고 두 가지를 고쳤다: 조치 이름이 줄바꿈되던 표, 기기 인증이 만든 토큰의 행위자가 익명으로 남던 것(토큰 주인을 행위자로, `owner`와 `via: device`를 상세에). 확인 도구에 감사 화면 3개를 올렸다. 전 화면 순회 `audit-menu`가 도는 중.

## [2026-11-01] 감사 로그 후속
선생님 지시로 리버스 프록시 뒤의 IP 설정(`server.forward-headers-strategy`, 믿을 프록시, 로그인 실패 제한과의 관계)을 `architecture/audit-log.md`와 `configuration-keys.md`에 적었고, 감사 화면의 적용과 초기화와 내보내기 단추를 BS5 작은 단추(`btn btn-sm`)로 줄였다.

## [2026-11-01] 감사 로그 범위 결정
선생님이 위키는 감사 로그에 기록하지 않기로 하셨다(git 이력이 있다). 2차(git 전송 이벤트, 웹훅과 syslog 스트리밍)는 1차 마무리(순회 비교, 단추 전후 확인) 뒤에 진행한다.

## [2026-11-01] X-9 2차 착수(D-63)
1차를 닫고(순회 136/136, 새 문제 0) 2차 선택지를 여쭈어 선생님이 git 이벤트(push와 거부와 위험한 조작), 범주별 보존(같은 사슬), 웹훅과 syslog를 고르셨다. 단계: B1 결정, B2 해시 v2와 비움(tombstone), B3 git 전송 이벤트, B4 스트리밍 코어와 웹훅, B5 syslog, B6 보존 보호와 상태 화면과 마무리.

## [2026-11-01] 감사 화면 단추 높이 보정
선생님 지적으로 적용과 초기화 단추가 다른 단추보다 길던 원인을 재서 확인했다: 전역 규칙(`.form-control { margin-bottom }`, A-306)이 입력창 아래에 여백을 주어 필터 줄이 37px가 되고 그 줄의 단추가 늘어났다. 입력창에 `mb-0`을, 단추 묶음에 `align-items-start`를 주어 모든 단추를 27.5px로 맞췄다.

## [2026-11-01] X-9 2차 B2
해시 v2(`content_hash`)와 git 이벤트 비움(`redacted_at`, 보관 파일 `audit-redact-*.jsonl`)을 구현했다. 시험 `AuditRedactionTest` 12건을 포함한 감사 시험이 통과한다.

## [2026-11-01] X-9 2차 B3
`GitHooks`가 git.push, git.force_push, git.ref_deleted, git.push_rejected를 감사 기록으로 남긴다. 복제와 가져오기는 제외한다. `GitHttpTest`에 5건을 추가했다.

## [2026-11-01] X-9 2차 B4~B6
웹훅과 syslog 스트리밍(커서, 적어도 한 번, HMAC 서명), 사이트 감사 화면의 상태 표와 `GET /-_-api/v1/admin/audit/streams`, 미전송 기록 보존 보호를 구현했다. 구현 판단은 A-319.

## [2026-11-01] X-10 관측성 결정(D-64)
VCS와 이슈 시스템에 맞춘 지표를 식별하고, 세 신호 모두 OTLP로 Grafana 스택(Alloy, Mimir, Tempo, Loki)에 보내기로 선생님이 확정하셨다. 로드맵 X-7(Mercurial)을 놓쳤던 것을 바로잡아 `vcs` 라벨을 git, svn, hg로 설계한다.

## [2026-11-01] X-10 C1~C3
의존성(`starter-actuator`, `starter-opentelemetry`)과 기본 꺼짐, 주소 설정 시 켜기, `/-_-actuator/health`만 노출, 요청 번호와 사용자 번호 MDC, `json-log` 프로파일을 구현했다. 구현 판단은 A-320 11~14.

## [2026-11-01] X-10 C4
OTLP 내보내기(지표, 추적, WARN 이상 로그), 수집기 주소에서 신호별 주소와 헤더 파생, 비밀값 비유출과 지표 카디널리티 시험, 요청 번호와 사용자 번호의 span 속성, 서비스 버전 리소스 속성을 구현했다. 실제 jar로 확인했다.

## [2026-11-01] X-10 관측성 완료(C1~C6)
OTLP로 지표, 추적, 로그를 Alloy에 보내 Grafana 스택에서 보는 것을 구현하고 실제 컨테이너로 확인했다. 시스템, VCS, 협업, 백그라운드 지표와 git, svn 추적 구간, 대시보드 5개, 알림 규칙 17개. 확인하며 task 태그, 히스토그램 버킷, 임시 비밀번호 로그, 시험 DB 공유 문제를 찾아 고쳤다.

## [2026-11-02] X-4 GPG 서명 검증 결정(D-65)
X-3(SSH 공개키)과 비교해 X-4를 먼저 하기로 했다. 서명 커밋 필수 규칙과 태그 서명을 포함하고, 만료와 폐기 키는 검증 시점 기준으로 Unverified로 본다. 설정 화면은 목록(삭제 버튼만)과 추가 두 화면으로 하고 이후 키류 설정도 같은 구성이다.

## [2026-11-02] X-4 GPG 서명 검증 구현(1~7단계)
BouncyCastle로 등록된 공개키를 직접 검증하고(실제 gpg 2.4.8의 Ed25519, RSA 키와 git 서명으로 호환 확인), `gpg_key` 테이블과 설정 화면, 커밋 이력, 커밋 상세, 풀 리퀘스트 변경 화면, 태그 목록의 Verified 표시, REST(`/user/gpg_keys`, 태그와 풀 리퀘스트 커밋의 `verification`), 감사와 지표, 규칙 묶음의 서명 커밋 필수(푸시 훅과 병합 검사)를 구현했다. 구현 판단은 A-321, A-322.

## [2026-11-02] X-3 SSH 접근 결정(D-66)
SSH 서버는 `yona.ssh.enabled` 설정으로 켜는 내장 Apache MINA SSHD로 하고, 시스템 sshd 방식은 `next` 구현을 참조해 뒤(X-3b)에 한다고 정했다. 배포 키를 이번에 포함하고(SSH 공개키 전용, 기본 읽기 전용), 설정 화면은 GPG와 같은 목록과 추가 두 화면이다. Mercurial도 SSH로 접근할 것이라 명령은 저장소 종류별 처리기로 나눈다.

## [2026-11-02] X-3 SSH 키와 배포 키, 내장 SSH 서버 구현(1~7단계)
공개키 읽기(실제 `ssh-keygen` 지문과 비교), `ssh_key`와 `deploy_key` 테이블과 서비스(사이트 내보내기와 가져오기, 삭제 처리), 설정 화면 두 벌(사용자 SSH 키, 프로젝트 배포 키), REST와 범위, MINA SSHD 서버(공개키 인증, 접근 규칙, 읽기 전용 배포 키, 푸시 훅 공유), 감사 행위자와 접속 주소(`withRemote`, `DEPLOY_KEY`), 지표, 인증 실패 한도, 프로젝트 홈의 HTTP/SSH 복제 주소를 구현했다. 토큰 범위 열이 255자를 넘어 1000자로 넓히고 시작 때 기존 열을 넓히는 보정을 더했다. 화면 확인 중 코드 화면의 브랜치 선택 상자가 탭을 밀어내는 BS5 전환 문제도 고쳤다. 구현 판단은 A-323, A-324.

## [2026-11-02] X-3b 시스템 sshd 연동(D-67)
X-3 보고의 범위 밖 항목 가운데 시스템 sshd 연동만 진행하라는 지시에 따라 구현했다. 훅 스크립트(`tools/ssh/yona-ssh-auth.sh`), 내부 인증 주소, 서명한 인증 표, 유닉스 소켓 중계, 공통 명령 실행기, `application.yml`의 SSH 설정(포트 포함), `git@호스트:소유자/이름.git` 복제 주소, 설치 가이드(`docs/yona-ssh-system-sshd.md`)를 만들고, 진짜 OpenSSH sshd 컨테이너로 복제와 푸시와 거부를 확인했다. 시험 도우미가 자식 프로세스 출력 파이프에서 멈춰 시험이 오래 걸렸던 일(시간 제한 없음)과 상대 소켓 경로 문제를 찾아 고쳤다. 구현 판단은 A-325.

## [2026-11-02] SSH 후속(D-68)
X-3 보고에서 남긴 항목을 진행했다(SVN의 SSH 접근은 선생님이 하지 않기로 하셔서 뺐다). 배포 키 푸시의 후속 작업을 키를 등록한 사용자에게 귀속하되 규칙 바이패스는 주지 않았고, 위키 저장소(`<이름>.wiki.git`)를 HTTP와 같은 규칙으로 SSH에서 받게 했으며, `gpg.format=ssh`로 서명한 커밋과 태그를 등록한 사용자 SSH 키로 검증해(GPG와 같은 표시, REST, 서명 커밋 필수 규칙) 빈 저장소 안내와 위키 복제 상자에 HTTP와 SSH 선택을 더했다. 구현 판단은 A-326.

## [2026-11-02] 2단계 인증 결정(D-69)과 git, SVN HTTP 토큰 전용(D-70)
X-2의 범위와 로그인 입구별 처리, 강제 설정(관리자 웹 UI, 별도 테이블), 복구 방안을 정했다(D-69). 계획을 확인하는 중 `BasicAuthResolver`가 git HTTP와 SVN WebDAV에서만 쓰이고 비밀번호가 맞으면 웹 세션 쿠키까지 발급해 2단계 인증을 우회할 수 있음을 찾아, git과 SVN의 HTTP 접근을 클래식 토큰만 받도록 먼저 바꾸었다(D-70, v1.6과 다른 동작). 설정 `yona.git-http-password-auth`를 없앴다.

## [2026-11-02] X-2 2단계 인증 구현(D-69)
TOTP(RFC 6238 벡터로 시험), 암호화 저장, 백업 코드, 알려진 기기, 로그인 입구 전체(웹 폼, AJAX 팝업, 소셜 로그인과 세션 이어받기, 메일 링크), 로그인 유지 쿠키 규칙, 설정 탭(QR, 백업 코드, 기기), 관리자 "보안"(강제 방식, 별도 테이블 `site_setting`)과 강제 이동, 관리자 해제와 긴급 해제, 보안 키(WebAuthn, 소프트웨어 인증기로 시험)를 구현했다. Playwright 가상 인증기로 실제 브라우저의 보안 키 등록과 로그인까지 확인했다. 화면 확인 중 로그인 팝업이 왼쪽 밖에 그려지는 BS5 전환 문제를 찾아 고쳤다. 구현 판단은 A-328.

## [2026-11-02] X-1 OAuth2 인증 서버 구현 계획(착수 대기)
선생님 지시로 X-1의 구현 계획만 세웠다(구현은 별도 지시 때까지 하지 않는다). `next` 브랜치의 구현(JWT, 자체 범위, 필터 체인 셋)과 이 저장소의 기존 요소(클래식 범위 D-36, 토큰 인증 경로, 기기 인증, 2단계 인증, 감사, 사이트 설정)를 대조해 단계 0~8과 데이터, 엔드포인트, 화면, 위험을 `architecture/oauth2-server-plan.md`에 적었다. 결정이 필요한 여덟 가지(라이브러리, 토큰 형식, 앱 등록 주체, 동적 등록, OIDC, git 접근, 수명, 범위)는 권장안과 이유와 함께 D-71에 질문으로 올렸다.

## [2026-11-02] X-1 계획 보강: 사용자 소유 앱과 조직 소유(X-39)
Yona가 OAuth 제공자라면 앱을 만드는 화면이 필요하다는 선생님 지적에 따라 계획을 고쳤다. 설정 탭 "OAuth 앱" 한 화면에 "내가 만든 앱"과 "승인한 앱"을 함께 두고(Forgejo 방식), 관리자 화면은 사이트 전체 목록으로 바꿨다. 조직 소유는 Gitea에 선례가 있어(PR #18084) 테이블을 소유자 종류와 번호로 처음부터 잡고 화면은 X-1 뒤 X-39로 열기로 했다(선생님 결정). 구현은 아직 시작하지 않았다.

## [2026-11-02] D-71 확정(X-1 OAuth2 인증 서버)
선생님이 질문 8개에 답했다: 권장안 수용(1, 2, 3, 4, 7, 8번), OIDC는 이번에 하지 않고 로드맵 X-40으로(5번), OAuth 토큰으로 git과 SVN HTTP 접근은 하지 않는다, 하면 안 된다(6번, 시험으로 고정). 구현은 별도 착수 지시를 기다린다.

## [2026-11-02] D-71 정정: CIMD 구현, 동적 등록은 하지 않음
Claude Code, Codex, Antigravity의 공식 문서를 확인한 뒤 선생님이 "CIMD를 구현하고 DCR은 빼라"고 정하셨다(앞서 CIMD를 빼는 것으로 잘못 이해해 적은 것을 바로잡았다). Claude Code와 Codex는 CIMD로 자동 등록하고, CIMD를 지원하지 않는 Antigravity는 수동 등록으로만 유지한다. 계획의 엔드포인트(등록 엔드포인트 없음), 데이터(CIMD 캐시 행), 설정, 단계 5, 속도 제한을 CIMD 기준으로 고쳤다. 같은 날 2단계 인증을 끌 때 다시 묻지 않는 결정도 A-328에 반영했다.

## [2026-11-02] X-1 OAuth2 인가 서버 구현(D-71)
인가 서버 본체(인가 코드, PKCE, 불투명 토큰 해시 저장, 갱신 토큰 회전과 재사용 탐지, 공개 앱의 갱신과 취소), 승인 화면(`frame-ancestors 'none'`, `localhost` 경고, 문서 호스트 안내), 자원 쪽(`/-_-api/v1`에서 OAuth 토큰, 보호 자원 메타데이터와 401 안내), CIMD(SSRF 방어를 실제 TLS 서버로 시험), 사용자가 만드는 OAuth 앱과 승인한 앱 화면, 관리자 앱 목록과 설정, 감사와 지표, 정리 작업, 사이트 내보내기와 삭제 처리를 구현했다. git과 SVN HTTP는 OAuth 토큰을 받지 않는다. 구현 판단은 A-329.

## [2026-11-02] X-6 MCP 서버 구현 계획(착수 대기)
선생님과 MCP 전송 방식을 확인했다(옛 HTTP+SSE는 폐기되었고 stdio는 원격 서버에 맞지 않아 Streamable HTTP만, 규격 2025-06-18). `next`의 구현(Spring AI 2.0.1 MCP 스타터, 도구 파일 셋)과 이 저장소의 X-1을 대조해 `architecture/mcp-server-plan.md`에 단계 0~6, 도구 목록, 인증과 대상 검증, 위험을 적고, 결정이 필요한 아홉 가지를 권장안과 이유와 함께 D-72에 질문으로 올렸다. 구현은 하지 않았다.

## [2026-11-02] D-72 확정(X-6 MCP 서버)
선생님이 질문에 답했다: 권장안 수용(1, 2, 3, 6, 8, 9번), 첫 도구는 읽기와 안전한 쓰기이고 나머지 쓰기 도구는 추가 로드맵 X-41(4번), **PAT는 받지 않고 OAuth 토큰만**(7번 정정), 새 읽기 전용 범위 `read:repo`를 더한다(5번, 뜻을 쉽게 설명드렸고 설계는 확인을 받는다). git 읽기 허용(10번)만 답변을 기다린다. 구현은 별도 착수 지시를 기다린다.

## [2026-11-02] X-6 단계 0, 0b
MCP 서버 뼈대(Spring AI 스타터, stateless `/mcp`)와 읽기 전용 범위 `read:repo`(외부 API 읽기, 프로젝트 목록, Git과 SVN HTTP 읽기, 5개 언어 설명)를 구현했다. 시험을 먼저 쓰고 구현했다.

## [2026-11-02] X-6 MCP 서버 완료
단계 0~6을 시험 먼저 쓰고 구현했다(전체 시험 통과). 도구 18개(읽기 11, 쓰기 7), `/mcp` 접근 필터, 토큰 대상 검증(RFC 8707), 관리자 설정, 감사와 지표, 문서(`architecture/mcp-server.md`). 공식 MCP SDK 클라이언트로 실제 jar에 인가부터 도구 호출까지 확인했다(401 발견, PKCE, resource, MCP 토큰은 외부 API 401, PAT는 /mcp 401).

## [2026-11-02] D-73 시스템 sshd 도우미를 Go 실행 파일로
선생님 제안으로 `tools/ssh-helper/`에 Go 실행 파일 `yona-ssh`(`auth`, `relay`)를 만들었다. Go 단위 시험과, 기존 중계 시험을 Go 실행 파일로 되풀이하는 `SshRelayGoHelperTest`가 모두 통과한다. 셸 훅은 대체 수단으로 남겼다. Windows 번들 OpenSSH 서버가 `AuthorizedKeysCommand`를 지원하지 않는다는 한계를 확인해 기록했다.
진짜 OpenSSH 8.0 sshd(AlmaLinux 8 컨테이너)에서 Go 도우미로 셸 거부 안내, 미등록 키 거부, 푸시, 복제, 없는 저장소 메시지, 비 git 명령과 개행 명령 거부를 확인했다.

## [2026-11-02] X-41 MCP 풀 리퀘스트 도구
`create_pull_request`, `review_pull_request`, `close_pull_request`, `reopen_pull_request`를 시험 먼저 쓰고 더했다(D-74). 병합과 삭제 도구는 넣지 않았다.

## [2026-11-02] X-41 MCP 병합 도구와 병합 중 표시 결함 수정
`merge_pull_request`를 더했다(D-75). 시험이 규칙 묶음이 병합을 막으면 `isMerging` 표시가 남는 것을 드러냈다. 처음에 이를 고쳤으나 R-76(v1.6 결함 재현, 선생님 결정)과 어긋나 되돌리고, R-76에 추후 검사와 승인 대기 항목으로 적었다.

## [2026-11-02] X-41 삭제 도구(이슈, 이슈 댓글)와 R-76 개선
선생님 승인으로 R-76(병합 중 표시 고착)을 개선했고(병합 조건 확인 뒤에 표시 저장, 병합기 예외 때 거둠), MCP 삭제 도구 `delete_issue`, `delete_issue_comment`를 웹과 같은 규칙으로 더했다(D-76). 다리가 화면으로 돌아오는 REST 오류의 상태를 알리도록 보완했다. X-41 완료.

## [2026-11-02] X-40 OIDC 제공자
서명 키를 운영자가 정하는 방식(자동 생성은 추가 논의)으로 OIDC 제공자를 시험 먼저 만들었다(D-77). 발견 문서, 공개키 목록, ID 토큰(RS256, 10분), 사용자 정보(`/oauth2/userinfo`), `openid` `profile` `email` 범위와 5개 언어 설명. 공개된 OIDC 클라이언트 라이브러리(`openid-client`)로 실제 jar에서 ID 토큰 서명과 nonce까지 검증했다. 로그아웃 연동과 키 자동 생성은 추가 논의 항목이다.

## [2026-11-02] jsoup 1.8.3에서 1.23.2로 (A-336)
선생님 지시로 jsoup을 올렸다. 들여쓰기 출력을 끄고 마크다운 후처리 시험 3건을 화면이 같은 출력으로 고쳤다. 화면이 달라지는 경우는 본문 바로 아래의 인라인 요소 사이 줄바꿈 하나뿐이다.

## [2026-11-02] X-39 범위 확대(조직 OAuth 앱, 소유자 이전, OAuth app policy)
GitHub 조직 설정과 Yona의 현재 조직 화면을 Playwright로 캡처해 대조한 뒤, 선생님이 조직 설정에 조직 소유 앱, 소유자 이전, OAuth app policy를 넣으라고 하셨다. 결정 질문 10개를 D-78에 권장안과 함께 올렸고 답변을 기다린다. 조직 삭제 때 앱과 토큰이 고아로 남는 문제, 승인 화면이 소유자를 사용자로만 찾는 문제를 범위에 넣었다.

## [2026-11-02] X-39 (가) 조직 소유 OAuth 앱
조직 설정에 "OAuth 앱" 탭(목록, 만들기, 수정, 비밀 값 다시 만들기, 지우기)을 더했다. 소유자를 `ClientOwner`로 일반화하고, 조직 삭제 때 앱과 인가와 승인을 지우며, 감사 기록을 조직에 속하게 하고, 승인 화면과 승인한 앱과 사이트 앱 목록에 조직 소유자를 보인다. 사용자 설정과 같은 템플릿 조각을 쓴다(A-338). 소유자 이전과 정책은 다음 단계이다.

## [2026-11-02] X-39 (나) 앱 소유자 이전
앱 수정 화면에 "소유자 이전"을 더했다. 이름을 다시 입력해 확인하고, 내 계정과 내가 관리하는 조직으로만 넘기며, 대상 한도와 소유자 중복을 거절한다(A-339).

## [2026-11-02] X-39 (다) 조직 OAuth app policy, 완료
제한을 켠 조직에서 승인하지 않은 앱의 OAuth 토큰을 비공개 자원에서 막는다(인터셉터, 접근 판단, 목록과 검색 조건). 정책 화면과 승인 화면 경고, 감사를 더했고 MCP 도구에도 같은 뜻으로 적용된다(A-340). 조직 설정 탭이 두 개 늘어 v1.6 탭 시험의 기대값을 바꿨다. X-39 전체 완료.

## [2026-11-02] X-8 Git LFS 계획서
의존 기준으로 X-8을 먼저 하기로 하고 구현 계획서를 썼다. 규격, 경로와 인증, 저장, 한도, SSH, 화면, 단계를 정리하고 결정 질문 12개를 권장안과 함께 D-79에 올렸다. 답변을 기다린다.

## [2026-11-02] X-8 Git LFS 결정 확정
선생님이 D-79를 확정했다: 1번 `basic` 먼저 `tus`는 뒤 단계, 2번 잠금 포함, 나머지 권장 수용. 후속 논의 항목(tus, 순수 SSH 전송, 객체 정리, Mercurial 주소, 잠금 목록)을 추가 논의 절에 올렸다.

## [2026-11-02] X-8 Git LFS 단계 1~5 구현
저장 계층과 batch, 객체 전송, 한도, 프로젝트 수명 주기와 포크, 잠금 API, SSH `git-lfs-authenticate`, 코드 보기의 포인터 안내, 프로젝트와 사이트 설정 화면을 시험 먼저 구현했다(A-341). 실제 `git-lfs` 클라이언트와 실제 SSH 확인(단계 0)은 내려받기 허락을 받은 뒤 한다. `tus`는 basic 전송이 끝난 뒤 단계 7로 한다.

## [2026-11-02] X-8 실제 git-lfs 확인
공식 git-lfs 3.8.1(허락을 받아 격리 폴더에 내려받음)로 HTTP와 내장 SSH 경로를 확인했다. 업로드, 내려받기, 잠금, 이어받기가 동작하고, 규격을 잘못 기억한 두 곳(`authenticated`, SSH 헤더 되돌려 주기)을 시험을 먼저 추가해 고쳤다(A-342).

## [2026-11-02] X-8 Git LFS 완료
`tus` 이어올리기(A-343), 시스템 sshd 중계의 `git-lfs-authenticate` 확인, 영어 화면 문구 정리까지 끝냈다. 실제 git-lfs 3.8.1로 6 MiB 객체를 2 MiB까지 올린 뒤 이어 올려 해시가 맞는 것을 확인했다.

## [2026-11-02] X-8 실제 sshd 컨테이너 확인
선생님 허락으로 AlmaLinux 8 컨테이너(OpenSSH 8.0 sshd)와 Go 도우미 중계에서 실제 git-lfs 3.8.1로 push, clone, lock, unlock을 확인했다. 컨테이너는 확인 뒤 지웠다.

## [2026-11-02] X-16 엔터프라이즈 SSO 계획서
선생님 지시로 구현 없이 계획서만 만들었다. 이 저장소의 자체 세션 로그인 구조, 소셜 로그인과 LDAP의 연결 규칙, 이전 구현(`next` 브랜치)의 시제품과 약점(이메일만으로 계정에 붙는 가로채기 위험 등)을 조사했고, 결정 질문 18개를 권장안과 함께 D-80에 올렸다. 답변을 기다린다.

## [2026-11-02] X-16 계획서 수정
선생님 지시로 SAML 로그인의 2단계 인증 면제, SAML SP 키쌍 관리(요청 서명과 Assertion 암호화), 사용자 설정의 연결된 계정 화면을 X-16 범위에 넣고, IdP 그룹과 역할 매핑은 `next`에도 없음을 확인해 별도 로드맵 X-42(할지는 나중에 결정)로 올렸다. 결정 질문에 19~22번을 더했다.

## [2026-11-02] X-16 IdP 시작 로그인
선생님이 IdP가 먼저 시작하는 로그인이 필요하다고 하셨다(SAML 요청 없는 응답, OIDC는 로그인 시작 주소). 보호 장치(서명 필수, Assertion 재사용 방지, 짧은 유효 시간, RelayState 제한, 감사)와 관리자 설정 기본값 질문(23번)을 계획서와 D-80에 반영했다.

## [2026-11-02] X-43 인증 구조 표준화(로드맵)
선생님 지시로 인증 구조의 스프링 시큐리티 표준화를 X-43으로 올렸다(할지는 나중에 결정). 데이터 형식(비밀번호 해시, 로그인 유지 쿠키)은 바꾸지 않아 마이그레이션 명령이 필요 없고, 해시 강화는 되돌릴 수 없어 운영자가 명시적으로 실행하는 선택 기능으로 논의 항목에 남겼다.

## [2026-11-02] 해시 강화 알고리즘
선생님이 해시 강화 알고리즘을 argon2로 정하셨다. 해시를 다루는 곳이 흩어져 있어(해시 8곳, 쿠키 3곳) X-43의 1, 2단계가 선행임을 로드맵과 논의 항목에 적었다.

## [2026-11-02] X-16 결정 확정
선생님이 D-80의 나머지를 권장안대로 수용하셨다(OIDC도 2단계 인증 면제 포함). 구현은 지시가 있을 때 단계 0부터 시작한다.

## [2026-11-02] X-16 엔터프라이즈 SSO 완료
OIDC와 SAML 2 로그인, 관리자 화면(설정, IdP 메타데이터 가져오기, SAML SP 키 만들기, 올리기, 교체), 로그인 화면 단추, SSO 전용 모드, IdP 시작 로그인(재사용 방지), 연결된 계정(본인과 관리자 해제), 지표와 감사를 구현했다. 가짜 IdP 시험 외에 Keycloak 26.4 컨테이너로 실제 로그인(암호화된 어설션과 IdP 시작 포함) 15건을 Playwright로 확인했다. 결과는 [enterprise-sso.md](architecture/enterprise-sso.md), 구현 판단은 A-344.

## [2026-11-03] 사내 인증을 쓰면 소셜 로그인 차단 (D-81)
선생님이 사내 IdP(SAML, OIDC)나 LDAP을 설정하면 소셜 로그인을 허용하지 않기로 하셨다. 소셜 단추를 숨기고 시작과 돌아옴을 막았으며, v1.6의 LDAP과 소셜 병행 동작이 바뀌는 점을 `differences-from-v16.md`에 적었다. 같은 날 Yona가 OIDC 제공자일 때 비밀번호, 2단계 인증, SAML, LDAP, 사내 OIDC 로그인 뒤 승인 요청이 이어지는지 시험을 더했다.

## [2026-11-03] LDAP 설정을 관리자 화면으로 (D-82)
선생님이 LDAP도 설정 파일에서 분리해 관리자 화면(`ldap_settings` 테이블)에서 켜고 끄게 하자고 하셨다. 사이트 관리 화면을 "SSO"(LDAP, OIDC, SAML 2 독립 체크박스)으로 넓혔다. 화면에서 저장하기 전에는 설정 파일 값을 그대로 쓴다.

## [2026-11-03] 내보내기와 가져오기에 새 테이블 연결
선생님 지적으로 확인한 결과 X-16 계획서가 정한 "사이트 데이터 내보내기에 설정 테이블 포함"이 빠져 있었다. 사내 로그인 설정 3개 테이블과 함께 앞서 만든 LFS 잠금, 조직 OAuth 정책과 승인까지 6개를 내보내기와 가져오기(69개 테이블)에 더하고 정리 규칙과 시험을 붙였다. 연결 정보(`linked_account`)는 v1.6처럼 제외된 채이다.

## [2026-11-03] X-23 Magpie 연동 구현 계획서
선생님이 X-23을 시작하자고 하셨다(X-7보다 먼저 끝낼 수 있다는 판단). Magpie의 계약과 선례 어댑터(`github`, `forgejo`)를 다시 읽고 Yona의 지금 REST(X-5, X-12, X-15, X-19 구현 후)와 대조해 빈칸을 정리했다. 어댑터는 코드가 아니라 마크다운 문서이고 `yona` CLI로 풀 수 있다는 점이 핵심이다. 구현은 하지 않았고 결정 질문 10개와 권장안을 [magpie-integration-plan.md](architecture/magpie-integration-plan.md)에 적었다.

## [2026-11-03] X-23 어댑터 도구 결정
선생님이 Magpie 어댑터가 `yona` CLI만 쓰되 `yona api`를 포함하고, Magpie 계약이 요구하는 동작은 모두 채우자고 정하셨다. 에이전트가 "GitHub 어댑터도 섞어 쓴다"고 한 말은 근거가 부족해 정정했고(GitHub는 `gh` 계열 하나, Jira는 REST 브리지 하나, 문서로 된 어댑터는 GitHub와 Forgejo뿐), 계획서의 질문 1과 5, 단계(CLI 단계 3b)와 4.3을 고쳤다.

## [2026-11-03] X-23 단계 0 완료, 결정 확정
선생님이 "진행해줘"로 나머지 질문을 권장안대로 수용하셨고 Magpie 저장소 내려받기(약 29MB)를 허락하셨다. `tools/github`, `forgejo`, `change-request`, `tracker`와 검증기를 읽어 어댑터 구성과 `Coverage`(완전과 부분) 규칙을 확인했다. GitHub 어댑터는 `gh` 계열만 쓴다. 활동 조회의 기준은 댓글이다. 다음은 단계 1(서버 REST)이다.

## [2026-11-03] X-23 단계 1 완료(서버, 이슈 계약)
이슈 목록에 `createdSince`와 `createdUntil`(UTC, 이상과 미만), 항목에 `closedAt`과 `authorFirstTime`을 더하고, 사람과 기간별 댓글 활동 조회(`GET $P/activity`, `kind`는 `commented`나 `triaged`, 밀어내기 후보 주소 포함)를 만들었다. 활동의 기준은 댓글이다. 시험은 `ExternalTrackerActivityApiTest`(7개)이고 OpenAPI 구조 시험과 범위 규칙에 올렸다. 다음은 단계 2(PR 목록 조건과 상세 보강)이다.

## [2026-11-03] X-23 단계 2와 3 완료(서버, PR 계약)
PR 목록에 `state=merged`와 `all`, 만든 기간과 병합 기간과 오래됨 조건, `sort=updated`, 항목의 `authorFirstTime`을 더했다. 토론 조회(`GET …/pullrequests/{n}/discussion`)와 리뷰 활동 조회(`GET …/activity/reviews`)를 만들었다. `get`, `status`, `post_review`, `land`, `reject`는 이미 있는 REST로 채워져 서버 변경이 없다. 시험은 `ExternalPullRequestMagpieApiTest`(6개)이고 OpenAPI와 범위 규칙에 올렸다. 다음은 CLI 옵션(단계 3b)과 어댑터 문서(단계 4)이다.

## [2026-11-03] X-23 어댑터 확인과 v1.6 결함 수정(D-83)
어댑터 문서의 조리법 17개를 실제 서버와 `yona` CLI로 그대로 실행하는 확인(`e2e/magpiecheck.mjs`)에서 REST로 만든 이슈의 만든 시각이 비는 v1.6 결함(R-131)을 찾았다. 선생님이 관련 v1.6 결함은 고치라고 하셔서(D-83) 이슈 가져오기의 시각을 채우도록 고치고 ISO-8601도 받게 했으며, 이전 결정 G16-M05는 이슈에 한해 대체했다. 같은 시각에 낸 작성자의 "첫 기여" 동률도 하나만 가리도록 고쳤다. `yona-cli`는 이슈를 만들 때 `createdAt`을 항상 보내고 `pr merge --method`를 더했다.

## [2026-11-03] X-23 빈 곳 채움
선생님이 Magpie가 요구하는 것이 빠짐없이 구현되었는지 물으셔서 점검해 세 곳을 더 채웠다. `list_authored_commits`(`GET $P/activity/commits`: 대표와 인증한 추가 이메일로 기본 브랜치의 커밋), `list_reviews_given`의 사람 생략 형태(`reviewer` 생략과 `membersOnly`), `list_triaged`의 분류 이벤트(상태, 담당자, 라벨, 마일스톤 변경). 어댑터 확인은 28건으로 늘었고 모두 통과했다.

## [2026-11-03] X-23 GitHub 어댑터 범위 맞춤
선생님이 Magpie의 GitHub 어댑터와 조리법 개수와 구조가 같은지 물으셔서 대조했고, 계약 밖의 쓰기 동작과 문서 네 개가 빠진 것을 확인했다. 선생님이 2안(서버 변경 없이 어댑터 문서만)을 고르셔서 `operations.md`에 쓰기 조리법 19개, `labels.md`, `issue-template.md`, `status-rollup.md`를 더했다. 실제 확인(`e2e/magpiecheck.mjs`)은 조리법 40개 64건이 모두 통과했다. 따옴표와 명령 치환이 든 제목이 셸에서 실행되지 않음도 실제로 확인했다. 확인 중 문서가 서버 응답 모양(이슈 라벨에 번호가 없음, PR 만들기 응답이 `result`로 감싸지 않음)과 어긋난 곳을 고쳤다. 기록은 A-345.

## [2026-11-03] X-23 프로필 API
선생님이 3안을 고르셔서 `GET /-_-api/v1/users/{user}`(로그인 ID와 이름, 범위 `read:user`, 없는 계정과 잠긴·삭제된 계정은 404)를 더했다. 어댑터의 `get_profile`이 이 API로 구성원이 아닌 기여자도 확인하고, 없는 계정은 `null`을 돌려준다. 시험을 먼저 쓰고(RED) 구현했으며 실제 확인은 64/64로 통과했다. 기록은 A-346.

## [2026-11-03] 로드맵 정리
선생님이 X-20(프런트엔드 현대화)을 보류하고, X-7(Mercurial)은 hg4j 라이브러리를 보완한 뒤에 착수하겠다고 하셨다. `roadmap.md`에 반영했다. 남은 대기 항목은 X-42, X-43(둘 다 할지는 나중에 결정), X-35(가장 낮은 우선순위)이고 X-25는 보류이다.

## [2026-11-03] X-44 팀 기능 계획
선생님이 GitHub처럼 구성원을 팀으로 모으는 기능을 물으셨고, 범위를 "깃허브"로 정해 로드맵 X-44로 올리고 구현 계획서만 쓰라고 하셨다. 조사 결과 Yona에는 팀 개념이 없고 조직 역할과 프로젝트 역할이 각각 둘뿐이며, 권한 판정은 `AccessControl`에 모여 있으나 `project_user`를 직접 읽는 파일이 25개 안팎 있다. `MentionService`의 정규식이 이미 `@조직/팀` 모양을 받지만 `@소유자/프로젝트`와 충돌한다. 계획서 `architecture/team-plan.md`(단계 0~9, 질문 12개), 결정 D-84를 썼다. 구현은 하지 않았다.

## [2026-11-03] X-44 단계 0 상세 확인
선생님이 단계 0의 상세 확인을 요청하셔서 GitHub 공식 문서와 Yona 코드를 확인했다. 계획의 가정 세 가지가 틀렸다: 중첩 깊이 한도는 문서에 없고, 팀 알림 설정은 멘션에만 적용되며, 팀 만들기의 GitHub 기본은 모든 구성원이다. 코드에서는 `project_user` 직접 조회를 접근 판정, 구성원 목록, 수신자·멘션으로 나누었고 v1.6 "게스트"의 정의 때문에 팀 접근자의 화면 판정을 바꿔야 함을 확인했다. 권한 5단계의 동작별 표와 리뷰 요청 저장 구조, 삭제·정리 지점도 정리했다. 질문이 12개에서 16개로 늘었다. 결과는 `architecture/team-plan.md` 4.8절.

## [2026-11-04] X-43 구현 계획서 작성
선생님이 X-43(인증 구조 표준화)의 구현 계획서를 요청하셔서 현재 코드를 확인해 `architecture/auth-standardization-plan.md`를 썼다. 확인한 사실: 비밀번호 해시 호출이 7개 파일에 흩어져 있고(`InitialDataLoader`는 고정값), `AccountService`는 `==`로 비교하며, 로그인 유지 쿠키는 읽기 1곳과 쓰기 2곳이 값을 각자 조립한다. 보안 필터 체인은 세 개이고 인증 관리자는 없다. `LocalAuthenticator.authenticateBasic`은 운영 코드에서 호출하는 곳이 없다(D-70 이후). 3단계(1 비밀번호 처리 일원화, 2 토큰과 쿠키를 제공자와 `RememberMeServices`로, 3 `formLogin`)로 나누고, SSO는 관리자를 합치지 않고 이벤트 경로만 맞추도록 범위를 줄이자고 제안했다. 승인 사항 5가지(시기, SSO 범위, 죽은 메서드 삭제, 3단계 재결정, 쿠키 재설계 시점)는 계획서 10절에 있다.

## [2026-11-04] 데이터베이스별 전체 시험 검증과 시험 환경 수정
선생님이 PostgreSQL과 MariaDB를 마저 검증하라고 하셔서 전체를 돌렸다. PostgreSQL은 컨텍스트들이 `public` 스키마를 공유해 닫히는 컨텍스트가 다른 컨텍스트의 테이블을 지워 33건이 실패했고, 컨텍스트별 스키마로 나누자 4건으로 줄었다. 남은 4건은 `SchemaColumnWidener`(운영 코드)가 스키마 없이 열 크기를 읽는 결함이어서 현재 스키마로 한정해 고쳤다. 마지막 1건은 무작위 값에 따라 가끔 실패하는 `QrCodeTest`(QR 여백 없음)였다. MariaDB는 선생님이 스키마 분리 문제일 것 같다고 하신 대로 컨텍스트별 데이터베이스로 나누자 감사 시험의 멈춤이 사라졌고, 격리 수준 차이(REPEATABLE READ)로 11건이 더 드러나 시험 연결을 READ COMMITTED로 맞췄다. Cubrid는 `next` 브랜치의 설정(`use_get_generated_keys=false`, 연결 수명 5분)으로 `this.con is null` 실패 41~99건이 사라지고 7건(메타데이터 조회 중단)만 남았다. 최종: H2 4,380 실패 0, PostgreSQL 4,380 실패 1(수정 완료), MariaDB 4,380 실패 1(수정 완료), MSSQL 4,375 실패 0(이전), Cubrid 4,379 실패 7. 같은 날 `architecture/v16-retained-defects.md`를 만들어 v1.6에서 그대로 유지한 결함을 모았다.

## [2026-11-04] 보안 결함 점검과 결함 문서 갱신
선생님이 명백한 결함만 코드로 조사해 시급한 보안 건을 알려 달라고 하셔서, 재현 목록(R)과 카탈로그(C)의 보안 후보를 v2 코드에서 읽고 임시 재현 시험(MockMvc, 커밋하지 않음)으로 확인했다. 시급으로 확정한 것은 6건이다: R-125 멘션 목록(비로그인으로 비공개 프로젝트의 이슈 제목과 구성원), C091 마크다운 렌더(비로그인으로 이슈 제목과 상태), C135 내 이슈의 `assigneeId=-1`(로그인만으로 모든 프로젝트의 미배정 이슈 제목), C092 번역 API(비공개 이슈 전문과 번호만으로 댓글), C093과 C056 댓글 수정의 충돌 응답(댓글 원문), C147 댓글로 새 이슈 폼(댓글 원문). 중간은 로그인 `redirectUrl`과 기본 로그인 페이지의 열린 리다이렉트이다. C155는 권한이 댓글 자신의 프로젝트로 판정되어 우회가 아니고, C169와 R-79는 v2에 `token_reset` 경로가 없어 해당 없음으로 고쳤다. R-125는 클래스 설명이 읽기 권한을 요구한다고 적었으나 코드에는 없는 불일치도 찾았다. `architecture/v16-retained-defects.md` 0절을 새로 쓰고 원본의 오래된 기록(R-79, R-125, C155, C169)을 교체했다.

## [2026-11-04] 나머지 결함도 코드로 확인해 결함 문서를 교체
선생님이 보안 점검과 같은 방식으로 나머지 결함도 코드로 확인하라고 하셔서, 재현으로 남아 있던 182건(R 102, C 80)을 현재 `next2` 코드로 다시 판정했다. JS 24건은 v1.6 브랜치의 같은 이름 파일과 해시를 대조하고 결함 줄을 문자열로 확인했고, 나머지 158건은 6개 묶음으로 나눠 코드와 템플릿을 읽었다. 결과는 재현 157, 일부 12, 해결 11, 해당 없음 1, 포인터 1(R-87)이다. 에이전트의 "해결됨" 판정 5건과 화면 6건은 직접 코드로 다시 확인했다. 새로 확인된 가장 큰 사실은 R-66이다: 로그인 없이 `GET /_init`을 부르면 모든 프로젝트의 저장소가 지워진다(임시 재현 시험으로 확인). D-27에서 선생님이 v1.6 재현을 택하신 항목이라 결정을 다시 여쭐 사항으로 올렸다. 그 밖에 Subversion HTTP가 "코드를 구성원에게만" 설정을 보지 않는 점(R-62), 프로젝트 가져오기의 `file:` 주소(R-46, 이미 수용한 결정), 소셜 로그인의 제공자 이메일 신뢰(R-59), LDAP 필터 삽입(R-60), 받는 메일의 `From` 신뢰(R-61), 상태를 바꾸는 GET(R-48)을 코드 판독으로 추가했다. 기록과 코드가 어긋난 것도 고쳤다: C045와 C179는 같은 결함으로 쉼표는 해결되고 조건만 재현이며, C089와 C137과 R-71은 이미 고쳐져 있었고, R-15와 R-59와 R-60 등은 일부만 재현된다. `architecture/v16-retained-defects.md`를 전체 교체했고 `refactoring-backlog.md`와 `v16-defect-catalog.md`의 어긋난 행 24개를 교체했다.

## [2026-11-04] 결함 문서를 건별로 분리
선생님이 결함이 뭉뚱그려져 분류되어 있어 구별이 안 된다고 하셔서, 한 행에 여러 결함이 묶인 27개 항목(R-59 14개, R-61 12개, R-60 11개 등)을 하위 결함 161건으로 나누어 4개 묶음으로 각각 코드를 읽고 판정했다(재현 143, 해결됨 13, 결함 아님 5). 단일 결함 169건을 합치면 건별 330건이다(재현 296, 해결됨 24, 결함 아님 5, 일부 4, 해당 없음 1). `일부`로 묶여 있던 항목의 실제 내용은 "한두 개만 고쳐지고 나머지는 그대로"였다. 건별로 보니 이전 점검과 달라진 것이 있다: R-59-2는 재현에서 해결됨, R-57-1과 R-51-3은 이전 설명이 코드와 달랐다. 건별 점검에서 보안 표시가 새로 붙은 것은 R-59-9(삭제된 사용자의 소셜 이어받기, 직접 읽어 확인), R-60-10(LDAP 검색 시간 제한 없음), R-15-4(긴 숫자 참조 하나로 500), R-50-4부터 R-50-6(검색의 권한 누락), R-62-5(SVN 구성원 전용 설정 무시) 등이다. `architecture/v16-retained-defects.md`를 건별 구조로 전체 교체했고 4절에 몇 줄이면 고칠 수 있는 결함 121건을 모았다.

## [2026-11-04] 정상 흐름을 바꾸지 않는 수정 후보 추림
선생님이 정상 사용 흐름은 바꾸지 않고 오류나 어색한 동작만 바로잡는 결함만 목록으로 뽑아 달라고 하셔서, 재현 결함 296건을 한 건씩 읽고 오류를 정상 처리로 바꾸는 것(23건), 문구와 키와 링크와 표시의 오타(57건), 화면 스크립트 오류(24건)만 104건으로 추렸다. 권한과 노출, 저장 데이터, 알림, 검색과 정렬, 가입과 로그인 규칙이 달라지는 것은 뺐다. `architecture/v16-safe-fix-candidates.md`에 있다.

## [2026-11-04] 정상 흐름을 바꾸지 않는 결함 100건 수정
선생님이 "tdd로 처리", "보안은 제외"라고 하셔서 `v16-safe-fix-candidates.md`의 104건 중 100건을 시험 먼저 쓰고 고쳤다(메시지 키, 500을 처리된 응답으로, 표시와 링크, 화면 스크립트 24건, 마지막 묶음). 화면 스크립트 시험을 위해 `src/test/js/`에 Playwright 기반 도구를 만들었다. 기존 시험이 v1.6 결함을 고정해 두었던 곳은 고친 동작으로 바꿨다. 고치지 않은 4건과 사유는 같은 문서의 "처리 결과"에 있다. H2 전체 4,424건 통과.

## [2026-11-04] 남은 결함 190건을 현재 코드로 재검증
선생님이 남은 결함을 코드로 다시 보고 문서를 갱신하라고 하셔서, 수정하지 않은 190건을 5개 묶음으로 나누어 읽기 전용으로 다시 판정했다. 결과는 재현 178, 일부 5, 이미 해결 5(C090, C125, R-50-2, C088, C086), 결함 아님 2(R-13, R-61-9)이다. 이전 근거의 줄 번호가 어긋난 곳과 설명이 틀린 곳(R-58-2는 로그인이 아니라 이전 화면의 OAuth)을 정정했고, `v16-retained-defects.md`의 판정과 근거와 메모를 교체했다. 이번 수정으로 고쳐진 110건은 `해결됨(2026-11-04 수정)`으로 표시했다. C093과 R-60-7은 코드 읽기만으로 판단했고 실행 확인은 하지 않았다.

## [2026-11-04] 보안 결함 31건 수정
선생님이 보안 결함 가운데 R-66(`/_init`)만 판단을 보류하고 나머지를 수정하라고 하셔서, 권한 검사(멘션 후보, 번역, 마크다운 이슈 링크, 검색, 내 이슈, 댓글 수정 순서, 새 이슈 폼, SVN 구성원 전용, 캐시 범위), 로그인 뒤 이동 주소, 가져오기 주소, LDAP, 이전 화면 OAuth state, 메일 보낸 사람 인증, 프로젝트 탈퇴 POST, 로그인 유지 쿠키와 권한 판정 기억, 요청 위조 방지를 시험 먼저 쓰고 고쳤다. 기존 시험 몇 개가 v1.6 결함을 고정하고 있어 고친 동작으로 바꾸었다. 시험에서는 요청 위조 방지를 끄고(`src/test/resources/application.properties`) 전용 시험 `CsrfProtectionTest`와 화면 스크립트 시험으로 검증하며, 실제 브라우저로 한 번 확인했다. 정한 판단은 decisions.md A-347이다. H2 전체 4,464건과 화면 스크립트 30건이 통과했다.

## [2026-11-04] 쉬움이면서 흐름이 유지되는 결함 34건 중 19건 수정
선생님이 권장 조치가 있는 결함 가운데 난이도가 쉽고 흐름이 유지되는 34건을 진행하되 흐름이 바뀌면 건너뛰고 사유를 적으라고 하셔서, 시험을 먼저 쓰고 19건을 고쳤다. 나머지 15건은 흐름 변경(R-19-2, R-34, R-52-2, R-52-3, R-89), 삭제 범위 확대(R-53-3, R-18, C150), 정책 결정(R-77, C180), 이미 해결 또는 결정됨(R-124-4, R-54-3, C167), 시험으로 확인 불가(R-65-4, R-59-7)로 건너뛰었다. 사유는 `v16-safe-fix-candidates.md`에 있다.

## [2026-11-04] 수정 후 남은 결함 140건을 현재 코드로 다시 확인
선생님이 남은 결함을 모두 코드로 읽어 갱신하라고 하셔서, 보안 수정과 쉬움 수정을 마친 뒤의 코드로 140건을 5개 묶음으로 나누어 다시 판정했다. 결과는 재현 126, 일부 6, 이미 해결 5, 결함 아님 3이다. 직전과 달라진 것은 R-56-6(재현에서 일부, 널 허용 표시가 늘어남), R-60-7(재현에서 일부, 웹 로그인이 삭제와 잠금을 앞뒤에서 막음), C029(재현에서 결함 아님, 검색 행의 작성자 표시가 NullUser와 같음)이다. R-77은 오늘 고친 두 경로 외에 외부 REST의 `saveLikeV16`에 남아 있음을 확인했다. R-57-3(기본 admin 시드 이메일)은 소스에서 값을 찾지 못해 코드만으로는 끝까지 확인하지 못했고, R-124-4는 받는 주소 쪽 경로의 예외 처리를 끝까지 확인하지 못했다. `v16-retained-defects.md`의 판정, 근거, 영향, 메모를 교체했다.

## [2026-11-04] 권장 조치 132건의 난이도와 흐름 유지 여부를 소스를 읽고 재판정
직전에 쉬움과 흐름 유지로 본 34건 중 15건을 건너뛰어야 했던 경험에 따라, 항목마다 소스와 호출처, 고정하는 시험을 직접 읽고 보수적인 기준으로 다시 판정했다. 처음 시도는 근거 텍스트만 읽고 판정해 선생님께 지적을 받았고 폐기했다. 결과는 쉬움 85(유지 7, 변경 78), 보통 36(유지 2, 변경 34), 어려움 11이며, 흐름 유지는 9건뿐이다. 그중 실제로 고칠 만한 것은 C130, R-52-6, R-61-7이고 나머지는 시험 불가이거나 죽은 코드(C150)이다.

## [2026-11-05] 안건표 맨 앞 10건 수정과 시험 시간 기록
선생님이 권장안 10건을 수용하셔서 C130, C150, R-52-6, R-54-3, R-59-7, R-61-7, R-65-4, C081, R-56-5, C011을 TDD로 고쳤다. 판단은 decisions.md A-348에 있다. 두 가지는 고치는 중에 정정했다. C081은 JPA 비관적 잠금이 Cubrid에서 번호 겹침을 막지 못해 갱신문 잠금으로 바꿨고, R-56-5는 MSSQL에서 반복 읽기가 쓰는 쪽과 서로 막아 내려받기 시험이 시간 초과로 실패해 SQL Server와 Cubrid는 기본 격리로 읽게 했다.

시험 시간(이 기록부터 그때그때 남긴다):

| 실행 | 범위 | 시작 | 걸린 시간 | 결과 |
|---|---|---|---|---|
| H2 | 전체 497개 클래스, 4486개 시험 | 10:47 | 약 12분 | 실패 0, 건너뜀 2 |
| PostgreSQL | 이번 수정 관련 483개 | 10:59:52 | 102초 | 실패 0 |
| MariaDB | 같은 범위 | 11:01:34 | 150초 | 실패 0 |
| MSSQL | 같은 범위 | 11:04:04 | 771초 | 실패 1(내려받기 시간 초과), 건너뜀 6 |
| Cubrid | 같은 범위 | 11:13 | 193초 | 실패 1(번호 겹침), 건너뜀 6 |
| Cubrid | 수정 후 같은 범위 | 11:23:11 | 184초 | 실패 0, 건너뜀 6 |
| MSSQL | 수정 후 같은 범위 | 11:26:15 | 767초 | 실패 1(내려받기 시간 초과) |
| 다섯 DB | 사이트 데이터 시험 19개 | 11:43 | H2 22초, MSSQL 84초, Cubrid 26초, PostgreSQL 22초, MariaDB 25초 | 모두 통과 |

MSSQL은 시험 컨텍스트 기동이 길어 같은 범위가 다른 DB의 5배쯤 걸린다.


## 2026-11-05 코드 브라우저 앵커 해석 수정 (C053, C180, R-38)

선생님이 C053이 정말 문제가 없는지 확인을 청하셔서 소스를 읽어 보니, 권장안(서버 링크에 앵커 붙이기)은 새 탭으로 열면 `cb-` 경로를 요청하는 결함을 만들었다. 대안으로 `yobi.code.Browser.js`의 해시 해석만 고쳤다(A-349). JS 시험 4건 추가(전체 36건 통과), Playwright로 실제 앱에서 이전 JS와 현재 JS를 같은 서버에서 비교했다: 이전은 `#cb-src` 진입 때 `/code/master/!/cb-src`를 요청하고 이동 경로가 `web / cb-src`였고, 현재는 요청 없이 `web / src`이다. 부트 jar 재빌드 3초(증분), JS 시험 전체 수 초, Playwright 비교 1분 이내. 커밋 34c43c61d.

## 2026-11-05 권장 수용 11건 수정 (C021, C046, C047, C048, C049, C058, C072, C079, C080, C087, C113-2)

선생님이 다음 10건 가운데 C053을 뺀 9건을 권장안대로 수용하고, C087은 최소 일치로, C113-2도 수용하셔서 11건을 TDD로 고쳤다(A-350). 시험은 먼저 실패(red)를 확인한 뒤 고쳤고 C021, C046은 수정을 빼서 다시 실패하는 것도 확인했다. 새 시험: 검색 3, 초안 1, 일괄 삭제 1, 라벨 API 1(기대 변경), 가져오기 1, 줄바꿈 1(기대 변경), SVN HEAD 2, 링크 변환 4, JS 1.

| 범위 | 시작 | 소요 | 결과 |
|---|---|---|---|
| JS 시험 전체 | | 수 초 | 37개 통과 |
| PostgreSQL 관련 범위(이슈, 조직, API, 가져오기, 줄바꿈, 마크다운, SVN) | 14:04:12 | 2분 4초 | 952개 통과 |
| H2 전체 | 14:06:21 | 11분 51초 | 497개 클래스, 4,499개 시험, 실패 0, 건너뜀 2 |

검색 쿼리를 바꾼 C047~C049는 PostgreSQL에서 확인했다. 잠금이나 트랜잭션을 건드리지 않아 MariaDB, MSSQL, Cubrid는 돌리지 않았다.

## 2026-11-05 댓글 작성자 조건의 익명 처리 (R-49-2 일부, A-351)

`commenterId=-1`을 v1.6처럼 조건 없음으로 맞췄다. 시험 1건 추가(수정 전 실패 확인). H2 관련 범위(domain.issue, web.issue, web.organization)와 PostgreSQL(IssueSearchServiceTest, MyIssuesTest)이 통과했다.

## 2026-11-05 안건표 다음 10건 중 8건 수정 (C128, C148, C154, C157, C162, C183, C187, R-101)

선생님이 8건을 권장 수용하셨다(R-11은 설명, R-110은 코드 검토를 요청하셔서 고치지 않았다). 시험 9건을 먼저 쓰거나 고쳐 실패를 확인한 뒤 고쳤다. C157은 화면의 `leaveBlocked`가 같은 조건이라 시험을 추가한 뒤 함께 고쳤다. 판단은 A-352에 있다.

| 범위 | 시험 수 | 결과 | 소요 시간 |
|---|---|---|---|
| H2 전체(`cleanTest test`) | 4,505(497 클래스, 건너뜀 2) | 실패 0 | 11분 55초 |
| PostgreSQL 관련 7개 클래스 | 167 | 실패 0 | 35초 |

## 2026-11-05 설정 단축키 Q (R-11, A-353)

선생님이 "프로젝트 역할 이름이 manager인 경우 보여지도록" 조정하라고 하셔서 `settingShortcutEnabled`를 프로젝트 관리자 역할 판정으로 바꿨다. 시험 1건을 먼저 추가해 실패를 확인했다(관리자는 `Q`가 있고, 일반 구성원과 비로그인은 없다). `dev.yona.web.project.*` 347건이 H2에서 통과했다(56초).

R-110 확인용으로 Playwright로 가입 화면(`/users/signupform`)이 보내는 실제 요청을 잡았다(`e2e/signupreq.tmp.mjs`). 이메일 칸을 벗어나면 `GET /user/isEmailExist?email=...`을 `Content-Type`과 본문 없이 보내고 200과 `{"isExist":...}`를 받는다. 400 검사는 화면의 정상 사용에서 걸리지 않는다.

## 2026-11-05 이메일 중복 확인의 JSON 본문 검사 제거 (R-110, A-354)

선생님이 실제 요청을 확인한 뒤 권장안을 수용하셔서 `isEmailExist`의 JSON 검사를 지웠다. 시험을 먼저 바꿔 실패를 확인했다(JSON 내용 형식의 빈 본문과 깨진 본문이 200이어야 한다). `dev.yona.web.user.*`가 H2에서 통과했고(52초) `SignupTest`가 PostgreSQL에서 통과했다(18초).

## 2026-11-05 안건표 다음 10건 중 8건 수정 (R-124-4, R-17, R-18, R-21, R-23, R-27, R-32, R-35)

선생님이 8건을 수용하셨다(R-112는 설명 요청, R-19-2는 비교 방식 확인 중이라 고치지 않았다). 시험을 먼저 바꾸거나 써서 실패를 확인한 뒤 고쳤다. R-17과 R-35는 고치기 전 코드로 되돌려 실패를 다시 확인했다. R-124-4는 `web/mailbox.md`에 문서화했고 판단은 A-355에 있다.

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 1건 실패: `ProjectDeletionServiceTest`가 프로젝트 로고를 남기는 v1.6 동작을 고정하고 있어 R-18에 맞게 고쳤다. 그 클래스를 다시 돌려 통과 | 11분 50초 |
| PostgreSQL 관련 19개 클래스 | 359건 통과, 실패 0 | 55초 |

## 2026-11-05 조직 이름 대소문자 개명과 제목 머리말 개수 (R-19-2, R-112, A-356)

시험을 먼저 바꿔 3건의 실패를 확인한 뒤 고쳤다. H2의 `web.organization.*`, `domain.issue.*`, `web.issue.*`, `ExternalOrganization*`가 통과했고(54초) PostgreSQL의 `IssueServiceTest`, `OrganizationSettingTest`, `ExternalOrganization*`가 통과했다(28초).

## 2026-11-05 안건표 다음 10건 중 5건 수정 (R-42-4, R-45-2, R-45-4, R-48-1, R-51-4)

선생님이 4건을 권장 수용, R-51-4는 페이지 제거로 결정하셨다. 시험을 먼저 바꾸거나 써서 실패를 확인한 뒤 고쳤다. R-41은 Playwright로 현재 코드와 고친 코드의 파일 보기 화면을 찍어 보여 드렸고(`e2e/commentcount.tmp.mjs`, `shots/r41-before.png`, `r41-after.png`) 아직 결정이 없다. 이 과정에서 `e2e/lib/http.mjs`의 `Session`이 서버의 `XSRF-TOKEN` 쿠키를 `X-XSRF-TOKEN` 머리글로 되돌려 보내지 않아 쓰기 요청이 403이던 것을 고쳤다(로그인 전에 `/users/loginform`을 받는다).

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 4,518건(497 클래스, 건너뜀 2), 실패 0 | 11분 42초 |
| PostgreSQL 관련 6개 클래스 | 통과, 실패 0 | 29초 |

## 2026-11-05 R-46-2 결함 아님으로 분류 (A-358)

선생님이 외부 저장소 가져오기가 구독과 방문 기록을 남기지 않는 것은 자연스럽다고 결정하셔서 코드는 바꾸지 않고 판정만 `결함 아님`으로 바꿨다. 요약표는 재현 71, 결함 아님 9이다.

## 2026-11-05 R-50-7과 R-43-2 수정 (A-359)

선생님이 두 항목을 설명을 들으신 뒤 권장 수용하셨다. 시험을 먼저 바꾸거나 써서 실패를 확인했다. R-43-2는 고치기 전 컨트롤러로 되돌려 실패를 다시 확인했다. H2의 `web.pullrequest.*`, `web.search.*`가 통과했고(54초) PostgreSQL의 `PullRequestActionTest`, `SearchHiddenListingTest`, `SearchTest`가 통과했다(28초).

## 2026-11-05 풀 리퀘스트 수정 폼의 기준 프로젝트 (R-43-4, A-360)

선생님이 권장 수용하셨다. 시험을 먼저 써서 실패를 확인했고 고치기 전 컨트롤러로 되돌려 다시 확인했다. H2의 `web.pullrequest.*`가 통과했고(50초) PostgreSQL의 `PullRequestActionTest`가 통과했다(21초).

## 2026-11-05 파일 보기의 댓글 수 (R-41, A-361)

선생님이 Playwright 스크린샷(`shots/r41-before.png`, `r41-after.png`)과 설명을 보신 뒤 권장 수용하셨다. 시험을 먼저 써서 실패를 확인했다. H2의 `web.code.*`와 `domain.comment.*`가 통과했고(3분 17초) PostgreSQL의 `CommitViewTest`가 통과했다(20초).

## 2026-11-05 v1.6과 v2의 화면 비교 (선생님 요청)

선생님이 "v1.6을 띄워 비교하면 되지 않느냐"고 하셔서, `tools/v16-diff/servers.sh restore rich`로 공식 1.16.0(19200)과 v2(19300)를 같은 데이터로 띄우고 Playwright로 같은 화면 10개를 찍어 나란히 놓았다(`e2e/v16compare.tmp.mjs`, `shots/v16-vs-v2/`). 2026-10-22의 "v1.6 화면은 캡처할 수 없다"(decisions.md)는 이 환경(공식 릴리스 실행)에서는 해당하지 않았다. 보고 확인한 화면은 프로젝트 홈, 이슈 목록, 이슈 보기, 코드, 설정, 좁은 폭(800)이다.

관찰한 차이: (1) 코드 화면은 브랜치 선택이 전체 폭으로 늘고 파일 목록의 첫 열과 마지막 열(`파일명`, `커밋한 날짜`)이 양쪽에서 잘려 보인다. (2) 프로젝트 홈의 저장소 주소 입력란과 `주소 복사` 단추가 오른쪽에서 잘려 보인다. (3) 폭 800에서 v1.6은 오른쪽 열을 유지하고 v2는 아래로 내려 쌓는다. (4) 라디오 단추 색이 BS5 기본 파랑이다. (5) 설정 화면의 탭과 항목(규칙, 배포 키, Git LFS, 병합 방식, 위키 메뉴)은 추가 개발 항목이다. (6) 이슈 목록의 열린 탭에 초안이 보이는 것은 C021 수정이다. 그 밖의 배치, 색, 글꼴은 거의 같았다. 코드 화면과 홈 화면의 잘림은 원인을 아직 조사하지 않았다.

## 2026-11-05 v1.6과 비교로 드러난 화면 잘림 수정 (A-362)

선생님이 고치라고 하셔서 코드 화면의 브랜치 선택 폭과 파일 목록 잘림, 프로젝트 홈의 저장소 주소 상자 잘림을 SCSS로 고쳤다. `src/test/js/layout.test.mjs` 3건을 먼저 써서 실패를 확인했고(고치기 전 스타일로 되돌려 다시 확인) 고친 뒤 통과했다. JS 시험 전체 40건과 H2의 `LegacyBootstrapLintTest`, `web.project.*`가 통과했다(58초). v2를 다시 빌드해 같은 데이터로 v1.6과 나란히 다시 찍어, 코드 화면은 브랜치 선택, 이동 경로, 목록 열, 날짜 열이 v1.6과 같은 자리에 오고 프로젝트 홈은 `주소 복사` 단추가 페이지 오른쪽 끝에 맞는 것을 확인했다.

## 2026-11-05 `.row` 사용 화면 점검 (A-363)

선생님이 `.row`를 쓴 곳을 모두 점검하라고 하셨다. 템플릿 54개가 `.row`를 쓴다. 같은 데이터의 v1.6과 v2에서 화면 230개를 열어 (1) 잘림과 내용 영역 밖 요소, (2) 그리드 열의 폭과 위치를 견주었다(`e2e/rowscan.tmp.mjs`, `e2e/colscan.tmp.mjs`, 오류 0건). 결함 세 곳을 더 찾아 고쳤다: 사용자 메뉴의 좁은 폭과 화면 밖 이동(전 화면), 사용자 페이지의 `최근 N일`, 조직 게시판의 검색 줄. 시험 세 건을 먼저 써서 실패를 확인했고(JS 시험 전체 43건 통과), v2를 다시 빌드해 v1.6과 나란히 다시 확인했다. `LegacyBootstrapLintTest`가 통과했다.

## 2026-11-05 남은 세 차이 처리 (A-364)

선생님 결정으로 사이트 관리 사용자 목록의 단추 열을 v1.6처럼 가입일 열 아래로 옮기고 하늘색 단추를 흰색으로 되돌렸으며, 이슈 수정 폼의 `상태` 단추는 글자를 왼쪽 정렬했다(`이슈 옵션`은 유지). 시험 세 건(JS `layout.test.mjs` 두 건, Kotlin `SiteUserManagementTest` 한 건)을 먼저 써서 실패를 확인했다. JS 시험 전체 45건, H2의 `web.site.*`, `ThemeColorTest`, `LegacyBootstrapLintTest`(50초)와 PostgreSQL의 `SiteUserManagementTest`가 통과했다. v2를 다시 빌드해 v1.6과 나란히 다시 확인했다.

선생님이 사용자 목록의 단추 줄이 날짜에서 너무 멀다고 하셔서 같은 항목(A-364)에서 한 번 더 고쳤다. 너비 992px 이상에서 목록 줄을 CSS 격자로 바꿔 단추 줄이 날짜 열 바로 아래에서 시작하게 했다. 시험(`layout.test.mjs`의 간격 검사)을 먼저 보강해 고치기 전 스타일로 되돌려 실패(41px)를 확인했고, 고친 뒤 통과했다. JS 시험 45건 통과. v1.6과 v2의 실제 화면에서 날짜 글자 아래에서 단추 열까지 13px, 줄 높이 115px로 같다.

## 2026-11-05 안건표 다음 10건 처리 (R-52-3, R-53-3, R-54-2, R-54-5, R-56-3, R-57-2, R-57-3, R-58-1, R-59-5, R-59-14, A-365)

선생님이 손글씨로 정하신 결정(와 이어서 R-57-2, R-57-3 권장 수용)을 사진을 읽어 먼저 확인한 뒤 진행했다. 9건을 고치고 R-59-14는 결함 아님으로 분류했다. 시험 9건을 먼저 쓰거나 고쳐 실패를 확인했다. 전체 시험에서 이전 수정이 남긴 시험 2건(`BranchSelectWidthTest`가 A-362 이후 규칙 모양을 못 찾음, `MessageParityTest`의 추가 키 목록)과 고정되어 있던 시험 1건(`SocialAccountServiceTest`의 `dup23`)이 실패해 고쳤다. `BranchSelectWidthTest` 실패는 A-362 때 H2 전체를 돌리지 않아 놓친 것이다.

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 4,535건(499 클래스, 건너뜀 2), 실패 0 | 12분 5초 |
| PostgreSQL 관련 8개 클래스 | 통과, 실패 0 | 36초 |

참고: `*SiteDataTest`처럼 넓은 패턴으로 몇 클래스를 함께 돌릴 때 `AuditSiteDataTest`가 감사 이벤트가 쌓여 한 번 실패한 적이 있다. 혼자 돌리거나 다시 돌리면 통과하고 전체 실행에서도 통과했다. 감사 이벤트를 트랜잭션 밖에서 남겨 시험 사이에 남는 순서 의존이다.

R-62-4(`HEAD` 읽기 권한, C080과 같은 결함)와 R-64-2(조직 검색의 작성자, 담당자 조건, C047과 같은 결함)는 앞서 C080과 C047을 고칠 때 함께 해결됨으로 바꾸지 못했다. 다음 10건을 고르다가 코드로 확인해 바로잡았다. 요약표는 재현 56, 해결됨 258이다(미해결 61건).

## 2026-11-05 안건표 다음 10건 2차 (R-59-6, R-61-11, R-61-12, R-62-3, R-66, R-68-3, R-77, A-366)

선생님이 R-59-6은 정상 동작(결함 아님), R-61-11, R-61-12, R-68-3, R-77은 권장 수용, R-62-3은 export로 zip, R-66은 127.0.0.1에서만으로 정하셨다. R-60-11, R-60-7, R-64-3은 설명을 요청하셔서 고치지 않았다. 시험을 먼저 바꾸거나 써서 실패를 확인한 뒤 고쳤다. 전체 시험에서 Subversion 내려받기가 비어 있다고 고정한 시험(`SvnCodeBrowserTest`)이 실패해 바꿨다. R-66은 같은 컴퓨터의 리버스 프록시 뒤에서 연결 주소가 프록시의 루프백이 되는 문제를 짚어 `X-Forwarded-For`, `Forwarded` 헤더가 있으면 막는 시험(처음에 실패)을 더했다.

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 4,538건(499 클래스, 건너뜀 2), 실패 0 | 11분 56초 |
| PostgreSQL 관련 7개 클래스 | 통과, 실패 0 | 1분 21초 |

R-83(조직 검색의 `!isMemberOf || !isAdminOf`)은 R-50-7과 같은 결함인데 앞서 함께 해결됨으로 바꾸지 못했다. 다음 10건을 고르다가 확인해 바로잡았다. 요약표는 재현 48, 해결됨 265이다(미해결 53건).

## 2026-11-05 설명을 요청하셨던 세 항목 수정 (R-60-11, R-60-7, R-64-3, A-367)

선생님이 세 항목을 설명을 들으신 뒤 권장 수용하셨다. 시험 6건을 먼저 바꾸거나 써서 실패를 확인한 뒤 고쳤다.

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 4,540건(499 클래스, 건너뜀 2), 실패 0 | 11분 53초 |
| PostgreSQL 관련 3개 클래스 | 통과, 실패 0 | 26초 |

## 2026-11-05 다음 안건 7건 중 4건 처리 (R-82, R-91, C016, R-99, A-368)

선생님이 R-82, R-91, C016을 수용하시고 R-99는 결함 아님으로 정하셨다. R-84, R-86, R-88은 설명을 요청하셨다. R-82는 C130으로 이미 고쳐져 있어 행만 바로잡았다. R-91과 C016은 시험 4건을 먼저 바꾸어 실패를 확인한 뒤 고쳤다.

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 4,540건(499 클래스, 건너뜀 2), 실패 0 | 11분 50초 |
| PostgreSQL 관련 2개 클래스 | 통과, 실패 0 | 18초 |

## 2026-11-05 R-86 수용, R-88 결함 아님 (A-369)

선생님이 R-86을 수용하시고 R-88은 결함 아님으로 정하셨다. R-84는 발생 가능성을 물으셔서 정하지 않았다. R-86은 시험을 먼저 바꾸어 실패를 확인한 뒤 고쳤다.

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 4,540건(499 클래스, 건너뜀 2), 실패 0 | 11분 52초 |
| PostgreSQL `AttachmentServiceTest` | 통과, 실패 0 | 16초 |

## 2026-11-05 다음 10건 중 8건 처리 (R-84, C020, C038, R-42-1, R-126, R-34, R-36, R-42-3, A-370)

선생님이 여덟 항목을 모두 수용하시고 R-42-6은 설명을 요청하셨다. 시험을 먼저 바꾸거나 써서 실패를 확인한 뒤 고쳤다. R-126과 R-34는 시험을 쓴 직후 코드를 먼저 고쳐서, 고친 파일 두 개를 되돌려 시험 5건이 실패하는 것을 뒤늦게 확인했다. 전체 시험에서 옛 동작을 고정한 `SiteDataTest` 한 건이 실패해 새 동작으로 바꿨다. 그 직후 `SiteDataTest`, `DataExchangeTest` 묶음을 다시 돌릴 때 한 번 실패했다가 재실행에서 통과했다(커밋되지 않은 행을 보는 순서 의존 시험으로 보이며 원인은 추적하지 못했다).

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 4,549건(건너뜀 2), 1건 실패 후 수정 | 11분 52초 |
| PostgreSQL 관련 11개 클래스 | 통과, 실패 0 | 54초 |

## 2026-11-05 미해결 36건 재검증

선생님이 36건을 현재 코드로 다시 확인하라고 하셔서 4개 읽기 전용 에이전트가 9건씩 나눠 현재 코드와 v1.6 원본을 읽고 판정했다. 36건 중 33건은 판정이 같았다. C167은 도달 경로가 v1.6과 v2에 모두 없어 결함 아님으로, R-92는 오늘 R-86 수정으로 확장자가 있는 한글 텍스트가 보기가 되어 일부로, R-96은 일반 검색 경로가 모두 이스케이프하지 않아 재현으로 바꿨다. 설명이 틀린 R-48-3(`updated`는 R-42-3으로 채워져 목록이 비지 않는다), R-45-1 등 8건은 행에 정정을 적었다. 미해결은 35건(재현 31, 일부 4)이다. 코드 변경은 없다.

## 2026-11-05 다음 10건 중 9건 처리 (R-42-6, R-43-3, R-44-1, R-45-1, R-46-1, R-48-3, R-50-3, R-52-2, R-52-5, A-371)

선생님이 여덟 항목을 수용하시고 R-46-1은 결함 아님으로, R-50-3은 텍스트 노드 순회 대신 HTML 인코딩 보완으로 정하셨다. R-44-3은 설명을 요청하셨다. 시험을 먼저 바꾸거나 써서 실패를 확인한 뒤 고쳤다. R-44-1의 시험 두 건은 쓴 직후 코드를 먼저 고쳐서, 고친 파일을 되돌려 실패하는 것을 뒤늦게 확인했다. 검색어 강조(R-50-3)는 JS 시험(Playwright, `src/test/js/misc.test.mjs`)으로 확인했고 JS 시험은 46건이 통과했다.

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 4,557건(건너뜀 2), 실패 0 | 11분 46초 |
| PostgreSQL 관련 7개 클래스 | 통과, 실패 0 | 35초 |
| JS 시험(`node src/test/js/run.mjs`) | 46건 통과 | 약 1분 |

## 2026-11-05 다음 10건 중 9건 처리 2차 (R-44-3, R-54-6, R-56-4, R-56-6, R-56-8, R-57-5, R-58-4, R-60-8, R-62-2, A-372)

선생님이 R-56-4, R-57-5, R-58-4, R-60-8, R-62-2를 수용하시고, R-56-6은 수용에 더해 문서와 교정 스크립트를, R-56-8은 v2에서 v1.6으로 돌아가지 않으니 수용으로 정하셨다. R-44-3은 유지에 보완 스크립트와 문서를, R-54-6은 문서화만 정하셨다. R-61-8은 누구의 영역인지 물으셔서 정하지 않았다. 시험을 먼저 바꾸거나 써서 실패를 확인한 뒤 고쳤다. R-56-6, R-56-8, R-62-2는 시험을 쓴 직후 코드를 먼저 고쳐서, 고친 파일을 되돌려 시험이 실패하는 것을 뒤늦게 확인했다. 새 교정 스크립트 시험(`DataFixScriptsTest`)은 스크립트가 현재 스키마에서 실행되는지를 확인한다.

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 4,566건(건너뜀 2), 실패 0 | 12분 00초 |
| PostgreSQL 관련 8개 클래스 | 통과, 실패 0 | 1분 27초 |
| JS 시험(`node src/test/js/run.mjs`) | 46건 통과 | 약 1분 |

## 2026-11-05 다음 10건 중 7건 처리 (R-61-8, R-64-4, R-74, R-89, R-92, R-96, R-55-2, A-373)

선생님이 R-61-8(권장), R-64-4, R-74, R-89, R-92, R-96, R-55-2를 수용하셨다. R-62-6, R-44-4, R-51-2는 질문이어서 정하지 않았다. 시험을 먼저 바꾸거나 써서 실패를 확인한 뒤 고쳤고, R-61-8, R-64-4, R-74, R-89, R-92는 고친 파일을 되돌려 시험 실패를 확인했다. 전체 시험에서 옛 와일드카드 동작을 고정한 시험 5건(R-96)이 실패해 새 동작으로 바꾸고 다시 돌렸다.

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`), 5건 수정 뒤 재실행 | 4,578건(건너뜀 2), 실패 0 | 11분 53초 |
| PostgreSQL 관련 11개 클래스 | 통과, 실패 0 | 46초 |

## 2026-11-05 다음 안건 4건 처리와 3건 설명 (R-62-6, R-44-4, R-56-1, R-56-7, A-374)

선생님이 R-62-6(권장안)과 R-56-1을 수용하시고, R-44-4와 R-56-7은 결함 아님으로, R-51-2는 가장 나중 영역으로 보류하셨다. R-56-2는 빠진 테이블 목록을 알려 달라고 하셨고, R-57-4, R-61-2, R-61-5는 풀어서 보여 달라고 하셨다. R-62-6은 고치기 전에 시험 2건이 실패하는 것을 확인했고, R-56-1은 고친 파일을 되돌려 3건이 실패하는 것을 확인했다.

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 4,582건(건너뜀 2), 실패 0 | 12분 01초 |
| PostgreSQL 관련 5개 클래스 | 통과, 실패 0 | 32초 |

## 2026-11-05 남은 안건 4건 처리 (R-56-2, R-57-4, R-61-2, R-61-5, A-375)

선생님이 R-56-2를 사용자 편의, 이슈와 글, 연동, 감사 테이블과 컬럼 추가로 정하시고, R-57-4는 현행 유지(결함 아님), R-61-2는 허용하지 않음(문서화), R-61-5는 지금 시점부터로 정하셨다. 내보내기와 가져오기 표가 69개에서 83개가 되었고, 새 테이블이 표에서 빠지면 실패하는 시험을 더했다. 이 작업 중 `POSTING_COMMENT`의 `project_id`가 가져오기에 없어 NOT NULL 위반으로 테이블이 실패하던 기존 문제도 찾아 고쳤다. R-61-5와 R-56-2는 코드를 되돌려 시험이 실패하는 것을 확인했다(각각 3건, 8건).

| 범위 | 결과 | 소요 시간 |
|---|---|---|
| H2 전체(`cleanTest test`) | 4,586건(건너뜀 2), 실패 0 | 11분 55초 |
| PostgreSQL 관련 5개 클래스 | 통과, 실패 0 | 36초 |


## 2026-11-06 화면 배치 v1.6 맞춤(A-377)

`_page.scss` 보정과 `layout.test.mjs` 시험 8건 추가(보정 전 7건 실패 확인). 전체 화면 비교(구조 요소 차이 972건에서 294건, 입력 요소 폭 차이 1,009건에서 451건)는 한 번에 약 10분이 걸렸다. 남은 차이는 `decisions.md` A-377에 적었다.


## 2026-11-06 Mercurial(X-7) 설계 보고서

Git이 닿는 곳을 전수 조사했다(JGit 파일 37개, 저장소 열기 41곳, 종류 비교 39개 파일 75줄, `@IsOnlyGitAvailable` 37곳). hg4j 1.1.0의 기능과 `next` 브랜치의 이전 시도(P3-12, P3-33)를 읽고 [architecture/mercurial-plan.md](architecture/mercurial-plan.md)에 공통화 계획과 단계, 위험을 적었다. 결정 질문 7개는 D-86(대기)에 올렸다. 구현은 시작하지 않았다.


## 2026-11-06 Mercurial 설계 보고서 정정

선생님이 hg4j에 있다고 지적해 다시 확인했다. 병합 커밋 저장은 `GraftInMemory.commit`(두 번째 부모 지원, `RebaseCommand`가 사용)에 이미 구현되어 있고 공개 진입점만 없다. bookmark 변경은 `registerPrePushkeyHook`, `registerPostPushkeyHook`가 이미 있다. 처음 조사에서 이름 몇 개로만 검색해 "없다"고 쓴 것이 오류였다. `mercurial-plan.md`와 D-86, 아티팩트를 고쳤다.


## 2026-11-06 hg4j 담당 세션 회신 반영

`hg-da` 세션이 훅 계약(`postChangegroup`의 `nodes` 목록, pushkey의 `namespace`, `key`, `old`, `new`)과 SSH 서버의 동일한 훅 지원, 폴더 한 단계 걷기가 없음을 확인해 회신했다. `mercurial-plan.md` 4.1절에 옮겼다. 병합 커밋 공개 진입점은 선생님의 진행 결정을 기다린다.


## 2026-11-06 hg4j 훅 실측 보충

`hg-da` 세션이 재푸시 실험으로 확인했다: 이미 있는 체인지셋만 담긴 번들에서도 `postChangegroup` 훅이 불리고 `nodes`가 이미 있던 노드를 담는다(실제 hg는 훅을 실행하지 않는다). Yona의 푸시 이벤트 변환기는 `nodes`를 푸시 전후 `heads`로 걸러 쓴다. `mercurial-plan.md` 4.1절에 반영했다.


## 2026-11-06 로드맵 X-47 추가

열린 upstream PR 9건을 `next2`와 대조해(처리할 것 0건) #849, #854, #855를 설계 참고로 분류하고, 선생님 지시로 로드맵에 X-47(저장소 종류와 무관한 커밋 후 처리, SVN 커밋 후 처리)을 올렸다. 공통화는 X-7 선행 정리 3단계와 함께 한다.


## 2026-11-06 hg4j 병합 커밋 진입점 구현 보고 반영

`hg-da` 세션이 `MergeCommitCommand`를 구현하고 시험을 마쳤다고 보고했다(실제 `hg`와 노드 해시 일치, 동시 푸시 잠금 시험 포함). 아직 커밋, 버전 올리기, 게시는 하지 않아 로컬 작업 트리에만 있고 1.2.0 후보이다. 이름 바꿈 추적이 없고, `TreeMergeCommand`가 한쪽 삭제와 다른 쪽 수정을 충돌로 보고하도록 바뀌었으며, changegroup 훅이 새 체인지셋이 있을 때만 불리고 `nodes`에 새 것만 담기게 고쳐졌다. `mercurial-plan.md` 4.1, 4.2절과 D-86 4번을 갱신했다.


## 2026-11-06 hg4j 1.1.1 게시 확인

선생님이 hg4j 변경이 1.1.1로 올라갔다고 알려 확인했다. hg4j 저장소의 커밋 `a545b7b`와 태그 `v1.1.1`, Gradle Plugin Portal의 플러그인 마커 1.1.1과 라이브러리 jar(`MergeCommitCommand`, `MergeCommitResult` 포함)를 확인했다. Maven Central 메타데이터는 확인 시점에 1.1.0까지였고 1.1.1 jar는 404였다. `mercurial-plan.md`와 D-86 4번의 버전 표기를 1.1.1로 고쳤다.


## 2026-11-06 hg4j 1.1.1 의존성 추가와 재검토

선생님 지시로 `build.gradle.kts`에 hg4j 의존성을 더했다. (1) 저장소: Gradle Plugin Portal(`https://plugins.gradle.org/m2/`)을 `io.github.search5.hg4j` 그룹으로만 한정해 더했다(Maven Central에 1.1.1이 반영되면 지운다). (2) `implementation("io.github.search5.hg4j:hg4j:1.1.1")`. (3) 시험 `Hg4jDependencyTest`: 병합 커밋 클래스, HTTP와 SSH 서빙 클래스, sshd 두 모듈의 버전 일치 3건(먼저 실패 확인). **재검토에서 발견한 문제:** hg4j가 `sshd-common` 2.20.1을 직접 요구하는데 Spring의 버전 관리가 `sshd-core`를 2.15.0으로 고정해, 실행 클래스패스에 core 2.15.0과 common 2.20.1이 섞여 올라왔다(내장 SSH 서버의 위험). 두 모듈을 hg4j가 시험한 2.20.1로 맞췄다. SSH 시험 포함 101건 통과. 전체 H2 시험은 이어서 돌린다.


## 2026-11-06 hg4j 1.1.1 Central 확인과 전체 시험

선생님이 Maven Central에 1.1.1이 올라왔다고 알려 확인했다(메타데이터 `release` 1.1.1, jar 200). 임시로 더한 Plugin Portal 저장소 블록을 지우고 `--refresh-dependencies`로 Central 단독 해결과 `Hg4jDependencyTest`를 확인했다. 전체 H2 시험(`cleanTest test`): 4,589건(건너뜀 2), 실패 0, **11분 54초**(저장소 블록을 지우기 전 설정으로 돌렸고, 의존성 해결과 위 시험만 지운 뒤 다시 확인했다). sshd 두 모듈을 2.20.1로 맞춘 변경 포함.


## 2026-11-06 D-86 확정

선생님이 D-86의 7개 질문을 모두 권장안으로 수용했다(bookmark, `Mercurial`, 병합 커밋부터, 게시된 hg4j, 공통화 먼저, 대상 선택 상자, GPG는 뒤로). 로드맵 X-7을 진행 중으로 바꾸고 공통화 1단계를 시작한다.


## 2026-11-06 Mercurial 공통화 1단계(1a, 1b)

`@IsOnlyGitAvailable`을 `@RequiresVcs(능력)`으로 바꾸고(1a) 웹과 도메인의 기능 확인용 `vcs ==` 비교를 `VcsType`/`VcsCapability` 질의와 템플릿용 `VcsSupport`로 바꿨다(1b). 새 시험 `VcsTypeTest`(능력 선언), 접근 검사 시험의 어노테이션 이름 갱신. 전체 H2 시험(`cleanTest test`): 4,598건(건너뜀 2) 실패 0, **11분 57초**. 백엔드 호출 분기는 2단계의 몫으로 남겼다.


## 2026-11-06 Mercurial 공통화 2단계(2a~2e)와 QR 시험 불안정 수정

종류별 구현 등록부 `VcsBackends`를 두고 수명(2a), 커밋 읽기(2b), 코드 읽기(2c), 파일 텍스트와 README(2d), 브랜치와 태그(2e)를 역할별 계약과 Git, Subversion 구현으로 나눴다. `openRepository`는 `openGitRepository`로 이름을 바꿔 Git 전용 하위 시스템만 쓰게 하고 남은 호출 지점을 `GitDependencyGuardTest`로 지킨다. 새 시험: `VcsBackendsTest`, `GitDependencyGuardTest`. 전체 H2 시험(`cleanTest test`)은 4,610건(건너뜀 2) 중 1건이 실패했고 **11분 45초**였다. 실패는 2단계와 무관한 `QrCodeTest`(무작위 비밀값 500회 중 가끔 1차원 바코드로 잘못 읽힘)였다. 원인은 시험의 판독기가 모든 형식을 시도한 것이고, `MultiFormatReader.decode(image)`가 미리 준 형식 설정을 지우므로 판독 때마다 `POSSIBLE_FORMATS=QR_CODE`를 넘기도록 고쳤다. 고친 뒤 15회 연속 통과했다. 전체를 다시 돌리지는 않았다.


## 2026-11-06 Mercurial 공통화 3단계(푸시 이벤트 중립화)

푸시 전 검사(`PushPolicy`)와 푸시 뒤 처리(`PushEvents`)를 JGit 타입에서 떼어 `RefUpdate` 목록만 받게 했다. `GitHooks`는 JGit 훅을 연결하는 어댑터로 줄었고, `Ruleset.pushViolation`과 `PostReceiveJobs`도 종류와 무관한 타입을 쓴다. 새 시험 `RefUpdateTest`, `PushPolicyTest`, `PushEventsTest`(`hg` 이름의 감사 기록 확인). 전체 H2 시험(`cleanTest test`): 4,618건(건너뜀 2) 실패 0, **11분 42초**.


## 2026-11-06 Mercurial 공통화 4단계(diff, 서빙 앞단, 종류 변경 대상)와 X-47 이름 정리

X-47(1)의 남은 일로 `PostReceiveJobs.CommitDetail`을 중립 `PushedCommit`(`domain/vcs`)으로 옮겼다. 4a: 변경 목록과 파일 내용 읽기를 `DiffReader`(`GitDiffReader`)로 나누고 `DiffService`는 종류와 무관하게 글 비교만 한다(`FileDiff`의 변경 종류와 모드는 중립 타입). 4b: `VcsServingGate`가 HTTP Basic 인증, 토큰 범위, 401과 403을 맡고 `GitHttpController`는 프로토콜만 남았다. 4c: `ProjectVcsService.targets`와 `change(project, target)`, 폼의 `targetVcs` 매개변수(대상을 주지 않으면 v1.6처럼 번갈아 바꿈). 새 시험 `DiffServiceContentTest`, `VcsServingGateTest`와 `ProjectVcsServiceTest`, `ProjectChangeVcsTest`의 추가분. 처음 전체 시험에서 `AuditCoverageTest`가 한 건 실패했다(`change(project)`가 감사 기록을 직접 남기지 않고 다른 메서드를 부르는 구조): 기본 인수를 가진 메서드 하나로 합쳐 고쳤다. 고친 뒤 전체 H2 시험(`cleanTest test`): 4,634건(건너뜀 2) 실패 0, **11분 59초**.


## 2026-11-06 Mercurial 5단계(읽기, 소단계 5a~5e) 완료

전체 9단계 중 5단계를 마쳤다. hg4j로 저장소 수명, 커밋 이력, 코드 보기, README, 이름표(브랜치)와 태그, diff를 읽고, 프로젝트 만들기와 종류 변경 화면, 빈 저장소 안내, 복제 주소를 연결했다. 전체 H2 시험(`cleanTest test`): 4707건(건너뛴 수는 기록이 깨져 알 수 없다) 실패 0, **13분 0초**. 구현 판단은 A-378. 다음은 6단계(HTTP와 SSH 서빙, 푸시 전후 처리).

5단계 화면 확인(Playwright, 한 번): 실제 서버(포트 19300)에서 `tester`로 Mercurial 프로젝트를 만들고 빈 저장소 안내(`hg clone`, `hg push`), 실제 `hg`로 만든 커밋의 코드 목록, 커밋 보기(diff), 태그(지우기 단추 없음), 종류 변경 선택 상자를 확인했다. 선택 상자가 안내 목록과 겹쳐 같은 상자 안으로 옮겼고, 선택을 바꾸면 안내 문구가 갈아 끼워지는 것을 확인했다.

## [2026-11-06] build | X-7 6단계(Mercurial 서빙) 전체 H2 시험

세 번 돌렸다. 1차 약 13분(9건 실패: HTTP 서빙을 스프링 라우트로 두어 `cmd`가 없는 요청이 라우트 없는 주소와 겹칠 때 404와 슬래시 이동 대신 500), 2차 13분 21초(1건 실패: 필터가 `request.getParameter`로 쿼리를 읽다 퍼센트 인코딩 오류에서 예외, 기존 400을 가로챔), 3차 13분 18초(전부 통과). 고친 내용: 라우트를 서블릿 필터(`HgHttpFilter`)로 바꾸고 쿼리 문자열을 직접 훑는다. 교훈: 새 경로나 필터를 더하면 라우트 시험 묶음(`TrailingSlashRedirectTest`, `SiteSecretTest`, `OptionsRequestTest`, `MalformedParametersTest`, `AttachmentControllerTest`)을 전체 시험 전에 먼저 돌린다. PostgreSQL은 이번에도 돌리지 않았다.

## [2026-11-06] build | X-7 7단계(포크, 가져오기, REST, 지표) 전체 H2 시험

13분 45초, 4,754건(건너뜀 2), 실패 0. 한 번에 통과했다(6단계에서 얻은 교훈대로 구현 직후 라우트 시험 묶음을 먼저 돌렸다). 화면 확인(Playwright)에서 가져오기 화면의 문구가 Mercurial을 골라도 Git이던 결함을 찾아 고쳤고, 포크 시험에서 hg4j `tags()`가 서버 저장소에서 비어 보이는 결함을 찾아 우회와 보완 요청을 했다. PostgreSQL은 이번에도 돌리지 않았다.

## [2026-11-06] build | X-7 8단계(풀 리퀘스트) 전체 H2 시험

14분 28초, 4,788건(건너뜀 2), 실패 0. 한 번에 통과했다. hg4j를 `includeBuild`(D-89)로 함께 컴파일해 7단계(13분 45초)보다 40초쯤 더 걸렸다. Git 풀 리퀘스트 관련 시험 338건은 8a의 구조 분리 뒤에도 그대로 통과했다. 화면 확인(Playwright)에서 Mercurial 포크의 새 풀 리퀘스트 화면이 병합 가능 여부를 보여 주는 것을 확인했다. 작업 중 찾은 문제: `PullCommand`가 보내는 쪽 이름표를 받는 저장소에 반영해 병합 전에 `main`이 앞서 나가는 것(번들 전달로 해결), hg4j `gradleApi()` 누출(hg4j 담당 세션이 고침). PostgreSQL은 이번에도 돌리지 않았다.

## [2026-11-06] build | X-7 9단계(LFS, 데이터 교환, GPG) 전체 H2 시험

1차 15분 24초, 실패 1건(`LegacyBootstrapLintTest`: 새 LFS 화면 템플릿이 Bootstrap 2의 `well` 표기를 써서 낡은 표기 점검에 걸림 → BS5 표기로 고침). 이어서 hg4j 훅 순서 수정(`dd32851`)을 반영하고 이름표 이동 종류 판정을 정확한 판정으로 되돌렸다(진짜 강제 푸시 시험 추가). 최종 전체 시험은 아래에 기록한다. hg4j는 아직 `includeBuild`(D-89). PostgreSQL은 이번 X-7 전체에서 돌리지 않았다.

최종 전체 H2 시험(X-7 9단계, hg4j 훅 순서 수정 반영): 15분 33초, 4,812건(건너뜀 2), 실패 0. 단계별 전체 시험은 5단계 13분, 6단계 13분 18초, 7단계 13분 45초, 8단계 14분 28초, 9단계 15분 33초로 늘었다(시험과 hg4j 함께 컴파일). PostgreSQL은 X-7 전체에서 돌리지 않았다.

## [2026-11-06] build | hg4j 우회 정리 뒤 전체 H2 시험

15분 28초, 4,812건(건너뜀 2), 실패 0. 우회 네 가지를 hg4j 정식 기능으로 바꿨다: 태그 읽기(`TagsCommand.setReadFromHeads`), 풀 리퀘스트 번들 범위(`BundleCommand.setDestination`), 푸시 거절 사유(`HgHookAbortException`), 포크와 가져오기 뒤 dirstate 삭제(hg4j `PullCommand`가 원본처럼 dirstate를 건드리지 않게 고쳐져서 걷음, `c583a0c`). 남은 일: hg4j 1.1.2 배포 뒤 `includeBuild` 제거(D-89), PostgreSQL 시험.

## [2026-11-07] build | Mercurial LFS 수명 주기 보완

LFS 파일이 있는 저장소의 포크가 해시 불일치로 실패하는 것을 점검 중 찾았다(Git LFS는 처음부터 포크 시험이 있었다). hg4j 수정 jar를 임시로 얹고 본문 복사(`HgLfsBlobs`)와 `HgLfsLifecycleTest` 5건을 추가했다. 관련 시험 329건 통과(4분 23초). 전체 H2 시험은 15분 24초, 4,817건(건너뜀 2) 전부 통과.

## [2026-11-07] build | 사이트 LFS 끄기를 Mercurial에 적용

원본 hg 7.2.4 `lfs`에는 서버 쪽 끄기(`experimental.lfs.serve`)만 있고 최대 크기와 용량 한도는 없어(hg4j 세션 확인), 선생님이 "끄기만 적용"을 고르셨다. hg4j에 `HgHttpWireServer.setLfsServing` 추가를 요청해 받은 임시 jar로 `HgHttpFilter`에 연결했고 사이트 LFS 화면에 안내 문구를 더했다(A-384). 전체 H2 시험은 15분 28초, 4,818건(건너뜀 2) 전부 통과.

## [2026-11-07] build | Mercurial LFS 코드 화면 점검

Git LFS 15개 기능을 hg4j 세션이 원본 hg와 대조했다(hg4j에 빠진 부분 없음). 코드 화면의 LFS 안내는 처음에 빠진 부분으로 보았으나, 시험으로 Mercurial 파일 읽기가 본문을 풀어서 보여 주는 것을 확인해 만들지 않았고 `HgLfsCodeBrowserTest` 2건으로 지킨다(A-385).

## [2026-11-07] build | Mercurial 지원 누락 점검과 보완

선생님 요청으로 Mercurial 지원에서 놓친 기능을 점검했다. Playwright 확인 중 사이트 LFS 화면의 이름과 사용량 집계 누락(A-386)을 찾았고, 코드를 훑어 마크다운 커밋 번호 링크 누락(A-387)과 Git에만 있는 두 추가 기능(줄 코멘트 스레드, 태그 관리)을 찾았다. 선생님이 둘 다 Mercurial에도 만들기로 결정해 줄 코멘트 스레드는 구현했고(A-388), 태그 관리는 원본 hg도 작업 폴더 없는 저장소에서는 거절하므로 hg4j에 새 명령을 요청하지 않고(철회) 임시 작업 사본으로 구현했다(A-389).

전체 H2 시험은 16분 5초, 4,831건(건너뜀 2) 전부 통과(태그는 hg4j `TagCommand` 사용 구현으로 확인).

## [2026-11-07] build | Mercurial 지원 누락 점검의 이어진 확인

커밋 댓글과 풀 리퀘스트 줄 댓글, 푸시 알림, 프로젝트 홈 이력을 Mercurial에서 시험으로 확인했다(Git과 같게 동작). 짧은 커밋 번호가 태그 목록과 diff 머리글에서 7자로 나오던 것을 종류별 길이(Mercurial 12자)로 고쳤다(A-390). 전체 H2 시험은 16분 33초, 4,837건(건너뜀 2) 전부 통과.

## [2026-11-07] build | X-7 전체 PostgreSQL 시험

`-Dyona.it.db=postgres`(Testcontainers 재사용 컨테이너 `postgres:16`)로 전체 시험을 돌렸다: 17분 52초, 4,837건(건너뜀 2), 실패 0. 같은 상태의 H2 전체 시험은 16분 33초였다. 이로써 X-7(Mercurial)의 H2와 PostgreSQL 시험이 모두 통과했다. 남은 일은 hg4j 1.1.3 공개 뒤 임시 수정본 jar를 걷는 것뿐이다.

## [2026-11-07] ingest | JS 라이브러리 업그레이드 계획

선생님 요청으로 서빙되는 JS 라이브러리(`static/assets`)의 현재 버전과 npm 최신 버전을 조사해 계획서(`architecture/js-upgrade-plan.md`)를 썼다. 코드는 바꾸지 않았다. Bootstrap 5.3.8은 이미 최신이고, 위험이 큰 것은 select2 4.x, marked, jQuery 4이다. 결정 질문은 계획서 7절에 있다.

## [2026-11-07] build | Mercurial 병합 방식 세 가지 화면 수준 확인

선생님이 Git에 있던 병합 방식 세 가지와 가능 여부 표시가 Mercurial에도 있는지 확인하라고 하셨다. 도메인 시험은 이미 있었고 화면, REST, 설정 시험이 없어 `HgMergeMethodWebTest` 11건을 더했다. 모두 통과했고 고칠 코드는 없었다(A-391). 전체 시험은 다음 실행에 포함된다.

## [2026-11-07] ingest | JS 업그레이드 계획 보강

jQuery 플러그인의 제거 대상 API 사용을 세어 jQuery 4가 플러그인 약 열 개의 교체와 묶임을 확인했다(3.7.1 권장). `marked.js`가 서버 렌더(Nashorn), 브라우저, 시험 기준에 byte 단위로 같은 파일 세 벌이라 올리면 서버 렌더가 v1.6과 달라진다는 것을 찾아 계획과 D-91에 적었다. 선생님 답변(select2 마지막 단독, 정리는 목록 먼저, marked 최신)을 반영했다.

## [2026-11-07] ingest | jQuery 의존 라이브러리 상위 버전 검토

선생님 요청으로 플러그인 열여덟 개의 npm 최신 버전과 jQuery 4 선언, 앱의 사용 횟수를 조사해 계획서에 표로 넣었다. At.js는 jQuery 4를 제외 선언(`<4.0.0`)하고 유지가 끝났으며 jquery.tmpl(12파일)과 Jcrop은 후속이 없거나 다른 라이브러리로 바꿔야 해서 jQuery 3.7.1을 권장한다. marked는 브라우저와 서버를 함께 올리기로 결정되었다(D-91). `.validate(`, `$.cookie`, `.dynatree(` 호출이 없어 보여 정리 후보에 올렸다.

## [2026-11-07] lint | JS 업그레이드 계획의 jQuery 4 평가 정정

선생님이 올릴 버전들이 jQuery 4를 지원하는지 물으셔서 공식 4.0 업그레이드 가이드의 제거 목록을 확인했다. `.bind`와 `.unbind`는 제거 목록에 없어 앞서 이를 제거 대상으로 세어 비용을 크게 잡은 것을 정정했다. 올릴 새 버전의 배포 파일을 내려받아 같은 목록으로 검사했다(jquery-pjax, At.js, event.drag, magnific-popup만 제거 API 사용). jQuery 4 단계는 치환 위주의 중간 크기 일이고 권장은 3.7.1 먼저 이어서 4.0.0이다.

## [2026-11-07] ingest | JS 라이브러리 대체 후보 조사

선생님 요청으로 없어지는 라이브러리의 대체와 유틸리티성 라이브러리의 경량 대체를 조사해 `architecture/js-library-alternatives.md`에 저장했다(코드는 바꾸지 않음, 미결정). jquery.tmpl은 템플릿 18블록의 `${}` 63개가 모두 단순 변수 참조라 문법을 유지한 채 바꿀 수 있고, underscore는 앱이 직접 호출하지 않는다는 것을 확인했다.

## [2026-11-07] build | JS 라이브러리 첫 묶음 업그레이드(D-91, A-392)

jQuery 3.7.1과 jQuery UI 1.14.2 효과 묶음, 손대지 않은 벤더 파일(autosize 6.0.1, NProgress 0.2.0 JS, Popper 2.11.8, Tippy.js 6.3.7, video.js 7.21.2, moment 2.31.0)을 올렸다. 확인: 전 화면 순회 비교(`jq331` 옛 상태 약 29분, `jqall` 새 상태 약 30분, 136화면, 새 문제 0, 실패 1건은 옛 상태에도 있던 `help-uikit` 404), Playwright 직접 확인 22개 항목(마이그레이션 화면의 AngularJS 1.5.8과 jQuery 3.7.1 조합 포함, 처음 시험은 화면이 GitHub로 이동해 잘못 실패했고 외부 이동을 막아 바로잡음). 전체 H2 시험 16분 20초, 4,856건(건너뜀 2): 첫 실행에서 `MigrationPageTest` 1건이 v1.6의 jQuery 1.9.0을 고정한 기대값 때문에 실패해 3.7.1로 고치고(의도된 차이로 `differences-from-v16.md`에 기록) 관련 66건을 다시 통과했다. 커밋은 둘로 나눴다(jQuery와 jQuery UI, 나머지 벤더 파일). 첫 커밋은 중간 상태(`yona-layout.js`를 옛 NProgress로 만든 것)에서 시험 42건을 통과한 것을 확인했다. 이번에 올리지 않은 것과 다음 단계는 `architecture/js-upgrade-plan.md` 0절에 있다.

## [2026-11-07] build | JS 벤더 파일 정리(A-393)

선생님 지시로 옛 파일과 쓰이지 않는 벤더 파일을 지웠다. 지우기 전에 후보마다 참조를 모두 검사했고 참조가 0곳인 14개만 `git rm`했다. 앞서 "호출 없음"이라 적었던 zclip(복사 버튼 2곳), cookie(템플릿 3곳이 로드), validation과 placeholder(번들 입력)는 검사에서 일부가 틀린 것으로 드러나 지우지 않았다. 지운 파일은 `JsLibraryVersionsTest`가 지킨다(먼저 실패를 확인한 뒤 삭제). 관련 시험 50건 통과(전체 H2 시험은 다시 돌리지 않았다: 참조 0곳을 `src/main`과 `src/test`까지 검색해 확인했다).

## [2026-11-07] build | 복사 단추 현대화와 zclip 제거(A-394)

선생님 지시로 Flash 기반 zclip 파일(`jquery.zclip.min.js`, `ZeroClipboard.swf`)을 지우고 복사 코드를 `navigator.clipboard`와 `execCommand` 대체 경로를 쓰는 도우미 `yona.Clipboard`로 바꿨다(번들은 지시대로 건드리지 않음). 코드 이력의 커밋 번호 복사 단추가 v1.6부터 `new Clipboard`의 `Illegal constructor`로 실패해 온 결함을 옛 jar에서 재현하고 함께 고쳤다(R-132). 관련 시험 116건과 Playwright 직접 확인을 통과했다. 전체 H2 시험은 돌리지 않았다.

## [2026-11-07] build | JS 번들 도구를 vite로 교체하고 yobi 이름을 yona로 변경(D-92, D-93, A-395~A-397)

선생님 지시로 (1) 번들 3개를 만드는 도구를 Closure Compiler에서 vite 8.3.0(이어 붙이기 플러그인)으로 바꾸고(`build-tools/js-bundle/`, 재현성 확보, 번들 크기 `yona-layout.js` 121KB에서 104KB, `yona-common.js` 113KB에서 90KB), (2) JS 전역 이름 `yobi`, `$yobi`와 `yobi.*.js` 파일 84개를 `yona`로 바꾸고, (3) 서버 쪽 쿠키, 인증 영역, 웹훅 User-Agent, 백업 파일명, Mercurial 예약 이름표, Git 숨은 참조를 `yona`로 바꾸었다(Git 이전은 `tools/migrate-git-refs.sh`). 시험을 먼저 만들어 실패를 확인했다(Node 시험 7건, `YobiNamespaceRemovedTest`, `GitRefsMigrationScriptTest`). 확인: 전체 H2 시험 4871건 통과(19:11~19:27, 16분 12초), 전 화면 순회(`yonarename`, 약 3분) 옛 상태 `jqall`과 비교해 새 문제 0, 상호작용 순회(`yonarename-i`, 29분 45초) 135/136(실패 1건은 옛 상태에도 있던 `help-uikit` 404). 해결한 실수: 시험 코드의 Kotlin 문자열 보간으로 컴파일 오류 1회, 기대 파일(`yobi.css`)이 소스 트리에 없다는 시험 가정 오류 1회.

## [2026-11-07] build | 번들 도구 정리와 clipboard.js 2.0.11 교체(A-398)

선생님 지시("1,2 진행")로 `compiler.jar`와 옛 `minify-js.sh`를 지우고, 번들 안의 clipboard.js를 2.0.0에서 2.0.11로 올리고, 쓰이지 않는 `jquery.validate.js`와 `jquery.placeholder.min.js`(와 그 초기화 호출)를 뺐다(`yona-common.js` 90,148에서 66,524 바이트). 시험을 먼저 만들어 실패를 확인했다. 확인: 전체 H2 시험 통과(20:13~20:29, 16분 17초), 전 화면 순회 `clip2`를 직전 `yonarename`과 비교해 새 문제 0, Playwright 직접 확인(ClipboardJS 2.0.11이 실제 클립보드에 쓰고 `success` 이벤트가 옴, `$.fn.placeholder`와 `$.fn.validate`는 없고 `FormValidator`는 있음, 입력 칸 placeholder 속성이 기본 지원으로 보임, 새 콘솔 오류 없음).

## [2026-11-07] build | select2 3.4.5를 4.1.0으로 올림(D-95, A-399)

선생님이 jquery.tmpl의 Mustache 교체(D-94) 전에 select2를 먼저 옮기라고 하셔서(D-95) 계획(`architecture/select2-upgrade-plan.md`)을 세우고 진행했다. 공식 4.1.0과 Bootstrap 5 테마로 올리고, `yona.ui.Select2.js`를 다시 쓰고, 숨은 input 5곳을 `<select>`로 바꾸고, 호출부 12개 파일과 SCSS(3.x 규칙 약 350줄)를 4.x에 맞췄다. 시험을 먼저 만들어 실패를 확인했다(정적 `Select2UpgradeTest` 6건, Playwright `select2.test.mjs`). 이름 변경과 jQuery 교체 때 놓친 `src/test/js` 53건 실패도 먼저 고쳤다. 확인: 전체 H2 시험 22:51~23:08(16분 26초, 4,876건 중 1건 실패는 `form-select` 누락을 고쳐 통과), JS 시험 75건 통과, Playwright 직접 확인 23건 통과, 전 화면 순회 `select2b` 23:16~23:18(2분 23초)이 직전 `clip2`와 비교해 새 문제 0(135/136, 기존 `help-uikit.anon` 404). 순회 첫 실행에서 `pulls-sent`의 `#contributors` 방어 오류를 찾아 시험을 먼저 만들고 고쳤다. 상호작용 순회(`--interact`)는 돌리지 않았다. 다음은 선생님 지시에 따라 Mustache 교체(D-94)이다.

## [2026-11-07] build | jquery.tmpl을 Mustache로 교체(D-94, A-400)

선생님이 select2 다음에 진행하라고 하셔서(D-94) jquery.tmpl 1.0.0을 Mustache 4.2.0으로 바꿨다. `$yona.render`와 `$yona.renderElement`를 `yona.Common.js`에 두고, jquery.tmpl에 기댄 호출 약 22곳과 템플릿 블록 13개와 인라인 문자열 템플릿을 옮기고 `jquery.tmpl.js`를 지웠다. 이스케이프는 jquery.tmpl과 같은 규칙으로 걸어 같은 HTML이 나오게 했다(R-133에 `&` 미이스케이프 결함을 기록). Yona 자체 도우미 `$yona.tmpl`은 그대로 두었다. 시험을 먼저 만들어 실패를 확인했다(`template.test.mjs`는 jquery.tmpl의 실제 출력을 기대값으로 함, `MustacheMigrationTest`, 번들 시험). 순회에서 번들이 입력보다 오래된 것(빈 템플릿 방어를 넣기 전에 번들을 만듦)을 찾아 "커밋된 번들이 현재 입력의 결과와 같다" 시험을 더하고 고쳤다. 확인: 전체 H2 시험 23:28~23:44(16분 29초) 통과, JS 시험 82건, 번들 시험 8건, Playwright 직접 확인 26건, 전 화면 순회 `mustache2` 23:51~23:53(2분 24초)이 직전 `select2b`와 새 문제 0(135/136, 기존 `help-uikit.anon` 404). 상호작용 순회는 돌리지 않았다. 다음 단계는 `js-upgrade-plan.md`의 남은 라이브러리 업데이트(Yona가 고친 벤더 파일의 패치 이식 등)와 jQuery 4이다.

## [2026-11-08] build | jquery-pjax를 htmx 2.0.11로 교체(D-96, A-401)

선생님이 "htmx로 pjax를 대체하자"고 하셔서(D-96) 목록 화면의 영역 교체를 htmx로 바꿨다. 먼저 사용처를 확인해 pjax는 전 화면 이동이 아니라 이슈 목록, 내 이슈, 풀 리퀘스트 목록, 조직 목록의 `div[pjax-container]` 교체뿐임을 바로잡았다(이전 위키의 "전 화면 이동"은 잘못). 시험을 먼저 만들어 실패를 확인했다(정적 `PjaxToHtmxTest` 6건 모두, `src/test/js/htmx.test.mjs` 13건 중 10건). 이전 동작과의 나란한 비교(pjax 기준 jar와 20개 시나리오)에서 회귀 2건을 찾아 고쳤다: (1) htmx의 속성 정착(settling)이 select2 원본 select의 `select2-hidden-accessible`을 지우던 문제(`attributesToSettle=[]`로 해결, 공식 문서화된 설정), (2) 조직 풀 리퀘스트 목록이 이전에 없던 부분 교체를 하게 된 문제(되돌림, R-136). 이전 동작에서 v1.6 결함 둘도 찾아 `refactoring-backlog.md`에 적었다(R-134 `_pjax`가 엑셀 링크에 섞임, R-135 pjax 대체 경로의 `rxTrim` TypeError). 서버 계약(`X-PJAX`, `X-Requested-With`, 조각 응답)은 바꾸지 않았다. 확인: 전체 H2 시험 첫 실행 08:40~08:56(16분 20초, 4,887건 통과, 실패 0), 마지막 수정 뒤 두 번째 실행 09:16~09:32(16분 22초, 4,892건 중 4,890건 통과와 2건 건너뜀, 실패 2건은 같은 날 만든 구현 전의 `V16DeadScriptRemovalTest`로 의도한 것), JS 시험 107건, 번들 시험 8건, 실제 앱 Playwright 44건(Chromium과 Firefox, 소요 약 35초), 전 화면 순회 `htmx2`(2분 25초) 새 문제 0, 이전 동작 비교 20개 시나리오(소요 2분 40초) 14개 일치와 나머지 6개의 의도한 차이. WebKit은 시스템 의존 패키지가 없어 확인하지 못했다. 상호작용 순회는 돌리지 않았다.

## [2026-11-08] build | v1.6의 죽은 JS 삭제(D-97, A-402)

선생님이 select2 작업에서 남겨 둔 정리 후보를 "지워"라고 하셔서(D-97) 지웠다. v1.6 git 이력으로 생긴 때와 쓰이지 않게 된 때를 밝혔다(`forceChange`와 `nonMember`와 `assignee.user.id` 핸들러는 2017-08-05, 프로젝트 라벨 편집은 2017-01-12). `yona.project.Home.js`는 474줄에서 154줄이 되었다. 시험을 먼저 만들어 실패를 확인했다(정적 2건 실패, 살아 있는 동작 JS 4건은 전후 모두 통과). 확인: 정적과 관련 Kotlin 시험 통과, JS 시험 107건, 실제 앱 Playwright(select2 26건, 프로젝트 홈 5건). 승인 대기 후보로 `#repositoryURL`(v1.6에서도 2013년에 사라진 요소)을 새로 찾았다. 전체 H2 시험은 이어지는 표지 이름 변경, 서버 계약 변경, select2 정리까지 마친 뒤 한 번 돌린다.

## [2026-11-08] build | pjax 이름을 마크업 표지와 서버 계약에서도 없앰(D-98, A-403)

선생님이 "pjax 안 쓰니까 바꿔야 한다", "서버 계약도 바꿔줘"라고 하셔서(D-98) 표지 `pjax-container`, `pjax-filter`, `pjax-page`를 `list-container`, `list-filter`, `list-page`로 바꾸고 죽은 `data-pjax`는 지웠다. 서버는 `X-PJAX`와 `format=pjax` 대신 htmx의 `HX-Request`와 `format=fragment`를 쓴다(`AjaxRequests.isPjax`는 `isHtmx`). 시험을 먼저 만들어 실패를 확인했다(Kotlin 컴파일 실패, JS 시험 실패). 확인: 관련 Kotlin 시험 163건 통과, JS 107건, 번들 8건, 실제 앱 Playwright 44건(소요 약 35초), 순회 `contract`(2분 24초) 새 문제 0, 같은 데이터 사본에 이전과 이후 jar를 병렬로 돌린 순회 `pre`와 `post`(약 3분) 픽셀 비교 23장이 1~50픽셀 차이. 첫 픽셀 비교에서 이슈 보기 높이가 53px 늘어 보였으나 원인은 이름 변경이 아니라 내가 돌린 select2 확인 스크립트가 기준 데이터를 바꾼 것이었다(데이터가 다른 비교는 쓰지 않는다). 전체 H2 시험은 select2 정리까지 마친 뒤 한 번 돌린다.

## [2026-11-08] build | select2 공식 번역 적용과 폭 임시 처리 제거(D-99, D-100, A-404)

선생님이 select2 번역을 v1.6에 억지로 맞추지 말고 최신을 쓰라고 하셨고(D-99), 레이아웃이 content-box에서 바뀌었다면 임시 처리를 걷되 화면은 달라지면 안 된다고 하셨다(D-100). 조사해 보니 select2 3.4.5 CSS도 border-box였고 content-box는 Yona의 자체 규칙이었으며 4.1.0 작업에서 이미 걷었다. 남은 폭 맞춤 규칙(`.fullsize !important` 11곳, 브랜치 `220px !important`)을 `data-width`로 바꿨다. 공식 i18n 파일(ko, ja, ru, en)로 바꾸고 직접 쓴 locale 파일 3개를 지웠다. 시험을 먼저 만들어 실패를 확인했다(Kotlin 3건, JS 1건). 화면 변화 없음의 확인: select2 상자 84개(31개 화면)의 위치와 크기를 전후 비교해 모두 같았고(`s2geom.tmp.mjs`, 한 번 기록에 1분 50초), 같은 데이터 사본 두 개에 이전과 이후 jar를 병렬로 돌린 순회 `pre2`와 `post2`(약 3분) 픽셀 비교는 20장이 50픽셀 이하의 기준 잡음이다. `display: inline-block` 규칙도 걷어 보는 실험을 했으나 25개 화면의 상자 위치가 달라져 되돌렸다. 확인: 전체 H2 시험(D-97부터 D-100까지의 변경을 합친 상태) 10:10~10:27(16분 17초), 4,899건 중 실패 3건, 건너뜀 2건. 실패 2건은 내가 놓친 기존 시험 `BranchSelectWidthTest`(지운 CSS 규칙과 옛 속성 순서를 직접 확인하던 것)라 `data-width` 방식에 맞게 고쳤고, 1건은 이번 변경과 무관한 `QrCodeTest`(무작위 비밀값 500개를 ZXing 그림 판독기로 읽는 확률 시험, 12번 중 1번 실패, 그림 판독기가 완벽한 합성 그림에서 가끔 코드를 못 찾는 한계)라 SVG의 칸 배치(여백 제외)를 `BitMatrix`로 만들어 디코더에 직접 넣는 방식으로 바꿔 12번 모두 통과하게 했다. 고친 뒤 관련 Kotlin 시험 묶음(코드 화면, 이중 인증, select2, htmx, 이슈 만들기 등)과 JS 시험 107건이 통과했다. 고친 뒤 전체 시험을 다시 돌리지는 않았다(고친 것은 시험 파일 둘뿐).

## [2026-11-08] build | 프로젝트 홈의 `#repositoryURL` 죽은 코드 삭제(D-97 후속, A-402 3항)

앞서 새로 찾아 보고한 후보(`#repositoryURL`은 v1.6에서도 2013년에 사라진 요소)를 선생님이 적용하라고 하셨고 "빌드는 하지 마"라고 하셨다. 정적 시험(`V16DeadScriptRemovalTest`)에 새 이름 3개(`repositoryURL`, `_onClickRepoURL`, `welRepoURL`)를 먼저 더하고 같은 규칙의 스크립트로 3개가 남아 있는(빨간) 것을 확인한 뒤 지웠다. Gradle과 번들 빌드는 하지 않았다(`project.Home.js`는 번들 입력이 아니다). 확인: Node의 JS 시험 107건 통과(프로젝트 홈의 복사, 설명 수정, 저장 4건 포함), 같은 규칙의 스캔에서 3개 모두 없음. Kotlin 정적 시험은 Gradle이 필요해 돌리지 않았고 다음 전체 시험에서 확인한다.

## [2026-11-08] build | Jcrop을 Cropper.js 2.3.1로 교체(D-101, A-405)

선생님이 "Jcrop은 Cropper.js로 바꾸고"라고 하셔서(D-101) 프로필 이미지 자르기를 바꿨다. 최신 Jcrop(0.9.15)도 `isFunction` 5곳과 `isArray` 3곳이 있어 올려도 jQuery 4에서 동작하지 않는다는 것을 받아서 확인했다. 시험을 먼저 만들어 8건 실패를 확인했다(`src/test/js/avatarcrop.test.mjs`, Gradle 없이 Node와 Playwright). 마우스로 끌기 시험을 더해 9건, 모두 통과했고 전체 JS 시험도 통과했다. 선생님이 "빌드는 하지 마"라고 하셔서 jar 빌드와 Gradle 시험, 실제 앱 순회는 하지 못했다. 같은 지시 아래 Jcrop 대체 후보와 Yona 팀이 패치한 벤더 라이브러리 목록(v1.6 git 이력과 공식 배포본 대조)도 조사해 보고했다.

## [2026-11-08] docs | 교체한 라이브러리 네 개의 패치 유무 정정(A-406)

선생님이 "패치가 없어진 3건은 새 버전이 패치 효과를 그대로 가지고 있다는 건가"라고 물으셔서 공식 배포본과 직접 대조했다. select2(cdnjs 3.4.5와 공백 무시 0줄), jquery.tmpl(공식 소스와 본문 동일, AMD 래퍼만 다름), pjax 2.0.1과 Jcrop 0.9.12(공식과 바이트 동일)는 처음부터 Yona의 기능 패치가 없었다. 이전 보고의 "패치가 필요 없어진 것"과 위키 표의 select2 "860자 차이"는 부정확했다(860자는 들여쓰기 차이가 만든 숫자). 실제로 패치가 있는 At.js는 최신 1.5.4에도 IME와 iframe 패치 효과가 없다.

## [2026-11-08] docs | EasyMDE 시험: 멘션 자동완성에서 At.js 패치 항목이 재현되는지(`architecture/markdown-editor-trial.md`)

선생님이 EasyMDE를 Yona의 조건에서 시험해 At.js에 가했던 패치 문제들이 기본 상태에서 생기는지, 생기면 패치를 EasyMDE에 옮겨 해결할 수 있는지 검토하라고 하셨다. 이 프로젝트의 이전 기록(`p3-46.md`)에서 EasyMDE+Tribute.js를 버린 이유(CodeMirror 5의 숨은 `<textarea>`가 Backspace 뒤 비어 Tribute가 맥락을 잃음, zurb/tribute#511)를 찾았다. 임시 폴더에서 EasyMDE 2.21.0+Tribute, 2.21.0+CodeMirror 5 `show-hint`, 3.0.0-beta.1(자동완성 공식 경로 없음, 직접 만든 DOM 플러그인)을 기준(At.js)과 같은 8개 항목으로 Chromium에서 시험했다(iframe 안과 밖). 결과: At.js 패치 네 건(IME, 2단 보기, Alt, 캐럿)은 At.js의 구조에서 나온 문제라 어느 조합에서도 같은 모양으로 재현되지 않았고, EasyMDE2+Tribute 조합은 이전 기록의 결함(T2 후보가 `@alic`에서 닫힘, Enter가 줄바꿈이 됨)이 재현되었다. `show-hint`와 EasyMDE3+플러그인은 8개 항목이 기준과 같거나 허용 가능한 차이였다. 시험 방식 오류 하나를 고쳤다(CodeMirror 6은 `input`이 아니라 `beforeinput`을 처리). 코드와 템플릿은 바꾸지 않았고 Gradle과 번들 빌드도 하지 않았다. 한계(Chromium만, 실제 입력기 아님, srcdoc iframe, Yona 통합 없음)는 문서에 적었다.

## [2026-11-08] build | 제목 머리말 컴포넌트 `<title-input>` 구현(D-102, A-407)

선생님이 At.js의 고유 기능과 우리가 가한 패치를 모두 반영한 머리말 전용 Lit 요소를 `../components/title-input`에 만들라고 하셨고, 같은 날 `components` 저장소는 빌드해도 된다고 하셨다. At.js 소스(`jquery.atwho.js` 1.5.3)와 git 이력(패치 4건)을 읽어 규칙을 정리했다. 패치 중 Alt 키와 캐럿(Firefox 한글 keyfix 포함)은 1.5.1로 갱신할 때 사라졌고 지금 사본에는 IME 방어와 2단 보기만 있다(A-407). 시험을 먼저 썼다(순수 로직 18개, 요소 시험은 모듈이 없어 전부 실패를 확인). 구현 뒤 118개, 라벨 연결 시험 12개를 더해 142개가 Chromium과 Firefox에서 통과했다. 변형 점검(Alt 처리와 중복 조회 방지를 일부러 지움)에서 처음 쓴 시험 하나가 변형에도 통과해 시험을 강화했다. esbuild 단일 번들 26KB(gzip 10KB)이고 번들 모드 요소 시험 100개도 통과했다. 시험 실행 시간: 소스 모드 전체 130개 약 78초(한글 머리말 시험 6개를 더하기 전). yona 화면에는 아직 붙이지 않았다(`architecture/title-input-component.md`의 "연동할 때 할 일"). 커밋은 하지 않았다(`components`에는 `title-input/` 미추적, yona 위키 3개 파일 수정).


## [2026-11-08] build | `<title-input>`을 yona의 머리말 화면 3곳에 연동(D-102, A-408)

선생님이 "yona에 붙여 달라, at.js를 쓰면서 머리말 자동완성을 쓰는 페이지에만, 이번에는 그래들 빌드까지 수용"이라고 하셨다. 이슈 작성, 이슈 수정, 게시글 작성의 제목 입력란을 `<title-input>`으로 바꾸고 본문 멘션은 At.js를 그대로 두었다. 번들은 `components/title-input`에서 빌드해 `lib/title-input/`에 복사하고 sha256을 기준 목록에 고정했다. `yona.TitleHeadAutoCompletion.js`는 이벤트 연결로 바꾸고 `_page.scss`에 호스트와 `::part(input)` 규칙을 더했다. 교체 전 모양은 옛 jar(포트 19400)에서 크롬 개발자 도구 프로토콜로 규칙과 계산값을 읽어 기준으로 삼았고, 교체 후 jar(포트 19401)와 제목 영역 픽셀을 비교해 같아지도록 고쳤다. **실제 앱 확인에서 시험이 잡지 못한 결함 여럿이 나왔다**(선택자, 전역 단축키가 제목 글자를 단축키로 받음, Enter 포커스 이동, `yona.board.Write.js`의 `input#title`, 호스트의 밑줄 중복, placeholder 색, 초기 캐럿). 모두 시험을 먼저 써서 실패를 확인한 뒤 고쳤다(`architecture/title-input-component.md` 표). 전역 단축키는 `yona-lib.js` 번들 안에 있어 번들을 다시 빌드했다(변경 전 소스로 다시 빌드하면 번들이 같음을 먼저 확인, 바뀐 번들은 `yona-lib.js` 하나). 시험: components 158개와 번들 모드 128개, JS 전체 128개, `build-tools/js-bundle` 8개, **Gradle 전체 H2 4907건(건너뜀 2, 실패 0) 16분 22초**, Playwright 실제 앱 확인 28개 항목(Chromium, Firefox). 커밋은 하지 않았다. 작업 중 확인용 앱은 `build/libs`의 jar를 건드리지 않도록 `-I` 초기화 스크립트로 `bootJar` 출력 폴더를 따로 지정해 만들었다(포트 19300의 앱이 그 jar를 쓰고 있다).

## [2026-11-08] fix | 부모 이슈 선택의 안내 글자 정정(A-409, R-138)

선생님이 이슈 수정 화면의 교체 전후 비교 이미지에서 "교체 전은 부모 이슈 선택, 교체 후는 프로젝트 선택"이라고 짚으셨다. 앞서 그 차이를 "옛 select2 차이"로만 적고 글자는 확인하지 않았는데, 실제로는 select2 4.1.0 교체(D-95)에서 생긴 회귀였다: v1.6이 `#parentId`에 잘못 단 `data-placeholder="프로젝트 선택"`을 select2 3.4.5는 가렸고 4.1.0은 드러냈다. `data-placeholder`를 첫 option의 글자와 같게 고쳤고(시험이 먼저 실패함을 확인) 4가지 상태를 실제 앱에서 확인했다.

## [2026-11-09] cleanup | 호출이 없는 파일 삭제와 jQuery 4에서 지워지는 API의 표준 JS 대체(D-103, A-410)

선생님이 "타입어헤드 관련해서 안 쓰면 진짜 지워", "호출이 없는 것도 확인해서 지워줘", "제거된 API 중에 표준 js로 보완되는 부분도 확인해서 업데이트 해줘"라고 하셨다. **타입어헤드는 쓰이고 있어 지우지 않았다**(구성원 추가, 대량 메일, 라벨 편집, `data-provider` 입력란 4곳). 호출이 없는 파일 92개(코드 강조 테마 79개 포함)를 지웠다. 지워질 API 37곳(`$.trim` 21, `$.parseJSON` 7, `$.isNumeric` 2, `$.isFunction` 4, `$.isArray` 2, `$.expr.filters` 1)를 앱 코드, 템플릿 인라인 스크립트, At.js, jquery.form, Viewer 래퍼, typeahead, elevator에서 표준 JS로 바꿨다. 시험을 먼저 만들었다: JS 하네스가 jQuery 3.7.1에서 지워질 API를 없앤 채 모든 시험을 돌려 기존 시험 4개가 실패했고(앱 코드의 사용처), 대체식이 원래 값과 같은지 비교하는 시험 9개와 플러그인 시험 5개(5개는 실패 확인), Kotlin `Jquery4ReadinessTest`(템플릿 인라인 스크립트 2곳은 처음 시험이 놓쳐 시험을 넓힌 뒤 고침). jQuery 4.0.0에 실제로 불러 이전에 실패하던 5곳이 모두 통과함을 확인했다. 번들 `yona-common.js`와 `yona-lib.js`를 다시 빌드했다. 별도로 선생님이 알려 주신 대로 실제 한글 입력기로 `<title-input>`이 동작함을 선생님이 확인하셨다는 사실을 기록했다(A-407, A-408, `title-input-component.md`, 컴포넌트 README). 공개 단추가 새 번호의 이슈를 만드는 것은 v1.6 `IssueApp.java:786-791`(`originalIssue.setNumber(Project.increaseLastIssueNumber(...))`)과 같은 동작이다.

## [2026-11-09] build | Ace 1.45.2로 업그레이드와 jQuery 4 정리 후속 검토(D-104, A-411)

선생님이 "ace 에디터 업데이트 해줘", "bootstrap-typeahead.js를 아직도 쓰는 게 맞냐", "angular 1.5.8 대신 vue3로 바꾸는 게 가능한지 확인해 줘"라고 하셨다. Ace는 1.1.3(2014, 별도 패치 없음)에서 1.45.2로 올렸다. 시험을 먼저 썼고(이전 Ace에서 3개 실패 확인) 공식 파일을 byte 그대로 들였다(215개, 9.4MB, 확장과 다른 테마 등은 제외). 기대값 3개는 추측이 틀려 실제 사용 방식에 맞게 바로잡았다(A-411). 타입어헤드는 쓰이고 있고 `data-provider`는 오타로 동작하지 않는다는 것, AngularJS를 Vue 3로 바꾸는 일은 약 1,000줄 규모로 가능하다는 것을 `js-upgrade-plan.md`에 적었다. 전체 H2 시험(정리 직후, Ace 교체 전) 4913건 실패 0, 16분 21초.

## [2026-11-09] verify | jQuery 4 준비, 호출 없는 파일 삭제, Ace 업그레이드의 전 화면 순회 비교

커밋 직전 jar(`head.jar`)와 변경 jar를 각각 `crawl.mjs --interact`로 순회해 비교했다(136장). `compare.mjs`: 새 문제 0, 상태 변화 0. 픽셀 비교 12장 중 보안 로그 3장은 실행 중 쌓이는 로그인 시각이고 코드 보기(Ace)는 159픽셀(코드 영역은 같음), 나머지는 1~47픽셀이다. 순회 두 번과 비교 59분(각 약 30분). 같은 변경의 Gradle 전체 H2 시험(정리 직후, Ace 교체 전): 4913건 실패 0(건너뜀 2), 16분 21초. Ace 교체 뒤에는 관련 시험(`AceVendorTest`, `Jquery4ReadinessTest`, `JsLibraryVersionsTest`, `StaticAssetsTest`, `V16DeadScriptRemovalTest`, `LegacyBootstrapLintTest`, `TitleInputIntegrationTest`, `JsMessagesTest`)과 JS 전체, 번들 도구 시험을 다시 돌려 통과했다.

## [2026-11-09] cleanup | canvas-to-blob.js 삭제(A-412)

선생님이 "표준 canvas.toBlob이 대신 가능할지 확인 필요"라고 하셔서 확인했다. 폴리필은 `toBlob`이 없는 브라우저에서만 채우고 `dataURLtoBlob`은 아무도 부르지 않는다. Chromium과 Firefox에서 네이티브 `toBlob`이 있고 128x128 PNG를 돌려주며 폴리필은 `toBlob`을 바꾸지 않음을 실행으로 확인한 뒤 지웠다. 실제 앱에서 아바타 자르기와 업로드를 양쪽 브라우저로 16개 항목 확인했다(서버에 PNG 저장, 128x128). 시험을 먼저 확장해 실패를 확인했다.

## [2026-11-09] docs | 직접 만든 JS를 표준 브라우저 기능으로 바꾸는 검토 기록(`architecture/standard-feature-replacement.md`)

선생님이 "직접 만든 것 중에 표준 브라우저가 지원하는 기능으로 바꿀 수 있는지 확인해줘"라고 하셨고, 이어서 "부품별 판단은 적어 놓고 하나씩 하자"고 하셨다. 부품 14개(S-01~S-14)의 판단과 상태를 문서로 적었고, 확인 중 발견한 것 3건(F-01 `yona.Sha1.js`가 호출 없이 로드됨, F-02 `yona.ui.Tabs.js` 복원 결함 R-139, F-03 `yona.Files.js`의 `FireFox` 대소문자 R-140)을 기록했다. 코드는 바꾸지 않았다. 첫 항목 S-01은 `yona.Clipboard.js`이다.

## [2026-11-09] cleanup | S-01 복사 도구를 yona.Clipboard 하나로 합치고 clipboard.js 제거(A-413)

이슈 보기의 메일 복사 단추를 clipboard.js에서 `yona.Clipboard.copy`로 옮기고 clipboard.js를 번들에서 뺐다(`yona-common.js` 66,183 → 56,865바이트). 모달 안에서 http일 때 임시 입력 칸을 모달 밖에 만들면 `copy()`가 `true`인데 클립보드가 비는 조용한 실패가 실제로 났다(Chromium과 Firefox). 도우미에 컨테이너 인자를 더해 풀었고 실제 앱에서 보안 연결과 http 두 경우를 두 브라우저로 16개 항목 확인했다. 관련 시험 460건, JS 155개, 번들 8개 통과(전체 H2는 돌리지 않음).

## [2026-11-09] cleanup | 동작하지 않는 복사 속성 제거(A-414)

선생님이 "동작 안 하는 data 속성은 제거"라고 하시고 복사 관련으로 범위를 좁히셨다. `project/home.html`의 `data-clipboard-target="cloneURL"`(읽는 곳 없음)을 지웠다. `data-clipboard-text`는 이슈 보기가 읽는 속성이라 두었다. 타입어헤드의 `data-provider="typeahead"`(동작하지 않는 오타 속성)는 범위 밖이라 두고 여쭙는다.

## [2026-11-09] cleanup | 메일 복사 단추의 속성 이름을 data-copy-text로 변경(A-415)

선생님이 "중립적으로 이름 변경"이라고 하셔서 `data-clipboard-text`를 `data-copy-text`로 바꿨다(템플릿 2곳, 시험 3곳). 시험을 먼저 바꿔 실패를 확인했고 실제 앱에서 두 브라우저와 두 경우(보안 연결, http)를 다시 확인해 16개 항목이 통과했다.

## [2026-11-09] cleanup | S-02 yona.Interval 제거, 입력 없음 규칙을 풀 리퀘스트 보기로 이동(A-416)

선생님이 A안을 고르셨다. `yona.git.View.js`가 60초 무입력이면 갱신 요청을 건너뛰도록 직접 처리하고 `common/yona.Interval.js`와 템플릿 태그를 지웠다. 가짜 시계 시험 7개를 먼저 써서 실패를 확인했다. 관련 Gradle 시험과 JS 162개 통과. 실제 앱의 풀 리퀘스트 화면은 확인하지 않았다.

## [2026-11-09] experiment | EasyMDE 3 + 멘션 플러그인 채우기 시험

서버가 채운 textarea에서 멘션 8개 항목은 두 브라우저에서 모두 통과했다. 채우기 고유 결함은 EasyMDE 3이 값을 설정할 때 앞뒤 공백과 빈 줄을 자르는 것(고치면 코드 블록 들여쓰기 손실)이고, 생성 직후 원문을 다시 넣어 해결된다. `architecture/markdown-editor-trial.md`에 기록했다. 코드는 바꾸지 않았다.

## [2026-11-09] experiment | CodeMirror 6 직접 사용(번들 없이 script type=module) 시험

선생님의 세 요건(번들 없는 module, 제출과 채우기, 멘션 3종)을 임시 폴더에서 두 브라우저로 확인했다. 20개 vendor 파일과 import map, 4.3KB 소스로 모두 통과했고 EasyMDE 3의 앞뒤 공백 자르기는 생기지 않았다. `architecture/markdown-editor-trial.md`에 기록했다. 코드는 바꾸지 않았다.

## [2026-11-09] decision | D-105 마크다운 입력란은 GitHub 방식(textarea + 서버 미리보기 + 웹 컴포넌트 보강)

선생님이 GitHub 방식으로 가자고 결정하셨다. CodeMirror 계열(EasyMDE 3, 직접 사용, 라이브 프리뷰)은 채택하지 않는다. S-03(`yona.KeyControl.js`)은 B안으로 닫았다.

## [2026-11-09] experiment | text-expander-element로 At.js 패치 네 건 재확인

IME, 2단 보기, Alt 키, 캐럿 네 건을 Chromium과 Firefox로 다시 확인했다. 모두 조건을 만족하고 Safari형 조합 중 Enter 보호막 한 줄과 Alt+Enter 차이만 남는다. `architecture/markdown-editor-trial.md`에 기록했다.

## [2026-11-09] feature | 편집기 서식 단추(markdown-toolbar-element) 추가, D-106, A-417

단추 열 개를 편집 탭에 붙였다. 모듈은 번들 없이 type=module, 공식 2.2.3 그대로. 실제 앱에서 서식 단추가 textarea에 남기는 contenteditable=false 때문에 At.js 멘션이 열리지 않는 문제와 단추가 넣은 @가 Mention을 시작하지 못하는 문제를 찾아 고쳤다. 실제 앱 21개 항목 통과.
관련 Gradle 시험(`dev.yona.web.*`, `audit.*`, `i18n.*`)은 9분 20초에 통과했다. 전체 H2 시험은 돌리지 않았다.

## [2026-11-09] feature | 본문 멘션을 text-expander-element로 교체, At.js 제거(A-418)

`yona.Mention.js`를 호출 모양 그대로 두고 엔진만 바꿨다. import map이 모듈 태그 뒤에 있으면 Firefox가 무시하는 문제를 실제 앱에서 찾아 레이아웃 head로 옮겼다. 실제 앱 43개 항목 통과. At.js, atwho.css, jquery.caret을 지웠다.
관련 Gradle 시험(`dev.yona.web.*`, `audit.*`, `i18n.*`)은 9분 12초에 통과했다(멘션 교체 뒤). 전체 H2 시험은 돌리지 않았다.

## [2026-11-09] verify | 멘션 교체 나머지 화면 확인(옛 빌드와 나란히)

코드 diff, SVN diff, 풀 리퀘스트, 마일스톤, 실제 2단 보기를 새 jar와 옛 jar로 같은 데이터에서 비교해 모두 같았다. 확인 중 여러 입력란과 복제된 입력란에서 동작하지 않을 수 있는 문제를 찾아 문서 단위 캡처 이벤트와 `data-mention-url`로 고쳤다.

## [2026-11-09] docs | 로드맵 X-20에 에디터 처리 메모

선생님이 "이대로 가자"고 하셔서 X-20 행에 에디터는 `next2`에서 D-105, D-106으로 별도 처리했다고 적었다. X-20 자체의 상태(보류)는 바꾸지 않았다.

## [2026-11-09] cleanup | S-03 Tab 들여쓰기가 되돌리기 기록을 남기도록 수정(A-419)

S-03을 다시 열어 `yona.KeyControl.js`가 `execCommand('insertText')`로 바꾸게 했다. 실패하면 예전 방식. 결과 계산은 그대로. 시험 7개와 실제 앱 16개 항목(두 브라우저) 통과.

## [2026-11-09] cleanup | S-05 keyCode와 which를 key와 button으로(A-420)

선생님이 A안을 고르셨다. 도우미 4개, 호출 14개 파일 약 20곳, ShortcutKey 표를 key 기반으로 바꿨다. 한글 조합 중 Enter 처리를 한곳으로 모았다. v1.6 결함 둘(단축키 조합 정렬, e.Control)은 그대로 두고 R-141, R-142에 적었다. JS 212개, 실제 앱 28개 항목 통과.
관련 Gradle 시험(`dev.yona.web.*`, `audit.*`, `i18n.*`)은 9분 10초에 통과했다(S-05 뒤). 전체 H2 시험은 돌리지 않았다.

## [2026-11-09] verify | S-05 남은 일곱 곳 실제 앱 확인

Pagination, 대량 메일, 라벨 편집기, git.Write, 하위 댓글(Esc, Meta+Enter, Ctrl+Enter), 마이그레이션 레이아웃 Esc를 두 브라우저에서 확인했고 댓글 폼 Esc는 JS 시험 두 개로 확인했다. 모두 이상 없음.

## [2026-11-09] docs | 하위 댓글 Esc 뒤 다시 열리지 않는 v1.6 동작을 논의 사항으로 기록(R-143)

선생님 요청으로 `refactoring-backlog.md`에 R-143(논의 필요)으로 적었다. 코드는 바꾸지 않았다.

## [2026-11-09] cleanup | S-06 yona.Files.js 업로드를 네이티브 XHR로, 옛 폼 경로 삭제(A-421)

선생님이 "표준 네이티브로 교체"를 확인하셨다. 업로드만 네이티브 XHR로 바꾸고 도달 불가 코드(폼 경로, IE, bXHR2, 자르기 없는 갈래)를 지웠다. TUS는 별도 항목으로 미룸. JS 223개, 실제 앱 26개 항목 통과(Firefox 붙여넣기는 합성 이벤트 한계로 못 봄).
관련 Gradle 시험(`dev.yona.web.*`, `audit.*`, `i18n.*`)은 9분 14초에 통과했다(S-06 뒤). 전체 H2 시험은 돌리지 않았다.

## [2026-11-09] docs | R-140(Firefox 붙여넣기 업로드)을 논의 사항으로 남기고 S-06 완료 처리

선생님 요청으로 R-140에 v1.6 커밋 `e753ec942`의 의도와 확인할 것을 적고 "논의 필요"로 표시했다. S-06은 완료로 유지한다.

## [2026-11-09] cleanup | S-07 jquery.requestAs를 yona.Request로 교체(A-422), v1.6 결함 R-144 발견

선생님이 A′안에 동의하셨다. 함수 하나와 표준 DOM 이벤트로 바꾸고 호출처 7곳을 고쳤다. 옛 빌드와 나란히 비교해 모두 같았고, 확인창을 취소한 뒤 다른 항목을 삭제하면 처음 항목이 삭제되던 v1.6 결함만 다르다(새 빌드는 눌린 항목을 삭제). JS 238개 통과.
관련 Gradle 시험(`dev.yona.web.*`, `audit.*`, `i18n.*`)은 9분 16초에 통과했다(S-07 뒤). 전체 H2 시험은 돌리지 않았다.

## [2026-11-09] cleanup | 수락 단추의 닿지 않던 요청 훅 삭제와 병합 재확인(A-422)

선생님 지시로 code.Diff.js와 git.View.js의 request:before 훅을 지우고, 새 jar로 두 브라우저에서 실제 병합과 변경 보기, 커밋 보기 댓글 상자를 다시 확인했다. JS 239개 통과.

## [2026-11-09] cleanup | S-08 Toast 네이티브 재작성, Dropdown 휠 막기를 CSS로(A-423)

Dialog는 유지. 변경 전후 화면을 같은 데이터에서 찍어 세 쌍이 바이트까지 같음을 확인했다. 확인 중 새 CSS 규칙을 선택자 목록 한가운데 끼워 넣어 글자 크기 규칙이 끊긴 것을 찾아 고쳤다. Firefox 휠은 자동 시험으로 확인할 수 없어 선생님 확인 대기. JS 249개 통과.
관련 Gradle 시험(`dev.yona.web.*`, `audit.*`, `i18n.*`)은 9분 21초에 통과했다(S-08 뒤). 전체 H2 시험은 돌리지 않았다.

## [2026-11-09] docs | R-145(Firefox 드롭다운 휠)를 논의 사항으로 기록, S-09 조사

Firefox 휠 확인을 R-145로 남기고 S-08 행에 연결했다. S-01~S-08은 S-04(유지)를 빼고 모두 완료. S-09는 Pikaday가 세 방식(팝업 4곳, 인라인 2화면)으로 쓰이고 moment 391KB와 얽혀 있음을 조사해 선택지 A~D를 적었다.

## [2026-11-09] feat | S-09 달력을 vanilla-calendar-pro 3.4.0으로 교체(D-107, A-424)

`yona.ui.Calendar.js` 계약(옵션, silent, change, 위치와 뒤집기)을 지키며 Pikaday를 바꿨다. 항상 보이는 달력(마일스톤, API 토큰)은 `yona.ui.Calendar.inline()`으로 통일했다. 시험: `calendar.test.mjs` 23개(JS 전체 272개 통과), 회귀 `dev.yona.web.*`, `audit.*`, `i18n.*` 전체 **9분 21초** 통과(17:55~18:04). 실제 앱 확인은 Chromium과 Firefox. 기존과 신규 화면 비교 이미지를 선생님께 드렸고 월과 연 선택(선택 상자에서 눌러서 여는 목록)의 차이를 안내했다.

## [2026-11-09] feat | 달력 언어를 Yona 언어 설정에 따르게 함(D-107, A-424)

`window.yona.language`를 `common/scripts.html`이 채우고 `Calendar.js`가 따른다. 시험: `calendar.test.mjs` 26개, `LoginFormPageTest`의 언어 전달 시험(변경 전 실패 확인). 실제 앱에서 ko, en, ja를 Chromium과 Firefox로 확인.

## [2026-11-09] feat | 달력의 한 주 시작 요일을 언어 관습에 따르게 함(A-424)

ru, uz는 월요일, ko, ja, en은 일요일. `calendar.test.mjs` 27개 통과, 실제 앱에서 5개 언어를 Chromium과 Firefox로 확인.

## [2026-11-09] feat | S-12 xssClean을 표준 Sanitizer API 우선으로(D-108, A-425)

`xssclean.test.mjs` 9개와 번들 확인 시험, JS 전체 286개 통과. 회귀 `web`, `audit`, `i18n` 2783개 중 달력 언어 변경이 만든 영어 화면 한국어 주석 1건이 실패해 고쳤다(9분 25초). 고친 뒤 관련 시험 통과.

## [2026-11-09] fix | xssClean이 작업 목록 체크 상자를 남기도록 고침(A-425)

서버의 v1.6 정책이 허용하는 체크 상자(`input type=checkbox`)를 남기고 다른 input은 지운다. 진짜 form은 지워지는 대로 둔다. `xssclean.test.mjs` 12개, JS 전체 289개 통과.

## [2026-11-09] feat | S-10 자동 완성을 BS2 플러그인 없이 다시 씀(D-109, A-426)

옛 구현에서 특성 시험 24개를 먼저 통과시키고 새 구현으로 옮겼다. JS 전체 314개, 번들 시험 8개, 회귀 `web`, `audit`, `i18n` **9분 18초** 통과. 마감일 표시(남은 일수, 기한지남 빨강)가 달력 교체 뒤에도 실제 화면에서 이어지는 것을 확인했다.

## [2026-11-09] refactor | S-13 jQuery 정적 유틸 32곳을 표준 JS로(D-110, A-427)

값 비교 시험 `jqutil.test.mjs` 13개와 보강 시험 2개를 먼저 두고 11개 파일을 바꿨다. JS 전체 328개, 번들 시험 8개, 회귀 `web`, `audit`, `i18n` **9분 19초** 통과. 다름이 있는 7곳은 화면 동작 확인 목록으로 위키에 남겼다.

## [2026-11-09] fix | F-01 삭제, F-02 탭 복원과 F-03 붙여넣기 조건 처리(D-111, A-428)

`yona.Sha1.js` 삭제, 탭 복원 수정(마지막 목록 id 저장 결함과 button 탭 미지원도 함께, `?tab=` 우선), Firefox 붙여넣기는 낡은 제외 조건을 없애 켜 둠. JS 전체 336개, 회귀 `web`, `audit`, `i18n` **9분 20초** 통과. 실제 Firefox 붙여넣기는 시험 환경 한계로 선생님 확인 대기.

## [2026-11-09] verify | R-140 Firefox 붙여넣기를 화면 있는 Firefox로 확인

`xvfb-run`과 `headless: false`로 Firefox 155를 띄우면 실제 클립보드 붙여넣기가 동작해 이미지가 업로드된다(headless에서는 빈 `clipboardData`). 같은 방법으로 R-145(휠)를 시도했으나 이 환경의 `xdotool`이 포인터를 움직이지 못해(Xvfb) 실제 휠 이벤트를 보내지 못했다.

## [2026-11-09] verify | R-143, R-144 확인과 R-145 입력 주입 시도

R-143(하위 댓글 Esc 뒤 다시 열리지 않음)을 Chromium과 Firefox에서 재현했다. R-144(삭제 확인창 주소)는 새 빌드가 눌린 댓글을 지우는 것을 두 브라우저에서 확인했다. R-145는 `python-xlib`(격리된 venv, 선생님 허락)로 XTEST 입력을 보내 포인터는 움직였으나 Playwright의 화면 있는 Firefox 페이지에는 마우스와 휠 이벤트가 전혀 닿지 않아 확인하지 못했다.

## [2026-11-09] fix | R-143 하위 댓글 Esc 뒤 다시 열기(D-112, A-429)

`visibility` 기본값이 `visible`임을 두 브라우저로 측정한 뒤 Esc에서 `display`만 바꾸게 고쳤다. 시험 7개를 먼저 만들어 다시 열기와 처리기 쌓임(Cmd+Enter 4번 제출)이 실패하는 것을 확인했다. JS 전체 343개, 실제 앱 확인.

## [2026-11-09] fix | 달력의 불필요한 change 제거(R-146 (2), (3), D-113, A-430)

마감일 입력란에 날짜를 직접 쓰고 벗어나면 저장 요청이 2번 나가던 것을 1번으로 줄였다(실제 앱 측정). 초기화 때 change도 없앴다. JS 전체 344개.

## [2026-11-09] fix | 달력 setDate("")와 하위 댓글 Ctrl+Enter(D-114, A-431)

빈 값으로 비우기와 Ctrl, Cmd+Enter 제출을 고쳤다. Ctrl+Enter는 `e.Control` 오타 외에 Chromium이 modified Enter에 `keypress`를 내지 않는 문제가 겹쳐 `keydown`으로 옮겼다. JS 전체 347개, 실제 앱에서 두 브라우저 확인.

## [2026-11-09] trial | jquery.pageslide를 Bootstrap 오프캔버스로 시험 구현(브랜치 trial/pageslide-offcanvas)

옛 플러그인에서 특성 시험 10개를 먼저 통과시킨 뒤 오프캔버스로 구현해 같은 시험 통과. 실제 앱에서 두 브라우저로 변경 전후 동일 확인. 회귀 9분 18초 통과. 채택 결정 대기.

## [2026-11-09] feat | jquery.pageslide를 Bootstrap 오프캔버스로 대체(D-115, A-432)

선생님이 채택해 시험용 브랜치를 `next2`에 합쳤다(fast-forward). `lib/jquery.pageslide.js`와 템플릿 7곳의 참조를 지웠다.

## [2026-11-09] feat | sendForm을 jquery.form에서 fetch로 대체(D-116, A-433)

선생님이 B안을 골랐다. 옛 구현에서 특성 시험 18개를 먼저 만들고 새 구현으로 통과시켰다. 실제 앱 요청 기록에서 `&amp;` 주소 회귀를 찾아 시험을 추가하고 고쳤다. `jquery.form.js`를 지웠다.

회귀(web, audit, i18n)는 jquery.form 제거 후 9분 13초에 통과했다.

## [2026-11-10] docs | Viewer.js와 관련 모듈 확인

쓰임은 layout.html의 `.markdown-wrap` 한 곳이고 패치는 renderList 한 줄이다. 공식 1.15.2에서는 그 코드가 다시 쓰여 없어졌다. 판단은 B(1.15.2로 올리기)로 정리했다.

## [2026-11-10] feat | Viewer.js 1.6.1을 1.15.2로 교체(D-117, A-434)

옛 판에서 특성 시험 10개를 먼저 통과시키고 공식 1.15.2에서도 통과시켰다. Yona의 renderList 패치는 대상 코드가 없어 옮기지 않았다. 실제 앱에서 배경 투명도 차이를 찾아 0.85로 덮어썼다.

회귀(web, audit, i18n)는 Viewer.js 1.15.2 교체 후 9분 14초에 통과했다.

## [2026-11-10] docs | marked 패치 분석

공식 1.2.9와 대조해 의미 있는 패치가 5곳임을 확인했다(위키의 37건은 변경 이력 수였다). 서버, 브라우저, 시험 기준의 세 벌이 같다.

## [2026-11-10] trial | marked 4.3.0 시험 구현과 비교(브랜치 trial/marked-4.3.0)

Nashorn 15.7도 marked 18을 읽지 못해 4.3.0으로 정했다. 입력 856건 비교에서 357건이 다르다(이름 있는 입력 5건). 1.2.9에는 알려진 ReDoS 권고가 3건 있다. 선생님 승인 대기.

## [2026-11-10] feat | marked 1.2.9를 4.3.0으로 교체(D-118, A-435)

선생님이 4.3.0과 차이를 승인했다. 패치 5개를 marked-yona.js로 옮기고 서버 Nashorn을 ES6 모드로 열었다. 1.2.9의 ReDoS 권고 3건이 사라진다.

회귀(web, audit, i18n, markdown)는 marked 4.3.0 교체 후 9분 26초에 통과했다.

## [2026-11-10] docs | marked 비교의 이메일 설명 정정

일반 이메일은 1.2.9도 링크였다. 4.3.0과의 차이는 `#1` 뒤나 강조 기호 뒤에 붙은 이메일뿐이다. 승인 때 "맨몸 이메일이 새로 링크가 된다"고 한 설명을 바로잡았다.

## [2026-11-10] feat | highlight.js 9.11을 11.12로 교체(D-119, A-436)

선생님이 clipboard.js 제거와 highlight 업을 지시했다. clipboard.js는 이미 없었다. 공식 cdn-assets에 언어 파일을 이어 붙인 팩으로 올리고 옛 PHP 별칭을 다시 등록했다.

## [2026-11-10] feat | 이전 화면을 AngularJS에서 Vue 3로 교체(D-120, A-437)

선생님이 지시했다. AngularJS 판과 Vue 판에서 같은 시나리오를 실제 앱으로 돌려 28개 관찰값이 같음을 확인했고 Firefox도 같다. vendor.js(1.6MB)를 지웠다.

회귀(web, audit, i18n, markdown)는 이전 화면 Vue 교체와 highlight.js 11 교체 뒤 9분 18초에 통과했다.

## [2026-11-10] fix | 이전 화면 레이아웃을 #main으로 감싸 가로로 늘어서던 것을 바로잡음

선생님 지적으로 확인했다. AngularJS 판에서도 같았다(body가 flex이고 감싸는 요소가 없었음). 이전 화면 시험 25개 통과, 전체 회귀는 생략했다.

## [2026-11-10] docs | 소규모 lib 파일과 화면별 JS의 현대화 검토, marked 4.3.0 유지 확정(D-121)

`architecture/modern-js-review.md`에 정리했다. 죽은 코드 3개(diff.js, jquery.browser.js, magnific-popup.css)를 찾았다. 코드는 바꾸지 않았다.

## [2026-11-10] feat | 소규모 lib 파일과 화면별 JS 현대화 4단계와 ES 모듈 뼈대(D-122, A-438)

죽은 코드 3개, humanize, rgbcolor, parseuri, jquery.elevator, Favico.js, validate.js를 없애고 문법 자동 고침(83개 파일)과 ES 모듈 뼈대를 더했다.

회귀(web, audit, i18n, markdown)는 소규모 lib 교체, 문법 현대화, ES 모듈 뼈대 뒤 9분 29초에 1건 실패(문법 고침으로 화살표 함수가 된 소스 문자열을 찾던 시험)했고 고친 뒤 통과했다.

## [2026-11-10] feat | 모듈 3개를 ES 모듈로 옮기고 표준 기능 리팩터링 계획을 세움(D-123)

Elevator, Favicon, FormValidator를 esm/ui/로 옮겼다. 템플릿은 진입점 type=module 하나로 불러온다. 계획은 architecture/standard-refactor-plan.md.

## [2026-11-10] refactor | $.ajax 계열 76곳을 yona.http로 이전(D-123 3단계)

esm/http.js가 jQuery와 같은 요청과 결과를 내는지 30개 입력으로 비교했다. 동작이 달라지는 곳은 refactor-deviations.md에 모은다.

회귀(web 전체)는 yona.http 이전과 service 스크립트 26개의 ES 모듈 이전 뒤 9분 21초에 1건 실패(템플릿 안 호출 글자를 찾던 시험)했고 고친 뒤 통과했다.

## [2026-11-10] refactor | service 스크립트 37개를 esm/service로 옮김(D-123 4-1, 4-2)

템플릿에는 type=module 태그를 넣었다. 남은 것은 service 10개와 common 34개.

## [2026-11-10] refactor | service 스크립트를 모두 esm/service로 옮김(D-123 4-3)

service/ 폴더가 비었다. 남은 것은 common/ 34개(4-4).

## [2026-11-10] refactor | common 스크립트를 ES 모듈로 옮김, yona-lib 번들 제거(D-123 4-4)

기반 3개(Common, Csrf, Htmx)와 템플릿 인라인 스크립트는 동작이 달라질 수 있어 보류하고 refactor-deviations.md에 적었다.

회귀(web, audit, i18n, markdown)는 common 스크립트 이전과 yona-lib 번들 제거 뒤 9분 30초에 2건 실패(이전한 스크립트 경로를 읽던 구조 시험)했고 고친 뒤 통과했다.

## [2026-11-10] test | 시험 없던 모듈 채우기와 5단계 일부(D-123)

- 시험이 없던 ES 모듈 42개 중 41개에 특성 시험을 채웠다(`usermenu`, `labeleditor`, `issueview`, `gitwrite`, `projectmember`, `writeforms`, `listviews`, `projectsettings`, `orgmisc`, `tasklist`, `logindraft`, `dialog`, `codecommentblock`, `codecommentbox`, `util`). JS 시험은 458개에서 581개가 되었다.
- `Migration.js`(1001줄)는 JS 시험이 없고, 이전 화면은 AngularJS 기록과의 e2e 비교(`mg-e2e.mjs`)로 확인한 상태다.
- 5-1 공용 `debounce`(`esm/util.js`)와 5-4 `Date.now()` 교체를 했다. 5-2(스크롤 처리기), 사용자 데이터가 든 HTML 문자열, 날짜 계산은 동작이 달라질 수 있어 `refactor-deviations.md` 10~13번에 적고 보류했다.
- v1.6 결함 `Usermenu`의 처리기 이중 부착(14번)을 고쳤다. 관심 등록 주소의 `&amp;`(4번)와 붙여넣은 이미지 이름(6번)은 결함이 아님을 확인했다.

## [2026-11-10] refactor | 콜백 연결 전부를 async/await로 전환, 보안 키 로그인 수정(D-123 5단계)

- `.done/.fail/.always` 연결 49곳(18개 파일)을 `async/await`로 바꿨다. 핸들러가 `return false`로 기본 동작을 막는 곳(멤버 추가, 로그인 제출, 라벨 수정)은 요청만 안쪽 `async` 함수로 분리했고, 반복문 안의 업로드는 병렬 동작을 지키려고 파일마다 따로 실행한다.
- 발견한 결함: `LoginDialog` 보안 키 로그인이 `yona.http.then(...).fail`을 이어 써서 `TypeError`로 깨져 있었다(내가 만든 `yona.http`가 일반 Promise를 돌려준 탓). `securitykey.test.mjs`로 재현하고 고쳤다. `yona.http`는 jQuery처럼 오류 응답에서도 `responseJSON`을 채우도록 맞췄고 `http.test.mjs`가 jQuery와 같은 값을 비교한다.
- 시험의 가짜 `yona.http`는 실제처럼 `then`을 가진 Promise로 바꿨다. JS 시험 586개, 전체 Kotlin 회귀 9분 26초 모두 통과. 실제 앱 56쪽 방문 오류 0건, 별 즐겨찾기 요청이 한 번만 나가는 것까지 확인했다.

## [2026-11-10] fix | 저장형 XSS 3곳 수정(11번 확인)

- 분류 이름이 `issue.MassUpdate`의 "라벨 떼기" 목록에 이스케이프 없이 들어가 이슈를 체크하면 실행되던 문제, 저장소의 파일 이름과 주소 해시가 `code.Browser` 목록에 속성과 요소로 주입되던 문제를 시험으로 재현하고 고쳤다. 실제 앱에서 같은 페이로드가 `xss:1`에서 `xss:null`로 바뀐 것을 확인했다.
- 원인은 v1.6의 `$yona.tmpl`이 값을 이스케이프하지 않는 단순 치환이라는 점이다. `$yona.escapeHtml`을 공개하고 사용자 데이터가 들어가는 호출처를 모두 거치게 했다.
- 번들 `yona-layout.js`는 생성물이라 `npm run build`로 다시 만들어야 반영된다.

## [2026-11-10] refactor | moment 제거: 날짜 검증과 상대 시각을 esm/dates.js로(동작 차이 13번 해결)

- `moment(값).isValid()`와 `moment(날짜).fromNow()`를 moment 2.31.0 규칙 그대로 옮긴 `esm/dates.js`로 바꿨다. 언어는 `scripts.html`이 `window.yonaLanguage`로 넘긴다.
- `dates.test.mjs`가 실제 moment와 비교한다: 날짜 검증 약 1만 건, 상대 시각 약 39만 건(Asia/Seoul, UTC, America/New_York, Europe/Moscow × en, ko, ja, ru, uz, fr) 모두 차이 0건.
- 템플릿(`code/view.html`, `common/calendar.html`)이 moment를 더 부르지 않는다. 라이브러리 파일은 시험의 기준으로 남겼고 삭제는 사용자 확인을 기다린다.

전체 회귀(web, audit, i18n, markdown)는 moment 제거와 XSS 수정 뒤 9분 33초에 1건 실패(영어 화면에 남은 한글 주석)했고 고친 뒤 해당 시험이 통과했다. JS 시험은 612개.

## [2026-11-10] refactor | 보류 항목 처리(D-124): 초안 타이머, 스크롤 처리기

- 5번: 초안 저장 타이머를 입력란별로 나누고 수정 댓글은 댓글 번호 키로 저장한다. 댓글 제출 때와 1시간마다 모든 초안 타이머를 취소한다.
- 10번: `issue.MassUpdate`의 `stuck` 판정을 `IntersectionObserver`로, `code.Diff` 코드 영역의 스레드 가로 고정을 CSS `sticky`로 바꿨다. 실제 커밋 화면에서 옛 방식과 6개 스크롤 지점의 위치가 같다.
- 발견한 결함: `$(document.body).scrollTop()`이 표준 모드에서 항상 0이라 미니맵 현재 위치 표시가 움직이지 않았다(`code.Diff`, `code.SvnDiff`). 고쳤다.

- 같은 날 이어서: 초안 1시간 만료(시간 기록 `yona.draftTimes`), 미니맵 처리기를 `rafThrottle`+`passive`+`ResizeObserver`로 바꿨다. 리뷰 목록 높이는 바꾸지 않고 비교 스크린샷을 `architecture/review-list-height/`에 보관했다.

- 같은 날 마지막: 리뷰 목록 높이를 CSS(`max-height: calc(100vh - 20px)`, 세로 flex)로 바꾸고 `code.Diff.js`의 `_setReviewListHeight`와 `_isReviewContainerStuck`를 지웠다. 실제 앱(Chromium, Firefox)에서 5개 스크롤 지점 모두 목록 높이 634px, 붙는 위치 10px을 확인했다.

## [2026-11-10] fix | SVN 미니맵 실제 확인과 댓글 위치 링크 수정

- 검증용 앱에 SVN 프로젝트(`admin/svnproj`, 리비전 2개, 댓글 여러 개)를 직접 만들어 미니맵을 Chromium과 Firefox에서 확인했다(12건 통과). 이때 미니맵 댓글 위치 링크가 `[object Object]`로 만들어지던 결함을 찾아 고쳤다.
- `moment-with-locales.min.js`를 앱에서 빼고 `src/test/js/vendor`로 옮겼다(시험의 비교 기준으로만 쓴다).
- 조직·프로젝트 이름은 서버가 HTML 문자를 거절하므로 XSS 경로가 없음을 확인했다.

## [2026-11-10] build | hg4j 1.1.3으로 올림

임시 snapshot jar 줄을 지우고 Central의 1.1.3을 쓴다. Mercurial, SSH, 병합, LFS 시험이 통과했다(3분 48초). 자세한 내용은 architecture/mercurial-plan.md.

## [2026-11-10] 검사 | `.review-container`의 `display: flex` 레이아웃 점검

- 이번 작업에서 `display: flex`를 넣은 곳은 `.review-container` 하나이다. 변경 전 스타일(flex와 `max-height` 없음)과 현재를 같은 화면에서 번갈아 적용해 위치와 크기를 비교했다.
- 커밋 비교 화면(Chromium, Firefox, 폭 1280/1024/768/480px): 카드가 적을 때 변경 전후가 완전히 같다. 카드가 많으면 목록 높이만 화면 높이로 제한된다(의도). 탭, 숨김/보임 버튼, 닫힘 탭 전환에 깨짐이 없다.
- 풀 리퀘스트 변경 화면: 검증용 DB에 Git 프로젝트 `admin/gitproj`(브랜치 `main`, `feature`)와 풀 리퀘스트 1건, 리뷰 댓글 8개를 직접 만들어 같은 검사를 했다. 3개 폭 모두 변경 전후가 같고, 숨김/보임 뒤 패널이 같은 위치와 크기로 돌아온다. 페이지 오류 0건.
- 결론: 레이아웃이 깨진 곳은 없다. 좁은 화면(패널이 본문 아래로 쌓이는 배치)에서도 긴 목록은 화면 높이로 제한되고 안쪽에서 스크롤된다.

## [2026-11-10] ci | `next`의 GitHub Actions 워크플로를 `next2`에서 동작하게 맞춤

`next`의 `.github/workflows/ci.yml`을 그대로 가져온 뒤, 깨끗한 클론(`git clone`)에서 CI와 같은 명령을 돌려 `next2`와 어긋나는 곳을 찾아 고쳤다.

| 문제 | 원인 | 조치 |
|---|---|---|
| 빌드가 GC 과부하로 중단 | `gradle.properties`가 없어 Gradle JVM 기본 힙(512MB)에서 `-Pkotlin.compiler.execution.strategy=in-process` 컴파일이 죽는다. 로컬은 빌드가 최신이라 가려져 있었다 | `gradle.properties`(Gradle과 Kotlin 데몬 힙 3GB)를 추가했다. 깨끗한 클론에서 빌드 1분 14초 |
| `JsLibraryVersionsTest`가 클론에서만 NPE | `javascripts/service`가 비어(스크립트를 `esm/service`로 옮김) git이 저장하지 않는다. 로컬에는 빈 폴더가 남아 있었다 | 시험이 `esm/service`를 읽게 고쳤다 |
| `push` 트리거가 `next`뿐 | 브랜치 이름이 고정되어 있었다 | `[next, next2]`, 캐시 쓰기 조건도 `next2`를 포함 |
| `mysql` 매트릭스 | `TestDatabase`에 MySQL이 없다(`h2\|postgres\|mariadb\|mssql\|cubrid`) | 매트릭스에서 뺐다 |
| `unit` 30분 제한 | 전체 시험이 로컬에서 16~18분 | 60분으로 늘렸다 |
| e2e 작업 | `next2`의 `e2e`는 전 화면 확인 도구(seed, crawl, compare)이고 `npm test` 시험 묶음, `package-lock.json`, `playwright.config.ts`가 없다. `/bootstrap-setup`과 `--yona.data`, `--yona.signup.require-email-verification`, `--yona.*.base-dir` 설정도 `next2`에 없다 | 앱 기동 확인 작업(`boot`)으로 바꿨다: `--yona.data-dir`로 기동해 `/-_-actuator/health`가 UP이고 `/users/loginform`이 200인지 본다. 깨끗한 클론에서 14초 만에 UP |

확인: 액션 버전(`checkout` v7, `setup-java` v6, `setup-gradle` v6, `upload/download-artifact` v7, `setup-node` v7)은 모두 실제 태그가 있다. JS 시험(633개)은 CI에 들어 있지 않다(`playwright`를 저장소 밖 `node_modules`에서 가져온다).

## 2026-11-10 소셜, SSO, LDAP 자동 생성 로그인 ID가 조직 이름과 겹치지 않게 했다 (R-59-15)

열린 PR 10건을 현재 `next`와 대조하다가 #847이 지적한 틈을 확인했다. v1.6의 가입 폼과 `isUsed`는 사용자 ID와 조직 이름을 함께 확인하지만, 소셜 로그인의 자동 생성(`newLoginIdWithoutDup`)은 사용자 ID만 확인한다. `generateLoginId`를 쓰는 소셜, SSO, LDAP 신규 생성이 모두 같은 틈이 있었다. TDD로 `SignupServiceLoginIdTest`에 3건(조직 이름 겹침, 대소문자와 `-yona` 겹침, 가입 폼 사용 여부 확인과 일치)을 먼저 추가해 실패를 확인하고 `SignupService.isFree`로 고쳤다. 관련 시험(social, sso, ldap, signup)은 통과했다. 장부는 `v16-retained-defects.md` R-59-15.

## 2026-11-10 v1.6 데이터 보정 4건을 이관 명령으로 분리했다 (D-125, A-439)

시작 때 자동으로 돌던 네 보정(`PullRequestStartup`, `ApiTokenService.migrateLegacyTokens`, `ReviewerSettingMigration`, `PullRequestReviewBackfill`)에서 `ApplicationRunner`를 떼고 `V16DataMigration`이 순서대로 돌리게 했다. 서버를 끈 상태에서 `scripts/migrate-v16.sh <jar>`(`--yona.migrate=v16`)로 실행하며, 이관하지 않고 시작하면 `V16MigrationNotice`가 경고만 남긴다. TDD로 `V16DataMigrationTest` 3건과 `V16MigrationWiringTest` 2건을 먼저 써서 컴파일 실패를 확인한 뒤 구현했다. 실제 실행으로 확인한 것: 빈 DB에서 종료 코드 0, 옛 토큰을 심은 파일 DB에서 서버가 경고하고 정상 시작, 이관 명령이 토큰 1건을 옮기고 종료 코드 0, 다시 돌리면 변화 0건. 실행해 보고서 웹 계층을 끄는 방식이 시작에 실패하는 것을 알아 임의 포트로 바꿨다.

전체 H2 시험(이관 명령 분리 뒤): 4,952건, 실패 0, 건너뜀 2, 16분 18초.

## 2026-11-10 토큰 범위를 범위당 한 행으로 바꿨다 (D-126, A-440)

선생님 지적으로 옛 토큰에 모든 범위를 적고 컬럼을 넓히던 설계를 바로잡았다. 토큰과 기기 인증 요청의 범위를 `api_token_scope`, `device_authorization_scope`에 한 행씩 저장하고, 옛 토큰은 범위 행 없이 접속 때 사용자 권한만 적용한다. `audit_log.token_scopes`는 `TEXT`로 바꾸고 `SchemaColumnWidener`와 그 시험을 없앴다. TDD로 `ApiTokenScopeRowsTest` 6건, `ApiScopeColumnMigrationTest` 5건, `ScopeColumnMigratorTest` 4건을 먼저 써서 컴파일 실패를 확인한 뒤 구현했다. 이전 빌드의 문자열 범위는 이관 명령의 0번 단계가 행으로 옮긴다.

전체 시험을 돌리던 중 실패 3종류를 찾아 고쳤다: `DataExchangeTest`(내보내기가 `API_TOKEN.scopes` 열을 읽어 `API_TOKEN_SCOPE` 표로 바꾸고 시험 2건 수정·추가), `ThemeColorTest`(배지를 `text-bg-warning`으로), `MessageParityTest`(새 키 `apiToken.scopes.unrestricted`를 의도적으로 더한 키 목록에 추가). 실제 앱 e2e(`e2e/token-scope.mjs`)는 이전 빌드의 DB 사본에서 이관 명령을 돌린 뒤 29건 모두 통과했다: 범위 생성, 편집 저장, 포함 관계, 모두 해제, 문자열에서 이관한 토큰, 범위 제한 없는 옛 토큰과 범위를 고른 뒤의 변화, 삭제.

## 2026-11-10 개인 소셜 로그인을 일체 제거했다 (X-48, D-127)

TDD로 `SocialLoginRemovedTest` 5건(클래스, 설정, 경로, 화면 틀, 로그인 화면에 단추 없음)을 먼저 써서 5건 모두 실패하는 것을 확인한 뒤 지웠다. 지운 것: `domain/social`, `web/social`, `ProviderLogos`, `restricted.html`, 설정 `social`·`socialLoginOnly`, 로그인·로그인 대화상자·가입·사이드바·사용자 메뉴·사용자 페이지의 소셜 부분, 로그인 화면 진입 때의 소셜 세션 이어받기, 소셜 시험 11개 파일, 소셜 설정 안내 문서 2개와 README 링크. 고친 시험: `RouteParityTest`·`RouteCoverageTest`(제거한 경로를 의도한 누락으로 등록), `SiteSecurityTest`(`/logout`을 `/users/logout`으로), `RealServerRenderTest`(익명 방문은 세션을 만들지 않는다), `SsoLoginPageTest`(소셜을 막는 시험 삭제), `AuditCoverageTest`. 영향 있는 5개 클래스는 통과했다.

## 2026-11-10 SSO로 연결된 사용자의 비밀번호 생성을 막았다 (D-128)

실제 SSO 로그인 흐름(가짜 OIDC IdP, Playwright)에서 로그인, 사이드바의 로그아웃 링크, 다시 로그인을 확인하다가 SSO 사용자가 비밀번호 재설정으로 로컬 비밀번호를 만들 수 있음을 알렸고, 선생님이 막으라고 하셨다. TDD로 `PasswordResetSsoTest` 6건을 먼저 써서 4건 실패를 확인한 뒤 `PasswordResetController`에서 막았다. 같은 흐름에서 `OAuthAuthorizationPurger`의 `@Transactional` 자기 호출 결함(하루 한 번 정리가 항상 실패)을 발견했고, 고치기 전이다.

## [2026-11-10] build | X-43 인증 구조 표준화 계획 갱신과 착수 결정 (D-129)

선생님이 "x-43 진행하자"고 하셔서 2026-11-04 계획서를 현재 코드와 대조해 다시 썼다. 전제가 바뀐 곳 일곱 가지: 로그인 유지 쿠키는 이미 서명 방식으로 재설계되었고(R-05 해결, `yona.token`), 소셜 제거로 쿠키를 만드는 곳이 한 곳이 되었으며, 해시 호출 지점은 8개 파일로 확정되었고, 토큰 범위 판정(`scopesOf`)과 SSO 비밀번호 차단(D-128)이 생겼고, 전체 시험은 선생님 지시 때만 돌리는 규칙이 생겼고, `authenticateBasic`은 아직 죽은 코드로 남아 있다. 1단계를 작업 다섯 개(특성화, 부품, 호출 지점 이동, 상수 시간 비교, 제공자)로, 2단계를 다섯 개로 쪼갰다. 코드는 아직 바꾸지 않았다.

## [2026-11-10] build | X-43 1단계 구현: 비밀번호 처리를 한 곳으로 (D-129, A-441)

TDD로 진행했다. 특성화 시험 10건(`UserPasswordCharacterizationTest`, `LocalAuthenticatorLdapOrderTest`)을 먼저 고정하고, `UserPasswordService`, `LegacyPasswordEncoder`, 구조 시험 `PasswordHashingStructureTest`(7개 파일을 목록으로 보이며 Red), `YonaPasswordAuthenticationProvider` 순으로 시험을 먼저 썼다. 호출 지점 7개 파일을 옮기고 `authenticateBasic`을 지웠다. 영향받는 클래스 시험은 모두 수정 없이 통과했고(보안·로그인·LDAP·SSO 묶음 70초, 로그인 관련 화면 묶음 69초), 전체 시험은 돌리지 않았다. 계획과 달리 `YonaUserDetailsService`는 만들지 않았고 제공자는 빈이 아니다(A-441).

## [2026-11-10] build | X-43 2단계 구현: 쿠키와 토큰을 표준 부품으로 (2-1~2-3, A-442)

특성화 시험 8건(`RememberMeAuthenticationTest`)으로 쿠키 인증을 고정한 뒤 `YonaRememberMeServices`(시험 6건 먼저), 토큰 제공자 둘(시험 7건 먼저)을 만들고 필터를 줄였다. 영향받는 시험 묶음(보안, 토큰, OAuth, 감사, Git 토큰, MCP, 2단계 인증, 로그인)은 수정 없이 통과했다(44초). 2-4(인증 이벤트)는 토큰 실패 횟수를 부르는 곳이 네 곳인데 세 곳이 `ProviderManager`를 쓰지 않고 로그인 감사도 흐름에 따라 달라, 그대로 옮기면 흩어진다고 판단해 범위 축소를 제안했다.

## [2026-11-10] build | X-43 3단계 구현: 비밀번호 로그인을 스프링 인증 필터로 (A-443)

선생님이 2-4를 접고 3단계로 바로 진행하라고 하셔서 `LoginController`의 비밀번호 로그인 판정과 성공, 실패 처리를 `PasswordLoginFilter`와 처리기 둘로 옮겼다. 시험 먼저: 특성화 7건(세션 식별자 회전, 캐시 금지 헤더, 감사 기록), 제공자의 SSO 전용 관문 2건, 매처 4건, 구조 시험 3건(Red 확인). 로그인 관련 묶음이 **수정 없이** 통과했고(46초, 48초) 실제 브라우저 16건(`e2e/login-flow.mjs`)도 통과했다. 실패 4건은 필터가 디스패처 서블릿 앞에서 응답을 끝내 `flash()` 매처가 읽는 출력 플래시 요청 속성이 비었던 것이며, `saveFlashBeforeDispatch`가 그 속성에도 노출하게 고쳤다. 전체 시험은 돌리지 않았다.

## [2026-11-10] build | X-49 수준 1~2: 범위를 SCOPE_ 표준 권한으로, 판정은 권한 기준으로 (A-444)

선생님이 통짜 커밋 후 진행하라고 하셔서 X-43까지 한 커밋(ee5a5e6af)으로 묶은 뒤 시작했다. 수준 1은 권한 변환(시험 7건 먼저), 수준 2는 `allowsAuthorities`(동등성 시험 먼저, 1만 건 이상). 필터 체인에 거는 방식은 MVC 패턴 선택 이전이라 동작이 달라져 인터셉터에 두었다. 영향 범위 시험(security, web.api, oauth2server, mcp, audit, web.access)이 수정 없이 통과(115초). 전체 시험은 돌리지 않았다.

## [2026-11-10] query | X-50 검토: 토큰 인증을 표준 자원 서버 필터로 바꾸는 안은 하지 않기로 함 (A-445)

선생님이 OAuth 토큰도 스프링 시큐리티로 하자고 하셔서 구현 전에 표준 `BearerTokenAuthenticationFilter`의 실패 흐름을 확인했다. 실패하면 체인을 잇지 않고 401로 끝나 "틀린 토큰은 익명으로 진행"이라는 현재 계약을 지킬 수 없다. 코드는 바꾸지 않았다.

## [2026-11-10] build | argon2id 도입 (D-131, A-446)

선생님 지시로 새 해시와 비밀번호 변경을 argon2id로 쓰고, v1.6 해시는 계속 확인하다가 로그인 성공 때 바꾼다. 시험 먼저: 서비스 3건 수정과 1건 추가, 제공자 3건 추가(갱신, 틀리면 유지, 쿠키 서명 변화). Red 5건을 확인한 뒤 구현했다. 기존 시험 중 v1.6 해시 일치를 단정한 곳을 고쳤다. 영향 범위 시험(security, web.user, web.site, web.git, domain.user, oauth2server, web.api)이 통과했다(172초). 알려진 영향: 되돌리기 불가, 해시가 바뀌는 로그인 때 다른 기기 쿠키가 한 번 무효.

## [2026-11-10] build | LDAP 접속과 검색을 스프링 시큐리티 LDAP 부품으로 교체 (D-132, A-447)

선생님 지시로 `JndiLdapDirectory`를 `SpringLdapDirectory`로 바꿨다. 시험 먼저: 실제 메모리 LDAP 서버 시험 8건을 새 클래스 이름으로 옮기고 특수 문자 이름, 제한 시간 시험을 더해 Red(컴파일 실패)를 확인한 뒤 구현했다. 기존 동작 시험이 수정 없이 통과했다(LDAP, 로그인, 보안, SSO 설정, OAuth 재개, 지표 묶음 59초). 설정 화면 코드는 바꾸지 않았다(작업 전 캡처 3장은 `shots/sso-before`).

## [2026-11-10] build | LDAP 서버별 호환성 시험 (A-448)

선생님 요청으로 OpenLDAP 3종(익명 허용, 익명 차단, 본인 항목만 읽기)과 Apache DS를 컨테이너로 띄워 `SpringLdapDirectory`를 확인했다. 로그인은 익명 설정과 무관하게 되지만, 로그인 사용자가 검색 기준 항목을 읽지 못하면(OpenLDAP 기본 규칙) 실패한다. 이메일 형식 바인드는 두 서버 모두 거부한다. Apache DS 익명 차단은 구성하지 못했다. 실제 서버 시험 7건 통과(스크립트 전체 10초).

## [2026-11-10] build | LDAP 먼저 검색해 DN 찾기와 조회용 계정 (D-133, A-449)

선생님 승인(yes)으로 LDAP을 "검색으로 DN 찾기 후 바인드"로 바꾸고 조회용 계정(DN, 암호화한 비밀번호)을 선택 입력으로 더했다. 익명 검색이 안 되면 v1.6 방식으로 되돌아간다. 시험 먼저: 디렉터리 9건(Red 확인), 설정 저장 7건, 화면 2건. 실제 서버 시험 9건(OpenLDAP 3종과 Apache DS)과 브라우저 8건 통과, 영향 범위 묶음 80초. 전체 시험은 돌리지 않았다.

## [2026-11-10] build | 정리 작업 확인, 쓰이지 않는 코드 제거, SSO 설정 화면 입력란 배치 (A-450)

`TemporaryFileCleaner`의 실제 실행 경로를 트랜잭션 없이 시험했고 지우기는 실패하지 않았다(원자성만 없음). `LegacyPasswordEncoder`와 `LdapQueries.filterOf`, `escapeFilterValue`를 시험과 함께 지웠다. SSO 설정 화면은 A-377의 206px 고정 규칙 때문에 입력란이 칸을 채우지 못했던 것이라 `w-100`과 `sso-form`(46rem)으로 고쳤다. 영향 범위 묶음(site, ldap, security, 정리 작업, 메시지, 테마) 73초.

## [2026-11-10] build | 신설 화면의 글 입력란 폭 점검과 수정 (A-451)

선생님 요청으로 전체 템플릿을 점검했다. 206px 고정 규칙에 걸리는 입력란 68개 중 v1.6을 옮긴 28개는 v1.6 모양이라 두고, 신설 화면 16개에 `w-100`을 더했다(감사 로그 필터, OAuth 앱, 배포 키, GPG, SSH, 기기 인증, 토큰, 위키 편집). 구조 시험을 먼저 써서 Red(16개)를 확인했다. 관련 화면 시험 244건 통과(74초). 위키 편집 화면은 이 인스턴스에서 열리지 않아 렌더링을 확인하지 못했다.

## [2026-11-10] query | 위키 편집 화면 렌더링 확인 (A-451 보완)

선생님이 위키를 켜서 확인하라고 하셔서 검증용 사본 DB의 `gitproj`에서 위키 메뉴를 켜고 `/admin/gitproj/wiki/_new`를 측정했다. 제목과 편집 메시지 입력란이 칸 전체 폭(938px)으로 첨부 칸과 정렬된다. 위키가 404였던 것은 프로젝트의 위키 메뉴가 꺼져 있어서였다.

## [2026-11-11] build | 위키 편집창 높이 수정, 2단계 인증 화면 확인 (A-452)

선생님이 위키 편집창 높이를 지적하셨다. 원인은 이슈 화면만 `.content-wrap`의 300px 규칙을 받는 것이라 `_wiki.scss`에 위키 전용 규칙을 더했다(Red 확인 후). 이어 2단계 인증 화면을 새 사용자로 TOTP를 실제 등록해 모두 캡처했고 이상이 없었다. 위키와 구조 시험 통과.

## [2026-11-11] build | 신설 화면 전반 점검, 규칙 묶음과 OAuth 앱 폼 너비 수정 (A-453)

선생님 승인으로 신설 화면 26곳을 자동 점검하고 일부는 눈으로 확인했다. 규칙 묶음 폼(옛 크기 클래스 정의 없음)과 OAuth 앱 폼(760px 카드와 어긋남)을 고쳤다. 구조 시험 4건 Red 확인 후 통과, 관련 클래스 묶음 통과. 위키 페이지와 OAuth 동의 화면은 보지 못했다.

## [2026-11-11] build | GitLab 방식 UI 정보 구조(IA) 제안 작성 (D-134, 확인 대기)

선생님 요청으로 현재 내비게이션(전역, 프로젝트, 조직, 사용자 설정 탭 11개, 사이트 관리 사이드바 13개, 프로젝트 설정 탭 10개)을 수집해 GitLab 방식 IA를 `architecture/ui-ia-gitlab.md`로 짰다. 맥락별 왼쪽 사이드바, 경로, 페이지 머리, 화면별 이동 대응표, 5단계 계획, 결정할 6가지를 담았다. 구현은 하지 않았고 브랜치 `ui-improvements`에서 확인을 기다린다.

## [2026-11-11] build | IA 보정: 레거시 핀 왼쪽 사이드바 반영 (D-134)

선생님이 레거시에도 왼쪽에 숨겨진 사이드 셸이 있다고 짚으셨다. 확인하니 `common/sidebar` + `/user/sidebar`의 핀 사이드바(상단 왼쪽 파란 화살표)가 있었고, 맥락 메뉴가 아니라 즐겨찾기, 프로젝트, 최근 읽은 이슈 전환 목록이며 iframe(`mainFrame`)으로 구현되어 있었다. 같은 목록이 오른쪽 `#mySidenav`에도 중복된다. 현재 구조 목록에서 빠뜨렸던 것을 정정하고, 새 셸의 전환기로 흡수하는 안(iframe 제거, 기억 키 유지)과 결정 7번을 더했다.

## [2026-11-11] build | IA 보정: 폰, 태블릿, 갤럭시 폴드 반응형 (D-134 8번)

선생님이 모바일 폰, 태블릿, 갤럭시 폴드 펼침 대응이 필요하다고 하셨다. 레거시 화면 7개를 6개 폭(344, 390, 673, 768, 1024, 1280)에서 측정하니 344, 390, 673px에서 5개가 정확히 10px 가로로 넘쳤고(`.row`가 여백 있는 컨테이너 없이 놓임) 768px 이상은 넘침이 없었다. 3구간(서랍, 레일, 고정) 설계와 폴드 대응 원칙, 뷰포트 매트릭스 시험, 결정 8번을 IA에 더했다. 실제 기기로는 확인하지 못했다.

## [2026-11-11] build | D-134 승인(3번 수정): 폰과 폴드 접힘은 사이드바 기본 접힘

선생님이 IA 권장안 8가지에 대체로 동의하시고 폰과 갤럭시 폴드 접힘은 사이드바 기본 접힘으로 고치셨다. 좁음 구간은 닫힌 채 시작하고 기억하지 않으며, 기억 값은 넓음에서만 쓴다는 규칙, 시험 항목(좁음에서 불러오면 닫힘)을 더했다. 상태를 승인으로 바꿨다. 항목별 확인이 아니라 "대체로 동의"를 읽은 것이라 결정 기록에 그렇게 적었다.

## [2026-11-11] build | IA 보정: 새로고침과 첫 그림(깜빡임 없음) 설계 (A-454)

선생님이 펼침 상태에서 새로고침하면 어떻게 되는지 물으셨다. 구간별 결과를 정리하고, 깜빡임을 막는 설계(기본 상태는 CSS, 접힘 기억은 그리기 전 스크립트와 `data-sidebar`, 전환 효과는 첫 그림 뒤에만)와 새 저장 키, 예전 키 옮김 규칙, 시험 항목 (아)~(카)을 IA에 더했다. 구현하지 않았다. CSP로 인라인 스크립트가 막히는지는 확인하지 못했다.

## [2026-11-11] build | IA 보정: 폰과 폴드 접힘은 기억에서 완전 제외 (A-454 보강)

선생님이 폰과 폴드 접힘은 기억 제외라고 하셨다. 읽기 규칙은 이미 있었고, 좁음에서 쓰지 않는다는 점과 예전 키의 이전과 삭제를 넓음에서만 한다는 점이 빠져 있어 명시하고 시험 항목 (타), (파)를 더했다. 구현하지 않았다.

## [2026-11-11] build | 새 UI 클라이언트 저장소(IndexedDB) 설계 (D-135, 확인 대기)

선생님이 새 UI는 IndexedDB를 적극 활용하라고 하셨다. 지금의 저장소 사용(localStorage 초안, 사이드바, 2단 보기, 탭, 안내 등)을 코드에서 조사하고 `architecture/ui-client-storage.md`를 썼다. 담을 것과 담지 않을 것(세션, 토큰, 비밀, 본문), 하이브리드(첫 그림 값만 동기 거울), `idb`, 시험, 결정 6가지를 담았다. IA의 깜빡임 방지와 IndexedDB의 비동기가 충돌해 하이브리드를 권했다. 구현하지 않았다.

## [2026-11-11] build | 새 UI htmx 활용 설계 (D-136, 확인 대기)

선생님이 htmx도 적극 활용하라고 하셨다. 현재 htmx 사용(D-96, 목록 영역 교체 5곳, `HX-Request` 계약, 서버 재로드 이력, 전체 이동 대체, CSRF는 `yona.Csrf.js`)을 코드로 확인하고 `architecture/ui-htmx-plan.md`를 썼다. 셸 이동, 폼 422, 행 갱신, 지연 불러오기, 폴링, 전환기 캐시, `Vary: HX-Request`, 화면 단위 옵트인(swap-safe 문턱), 시험, 결정 8가지를 담았다. IA의 전환 문장과 저장소 설계의 `switcher` 값(조각 문자열)을 맞춰 고쳤다. 구현하지 않았다.

## [2026-11-11] build | IA 보정: 사용자 팝업 메뉴와 로그인 후 홈(대시보드), 이전 오류 정정 (D-134)

선생님이 기존 사용자 팝업 메뉴와 로그인 후 홈을 물으셨다. 실제 화면으로 확인하니 IA에 오류가 둘 있었다: (1) "홈 탭 7개"는 틀렸다. 7개는 사용자 팝업 패널의 탭(즐겨찾기, 프로젝트와 하위 4탭, 최근 읽은 이슈)이고 홈은 소개 블록과 탭 3개(알림, 내 이슈, 내 파일)이다. (2) 상단 바의 "코드 주고받기(내가 관련된 것)"는 v1.6에 없는 화면(내 풀 리퀘스트)이라 뺐다. 사용자 팝업 패널을 짧은 드롭다운과 전환기로 나누고, 홈 탭 3개를 홈 사이드바 항목으로 옮기고, 오른쪽 요약 열은 넣지 않는 설계(4.2.2절)와 결정 9~11을 더했다. 구현하지 않았다.

## [2026-11-11] build | 새 UI 단축키 설계 (D-137, 확인 대기)

선생님이 전역 단축키를 물으셨다. v1.6 위키의 전수 조사표(`web/js-common-module-details.md`)와 코드(`ShortcutKey.js`, `Usermenu.js`, `scripts.html`, `project/menu.html`)를 읽고, 현재 화면에서 `H I C N A U F` 동작을 확인했다(`B`는 게시판 메뉴가 꺼진 프로젝트라 동작하지 않음, `ALT+S`는 `accesskey`라 자동 시험 불가). `architecture/ui-shortcuts.md`에 현황, 문제점, 전역/맥락/화면 설계, 접근성, 시험, 결정 8가지를 썼다. `CTRL+SHIFT+ENTER`의 v2 동작은 확인하지 못했다. 구현하지 않았다.

## [2026-11-11] build | 홈과 사용자 메뉴 확인 보강: 알림이 있는 알림 화면, 내 파일, 일반 사용자 상단 바 (A-455)

선생님이 확인하지 못한 부분을 채워 진행하라고 하셨다. 검증용 사본 DB에 일반 사용자를 가입시키고 이슈, 댓글, 파일을 채워 화면을 열어 확인했다. IA의 사이트 관리 위치를 정정했고(상단 바 렌치 유지, 일반 사용자에게는 없음), 알림 항목 구성과 "More", 내 파일의 영문 열 이름, 사용자 패널의 빈 상태를 기록했다. 확인 도중 스크립트가 이슈를 닫은 일(검증용 DB에만 영향)을 기록했다.

## [2026-11-11] build | 알림 More 단추 400 결함 수정, 알림 종류 전수 시험, 확인 항목 마무리 (A-456)

검증용 DB에 알림 47개를 채워 More를 눌러 보다가 요청 주소에 `&amp;`가 글자로 남아 400이 나는 결함을 찾아 TDD로 고쳤다. `NotificationEveryTypeTest`(34종, ko/en)를 더했고, 일반 소유자 상단 바, 비로그인 홈, 핀 사이드바 안의 화면, 응답 헤더(CSP 없음)를 확인해 IA 문서 9절의 미확인 항목을 정리했다.

## [2026-11-11] build | 단축키 v2 동작 확인 마무리, 코드 이력 `A` 덮어쓰기 결함 기록 (R-147)

`L E ← → CTRL+A Q S CTRL+ENTER`가 동작하고 `CTRL+SHIFT+ENTER`는 v1.6처럼 동작하지 않음을 Playwright로 확인했다. 25개를 넘는 이력을 만들어 코드 이력의 `A`가 전역 `A`에 덮이는 v1.6 결함을 찾아 장부(R-147)에 올렸다.

## [2026-11-11] build | 화면 동작 계약 조사(템플릿 230개)와 확인 중 찾은 v2 결함 수정 (A-457, R-148~151)

선생님이 작업 브랜치의 템플릿 기준으로 모든 버튼, 단축키, 레이아웃, 팝업의 동작을 스크립트, 컨트롤러, 권한까지 조사해 v2 계약으로 정리하라고 하셨다. 담당 여덟 개가 `ui-contract/`에 28개 파일(약 7.5천 줄)을 썼다(관리자 역할은 선생님 지적으로 추가). 총괄이 "추측" 항목을 Playwright로 확인해 select2 `val` 다섯 곳, `item-search` 복원, `Maximum length is {0}`, `pageNum=0`의 500, 네트워크 오류 `readyState`를 TDD로 고쳤고, v1.6과 같은 결함 4건을 장부에 올렸다. 조사 담당 한 명의 틀린 판단(이슈 수정 상태 드롭다운)을 정정했다.

## [2026-11-11] build | 서버 권한 후보 재현(비공개 프로젝트와 비구성원)과 2단계 강제 화면 수정 (A-458, R-152~158)

선생님이 데이터를 넣어 재현하라고 하셨다. 검증용 앱에 비공개 프로젝트와 비공개 PR 등을 만들어 비구성원으로 요청해 후보 여덟 건을 모두 재현했다. 가장 심각한 것은 비구성원이 PR을 만들어 비공개 저장소를 자기 저장소로 복사해 읽는 결함(pullrequest-F1)이다. v1.6과 같은 구조의 일곱 건은 장부에 올리고 선생님 결정을 기다리며, v1.6에 없는 2단계 강제의 결함(보안 키 추가 화면)은 고쳤다.
`ui-improvements`의 `9e196f957`을 이 브랜치로 옮겼다(충돌 없음). select2 4.x change 처리기, `jquery.search.js` 복원(`esm/ui/ItemSearch.js`), `Maximum length is 255`, `/sites/userList`와 내 이슈의 `pageNum=0`, `yona.http` 네트워크 오류의 `readyState 0`이다. 근거와 장부(A-457, R-148 이후)는 `ui-improvements`의 위키에 있다.

## [2026-11-11] build | 서버 권한 검사 보강: 코드 주고받기, 이슈 API, 댓글 추천, 게시글 수정과 공지 (A-459)

선생님이 서버 권한 검사를 더하라고 하셨다(새 UI의 정보 구조를 다시 짤 때 벽이 되지 않도록). 비구성원으로 재현한 누락을 TDD로 고쳤다: 코드 주고받기 보내는 쪽과 받는 쪽 읽기 검사, 풀 리퀘스트 소속 확인(댓글, 멘션 후보), 코드 접근 제한의 풀 리퀘스트 화면 적용, 이슈 보조 API 읽기 검사, 담당자 변경 403, 댓글 추천 소속 확인, 게시글 수정 검사 순서와 공지 권한. 달라진 점은 `architecture/differences-from-v16.md`에 표로 적었다. 2단계 강제의 보안 키 추가 화면 수정(A-458)도 함께 들어왔다.

## [2026-11-11] build | `next`와 소스 동기화 확인, `next`에만 있던 이식 기록 반영

`ui-improvements`와 `next`의 `src`가 완전히 같음을 확인했다(`git diff ui-improvements next -- src` 비어 있음). 화면 결함 수정(A-457), 2단계 강제 화면(A-458), 서버 권한 검사 보강(A-459), 알림 More 단추 수정이 양쪽에 같은 내용으로 들어 있다. `next`의 커밋은 `53fa7f9f5`(More), `9df6b12a3`(A-457), `19444a750`(A-458), `21a8463cb`(A-459)이고, `next`의 log에는 "알림 More 단추 요청 주소의 `&amp;` 결함 수정"과 "ui-improvements의 화면 결함 수정 이식" 항목이 따로 있다(이 브랜치에는 같은 내용이 위 A-456, A-457 항목에 있다). 위키는 `ui-improvements`가 `ui-contract/`와 IA 문서(D-134~D-137), 재현 결과(A-458, R-147~R-159)를 더 가지고 있고, `next`는 `differences-from-v16.md`의 \"서버 권한 검사 보강\" 표와 A-459를 같은 내용으로 가진다.

## [2026-11-11] build | 변경된 화면 동작을 web 위키에 반영, 남은 발견 사항 집계와 다섯 건 확인 (R-160~R-164)

선생님이 변경된 화면 사항의 위키 반영과 ui-improvements 중 발견된 결함을 점검하라고 하셨다. A-456~A-459의 화면과 서버 동작 변경을 `web/`의 열네 페이지와 `architecture/two-factor.md`, `standard-refactor-plan.md`에 반영했다. 계약 조사의 발견 사항 251건 중 221건이 코드 읽기 근거로만 남았음을 집계해 `ui-contract/index.md`에 적고, 그 가운데 영향이 있어 보이는 다섯 건을 브라우저로 확인해 장부에 올렸다.
## [2026-11-11] build | 계약 조사 재현 결과의 수정과 선생님 결정 반영 (A-460)

`ui-improvements`의 재현 검증에서 나온 v2 신규 결함과 v2 추가 기능의 결함을 이 브랜치에 고쳤다(커밋 약 20개, 시험 먼저). 메일 화면 표현식 실행, 익명 내 파일, 익명 파일 업로드 명의 위조를 막았고, 선생님 결정(`site-F6` 켜기 단추, `code-F7` Mercurial 기본 위치와 12자, `shell-F14` 죽은 파일 정리)을 반영했다. 컨텍스트 경로(`shell-F16`)와 OAuth 설계 한계는 선택을 기다린다. 표는 `architecture/differences-from-v16.md`에 있다.

## [2026-11-11] build | 계약 조사 221건의 재현과 v1.6 대조 완료, 결과 문서와 선택 대기 정리 (A-460, A-461)

담당 일곱 명이 발견 사항 221건을 v2와 공식 v1.16.0에 같은 요청으로 재현해 판정했다(v1.6 결함 유지 139, 결함 아님 32, v2 추가 기능의 결함 28, 문서 문제 11, v2 신규 결함 10, 재현 불가 1). v2 쪽 결함은 선택 대기 8건과 조치 없음 1건을 뺀 나머지를 고쳤다(`next`와 `ui-improvements`). 계약 문서의 각 행에 판정과 수정 상태를 표시하고 `ui-contract/verification/index.md`를 만들었다. 남은 선택지와 권장안은 A-461이다.

## [2026-11-11] fix | v1.6에서 물려받은 결함 74건 수정과 확인 대기 20건 정리 (A-462, A-463)

선생님 지시("1.6부터 있던 결함도 수정해줘")에 따라 담당 네 명(W1~W4)과 총괄이 "v1.6 결함 유지" 139건을 분류해 74건을 시험 먼저로 고쳤다. SKIP 49건, ASK 20건은 `decisions.md` A-463에 선택지와 권장안을 적었다. 네 담당의 커밋을 `ui-improvements`에서 합쳐 충돌 4곳(시험 파일의 나란한 추가, 메시지 파일 끝, `failureReason` 중복 정의)을 풀었고, `next`에는 소스와 시험만 같은 순서로 옮겼다. `SiteSecretTest`의 argon2id 이전 기대값 회귀를 고쳤다. 계약 문서의 검증 태그 65건을 "수정함"으로 갱신했다. 시험: 담당 합집합 Kotlin 클래스(1034건)와 JS 전체(653건)가 통과했고, 총괄이 고친 6건은 각각 수정을 빼면 실패하는 것을 확인했다.

## [2026-11-11] fix | A-461과 A-463 결정 28건의 구현 (A-464)

선생님 결정(project-F21 유지, issue-F24는 메뉴가 꺼지면 접근 차단, 나머지 권장안 수용)에 따라 시험 먼저로 구현했다. 로그인과 기기 코드 잠금과 DB 저장, OAuth 동의 폼 CSRF, 컨텍스트 경로, 한글 아이디와 이름 규칙, 메뉴를 끈 기능의 주소 차단, 관리자 자기 보호, 이전 화면 정리, 고정 문구의 메시지 키 전환 등이다. 시작 시점부터 실패하던 `DataTablesTest`(X-43의 `api_token_scope` 표가 목록에 없었다)와 병합 때 드러난 회귀 시험 셋(`ExternalPullRequestApiTest`의 비공개 프로젝트 준비, `MigrationPageTest`의 영어 화면 한국어 주석, `SiteSecretTest`)도 고쳤다. 남은 것은 welcome-F3(비밀번호 정책 값)과 도움말 본문의 네 언어 번역이다.

## [2026-11-11] feat | 비밀번호 정책 NIST 기준 구현 (A-465, welcome-F3)

선생님 결정에 따라 최소 8자, 최대 128자, 흔한 비밀번호와 아이디, 이메일과 같은 값 거절 정책을 `PasswordPolicy`로 두고 가입, 변경, 재설정, 최초 관리자 설정에 적용했다. 화면의 4자 검사를 8자로 올렸고 메시지 3개를 더해 5개 언어로 옮겼다. 정책 이전에 한 글자 비밀번호를 쓰던 시험들은 정책에 맞는 값으로 바꿨다. 시험: Kotlin 15개 클래스와 JS 661건 통과.

## [2026-11-11] feat | Mercurial "기본으로 설정" 구현 (A-467, code-F7)

선생님 결정에 따라 아무 일도 하지 않던 단추를 구현했다. 기본으로 정한 북마크 이름을 `.hg/yona-default-branch`에 적고 기본 판정의 첫 후보로 삼는다. `@` 북마크로 구현하려던 처음 안은 `@`가 리비전에 고정되어 새 커밋을 따라가지 않는 결함이 있어 바꿨다(A-467). `VcsType.MERCURIAL`에 `DEFAULT_BRANCH`를 켜고 서버는 없는 이름을 400으로 답한다. 계약 문서(`code.md`, `code-vcs.md`, `project-settings.md`)를 맞췄다.


## [2026-11-11] docs | UI 정보 구조(IA) 재설계 v2와 TS 전환 조사 (D-138, D-139)

선생님 지시로 갱신된 UI 계약에서 IA를 다시 도출했다. 주소 181개와 템플릿 230개를 전수로 대 보아(`ui-screen-map.md`) 기존 골격에 빠졌거나 어색한 것 22가지를 찾았고, Bootstrap 5 구성 요소 대응과 TypeScript 구현 구조를 포함한 `ui-ia-v2.md`를 썼다. 스크립트 전환 조사(`ui-ts-inventory.md`: 모듈 88개, 인라인 119블록, 시험 체계, 도구 체인 선택지)를 반영했다. D-138(골격 19가지)과 D-139(TS와 BS5 12가지)를 권장안과 함께 확인 대기로 기록했다. 구현은 하지 않았다. 선생님이 모든 작업 뒤 죽은 코드를 모두 제거하라고 지시하셔서 P4 정리 단계에 넣었다.


## [2026-11-11] docs | 프로젝트 좌측 메뉴를 평평한 목록으로 변경 (D-140, A-468)

선생님이 새 설계에서도 프로젝트 좌측 메뉴를 코드, 이슈, 코드 주고받기, 리뷰, 마일스톤, 게시판, 위키로 보여 달라고 하셨다. 묶음 제목이 있던 GitLab식 구성을 지금의 가로 메뉴와 같은 이름과 순서의 평평한 목록으로 바꿨다(홈 맨 위, 설정 맨 아래, 코드와 설정만 하위 펼침). 라벨은 v1.6처럼 설정 아래로 돌려 D-138 8번의 모호함이 풀렸다. `ui-ia-v2.md`와 `ui-screen-map.md`를 고쳤다. 조직 사이드바를 같은 방식으로 맞출지는 확인 대기이다.


## [2026-11-11] docs | 새 UI 단순화: 평평한 사이드바, 설정 분리, 전환기 상단 바, 반응형 2단계 (D-141, A-469)

선생님이 IA가 복잡해 보인다고 하셔서 복잡하게 만든 곳(사이드바 안의 층, 설정 항목의 펼침, 3단계 폭 구간, 사이드바 맨 위 전환기)을 진단하고 선택을 받았다. 모든 맥락의 사이드바를 묶음 제목 없는 평평한 목록으로, 설정은 "← 프로젝트로"가 붙는 전용 목록으로 분리, 전환기는 상단 바 드롭다운으로, 반응형은 Bootstrap 기본 `lg`의 고정과 서랍 2단계로 바꿨다(아이콘 레일 폐지). `ui-ia-v2.md`와 `ui-screen-map.md`를 고쳤다. "내 코드 주고받기"를 넣을지는 확인 대기이다.

## [2026-11-11] docs | 화면 틀과 아티팩트에 현재 요나 테마색 적용

선생님이 테마색은 같게 하라고 하셔서 실제 앱에서 색을 측정해(상단 바 #1B1B1B, 주황 #FF7332, 활성 메뉴 글자 #FC491E, 성공 #198754) 아티팩트와 화면 틀 230개의 팔레트를 맞췄다. 새 UI도 D-58의 팔레트와 요나 주황을 그대로 쓴다(`ui-ia-v2.md` 4.2). 텍스트로 쓰는 주황만 읽기 쉽게 한 단계 어두운 값(#B8430C)을 썼다.

## [2026-11-11] decision | IA 재설계와 TypeScript 전환 승인 (D-135~D-141)

선생님이 "이대로 진행하자"고 하셔서 D-135, D-136, D-137, D-138, D-139, D-140, D-141을 권장안 전부와 함께 승인으로 기록했다. 겹치는 곳은 D-141이 우선한다. 프로젝트 밖 사이드바에 "내 코드 주고받기"는 넣지 않는다. 추적되지 않는 `frontend/` 폴더 정리와 `loadModule` 폴백 경로 정리는 삭제이므로 별도 확인 전까지 하지 않는다. 구현은 P-1(TS 기반)부터 시험을 먼저 쓰며 시작한다.

## [2026-11-11] feat | TypeScript 빌드 기반과 첫 모듈 (D-139, P-1, A-470)

Gradle `installTs`와 `compileTs`로 `src/main/frontend/ts`를 빌드해 `/assets/javascripts/esm/` 아래에 싣는 기반을 만들었다. 시험을 먼저 썼다: JS 시험 5개(`tsfoundation`)와 Kotlin `TsAssetBuildTest` 3개가 구현 전에 실패했고(Red), 도구 체인과 `core/config.ts`의 `url()`을 만든 뒤 통과했다(Green). 구성은 `architecture/ui-ts-build.md`.

## [2026-11-11] docs | 없앤 구성 요소 장부 (선생님 지시)

화면을 리팩터링할 때 옛 요나 화면의 구성 요소가 새 화면에 없으면 왜 없는지 나중에 볼 수 있게 `architecture/ui-removed-elements.md`를 만들었다. 이미 결정된 옮김과 합침 17건을 미리 적었고, 새 상단 바에서 입구가 사라지는 요소(상단 바의 내 이슈 링크, 개발팀 문의 링크, 업데이트 알림 띠, 프로젝트 머리 배경 배너)는 **확인 필요**로 표시했다. 화면을 새 셸로 옮길 때 같은 커밋에서 갱신한다.

## [2026-11-11] feat | 사이드바 숨기기(TypeScript 첫 화면 모듈) (A-472)

`shell/sidebar.ts`를 만들었다. 시험을 먼저 썼다(JS 5개와 Kotlin 템플릿 시험). 넓은 폭에서 사이드바를 숨기고 다시 보이며 상태를 기억한다. `next` 브랜치로는 이동하지 않는다는 지시를 받아 `ui-improvements`에서만 작업한다.

## [2026-11-11] feat | 사이드바 htmx 이동 (D-136, A-473)

`shell/navigation.ts`를 만들고 사이트 관리 7개, 내 설정 8개 화면을 swap-safe로 옵트인했다. 표지가 있는 화면끼리는 본문, 사이드바, 제목 띠만 바꾸고 문서를 다시 불러오지 않는다(실제 브라우저에서 확인: 센티널 유지, 요청은 XHR 하나). `/loop`를 멈추지 말라는 지시를 받아 반복을 다시 걸었다.

## [2026-11-11] feat | 상단 바: 전환 단추와 짧은 아바타 메뉴 (A-474)

핀 사이드바(iframe) 진입을 전환 단추로 합쳤다. 시험 3개를 새 동작에 맞게 고쳤고 TopBarShellTest 4개를 더했다.

## [2026-11-11] feat | 조직 설정 5개, 프로젝트 4개 swap-safe 표지 (A-473 이어서)

스크립트 없는 화면에 표지를 달고 시험 2개를 더했다. 옛 선택자로 실패하던 DeployKeySettingsTest도 고쳤다.

## [2026-11-11] feat | loadModule 화면 6개 swap-safe (A-473 이어서)

초기화 스크립트를 본문 안으로 옮기고 await import로 순서를 보장했다. 교체 뒤 404 없음 확인.

## [2026-11-11] feat | 내 설정 4개 swap-safe

비밀번호, 이메일, 알림, 토큰 화면. 브라우저에서 교체 5회 오류와 404 없음.

## [2026-11-11] feat | 내 설정 목록 6개 swap-safe

ssh, gpg, oauth-apps, linked-accounts, token-edit, two-factor. 브라우저 교체 5회 오류와 404 없음.

## [2026-11-11] feat | 사이트 관리 데이터 화면 6개 swap-safe

브라우저 교체 6회 오류와 404 없음, 삭제 모달 동작 확인.

## [2026-11-11] feat | 프로젝트 설정 deploykeys, lfs, webhooks swap-safe

브라우저 교체 5회 오류 없음.

## [2026-11-11] feat | 조직 홈, 조직 PR 목록, 이슈 라벨 swap-safe

## [2026-11-11] refactor | 죽은 템플릿 조각 제거

옛 가로 메뉴 조각 4개와 설정 메뉴 파일 2개를 지웠다. SCSS 규칙은 남겼다. 관련 시험 클래스 통과.

## [2026-11-11] refactor | 옛 메뉴 SCSS 규칙과 죽은 선택자 제거

빌드 통과, 프로젝트, 사이트 관리, 조직, 모바일 화면 확인. 좁은 화면에서 `.shell-main`의 가로 스크롤 10px을 `overflow-x: clip`으로 막았다.

## [2026-11-11] verify | JS 시험 전체 676개 통과, htmx 이동의 현재 경계 기록 (A-475)

## [2026-11-11] feat | 화면 수명주기 core/page.ts와 마일스톤 목록 (A-475)

onPageLeave/runPageLeave, 본문 교체 직전 호출. JS 시험 2개 추가, N 단축키 동작 확인.

## [2026-11-11] feat | select2 한 번 싣기(A-476)와 게시판 목록 swap-safe

## [2026-11-11] feat | 이슈 목록 계열 swap-safe, boost 요청은 전체 화면 (A-477)

PullRequestViewTest의 옛 선택자도 고쳤다.

## [2026-11-11] feat | PR 목록, 위키 swap-safe, 교체 뒤 위젯 초기화

## [2026-11-11] feat | 프로젝트 설정 본 화면 swap-safe

## [2026-11-11] feat | 리뷰 목록 swap-safe, 일반 이동 경계 기록 (A-478)

## [2026-11-11] fix | 줄 댓글 아이콘이 사이드바에 가려짐 (A-479), 전수 촬영 추가분

2단계 인증, 익명 상태, 줄 댓글 화면을 더 찍었다(촬영 도구와 계획표는 작업 폴더에 있다).

## [2026-11-11] fix | 전환 단추를 햄버거 아이콘으로, 상단 바 맨 왼쪽 (A-480)

## [2026-11-11] test | 상단 바 햄버거 정렬 시험 (topbar.test.mjs)

컴파일된 실제 CSS로 햄버거, 로고, 검색창, 상단 바의 세로 중심을 재고(폭 1280, 420), 로고보다 왼쪽에 있는지 본다. 수정 전 CSS에서 실패(14 대 20)하고 수정 뒤 통과함을 확인했다.

## [2026-11-11] fix | 사이드바를 본문과 구분되는 패널로 (A-481)

바탕, 경계선, 머리글, 활성 색 바탕. 폭 216px. 5개 맥락과 접힘, 폰 서랍을 브라우저로 확인했다.

## [2026-11-11] fix | 사이드바 패널이 짧은 화면에서도 화면 아래까지 (A-482)

shell/fill.ts. CSS flex 방식은 상단 바 겹침 때문에 폐기했다.

## [2026-11-11] feat | 프로젝트와 조직 머리를 얇은 한 줄로, 배경은 홈 표지로 (A-483), 폰 폭 상단 바 (A-484)

## [2026-11-12] revert | 머리를 본문 안으로 옮긴 변경을 되돌림 (A-485)

선생님 결정으로 머리는 상단 바 아래 전체 폭 한 줄을 유지한다(A-483 상태).

## [2026-11-12] fix | 프로젝트 홈 표지는 기본 배경도 보인다 (A-486)

## [2026-11-12] fix | 상단 바 햄버거를 사이드바 단추로, 전환은 별도 아이콘, 사이드바 머리글 숨김 (A-487)

## [2026-11-12] feat | 사이드바 접기를 맨 아래로, 접으면 좁은 띠, 햄버거는 폰 폭만 (A-488)

## [2026-11-12] fix | 햄버거는 v1.6 사이드바, 접힌 띠에 항목 아이콘 (A-489)

## [2026-11-12] fix | 사이드바 패널을 왼쪽 덮어 쓰기로 (A-490)

## [2026-11-12] feat | 햄버거 패널에 사용자 줄, 새로고침, 하단 문구, 상태 기억 (A-491)

## [2026-11-12] fix | 햄버거 패널의 사용자 정보 줄 제거 (A-492)

## [2026-11-12] fix | 홈 안내 영역을 기본 접힘으로 (A-493)

## [2026-11-12] fix | 로고가 없는 프로젝트는 목록에서 기본 로고 (A-494)

## [2026-11-12] fix | 프로젝트 목록 로고 영역에 테두리 (A-495)

## [2026-11-12] fix | 검색줄의 검은 포커스 링을 주황 포커스로 (A-496)

## [2026-11-12] note | 프로젝트 목록 확장성 후보를 refactoring-backlog에 기록 (R-165)

## [2026-11-12] fix | 로고가 없는 그룹은 목록에서 기본 그림 (A-497)

## [2026-11-12] fix | 내 이슈의 즐겨 찾는 이슈 필터가 걸리지 않던 결함 수정 (R-150, A-498)

## [2026-11-12] fix | 내 파일 표의 머리글, 파일 이름, 내려받기 열, 날짜 (A-499)

## [2026-11-12] feat | 내 파일 검색과 쪽 이동을 목록만 바꾸는 htmx로, 검색란은 v1.6처럼 비움 (A-500)

## [2026-11-12] fix | 프로젝트 홈 대시보드 막대가 칸 밖으로 겹치던 것 (A-501)

## [2026-11-12] fix | 대시보드 라벨별 이슈의 배지와 숫자를 한 줄로 (A-501 보강)

## [2026-11-12] fix | 대시보드 분류 이름을 v1.6처럼 배지 앞에 오른쪽 정렬 (A-501 정정, 실행 중인 v1.6으로 확인)

## [2026-11-12] fix | 대시보드 막대와 라벨 개수를 v1.6과 같게 되돌림 (A-501 최종 정정, 실행 중인 v1.6로 실측)

## [2026-11-12] done | 새 UI 셸 후속 작업 완료 처리 (A-489 ~ A-501)
- 완료: 햄버거 사이드바 패널(왼쪽 덮어쓰기, 새로고침과 하단 문구, 열림과 탭 기억, A-489~492), 사이드바 항목 아이콘과 접힌 띠(A-489), 홈 안내 기본 접힘(A-493), 프로젝트와 그룹 목록의 기본 로고와 로고 테두리(A-494, A-495, A-497), 검색줄 포커스(A-496), 즐겨 찾는 이슈 필터 오류(R-150, A-498), 내 파일 표와 htmx 목록 교체(A-499, A-500), 프로젝트 홈 대시보드를 v1.6 실측에 맞춤(A-501).
- 후보로 남김: 프로젝트 목록의 대규모 확장성(R-165). 폰 폭의 프로젝트 홈 오른쪽 열과 이름 중복은 선생님이 나중에 고민하기로 하셨다.
- 아직 다른 점: 대시보드 담당자별 줄의 세로 간격(v1.6 약 34px, v2 약 21px).
- 확인에 쓴 촬영용 DB(포트 19541)에는 `[샘플]` 이슈 5건(`#4`~`#8`)과 댓글, 공유, 즐겨찾기가 남아 있다. 서버는 종료했고 저장소에는 넣지 않았다.
- 공용 v1.6 서버(19200)는 읽기만 했고 멈추거나 데이터를 바꾸지 않았다.

## [2026-11-12] note | 모바일 폰 세로 모드 개선을 백로그에 모음 (A-502, M-1~M-5)

## [2026-11-12] feat | sidebar 브랜치: 햄버거 패널의 기능 전체를 맥락 사이드바 안으로 (A-503)

## [2026-11-12] fix | 기억한 탭을 복원할 때 하위 탭의 active를 지우던 결함 (A-503 함께, 덮는 패널에도 있음)

## [2026-11-12] feat | sidebar 브랜치: 사이드바 맨 위 보기 선택 단추 줄(홈, 즐겨찾기, 프로젝트, 최근 읽은 이슈) (A-504)

## [2026-11-12] fix | 사이드바 보기를 저장하지 않고 새로 열면 홈으로 시작 (A-504 정정)

## [2026-11-12] feat | sidebar 브랜치: 사이드바 폭 256px, 하단 접기 단추를 없애고 상단 바 햄버거가 접고 펴기 (A-505)

## [2026-11-12] fix | sidebar 브랜치: 프로젝트 하위 탭 한 줄, 새로고침을 선택 단추 줄의 단추로 (A-506)

## [2026-11-12] fix | 사이드바 개수 배지 크기 축소 (A-507)

## [2026-11-12] fix | 병합 상자를 Bootstrap 분할 단추로, 주황 변형 btn-yona 추가 (A-508)

## [2026-11-12] fix | 병합 방식 목록 항목 여백 정리 (A-509)

## [2026-11-12] fix | 병합 확인 칸 확대와 정리, 방식 목록이 칸에 가려지던 결함 수정 (A-510)

## [2026-11-12] feat | 프로젝트 홈 머리에 배경 이미지 120px 배너 (A-511, 표지는 임시 유지)

## [2026-11-12] fix | 프로젝트 홈 머리 배너의 높이를 키우지 않고 얇은 줄 그대로 이미지를 깜 (A-511 수정)

## [2026-11-12] fix | 프로젝트 홈 본문 표지 제거, 머리 줄과 사이드바 사이 틈 0 (A-512)

## [2026-11-12] fix | 머리 줄 아래 회색 테두리 제거 (A-513)

## [2026-11-12] feat | 머리 배경 이미지를 프로젝트 하위 모든 화면과 조직 화면에 적용 (A-514)

## [2026-11-12] fix | 머리 줄 아래 본문 위 여백 12px (A-515)

## [2026-11-12] feat | 코드 화면 커밋 탭 제거, 커밋 이력 링크와 되돌아가기 링크 (A-516, 임시 확정 대기)

## [2026-11-12] fix | 코드 도구 줄 단추 간격 통일 (A-517)

## [2026-11-12] fix | 항상 보이는 달력 폭을 열에 맞춤 (A-518)

## [2026-11-12] fix | 마일스톤 목록의 빈 필터 상자 제거 (A-519)

## [2026-11-12] feat | 마일스톤 상세를 이슈 목록 왼쪽, 마일스톤 정보 오른쪽 열로 재배치 (A-520)

## [2026-11-12] fix | 마일스톤 상세의 제목, 진행률, 검색바를 필터 위 왼쪽 본문 머리로 (A-521)

## [2026-11-12] fix | 일괄 변경의 라벨 추가 단추가 라벨 없는 이슈에서 꺼지던 회귀 (A-522)

## [2026-11-12] feat | 일괄 변경 도구줄을 선택 시에만 나타나게, 상태 단추, 선택 개수와 해제 (A-523)

## [2026-11-12] fix | 일괄 변경의 빈 체크박스 줄 정리: 정렬과 같은 줄, 전체 선택 글자, 선택 중 정렬 숨김 (A-524)

## [2026-11-12] fix | 전체 선택과 정렬 필터의 세로 중심 맞춤 (A-525)

## [2026-11-12] feat | 전체 선택 체크박스 제거, 선택 후 모두 선택 링크와 Ctrl+A (A-526)

## [2026-11-13] fix | 마일스톤 상세의 빈 필터 줄 제거 (A-527)

## [2026-11-13] feat | 마일스톤 상세의 검색바를 탭 줄 오른쪽 끝 220px로 (A-528)

## [2026-11-13] fix | 마일스톤 검색바 오른쪽이 잘리던 것: 입력칸 폭을 상자에 맞춤 (A-529)

## [2026-11-13] fix | 마일스톤 상세 단추 영역: 목록 링크 분리, 세로 묶음, 삭제 맨 아래 (A-530)

## [2026-11-13] fix | 단축키 안내 모달이 화면 밖에 열리던 것과 게시판 라벨 선택의 크기 (A-531)

## [2026-11-13] fix | 위키 오른쪽 열: 로컬 복제 영역을 페이지 검색과 목록 위로 (A-532)

## [2026-11-13] fix | 위키 복사 단추를 입력칸과 한 줄로, 파일 첨부를 사이트의 파일 올리기 단추로 (A-533)

## [2026-11-13] feat | 프로젝트 설정 개선 1차: 멤버 폭, 라벨 분류 열, LFS 카드 (A-534)

## [2026-11-13] feat | 위험 구역 한 화면 합치기와 동의 없이 열리던 확인 창 수정, 멤버 폭 760px (A-535)

## [2026-11-13] feat | 삭제 확인 창의 owner/name 재입력 (A-536)

## [2026-11-13] fix | 위험 구역 동의 체크박스 제거와 모달 머리글 정리 (A-537)

## [2026-11-13] feat | 이관과 저장소 타입 변경도 owner/name 재입력 (A-538)

## [2026-11-13] fix | 위험 구역 확인 창의 재확인 문구 제거 (A-539)

## [2026-11-13] feat | 위험 구역 확인 창을 실행 단추 하나로 (A-540)

## [2026-11-13] fix | 확인 창 단추를 입력란 바로 아래에 붙이고 비활성 글자가 보이게 (A-541)

## [2026-11-13] feat | 저장소 타입 변경을 Git, Subversion, Mercurial 세 종류 선택으로 (A-542)

## [2026-11-13] fix | 확인 창의 입력란과 실행 단추 간격 축소 (A-543)

## [2026-11-13] feat | 웹후크 옵션 설명과 실제 발송 확인 (A-544, R-166)

## [2026-11-13] feat | 웹후크 목록과 등록을 따로 화면으로 (A-545)

## [2026-11-13] fix | 사이트 공통 알림 창이 왼쪽 위에 붙어 열리던 문제 (A-546)

## [2026-11-13] fix | 웹후크 한국어 검증 문구 오타 (A-547)

## [2026-11-13] decision | Incoming webhook을 로드맵 X-51로 등재 (D-142)

## [2026-11-13] feat | 규칙과 배포 키 화면의 빈 상태 카드와 개수 요약 (A-548)

## [2026-11-13] feat | 새 배포 키 화면 정리 (A-549)

## [2026-11-13] feat | 규칙 묶음 편집 화면을 구역 카드로 (A-550)

## [2026-11-13] decision | 화면 레이아웃은 데이터 특성에 맞춘다, 카드 통일은 하지 않는다 (D-143)

## [2026-11-13] feat | 프로젝트 설정 첫 화면을 구역 제목으로 묶기 (A-551)

## [2026-11-13] fix | 규칙 묶음 편집 화면에서 카드 상자를 걷어내고 구역 제목 폼으로 (A-552)

## [2026-11-13] fix | 규칙 묶음 폼 텍스트 박스 크기와 포커스 스타일, 20px로 줄어든 회귀 수정 (A-553)

## [2026-11-13] fix | 규칙 묶음 폼 구역 제목과 내용 사이 간격 축소 (A-554)

## [2026-11-13] verify | 규칙 묶음 바이패스의 푸시와 병합 우회를 실제로 확인 (A-555)

## [2026-11-13] roadmap | 규칙 묶음 바이패스 목록(개별 사용자)을 X-35a로 등재, 착수하지 않음

## [2026-11-13] feat | 이슈 라벨 화면을 분류 소제목 목록과 한 줄 입력, 접이식 복사로 (A-556)

## [2026-11-13] feat | 새 라벨 폼의 색 입력을 색상 선택기로 (A-557)

## [2026-11-13] feat | 라벨 수정 모달을 색상 선택기와 현재 색 칩으로 정리 (A-558)

## [2026-11-13] fix | 색상 선택기를 글자가 붙은 상자 안에 넣어 선택기로 보이게 (A-559)

## [2026-11-13] decision | 웹후크는 등록과 삭제만, 편집 구현을 되돌림 (A-560)

## [2026-11-13] fix | 이슈 템플릿 편집 화면에서 사이드바가 이슈를 활성으로 (A-561)

## [2026-11-13] fix | 이슈 템플릿 편집의 사이드바 활성을 프로젝트 설정으로, 비구성원 커밋 결함 R-167 기록 (A-562)

## [2026-11-13] feat | 프로젝트 설정 첫 화면 구역 재설계(가로 선택, 체크 목록, 병합 표) (A-563)

## [2026-11-13] fix | 코드 메뉴를 껐다 켜면 풀 리퀘스트, 리뷰 선택과 패널을 되돌린다 (A-564)

## [2026-11-13] feat | 이슈 템플릿은 프로젝트 소유자와 사이트 관리자만 변경(푸시, 온라인 편집, 설정 단추) (A-565, R-167)

## [2026-11-13] fix | 프로젝트 만들기와 가져오기 입력란 폭, 목록 제목 위치, 대시보드 0개 라벨 개수 (A-566)

## [2026-11-13] fix | 이슈 화면 다듬기: 프로젝트 선택 표기, 하위 이슈 블록, 저장 단추 색, 이슈 옵션 단추, 라벨 입력 글꼴 (A-567)

## [2026-11-13] fix | 코드 주고받기 화면 다듬기: 제목 입력란 폭, 커밋 탭 문구, 목록 단추 높이, 포크 폼, 충돌 절차 접기 (A-568)

## [2026-11-13] fix | 코드 주고받기 목록 탭 줄: 밑줄을 전체에 잇고 새 코드 보내기 단추를 줄 위에 띄움 (A-569)

## [2026-11-13] fix | 코드 화면 다듬기: 비교 범위 표시와 표 정렬, 브랜치 칩과 요청 제목, 태그 행, 빈 저장소 안내, SVN 커밋 머리 (A-570)

## [2026-11-13] feat | 변경된 내용 화면의 변경 파일 트리(추가 기능), 파일을 고르면 그 diff만 보임 (A-571)

## [2026-11-13] feat | 비교 화면의 되돌아가는 링크와 변경 요약 줄, 파일 트리의 폴더 선택, 커밋 목록은 로드맵 X-52로 보류 (A-572)

## [2026-11-13] fix | 게시판 글 수정: 제목 라벨 제거, 수정 알림 체크 위치, 저장 단추 테마색 (A-573)

## [2026-11-14] fix | 위키 페이지 제목 크기를 다른 화면과 맞춤 (A-574)

## [2026-11-14] fix | 지시 밖으로 바꾼 위키 본문 제목과 부제 크기를 되돌림 (A-574 정정)

## [2026-11-14] revert | 위키 제목 크기 변경을 되돌림 (A-575, A-574 되돌림)

## [2026-11-14] fix | 위키 이력 제목, diff 색, 빈 위키 틀, 편집의 파일 올리기 상자, 마일스톤 저장 단추 (A-576)

## [2026-11-14] fix | 조직 화면 다듬기: 새 그룹, 감사, 게시판 필터, 그룹 삭제 절차, OAuth 카드와 비밀 값 (A-577~A-579)

## [2026-11-14] fix | OAuth와 감사 화면을 조직, 사용자, 사이트에서 통일(카드 400x200), 검색 돋보기 정렬, 그룹 삭제 실제 시험 (A-580)

## [2026-11-15] fix | 사용자 설정 화면 다듬기: 단추 색, 카드 목록, SSH 안내, 알림 검색, 보안 기록 검색, 2단계 인증 방식 카드, 앱 이전 확인 절차, 기기 인증과 승인 카드 (A-581~A-584)

## [2026-11-15] fix | SSH 키 목록 카드, 새 GPG 키 안내 카드 (A-585)

## [2026-11-15] fix | 빈 SSH 목록, 보안 키 추가, 알림 선택 제목, 비밀번호, 내 파일 제목, 로그인 창과 2단계 인증 화면 통일, 오류 홈 단추, 확인된 사용자 로그인 (A-586)

## [2026-11-15] fix | 빈 GPG 키 목록을 빈 상태 상자로 (A-587)

## [2026-11-15] review | 사용자 영역 점검을 완료 처리하고 영역별 점검 현황(ui-review-status.md)을 만들었다

## [2026-11-15] fix | 연결된 계정 값 가림 방식, OAuth 앱 비밀 값 새로 만들기 위험 구역, 앱 양식 라벨 정렬 (A-588)

## [2026-11-15] fix | OAuth 앱 수정 제목과 클라이언트 ID 줄 간격 (A-589)

## [2026-11-15] review | 점검 현황의 남은 영역을 영역별 표로 다시 정리했다

## [2026-11-15] review | 위키 수정 화면 유지 결정, 게시판 상세 편집 아이콘 중복의 정체를 v1.6 원본 구조로 확인 (A-590)

## [2026-11-15] fix | 게시판 상세의 오른쪽 열 편집, 삭제 아이콘 제거, 새 글쓰기 단추 유지 (A-591)

## [2026-11-15] fix | 이슈 상세의 오른쪽 열 편집, 삭제 아이콘 제거 (A-592)

## [2026-11-15] decision | 사이트 관리 시안 일부 수용, 데이터 가져오기 TUS 도입 방향(D-144, X-53), 이메일 비밀번호 발송은 로드맵(X-54) (A-593)

## [2026-11-15] ui | 사이트 관리 수용안 적용: SSO 구역 제목, 카드, 비밀번호 재설정과 프로젝트 삭제 모달 (A-594)

## [2026-11-15] decision | TUS 가져오기 세부 확정: tus-java-server, 설치 디렉터리 조각 저장과 정기 정리, 완료 후 자동 가져오기, 10GB (D-144)

## [2026-11-15] fix | 사용자 삭제 확인 창을 실행 단추 하나로 정리 (A-595)

## [2026-11-15] ui | 사이트 관리 목록 로고 칸과 감사 로그 상세 열 정리, 나머지 현행 유지 (A-596)

## [2026-11-15] feat | 데이터 가져오기 TUS 이어 올리기 구현: tus-java-server, tus-js-client, 10GB, 24시간 정리 (D-144, X-53, A-597)

## [2026-11-15] ui | 검색 화면: 검색창 한 줄, 프로젝트 결과 강조, 결과 없음 안내, 건수 쉼표 (A-598)

## [2026-11-15] fix | 검색 결과 문구 "검색되었습니다"로 맞춤법 수정, 검색 영역 완료 (A-599)

## [2026-11-15] ui | 오류 화면: 400, 500 일반 화면에 마스코트 추가, 나머지 현행 유지 (A-600)

## [2026-11-15] ui | 첫 화면: 안내 접기 단추 힌트 추가, 알림 빈 공간 원인 확인, 로그인 전 첫 화면 시안 (A-601)

## [2026-11-15] ui | 첫 화면: 알림 줄바꿈 중복 제거, Edit 표시 보완, 로그인 전 첫 화면 적용, 첫 화면 영역 완료 (A-602)

## [2026-11-15] fix | 환영 화면: 오류 문구 표시(secret-form 분리), 폼 가운데 배치, Powered by 제거, 재시작 문구 (A-603)

## [2026-11-15] ui | 환영 폼과 로그인 2단계 코드 입력란을 v1.6 밑줄 모양으로 되돌림 (A-604)

## [2026-11-15] ui | 리뷰 스레드와 이전 작업은 유지로 확정, 2단계 인증 관련 전체 화면 11장 확인용 캡처

## [2026-11-15] ui | 도움말 현행 유지 확정, 화면 영역별 점검 전부 완료

## [2026-11-16] chore | 죽은 코드 정리: 메시지 키 26, Kotlin 함수 8, CSS 규칙 106, A-463 죽은 코드 (A-605)

## [2026-11-16] test | 전체 통합 시험 5개 DB 순회: H2 18분 51초(10건 실패, 고친 뒤 18분 42초 통과), PostgreSQL 20분 3초(1건 실패), MariaDB 27분 30초(통과), MSSQL 24분 42초(5건 실패), Cubrid 38분 49초(30건 실패). 각 5,364건. 고친 뒤 실패했던 시험 묶음을 H2, PostgreSQL, MSSQL, Cubrid에서 다시 돌려 통과를 확인했다(A-606)

## [2026-11-16] test | 전체 시험 재실행: PostgreSQL 19분 49초(1건 실패 LFS 감사 행 순서, 고침), MSSQL 24분 30초(통과), Cubrid 41분 17초(6건), 38분 1초(2건), 44분 8초(3건). Cubrid의 남은 실패는 모두 스키마 조회(`getSchemaInfo`)의 "Has been interrupted"이며 단독 실행에서는 통과한다(A-607)

## [2026-11-16] test | A-607 적용 뒤 전체 시험: Cubrid 39분 4초 통과, PostgreSQL 20분 3초 통과. 직전 Cubrid 실행은 디스크 100%로 무효였다(`build/tmp/it-*` 약 10GB와 내 로그 3GB를 지워 확보)

## [2026-11-16] test | next(ui-improvements와 트리 동일) 전체 시험: Cubrid 34분 13초 통과, PostgreSQL 18분 57초 통과. Cubrid는 A-607 이후 연속 2회 통과

## [2026-11-16] migration | v1.6 DB 이관 리허설: MariaDB 10.11에 v1.6 스키마(evolutions 32개)와 합성 데이터를 만들어 처음 시작, 이관 2회, 로그인, 옛 토큰을 확인하고 `architecture/v16-migration-guide.md`로 정리했다. 발견한 함정: Java 21, `yona.secret`, 스크립트와 겹치는 `--server.port`, 저장소 디렉터리. 시험 도구: `tools/v16-migration-rehearsal/seed.sql`

## [2026-11-16] migration | v1.6 application.conf 변환을 `scripts/migrate-v16.sh --v16-conf=`에 추가(`V16ConfigConverter`, `V16ConfigMain`, 시험 15건). 재리허설로 v2를 시작하지 않은 v1.6 DB에서 스크립트 한 번으로 변환, 스키마 90개 테이블, 이관, 로그인, 옛 토큰을 확인했다(A-608)

## [2026-11-16] migration | LDAP 설정 파일 값을 사이트 설정(DB)으로 옮기는 이관 5단계 추가(`LdapSettingsMigration`, 시험 4건). 가이드에 LDAP과 비밀 키 설명 추가(A-609)

## [2026-11-16] migration | 설정 변환 보강: v1.6이 읽는 키 71개를 대조해 누락 12개 추가, 값의 의미가 다른 설정(`smtp.mock`, 최상위 `protocol`, LDAP 기본값, 키가 없을 때의 기본값 3개) 처리, include 문서화, 가이드와 대응표 갱신(A-610). 변환기 시험 20건

## [2026-11-16] migration | 이관 설정 키 78개의 v2 사용처를 코드에서 전수 확인하고 키별 설명 문서(`architecture/v16-config-key-reference.md`)를 작성(A-611). 모두 정확한 목적으로 쓰이며 비밀 키는 다섯 곳에 쓰인다

## [2026-11-16] verify | 실제 v1.6 내보내기 파일(85개 키)을 v2에 가져와 다시 내보내 비교: 모든 테이블 행 수 같음, 값 차이는 새 컬럼 기본값, 추가 내보내기 컬럼, 시퀀스 계산, 로그인 부수 효과로 설명됨. 저장소를 읽는 화면의 500은 저장소 디렉터리 부재 때문(`subsystems/data-exchange.md`)

## [2026-11-16] verify | 저장소를 포함한 v1.6 이전 비교(xport2): 가져온 v2와 기준 v2의 상태 코드 1,221개 일치, 본문 diff는 1,077개 중 4개만 다름(웹훅, 즐겨찾기, 최근 방문 = 파일에 없는 테이블). 초안 이슈 복원과 저장소 없는 프로젝트의 읽기 화면을 v1.6과 같게 고침(A-612)

## [2026-11-16] verify | 공식 v1.6 설치(H2 1.3 파일)에 v2 jar를 바꿔치기하는 실험: H2 옵션 거부, 옛 파일 읽기 불가(빈 DB가 새로 생김), SQL 덤프는 문법 변환 필요. MariaDB 설치는 가능. 변환기가 H2 파일 주소에서 안내(A-613)

## [2026-11-16] merge | Mercurial 스쿼시: hg4j 세션 확인(setSquash는 공개 API로 대체 불가), yona의 createMerge 불린 분기를 createMerge와 createSquash로 분리, 병합 방식 문서에 hg4j 쓰임 기록(A-614)

## [2026-11-16] build | Subversion SSH 접근(svn+ssh): `ra-svn` 브랜치에서 `ra_svn` 프로토콜을 직접 구현(부호기, 서버, 읽기, 체크아웃과 갱신, 커밋, diff, status, switch, blame, merge 정보, 잠금), 내장 SSH 서버에 연결하고 Git SSH와 같은 사용자별 권한 적용. 시험 53건, 진짜 svnserve 대화 녹화로 형식 확인(X-55, A-615)

## [2026-11-16] build | svn+ssh를 시스템 sshd 중계로도 제공(시험 4건)하고 SVN 프로젝트의 SSH 복제 주소를 홈과 빈 저장소 안내에 표시(X-55)

## [2026-11-16] build | svn+ssh에 깊이(희소 체크아웃), 리비전 속성 변경, svnsync(replay, partial-replay), get-deleted-rev 추가. 진짜 svnserve 녹화로 형식 확인, 시험 13건 추가, Subversion 66건과 중계 17건 통과(A-616)

## [2026-11-16] build | svn+ssh 압축 전송(svndiff1) 추가, Yona 저장소가 svnsync 대상이 되지 못함을 시험으로 확인(A-616)

## [2026-11-16] build | SVNKit을 Jakarta용 포장판(sonia.svnkit 1.10.10-scm2-jakarta)으로 교체: javax 변환 프록시와 war 풀기 제거, DavServletAdapter로 대체, A-148 패치는 jar 입력으로 유지. svndiff2(LZ4) 압축 추가. SVN 관련 54개 클래스 780건 통과(A-617)

## [2026-11-16] build | Mercurial SSH 주소의 사용자 이름을 hg로 표시하고 내장 서버가 git과 hg를 모두 받음(yona.ssh.hg-user, A-618)

## [2026-11-16] build | Subversion 빈 저장소 안내에 인증 방법 안내 추가(HTTP는 토큰, SSH는 SSH 키), 시험 2건

## [2026-11-16] build | 프로젝트 홈의 HTTP/SSH 선택 단추가 주소 입력란과 7px 겹치고 높이가 어긋나던 것을 고침: 입력란을 border-box 180px, 높이 30px로 고정하고 선택 단추도 30px, 입력란과 경계선 1px을 공유(Playwright로 상자 좌표 측정)

## [2026-11-16] build | 프로젝트 홈의 복제 주소 상자를 BS5 input-group으로 교체(A-619), 절대 위치 제거. SSH 사용/미사용 두 상태를 Playwright로 좌표 측정

## [2026-11-16] test | next(ra-svn 병합, Jakarta SVNKit, hg 사용자, 복제 주소 상자 변경 포함) 전체 시험: H2 19분 37초 통과(614개 클래스 5482건, 실패 0, 건너뜀 11). 직전의 선별 실행에서 놓친 2건(MessageParityTest의 새 키 목록, RelativeUnitsTest의 px 줄 높이)을 고친 뒤의 결과이다

## [2026-11-17] build | 보안 점검: 서버 의존성 297개와 번들 JS 18개를 OSV에 조회(48건), 코드 패턴 점검. ra_svn 읽기 한도와 lz4-java 포크 치환을 바로 고침(A-620). 보고서는 architecture/security-review-2026-11.md

## [2026-11-17] test | 정화 정책 강화와 의존성 일괄 상향 뒤 전체 시험(H2): OpenTelemetry API만 1.67로 올린 첫 실행은 13분 26초에 1,666건 실패(계측 모듈과 버전 어긋남, 보류), 1.62로 고정한 두 번째 실행은 20분 2초에 5,491건 중 1건 실패(변경 이력의 history-made-by class, 허용 목록에 더해 고침). 고친 뒤 관련 31개 클래스 582건 통과(A-621, A-622)

## [2026-11-17] build | GitHub Dependabot 경보 6건(build-tools/js-bundle의 vite) 처리: vite 8.3.0 -> 8.3.8, npm audit 0건, 번들 시험 8건 통과, 번들 산출물 변화 없음

## [2026-11-17] build | GitHub CI가 연속 실패한 원인 두 가지를 찾아 고침: (1) 844b96a0의 컴파일 오류, Guava 33.7.2가 checker-qual을 끌고 오지 않아 전체 컴파일(CI)에서만 실패(로컬 증분 컴파일은 통과), checker-qual을 컴파일에만 명시. (2) 06ea924e 이후의 SshRelayServerTest 11건, CI에 socat이 없어(`socat: command not found`) ci.yml의 설치 목록에 추가

## [2026-11-17] build | 셸 훅(yona-ssh-auth.sh)과 socat 의존 제거(A-623): CI의 socat 설치 대신 셸 훅과 그 시험을 없애고 SshRelayServerTest가 Go 도우미로 17건을 돌림, 운영 문서와 위키를 Go 도우미 기준으로 정리

## [2026-11-17] build | CI에 Go 설치 단계 추가(actions/setup-go@v7, tools/ssh-helper/go.mod 기준), 러너 이미지 의존 제거

## [2026-11-17] build | CI 작업 이름의 Kotest를 JUnit으로 바로잡음(Kotest는 쓰지 않는다: 시험은 JUnit 606개 파일). CI 실행 43981500649 결과: 빌드, JUnit 스위트, PostgreSQL, MariaDB, Cubrid, 부팅 통과, MSSQL만 Maven Central 429(요청 제한)로 실패해 재실행

## [2026-11-17] ingest | GitHub 이슈 #843(이슈 전문 검색) 검토: 이슈가 가리키는 검색을 코드로 확인(통합 검색은 이슈 제목과 본문, 이슈 목록 필터는 제목, 본문, 댓글), 독립 항목 6개(X-56~X-61)로 나눠 로드맵에 제안으로 등재, 쓰기 이음새(아웃박스) 설계를 architecture/search-engine-design.md에 남김. 구현 없음, D-28 결정 대기

## [2026-11-17] build | 선생님 지적으로 X-58의 범위를 "아웃박스 기록"에서 "DB 쓰기부터 검색 엔진 갱신까지"로 고침. 엔진 어댑터의 쓰기 쪽과 반영 작업, 재색인과 대조를 X-58에 포함하고 X-59는 검색 쪽으로 좁힘

## [2026-11-17] build | 선생님 지적("검색 엔진은 옵셔널")으로 X-58을 엔진 무관한 틀로 다시 정리: backend=db 기본에서는 아웃박스 기록과 반영 작업을 하지 않고, 틀은 시험용 메모리 엔진으로 검증, 실제 엔진은 같은 적합성 시험을 통과, 엔진을 켜고 끄는 흐름과 아웃박스 표 위치(열린 질문)를 설계 문서에 추가

## [2026-11-17] build | 선생님 지적("비공개는 검색에 걸리면 안 됨")으로 검색 설계에 4.1절 추가: 공개 범위를 질의의 필터 조건으로 걸기(문서에 projectScope와 organizationId), 돌려주기 전 DB 재확인, 공개 범위 변경은 fail-closed, 누출 시험을 적합성 시험의 통과 조건으로. 결과를 받은 뒤 거르는 방식은 쓰지 않는다

## [2026-11-17] build | 검색 설계 논의를 문서에 기록(구현 없음): 4.1의 3번을 프로젝트 번호 단위 확인과 걸러지면 오류 기록으로 조정(정책 이중 구현 위험, 쪽 나누기), 4.2에 논리 문서와 엔진별 물리 매핑 절 추가(문서 단위, 매핑 버전, Nori 플러그인), PoC는 정확도이지 속도가 아니라는 점과 엔진의 필요를 수치로 판단한다는 점을 2절에 추가, 결정 항목 5~7 추가

## [2026-11-17] build | v1.6 H2 설치용 이관 스크립트 추가(X-62, A-624): tools/h2-export/H2Export.java(옛 H2 1.3으로 읽어 가져오기 형식 JSON), scripts/migrate-v16-h2.sh, 이관 명령의 --yona.migrate.import-file 단계(V16ImportFile), 설정 변환기의 H2 안내 문구 갱신. 실제 v1.6 1.16.0 H2 파일로 리허설 14.7초, 61개 공통 테이블 393행 일치와 값 대조, v2 기동과 화면 확인. 시험 18건 추가

## [2026-11-17] build | 신규 설치 가이드 추가(architecture/fresh-install-guide.md): 빈 H2 파일 DB로 첫 기동, 환영 화면, 약한 비밀번호 거절, 재시작 후 관리자 로그인까지 직접 확인. 다른 DB 첫 기동은 미확인으로 명시

## [2026-11-17] build | 신규 설치 가이드(6절)와 이관 가이드(7절)에 SSH 접근 설정 추가: 내장 서버(yona.ssh.enabled)와 시스템 sshd 연동(yona.ssh.relay.enabled)을 별도 플래그로 구분, 두 플래그 꺼짐, 내장 켜짐, 연동 켜짐을 H2로 직접 기동해 확인

## [2026-11-17] build | Subversion SSH 사용자 이름을 svn으로 표시하고 내장 서버가 git, hg, svn을 모두 받음(yona.ssh.svn-user, A-625). 시스템 sshd용 hg, svn 계정 안내를 sshd 문서와 두 가이드에 추가

## [2026-11-17] build | 중계 방식 Mercurial 시험 3건 추가(SshRelayServerTest 20건 통과), 진짜 OpenSSH 8.0 sshd에서 git, hg, svn 계정과 Match User git,hg,svn으로 세 종류 복제, 푸시, 커밋과 미등록 키 거부를 확인(A-625의 미확인 해소)
## [2026-11-17] build | e2e 도구 첫 기동(e2e/lib/server.mjs)을 고침: 시험용 관리자 비밀번호를 새 비밀번호 정책을 통과하는 값으로 바꾸고, 환영 화면 POST에 CSRF 쿠키와 머리글을 붙이고, 성공 여부를 비밀 키 파일 생성으로 판단해 재시도하며, 실패하면 띄운 서버를 내린다. 빈 데이터 폴더에서 두 번 연속 기동, 관리자 로그인, 가입 사용자 로그인, 기기 인증 토큰 발급을 확인

## [2026-11-17] build | 내장 SSH 서버 설정 키를 yona.ssh.mina.*(enabled, port, bind-address, host-key-path)로 이동, 옛 키 호환 없음(A-626). 관련 시험 210건 통과(26개 클래스), 위키와 sshd 문서 갱신

## [2026-11-17] build | v1.6이 읽지 않는 설정 키를 이관 변환기에서 제외(A-627): v1.6 소스의 설정 읽기와 변환기 키 87개를 대조해 project.creation.default.menus가 유일한 죽은 키임을 확인, 기본 설정 파일을 그대로 쓴 사이트의 새 프로젝트 기본 메뉴가 달라지던 버그를 고침(INERT_KEYS). 변환기와 이관 관련 시험 33건 통과

## [2026-11-17] build | 요청당 DB 질의 줄이기(A-628): hibernate.default_batch_fetch_size=32, RequestMemo(읽기 요청 범위 보관소), 시험 RequestMemoTest 9건과 QueryCountTest 4건. 이슈 목록 질의 57에서 37, 검색 31에서 21. Cubrid 이슈 목록 p50 -22%, 검색 p50 -20%. 세 DB 성능 측정 도구는 tools/db-bench(bench, probe, trace)

## [2026-11-17] build | Cubrid 접속 주소에 JDBC 준비된 문장 캐시 옵션을 자동으로 더함(A-629, CUBRID 11.4 공식 매뉴얼 근거). 앱 측정: 단건 API 동시 16 183에서 761건/초, 쓰기 1.7~2.4배. 실제 Cubrid에서 문장 캐시를 켠 채 선별 시험 22개 클래스 306건 통과(처음 202건은 시험 주소가 옵션을 덮어 캐시가 꺼진 채였던 것을 발견해 바로잡음), 기본 설정 부트 jar로 운영 경로도 확인

## [2026-11-17] build | DB 성능 비교 문서 추가(architecture/db-performance-comparison.md): 세 DB를 현재 코드로 전체 규모(이슈 5,000건)에서 측정(오류 0), 개선 전후, Cubrid 원인 분석(JDBC 왕복과 커밋 4배, 질의 수, CPU 포화), 설정 시도, 공식 자료, 한계. 단일 실행임을 명시
## [2026-11-17] build | Cubrid 대소문자 무시 검색을 lower 대신 정렬 규칙 utf8_en_ci로(A-630): YonaCubridSqlAstTranslator, CubridCollationProbe(DB 문자 집합 UTF-8 확인), 시험 6건. 검색 p50 87ms에서 44ms, 동시 16 처리량 2.1배. utf8_ko_ci는 없고 utf8_en_ci는 UTF-8 DB면 로케일과 무관하게 있음(앞선 설명 정정). SQL_LOG=OFF 운영 권장(A-631), 앱 전체 규모에서 읽기 +19~28%, 쓰기 +9~12%

## [2026-11-17] build | Cubrid 성능 작업을 마무리하고 남은 과제를 문서로 남김: roadmap.md 보류 항목과 db-performance-comparison.md 10절(질의 더 줄이기, CPU 증설, 미확인 항목). 서버 CPU 구성(cub_cas 59%, cub_server 41%)과 페이지 크기 시험(차이 없음, 적용 여부 미확인)을 비교 문서에 반영

## [2026-11-20] build | 메일 모의 발송(smtp.mock)을 v2에 되살림(D-145, A-632): v1.6 메일 플러그인 바이트코드로 동작 확인(키가 없으면 true, 접속 설정과 send를 건너뛰고 debug 로그만 남김). yona.smtp.mock과 MailTransport 추가, 변환기는 값을 옮기고 키가 없으면 true로 고정(A-610의 누락 수정). 시험 MailTransportTest 5건, 변환기 22건, 메일 관련 11개 클래스 113건 H2 통과

## [2026-12-12] build | hg4j 1.1.3에서 1.2.0(클린룸, Apache-2.0, 미게시 jar)으로 전환(D-146, A-633): 컴파일 오류 309건 포팅, secret 범위와 쓰기 판정 반영, Mercurial 웹 편집 추가, 이슈 템플릿 제한을 hg push에도 적용, 요청 머리 한도 확장. Mercurial 관련과 게시판 작성 시험 649건 H2 통과(7분 44초)

## [2026-12-12] build | Mercurial 기본 브랜치를 `default`로 고정하고 위험 구역에 저장소 복구와 다시 만들기를 추가(D-147, A-634). 관련 클래스 699건 H2 통과(8분 45초). 화면 확인에서 결과 화면의 500 오류를 찾아 고침

## [2026-12-12] build | Mercurial `default`의 보호 규칙을 push에도 적용(A-634 (7)). 관련 클래스 705건 H2 통과(8분 12초)

## [2026-12-13] build | Mercurial topic 지원을 추가(D-148, A-635). 새 hg4j jar(SHA-256 aafed8e8…)로 전환. 함께 고친 결함: Mercurial HTTP push가 CSRF 검사에 403(A-636), 같은 프로젝트 풀 리퀘스트의 미리보기 병합 커밋 노출(A-635 (8)). 관련 클래스 505건 H2 통과(9분 40초, 11:38:35~11:48:15). Playwright로 topic push, 화면, 병합 확인

## [2026-12-13] build | topic을 실제 hg-evolve 12.0.0(topic 2.0.0)으로 확인하고, draft topic 위에 쌓은 topic 없는 커밋의 push를 거절(D-148 선택 3). 관련 클래스 512건 H2 통과(9분 31초, 12:18:04~12:27:35)

## [2026-12-13] build | SSH topic 시험 4건 추가. hg4j SSH 명령 표에 topic 명령이 빠져 있던 결함을 확인했고 새 jar(SHA-256 4df8e878…)에서 12건 통과. amend와 rebase로 다시 쓴 옛 커밋을 안내와 함께 열도록 구현(D-149, A-637). 관련 클래스 636건 H2 1건 실패(11분 18초, 21:36:00~21:47:18, 메시지 키 목록 누락) 후 MessageParityTest 2건 통과

## [2026-12-13] build | Mercurial 차이 표의 12자 커밋 번호 겹침을 수정(A-638). 차이, 커밋, 비교 관련 클래스 154건 H2 통과(3분 22초, 22:05:38~22:09:00)

## [2026-12-13] build | topic을 풀 리퀘스트의 받는 브랜치로 지원(D-150, A-639), Mercurial 커밋 번호 표시와 비교 요약 수정(A-640). 관련 클래스 708건 H2 통과(10분 37초, 22:25:09~22:35:46), 번호 수정 뒤 489건 통과(5분 56초, 22:38:32~22:44:28)
## [2026-12-13] fix | amend한 topic이 풀 리퀘스트에 반영되지 않던 결함(A-641). 커밋 번호가 나오는 화면 20개를 좌표로 검사해 겹침 없음을 확인. A-641 뒤 `*Hg*` `*Mercurial*` `*PullRequest*` 602건 H2 통과(12분 56초, 23:20:53~23:33:49)
## [2026-12-14] build | hg4j `GraftCommand.addExtra` 반영: topic으로 리베이스를 연다(A-642). 관련 658건 H2 통과, 건너뜀 6(9분 44초, 00:04:10~00:13:54). 건너뛴 6건은 hg-evolve를 지정해 SSH, HTTP 61건으로 다시 돌려 통과(2분 56초, 00:14:03~00:16:59)
## [2026-12-18] build | JDK 21 → 25(D-151, A-643): Gradle 8.14.3 → 9.9.4, 툴체인 25(클래스 파일 69), Gradle 10에서 사라질 빌드 스크립트 문법 8곳 정리, Mockito 에이전트를 `-javaagent`로 미리 실음. Git, SSH, Mercurial, SSO, 메일, LFS, 이관, SVN 등 JVM에 민감한 시험 603건 H2 통과(10분 32초, 13:26:44~13:37:16), 실행 중 에이전트 경고 제거 뒤 50건 재확인. 응용 jar는 Java 25에서 기동해 HTTP 200, Java 21에서는 `UnsupportedClassVersionError`(69)로 시작하지 않는다. 전체 시험은 돌리지 않았다
## [2026-12-18] review | 보안 위협 전수 점검: 영역 5개를 읽기 전용으로 점검하고 높음 항목을 코드로 재확인했다. 높음 8, 중간 17, 낮음 다수. 수정은 하지 않았다. 의존성은 알려진 취약점 3건(기존 수용 항목), npm audit 0건. `architecture/security-review-2026-12.md`
## [2026-12-18] fix | 보안 점검 높음 8건과 중간 5건(계정 선점, 세션 유지, 로그인 제한, 가입 승인, 푸시 검사)을 TDD로 수정(D-152, A-644~A-656). 항목마다 v1.6 원본을 확인해 정상 동작인지 판정했다. 영향받는 113개 클래스 1,266건 H2 통과, 실패 0, 건너뜀 0(2분 36초, 16:32:17~16:34:53). 전체 시험은 하지 않았다
## [2026-12-18] fix | 보안 점검 중간 6건(M-7 사용자 검색, M-11 비밀 파일 권한, M-13 외부 API 가져오기, M-14 내 이슈 목록, M-15 초안, M-17 숨은 구성원)을 TDD로 수정(A-657~A-662). 항목마다 v1.6 원본을 확인했고 모두 v1.6의 결함이거나 확인 누락이었다. 묶음 시험 208개 클래스 2,273건 중 M-4 병렬 시험이 간헐 실패해 경쟁 결함(A-663)을 고쳤고, 고친 뒤 `security.*`, `web.user.*`, `web.welcome.*` 재실행 통과(1분 10초, 17:20:42~17:21:52). 묶음 1차 실행은 5분 21초(17:12:52~17:18:13)
## [2026-12-18] fix | M-2 이메일 확인 링크를 한 번만 쓰고 24시간 안에만 열리게 고침(A-664, 선생님이 권장안 수용). `web.user.*`, `domain.audit.AuditAccountTest`, `audit.*` H2 통과
## [2026-12-18] fix | M-5 LDAP 폴백을 연결하지 못할 때만 허용(A-665, 선생님이 1번 선택). 인증 거부와 사용자 없음은 폴백하지 않는다. 설정 화면 안내 문구 5개 언어 수정. `domain.ldap.*`, `web.welcome.*`, `*LdapLogin*`, `web.site.*` H2 통과
## [2026-12-18] lint | 보안 점검 M-9를 철회: `/_init`은 A-366으로 이미 제한되어 있어 새 결함이 아니었다(프록시가 헤더를 붙이지 않는 설정은 운영 안내)
## [2026-12-18] lint | M-10 메일 발신자 인증: 코드는 바꾸지 않고 서버 설정 운영 안내를 `web/mailbox.md`에 추가, 사용자별 토큰 주소는 로드맵 X-63(대기)으로 기록(A-666)
## [2026-12-18] fix | M-12 프로젝트 가져오기 주소 판정을 `ImportSourcePolicy`(AddressPolicy.isPublic)로 바꿔 `100.64/10`, `fc00::/7`을 막음(A-667). 명세를 `web/import.md`에 먼저 썼다. `ImportSourcePolicyTest`, `web.project.*Import*`, `repository.hg.*` H2 통과. 재바인딩과 리디렉션은 한계로 기록
## [2026-12-18] ingest | 선생님이 결정한 M-2, M-5, M-10의 사후 명세를 `web/account.md`, `web/ldap.md`, `web/mailbox.md`에 표로 정리(A-664, A-665, A-666). M-9 철회는 `web/repository-init.md`의 기존 명세(A-366)가 그대로이다
## [2026-12-18] ingest | 보안 점검 수정 전체(H-1~H-8, M-1, M-3, M-4, M-6, M-7, M-8, M-11, M-13, M-14, M-15, M-17)의 사후 명세를 해당 기능 페이지(`web/markdown`, `watch-and-favorite`, `issue-edit`, `issue-view`, `search`, `fork`, `signup-and-password`, `attachments`, `code-browser`, `account`, `project-members`, `external-issue-api`, `subsystems/initial-data`, `authentication`, `git-http`)에 표로 정리. 앞의 M-2, M-5, M-10, M-12 명세와 합쳐 결정한 수정 모두에 명세가 있다
## [2026-12-18] fix | M-16 자원 소모: 자동 링크 정규식을 경로 255자 상한으로 묶어 선형 시간으로(10만 자 46초 → 2초 안, 이전 정규식과 무작위 30만 입력 비교), `UploadSizeLimitFilter`로 업로드 크기를 받기 전에 제한(A-668). 마크다운 전역 잠금은 X-64, Git pack 크기 제한은 X-65로 로드맵(대기). 명세는 `web/markdown.md`, `web/attachments.md`. `markdown.*`, `UploadSizeLimitFilterTest`, `AttachmentControllerTest`, `AttachmentUploadTest`, `web.site.*`, `ExternalSiteBackup*`, `TextBodyLimitFilterTest` H2 통과

## [2026-12-24] fix | Spring 보안 권고(2026-12-17) 대응: Spring Boot 4.1.4(Security 7.1.4, Framework 7.0.12)로 상향하고 인가 코드와 갱신 토큰의 동시 사용 시험 `OAuthTokenConcurrencyTest`를 추가(A-669). `oauth2server.*`, `repository.hg.*`, `HgHttpTest`, `web.api.*Api*` H2 통과(4분 37초)

## [2026-12-24] ingest | v1.6에서 2.0.0-rc2로 올리는 운영자용 매뉴얼을 GitHub 위키(yona-projects/yona.wiki)에 새 페이지로 작성하고 Home의 업그레이드 목록에 연결. 근거는 `architecture/v16-migration-guide.md`와 `scripts/migrate-v16*.sh`. 새 환경에서 처음부터 따라 해 본 시험은 하지 않았다

## [2026-12-24] lint | 이관 매뉴얼에서 Git 풀 리퀘스트 숨은 참조 이전(`tools/migrate-git-refs.sh`, D-93, A-397)과 `yobi` 이름 바꾸기 영향(쿠키, 인증 영역, 웹훅 User-Agent, 백업 파일 이름)이 빠져 있던 것을 선생님이 지적해 위키 페이지와 `v16-migration-guide.md`에 추가. 임시 저장소로 `--dry-run`, 실제 이전, 재실행(0개)을 확인

## [2026-12-24] fix | `scripts/migrate-v16.sh`가 데이터 이관 성공 뒤 `tools/migrate-git-refs.sh`를 함께 돌리도록 고침(A-670, `--skip-git-refs`, 데이터 디렉터리는 `--yona.data-dir`, `--yona.data`, `YONA_DATA_DIR`). 시험 `MigrateV16GitRefsTest` 6건을 먼저 만들어 실패를 확인한 뒤 통과, `MigrateV16H2ScriptTest`, `GitRefsMigrationScriptTest` 통과

## [2026-12-24] migration | 위키 매뉴얼대로 길 A, B, C를 모두 리허설했다. v1.6 1.16.0 공식 배포본(H2판과 MariaDB판)으로 소량 데이터(사용자 3명, 프로젝트 2개, 이슈 3건, 댓글, 게시글, 마일스톤, 라벨, 포크, 풀 리퀘스트 2건, 옛 토큰 2개)를 만들어 길 A(MariaDB 10.11, 이관 2회), 길 B(H2 직접 읽기), 길 C(내보내기·가져오기)로 넘겼다. 세 길 모두 로그인(v1.6 비밀번호), 화면, git clone, 숨은 참조 `refs/yobi`→`refs/yona`(4개), 이관된 풀 리퀘스트 병합이 통과했고 옛 토큰은 A·B만 살아남았다(C는 매뉴얼대로 제외). 발견: (1) H2판 배포본의 evolutions(132개)는 H2 방언이라 MariaDB에서 기동하지 못하고 MariaDB판 배포본(evolutions 33개, longtext)을 써야 한다. (2) 오늘 A-669의 Thymeleaf 3.1.7 때문에 이슈 상세가 수정 권한자에게 500이었다(이미 올린 rc2 jar에 들어 있음). (3) MariaDB에서 `RecentVisitService`가 읽기 전용 트랜잭션에 합류해 처음 방문하는 PR 화면이 500이었다. 둘 다 시험을 먼저 만들어 고쳤다(A-671). 시험 도구는 세션 임시 폴더에 두었고 저장소에는 넣지 않았다.
- 같은 날 확인: A-669 갱신 뒤 `SvnCommitViewWebTest`의 "두 리비전을 비교하면 패치를 보여 준다"가 실패했다. 원인은 Thymeleaf 3.1.7이 자바스크립트 문자열의 `$`를 `$`로 이스케이프하는 것이며 브라우저에서는 같은 문자열이라 동작은 같다. 시험이 비교 전에 되돌리도록 고쳤다. 사용자·사이트·OAuth·코드·LFS 화면 시험 875건을 한 번에 돌릴 때 `SiteOAuthAppsTest`, `OAuthAppsSettingsTest`가 한 번 실패했으나(다른 시험이 남긴 행 때문으로 보인다) 세 클래스를 따로 돌리면 통과한다. 시험 사이 데이터 오염의 원인은 따로 찾지 않았다.

- 2026-12-24 앞 항목의 `SiteOAuthAppsTest`, `OAuthAppsSettingsTest` 순서 의존 실패의 원인을 찾았다. 같은 세션에서 만든 `OAuthTokenConcurrencyTest`가 트랜잭션 없이 커밋해 동의 화면 통과로 `oauth_consent` 행과 앱 2건을 남겼고, 두 시험이 `consents.findAll().isEmpty()`, `clients.count() == 0`처럼 전체 테이블이 비어 있다고 가정해 실패했다(세 클래스를 함께 돌리면 재현, 메시지 `expected 0 but was 2`). 동시성 시험의 `@AfterEach`가 인가만 지우던 것을 인가, 동의, 앱 순서로 지우게 고쳤고 같은 조합이 통과한다. 제품 결함은 아니다.

## [2026-12-24] fix | 즐겨찾기한 뒤 읽기 권한을 잃은 프로젝트가 즐겨찾기 응답, 사용자 메뉴, 이슈 폼 선택지에 남던 것을 고쳤다(A-672, 이슈 861). 실패하는 시험 3건을 먼저 만들었고 영향받는 7개 클래스 122건이 통과했다(31초). 같은 날 외부에서 제보한 이슈 조회 API의 권한 누락은 v1.16.0에서 재현되지만 v2는 rc1부터 읽기 권한을 확인해 해당하지 않는다. v1.x는 고치지 않는다(선생님 결정)

## [2026-12-24] fix | 읽기 권한 누락 두 유형을 전수 조사해 고쳤다(A-673, 선생님 지적 "왜 계속 남는 유형이 나와?"). 사용자별 기록을 다시 보여 주는 화면(최근 방문, 구독, 최근 읽은 이슈와 글, 알림 설정, `/user/issues/new`)과 요청으로 받은 번호를 확인 없이 조회하는 곳(`parentIssueId`, `parentCommentId`, 이슈 공유의 프로젝트 번호, 외부 API `issuelabel`)이다. 모두 실패하는 시험을 먼저 만들었고 영향받는 30개 클래스 487건이 통과했다(1분 22초)

## [2026-12-24] build | 컨테이너 배포 파일(Dockerfile, compose, Helm)과 설계 문서 3개를 `yona-install`에서 `deploy/`와 `architecture/`로 옮겼다(D-153, 선생님 제안). `ghcr.io/yona-projects/yona:2.0.0-rc2`(amd64, arm64)를 게시했고 rc2 태그와 jar는 바꾸지 않았다. 옮긴 위치에서 이미지, compose, 차트 시험이 통과했다

## [2026-12-25] fix | CI에서 실패한 `AttemptLimiterStoreTest`(Cubrid)와 `AutoLinkRendererTest`의 원인을 고쳤다(A-674). Cubrid 방언이 `for update`를 그리지 않아 시도 한도를 넘던 결함은 실패하는 시험을 먼저 만들어 재현했다. 영향받는 시험: Cubrid 257건(1분 32초), H2 222건(49초), PostgreSQL 222건(52초), MariaDB 222건(1분 30초), MSSQL 222건(1건 건너뜀) 통과. MSSQL은 시험이 끝난 뒤 종료 훅이 데이터베이스를 먼저 지워 `create-drop`이 연결을 오래 기다리는 시험 도구 문제로 프로세스를 직접 끝냈다

## [2026-12-25] build | `v2.0.0-rc2`의 태그, jar, 릴리스 노트와 `ghcr.io/yona-projects/yona:2.0.0-rc2` 이미지를 A-674 수정이 들어간 `10827e97a`로 바꿨다(선생님 승인). CI의 모든 작업이 통과한 커밋이다. jar의 SHA-256은 `8cfbeb60…`이고, 다시 받은 jar와 amd64, arm64 이미지 안의 jar가 같은 해시이며 amd64 이미지 시험이 통과했다

## [2026-12-25] fix | CI에서 가끔 실패한 `OAuthTokenConcurrencyTest`의 원인과 같은 유형의 동시성 결함을 고쳤다(A-675). 고치기 전 코드에서 재현 시험 25건이 모두 실패함을 확인했다. 영향받는 시험 534건: H2(1분 21초), PostgreSQL(1분 30초), MariaDB(2분 42초), MSSQL(2분 37초, 1건 건너뜀), Cubrid(7분 22초, 16건 건너뜀) 통과

## [2026-12-25] fix | 최근 방문 기록이 요청 하나에 DB 연결을 두 개 쥐던 구조를 고쳤다(A-676). 고치기 전 코드에서 연결 대기와 동시 삭제 오류(20번 중 20번)를 재현했다. 영향받는 시험 542건(2건 건너뜀): H2(2분 40초), PostgreSQL(2분 45초), MariaDB(3분 19초), MSSQL(9분 42초, 종료 훅의 대기 포함), Cubrid(3분 38초) 통과

## [2026-12-25] build | `v2.0.0-rc2`의 태그, jar, 릴리스 노트와 `ghcr.io/yona-projects/yona:2.0.0-rc2` 이미지를 A-675와 A-676 수정이 들어간 `1badadb3e`로 다시 바꿨다(선생님 승인). CI의 모든 작업이 통과한 커밋이다. jar의 SHA-256은 `b52d500e…`이고, 다시 받은 jar와 amd64, arm64 이미지 안의 jar가 같은 해시이며 amd64 이미지 시험이 통과했다

## [2026-12-25] feat | compose와 Helm 차트(0.2.0)가 PostgreSQL을 기본으로 함께 띄운다(D-154). 외부 DB는 주소를 적어 고른다. 렌더링과 구조 시험, compose 세 구성의 실제 시작, minikube 설치 시험(1분 33초)이 통과했다. 첫 클러스터 시험에서 Yona가 시작하지 못하는 결함을 찾아 고쳤다(`pg_isready`에 사용자 이름이 없어 접속을 시도하지 않고 계속 기다림)

## [2026-12-25] fix | 릴리스 jar가 `2.0.0-SNAPSHOT`으로 기록되어 같은 버전을 새 버전으로 알리던 문제를 고쳤다(A-677). 임시 클론에서 태그 없음, 태그 있음, 직접 지정, git 저장소가 아닌 폴더의 네 경우와 태그로 만든 jar(39초)의 기록된 버전을 확인했고, 업데이트 확인 시험이 통과했다. rc2 파일은 그대로 둔다

## [2026-12-26] fix | 휴대폰과 폴드 폭의 화면 깨짐을 고쳤다(D-155). 새 `_mobile.scss`에 폭 제한 규칙만 모았고 344, 360, 390, 768px에서 주소 80여 개를 확인했다. 확인 중에 찾은 알림 설정 스위치의 회귀(A-678)도 고쳤고, 풀 리퀘스트를 만든 직후 댓글이 500이 되는 결함은 R-168로 적었다. 영향받는 스타일 시험 49건 통과(jar 빌드 포함 32초)

## [2026-12-26] feat | 휴대폰에서도 이슈의 담당자, 마일스톤, 목표 완료일, 라벨을 바꿀 수 있게 했다(D-156). 390px 화면에서 네 항목을 바꾸고 다시 열어 저장된 것을 확인했다. 확인 중에 찾은 활동 기록 라벨의 회귀(A-679)와 잘리던 저장 알림도 고쳤다. 영향받는 시험 88건 통과(36초)

## [2026-12-26] test | CI(`9413fb6f0`)에서 한 번 실패한 `GitHttpTest`의 최근 방문 시험을 고쳤다. 방문은 응답을 닫은 뒤에 기록하므로(A-676) 푸시가 끝난 직후의 다음 방문과 순서가 바뀔 수 있다. 시험이 푸시의 기록을 기다리게 했다. 기록을 300ms 늦춰 고치기 전 실패와 고친 뒤 통과를 확인했다(61건, 25초)

## [2026-12-27] fix | 폰, Z Fold7 펼침, 태블릿에서 전체 화면 템플릿 131개를 모두 열어 확인하고 고쳤다(D-155). 주소 201개를 13가지 폭에서 2,600여 번 검사하고 메뉴와 대화상자를 약 2,600번 눌렀다. 검사하다 찾은 데스크톱의 회귀 두 건(라벨 색 A-680, 이주 경고 문구 A-681)도 고쳤다. 영향받는 시험 954건(4분 6초) 중 라벨 글자색을 기대값에 넣어야 하는 1건을 고친 뒤 통과했다

## [2026-12-27] build | `v2.0.0-rc3`을 릴리스했다(선생님 지시). 태그는 `c859f0490`이고 jar의 SHA-256은 `0d934ede…`이다(깨끗한 클론에서 `-PreleaseVersion`으로 빌드, 46초). `ghcr.io/yona-projects/yona:2.0.0-rc3`(amd64, arm64)을 게시했고, 다시 받은 jar와 두 이미지 안의 jar가 같은 해시이며 amd64 이미지 시험이 통과했다. rc2로 만든 PostgreSQL 데이터를 rc3로 열어 스키마가 같음을 확인했다. 선생님 지시로 CI가 끝나기 전에 릴리스했다. 운영 서버(k3s)도 DB를 백업한 뒤 rc3로 바꿨고 42초 만에 정상 상태가 되었다

## [2026-12-27] fix | 좁은 폭에서 본문 위에 하나 더 나오던 서랍 단추를 없애고 상단 바 햄버거로 합쳤다(A-682, 선생님 지적). 방문자에게도 사이드바가 있는 화면에서 햄버거를 보인다. 로그인한 사용자와 방문자로 6가지 폭(360, 750, 832, 984, 1180, 1360)에서 서랍 열기, 메뉴 이동, 상단 바 한 줄, 가로 넘침을 확인했다

## [2026-12-27] build | `v2.0.0-rc3`의 태그, jar, 릴리스 노트와 `ghcr.io/yona-projects/yona:2.0.0-rc3` 이미지를 A-682 수정이 들어간 `f56a18f29`로 바꿨다(선생님 지시). jar의 SHA-256은 `25913e8b…`이고, 다시 받은 jar와 amd64, arm64 이미지 안의 jar가 같은 해시이며 이미지 시험이 통과했다. CI가 끝나기 전에 바꿨다. 운영 서버(k3s)는 노드에 남은 이전 이미지를 쓰지 않도록 이미지 다이제스트까지 지정해 반영했고 43초 만에 정상 상태가 되었다

## [2026-12-27] feat | 사이트 관리의 보안 화면에 회원 가입 허용 설정을 더하고 SSO 전용 모드의 가입 우회를 막았다(D-157). 관련 시험 353건과 PC(1360px), 폰(390px) 화면을 확인했다. A-682 때 고치지 않아 CI를 실패시킨 `LayoutParityTest`의 옛 기대값도 고쳤다

## [2026-12-27] build | `v2.0.0-rc3`의 태그, jar, 릴리스 노트와 `ghcr.io/yona-projects/yona:2.0.0-rc3` 이미지를 D-157이 들어간 `b65eed8cc`로 다시 바꿨다(선생님 지시). jar의 SHA-256은 `594dfb12…`이고, 다시 받은 jar와 amd64, arm64 이미지 안의 jar가 같은 해시이며 이미지 시험이 통과했다. 선생님 지시로 CI가 끝나기 전에 바꿨다. 운영 서버(k3s)에 42초 만에 반영하고 회원 가입을 껐다

## [2026-12-27] fix | D-157이 방문자의 화면마다 질의를 2회 늘려 CI의 `QueryCountTest` 2건이 실패한 것을 고쳤다. 가입 허용과 SSO 전용 모드를 질의 한 번으로 읽어 이전 수준(목록 37회, 상세 33회)으로 되돌렸다. 상한은 올리지 않았다

## [2026-12-27] build | `v2.0.0-rc3`의 태그, jar, 릴리스 노트의 해시와 `ghcr.io/yona-projects/yona:2.0.0-rc3` 이미지를 질의 수 수정이 들어간 `28c54057d`로 네 번째로 바꿨다(선생님 지시). jar의 SHA-256은 `8771f5dc…`이고, 다시 받은 jar와 amd64, arm64 이미지 안의 jar가 같은 해시이며 이미지 시험이 통과했다. CI가 끝나기 전에 바꿨다. 운영 서버(k3s)에 53초 만에 반영했다

## [2026-12-27] feat | yona-cli에 `org create`와 `org edit`를 더했다(선생님 지시). 서버의 `POST /orgs`, `PATCH /orgs/{org}`를 그대로 쓰므로 서버는 바꾸지 않았다. 새 rc3 서버를 로컬에 띄워 생성, 이름 바꾸기, 설명 비우기와 오류(400, 404, 409)를 확인했다

## [2026-12-27] build | yona-cli 0.1.1을 릴리스했다(선생님 지시). `org create`, `org edit`를 더하고, 오류가 두 번 출력되던 결함과 도움말의 "yuna" 오타를 고쳤다. 다시 받은 파일 5개의 체크섬이 일치한다. rc3의 `28c54057d` CI는 전체 작업이 통과했다

## [2026-12-27] fix | 새 저장소의 기본 브랜치가 `main`인데 `master`만 올리면 코드 화면이 열리지 않고 복제한 폴더가 비던 결함을 고쳤다(A-683). 처음 올린 브랜치를 기본 브랜치로 삼는다. 위키 저장소와 SSH 푸시에도 적용하고 빈 저장소 안내의 명령도 고쳤다. 운영 서버의 저장소 116개 가운데 78개가 이 상태였다

## [2026-12-27] build | `v2.0.0-rc3`의 태그, jar, 릴리스 노트와 `ghcr.io/yona-projects/yona:2.0.0-rc3` 이미지를 A-683이 들어간 `52a52a807`로 다섯 번째로 바꿨다(선생님 지시). 이번에는 CI의 전체 작업이 통과한 뒤에 바꿨다. jar의 SHA-256은 `fdedf58f…`이고, 다시 받은 jar와 amd64, arm64 이미지 안의 jar가 같은 해시이며 이미지 시험이 통과했다. 운영 서버(k3s)에 55초 만에 반영했다. 기본 브랜치가 없던 저장소 78개는 `yona project edit --default-branch`로 `master`(77개)와 `cefweaver146`(1개)으로 바꿨다

## [2026-12-27] feat | 사용자 페이지와 사이드바의 프로젝트 목록을 개인과 참여 중으로 나누고(A-684, A-685), 사이드바와 알림 설정에서 탭의 목록이 겹쳐 보이던 결함을 고쳤다(A-686). PC(1360px), 폴드(884px), 폰(390px) 화면을 확인했다

## [2026-12-27] test | 복제 주소 상자를 A-619로 바꾼 뒤 옛 폭을 기대하던 `layout.test.mjs` 1건을 실제 구조와 폭(214px)으로 고쳤다. 화면은 바꾸지 않았다. JS 시험 전체가 통과한다

## [2026-12-28] fix | A-685의 참여 중과 즐겨찾기 조회가 CUBRID에서 500이 되던 것을 고쳤다. `in (하위 질의)`가 괄호 두 겹인 SQL이 되어 CUBRID가 값 하나로 읽었으므로 `exists`로 바꿨다. 푸시 뒤 훅이 끝나기 전에 기록을 읽던 `HgHttpTest` 4곳도 기록을 기다리게 했다. 관련 시험이 H2, CUBRID, PostgreSQL, MariaDB, MSSQL에서 통과했다

## [2026-12-28] build | `v2.0.0-rc3`의 태그, jar, 릴리스 노트와 `ghcr.io/yona-projects/yona:2.0.0-rc3` 이미지를 A-684~A-686과 CUBRID 조회 수정이 들어간 `5bcc1acd8`로 여섯 번째로 바꿨다(선생님 지시). CI의 전체 작업이 통과한 뒤에 바꿨다. jar의 SHA-256은 `92caed85…`이고, 다시 받은 jar와 amd64, arm64 이미지 안의 jar가 같은 해시이며 이미지 시험이 통과했다. 운영 서버(k3s)는 DB를 백업한 뒤 44초 만에 반영했다

## [2026-12-28] test | 화면 스크립트 시험 877건을 CI에 더했다(A-687, 선생님 승인). 이 컴퓨터(5분 1초)와 우분투 24.04 컨테이너의 깨끗한 클론에서 모두 통과했다. 절대 경로를 쓰던 시험 1건을 고치고, 영어 등에서 사이드바의 프로젝트 하위 탭이 잘리던 결함도 고쳤다

## [2026-12-28] build | `v2.0.0-rc3`의 태그, jar, 릴리스 노트와 `ghcr.io/yona-projects/yona:2.0.0-rc3` 이미지를 A-687의 탭 수정이 들어간 `d5d7cf998`로 일곱 번째로 바꿨다(선생님 지시). 앱에서 달라진 것은 스타일 한 곳뿐이라 CI의 DB 시험이 끝나기 전에 바꿨다. jar의 SHA-256은 `09500120…`이고, 다시 받은 jar와 amd64, arm64 이미지 안의 jar가 같은 해시이며 이미지 시험이 통과했다. 운영 서버(k3s)는 DB를 백업한 뒤 54초 만에 반영했다

## [2026-12-28] test | `d5d7cf998`의 CI에서 MariaDB의 `SshServerTest` 1건이 실패한 것을 고쳤다. 이슈 언급은 푸시와 별개의 스레드가 남기는데 시험이 기다리지 않고 읽었다. 푸시 뒤 처리를 1초 늦춰 푸시 관련 시험 12개 클래스(233건, 5분 15초)를 돌려 같은 유형을 찾았고, `HgHttpTest`의 감사 기록 시험 1건이 더 나와 함께 고쳤다. 늦춘 상태(H2)와 MariaDB에서 통과했다. 서버 코드는 바꾸지 않았다

## [2026-12-28] fix | 코드 리뷰 22건과 같은 유형으로 찾은 것, 보안 검토의 참고 1건을 고쳤다(A-688~A-707, 선생님 승인). 메일 인증 헤더를 쓴 서버의 확인은 A-666의 결정대로 만들지 않았다. 고친 코드를 쓰는 시험 1,367건이 H2에서 통과했고(3분 2초, 1건은 첨부 삭제 안내를 고친 뒤 통과), 관련 시험이 CUBRID(3분 20초)와 PostgreSQL(2분 36초)에서, 이슈 2,200개인 프로젝트의 삭제가 SQL Server에서 통과했다. 저장하지 못한 웹 편집의 안내를 1360px과 390px에서 확인했다

## [2026-12-28] fix | 위 수정을 다시 검토해 코드 리뷰 9건과 보안 검토 3건, 참고 항목을 고쳤다(A-708~A-711). 웹 커밋의 브랜치 이름을 돌려 쓰면 보호 규칙을 피하고 다른 프로젝트의 저장소에 쓸 수 있던 결함과, 받는 브랜치를 `HEAD`로 적어 병합 규칙을 피하던 결함은 고친 부분만 되돌려 실제로 성공하는 것을 확인했다. 관련 시험 128개 클래스 1,945건이 H2에서 통과했고(6분 50초, 감사 시험의 목록 1건은 고친 뒤 통과), SQL이 바뀐 시험이 CUBRID에서 통과했다(1분 57초)

## [2026-12-28] fix | 세 번째 검토(코드 리뷰 5건, 보안 검토 5건과 참고 항목)를 고쳤다(A-708~A-712). 다른 프로젝트의 브랜치를 태그 삭제 요청으로 지울 수 있던 결함은 고친 부분만 되돌려 실제로 성공하는 것을 확인했다. 악의적인 원격을 가져올 때는 다른 저장소의 파일에 쓰려고 하는 것까지 확인했다. 관련 시험 163개 클래스가 H2에서 통과했다(8분 21초)

## [2026-12-28] fix | 네 번째 검토(보안 검토 3건, 코드 리뷰 3건과 참고 항목)를 고치고, 풀 리퀘스트의 받는 브랜치를 바꾸면 승인을 해제하게 했다(A-712, A-713, 선생님 결정). 보안 검토의 3건은 모두 Mercurial의 `default` 보호 규칙을 피하는 길이었다. 없는 주소를 가져올 때의 안내 문구가 3차 수정으로 달라진 것도 되돌렸다

## [2026-12-28] fix | 다섯 번째 검토(보안 검토 중간 등급 3건, 코드 리뷰 2건)를 고쳤다(A-708, A-709, A-712). 높음 등급은 나오지 않았다. `debugpushkey`로 topic을 공개하는 길과 풀 리퀘스트가 가져온 커밋을 다시 push하는 길은 고친 부분만 되돌려 실제로 규칙을 피하는 것을 확인했다. 직접 관련된 시험이 H2에서 통과했다(4분 5초). 넓은 확인은 CI에 맡긴다

## [2026-12-28] fix | 남아 있던 낮은 등급의 보안 항목 다섯 가지를 배포 전에 고쳤다(A-711, A-713~A-716, 선생님 지시). 직접 관련된 시험이 H2에서 통과했다(3분 12초)

## [2026-12-28] fix | 위 수정의 코드 리뷰를 열한 번 돌려 나온 41건 가운데 40건을 고쳤다(A-711, A-714~A-717, 선생님 지시: 시험을 먼저 쓰고 실패를 확인한 뒤 고친다). 1건은 지금 동작을 유지하기로 하셨다(D-158, R-169). 초안을 지켜보는 사람을 조회하는 API만 실패를 미리 확인하지 못했다. `pull_request`에 `checked_commit_id`, `checked_to_branch`가 더해졌다. 내보내기에서 빠진 컬럼을 전수 대조해 LDAP 접속 계정과 암호화된 비밀번호도 넣었다. 직접 관련된 시험이 H2와 CUBRID에서 통과했다

## [2026-12-28] lint | 제품 코드를 21개 영역으로 나눠 전수 리뷰했다(9879b73df 기준, 지적 853건: 높음 16, 중간 150, 낮음 427, 사소함 260). 높음 가운데 14건을 고쳤다(A-719, 중복 1건 포함). 프로필 이메일의 확인 절차(08-2)는 결정 대기이고 `/_init`(12b-1)은 선생님 지시로 건너뛰었다. 나머지는 고치는 중이다

## [2026-12-28] fix | 전수 리뷰의 중간 등급 150건을 정리했다(A-720~A-728). 141건을 고쳤고 7건은 이미 고쳐져 있었으며 2건은 틀린 지적이었다. 시험을 먼저 쓰고 실패를 확인한 뒤 고쳤다. `cee1f5fcd`의 CI(28~30분)에서 다섯 DB 모두 같은 시험 2건이 실패했다. 하나는 커밋한 알림을 지우지 않은 시험, 하나는 `%23`을 이중으로 인코딩한 시험이었고 둘 다 재현해 고쳤다. 화면 스크립트 시험 920건이 통과했다

## [2026-12-28] fix | 전수 리뷰의 낮음과 사소함 687건 가운데 377건을 정리했다(A-729~A-735, D-159~D-161). REST, 저장소와 SSH, 풀 리퀘스트와 이슈, 프로젝트와 사용자, 인증, 화면 앞쪽이다. 검토하다 이번 수정이 만든 결함 두 개를 찾아 고쳤다: 초안 표시가 비어 있는 이슈가 내보내기에서 모두 빠지는 것, 비공개 프로젝트의 메일에서 링크가 사라지는 것. `a91ff34d7`의 CI에서 MSSQL과 MariaDB의 1건(대소문자만 다른 로그인 ID를 저장할 수 없는 DB), CUBRID의 1건(행의 순서에 기댄 비교)이 실패해 시험을 고쳤다. 저장소의 관련 시험은 10분 14초, 프로젝트와 인증과 REST의 84개 클래스는 5분 9초 걸렸다

## [2026-12-28] fix | 전수 리뷰의 낮음과 사소함 687건을 모두 정리했다(A-729~A-741, D-159~D-162). 629건과 결정을 받은 9건을 고쳤고 48건은 이미 고쳐져 있었으며 1건은 틀린 지적이었다. 웹훅 등록 오류가 JSON으로 보이던 것은 선생님이 화면에서 찾으셨고 같은 유형인 이슈 일괄 변경도 고쳤다. `b4e118495`의 CI에서 PostgreSQL, MariaDB, MSSQL이 통과했다. 마지막 그룹을 합친 상태의 관련 시험은 H2에서 1,195건이 통과했고(5분 13초) 화면 스크립트 시험 1,017건이 통과했다

## [2026-12-28] lint | 전수 조사 이후의 수정 전체(198개 커밋, 파일 1,186개)를 9개 영역으로 나눠 다시 리뷰했다(선생님 지시). 지적 120건: 높음 0, 중간 16, 낮음 52, 사소함 52. 중복 2건을 뺀 118건과 캡처에서 찾은 4건, 고치다 찾은 화면 결함 3건을 고쳤다(A-742~A-745, D-163). 직접 관련된 시험이 H2에서 묶음별로 통과했다(3분 52초, 5분 36초, 2분 9초). `83f34dccc`의 CI는 화면이 바뀐 것을 따라가지 못한 시험 3건 때문에 실패했고 모두 고쳤다. 관련 시험을 고를 때 바뀐 화면을 여는 기존 시험까지 넣기로 했다

## [2026-12-28] lint | 고친 부분만 다시 리뷰했다(2차, 약 4,000줄). 지적 37건: 높음 1, 중간 2, 낮음 20, 사소함 14. 높음과 중간은 모두 이전부터 있던 결함이다. 높음은 감사 로그의 REST 내려받기가 기록을 남기지 않던 것이고 고친 뒤 PostgreSQL에서도 통과했다. 모두 고치고(A-746, A-747) 같은 유형을 전수로 찾았다. 화면 스크립트의 요청 98곳을 조사해 76곳을 고쳤다. 화면 스크립트 시험 1,068건이 통과했고, 실제 서버에서 연달아 고르기와 두 번 누르기를 확인했다. `6ac5952c4`의 CI는 바로잡은 우즈베크어 문구의 옛 값을 기대하던 시험 1건 때문에 실패했고 고쳤다. 쓰이지 않는 첨부 틀 두 개도 지웠다(선생님 승인)

## [2026-12-28] lint | 고친 부분만 다시 리뷰했다(3차). 지적 20건: 높음 0, 중간 3, 낮음 11, 사소함 6. 모두 고쳤다(A-748, A-749). 서버는 이슈를 옮길 때 옛 프로젝트의 기록이 새던 길을 원인에서 막았고, 화면은 이탈을 취소하면 단추가 눌리지 않던 것과 저장 순서가 뒤바뀌던 것을 고쳤다. 관련 시험 51개 클래스가 H2에서 통과했고(2분 7초) 쿼리와 관련된 6개 클래스는 CUBRID에서도 통과했다. 화면 스크립트 시험 1,077건이 통과했으며, 이탈 취소와 떠날 때의 저장을 실제 서버에서 확인했다

## [2026-12-28] lint | 고친 부분만 다시 리뷰했다(4차). 지적 17건: 높음 0, 중간 1, 낮음 11, 사소함 5. 16건을 고쳤고, 이탈 확인창에서 떠나기를 고른 뒤 새 화면이 늦을 때 단추가 풀리는 1건은 브라우저가 선택을 알려 주지 않아 A-749의 한계로 적었다. 조직의 이름을 바꾼 뒤에 다른 프로젝트가 그 이름이 되는 경우도 A-748의 한계로 적었다. 떠나는 순간에 남은 저장을 보내는 방식은 예외가 계속 나와 없애고 이탈 확인창으로 묻게 바꿨다. 관련 시험이 H2와 CUBRID에서 통과했고 화면 스크립트 시험 1,076건이 통과했으며 실제 서버에서 확인했다. 리뷰가 끝날 때까지 푸시하지 않는다(선생님 지시)

## [2026-12-28] lint | 고친 부분만 다시 리뷰했다(5차). 지적 5건: 높음 0, 중간 1, 낮음 3, 사소함 1. 댓글을 등록할 때 기다리는 저장이 있으면 이탈을 묻던 것, 첨부를 지울 때의 커서, 하나만 고르는 분류의 라벨이 이미 둘 달린 이슈를 고칠 수 없던 것(A-750)을 고쳤다. 4차에서 `issuelabel`에 넣은 400은 되돌려 v1.6과 같게 했다. 이름을 여러 번 바꾼 프로젝트를 가려내지 못하는 것은 A-748의 한계에 적었다. 관련 시험이 H2에서 통과했고 화면 스크립트 시험 1,078건이 통과했다

## [2026-12-28] lint | 고친 부분만 다시 리뷰했다(6차). 지적 6건: 높음 0, 중간 0, 낮음 2, 사소함 4. 댓글을 등록하기 전에 기다린 저장이 실패하면 등록하지 않게 하고, 되살아난 화면에서 다시 등록할 수 있게 했으며, 배타 분류 설명과 시험을 맞췄다. `2e944c896`의 CI에서 SQL Server의 `UncountedPageTest` 1건이 실패했다. SQL Server는 개수를 `count_big`으로 세는데 시험이 `count(`만 찾았다. 시험을 고쳐 SQL Server에서 통과했다. 화면 스크립트 시험 1,079건이 통과했다

## [2026-12-28] lint | 고친 부분만 다시 리뷰했다(7차). 지적 6건: 높음 0, 중간 0, 낮음 3, 사소함 3. "댓글 쓰고 이슈 닫기"를 그만둔 뒤 일반 등록을 누르면 이슈까지 닫히던 결함(이전부터 있던 것)과 가중치 저장 실패를 알리지 않던 것을 고쳤고, 댓글을 올릴 때 초안의 처리기만 떼게 했다. 화면 스크립트 시험 1,079건이 통과했다. `2e944c896`의 CI는 SQL Server의 시험 1건(6차에서 고침)을 빼고 나머지 네 DB가 통과했다

## [2026-12-28] lint | 고친 부분만 다시 리뷰했다(8차). 지적 4건: 높음 0, 중간 0, 낮음 1, 사소함 3. 공백만 넣고 "댓글 쓰고 이슈 닫기"를 눌러 막힌 뒤의 일반 등록이 이슈를 닫던 남은 갈래를 고쳤고, UI 계약에서 실패를 알리지 않는다고 적힌 다섯 곳을 지금 코드와 맞췄다. 화면 스크립트 시험 1,080건이 통과했다

## [2026-12-28] lint | 고친 부분만 다시 리뷰했다(9차). 제품 코드와 시험의 지적은 없었고 UI 계약과 기록의 사소한 어긋남 7건이 나와 고쳤다. 공유자와 게시글 지켜보기의 실패 알림, 다음 상태 단추의 권한, 댓글 폼의 순서를 지금 코드와 맞추고 낡은 줄 번호를 함수 이름으로 바꿨다

## [2026-12-28] lint | 문서를 고친 것까지 다시 리뷰했다(10차). 코드의 지적은 없었고, 이미 고친 shell-F3을 결함으로 적어 둔 네 곳과 다음 상태의 권한 설명, 낡은 줄 번호를 고쳤다

## [2026-12-28] lint | 11차 리뷰의 지적 6건(모두 문서, 낮음 3, 사소함 3)을 고쳤다. 이미 고친 결함 네 건과 단축키의 입력란 제외 규칙을 문서 전체에서 맞췄다. UI 계약의 줄 번호와 발견 사항의 상태는 조사한 때(2026-11-11)의 기록임을 안내 문서에 적었다

## [2026-12-28] lint | 12차 리뷰의 지적 3건(모두 단축키 설계 문서, 낮음 1, 사소함 2)을 고쳤다. 같은 문서를 처음부터 끝까지 다시 읽어 맞추고, 단축키가 v1.6과 다른 점을 차이 장부에 더했다

## [2026-12-29] lint | 13차 리뷰의 지적 5건(모두 단축키 문서와 장부, 낮음 1, 사소함 4)을 고쳤다

## [2026-12-29] lint | 14차 리뷰의 지적 6건(모두 문서, 낮음 3, 사소함 3)과 함께 적힌 가져오기의 옛 설명을 고쳤다

## [2026-12-29] lint | 15차 리뷰의 지적 4건(모두 문서, 낮음 1, 사소함 3)을 고쳤다. v1.6에서도 답글 입력란의 Ctrl+Enter는 전역 처리기로 동작하므로 차이 장부에서 뺐다

## [2026-12-29] chore | 선생님 지시로 v1.6에서 온 파일 1,517개를 지웠다(D-164). v1.6 소스는 커밋 `60a5ac406`에서 읽는다. `README.md`의 옛 문서 링크는 위키의 v2 문서로 바꿨다

## [2026-12-29] lint | 전수 수정에서 바뀌지 않은 시험 코드 456개 파일을 모두 리뷰하고 지적 165건(중간 1, 낮음 62, 사소함 102)을 고쳤다(A-751~A-754). 1건은 정한 정책(A-666)이라 그대로 두었다. 같은 유형을 찾다가 대소문자를 무시하는 DB의 SSO 로그인과 브랜치 삭제 결함을 찾아 고쳤다. 네 갈래로 고쳐 합친 뒤 세 갈래의 143개 클래스가 H2에서 통과했다(13분 6초)

## [2026-12-29] lint | 시험 코드와 스타일을 고친 것을 다시 리뷰했다(1차, 344개 파일). 지적 22건: 높음 0, 중간 0, 낮음 5, 사소함 17. 모두 고쳤다. 가져오기 시험의 정리가 시험 트랜잭션과 함께 되돌려지던 것을 트랜잭션 뒤로 옮겼고, 휴대폰에서 관리자 로그인 띠가 일괄 변경 도구줄을 가리던 것을 고쳤다. 컨트롤러가 글로 답하는 곳을 `plainText`로 모았고 쓰지 않는 가져오기 73줄을 지웠다. 관련 시험 52개 클래스(3분 1초)와 화면 스크립트 시험이 통과했다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(2차). 지적 7건: 높음 0, 중간 0, 낮음 1, 사소함 6. 이슈 목록을 거를 때마다 도구줄의 폭 변경 처리기와 관찰자가 쌓이던 것을 고치고, 글로 답하는 남은 세 곳을 `plainText`로 모으고, 순회 도구의 종료 코드와 감사 로그 문서를 맞췄다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(3차). 지적 7건: 높음 0, 중간 0, 낮음 1, 사소함 6. 이메일 확인 링크와 가입 직후의 로그인이 감사 로그에 남지 않던 것을 고치고(A-755), 감사 로그 문서의 이유 값과 연결 지점을 코드에 맞췄다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(4차). 지적 5건: 높음 0, 중간 0, 낮음 1, 사소함 4. 트랜잭션 안에서 남기는 로그인 기록이 DB 연결을 하나 더 쥐어 요청이 몰리면 멈추던 것(같은 유형인 비밀번호 로그인, 변경, 재설정, 기기 승인의 시도 횟수도 함께)과, 판정 직후 잠긴 계정의 로그인을 성공으로 남기던 것을 고쳤다(A-756)

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(5차). 지적 9건: 높음 0, 중간 1, 낮음 3, 사소함 5. 새 시험이 다른 시험이 남긴 횟수 때문에 실패할 수 있던 것과, SSO와 2단계 인증이 확인 직후의 잠금을 실제로는 알아채지 못하던 것을 고쳤다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(6차). 지적 5건: 높음 1, 중간 0, 낮음 1, 사소함 3. 5차 수정이 상태가 비어 있는 사용자의 로그인을 막던 것(커밋만 하고 배포하지 않았다)과 문서의 횟수 규칙을 고쳤다. 좁은 폭의 상단 바, 첫 화면 제목, 하위 이슈 제목, 옮기기 알림판, 편집기의 체크리스트 단추, 조직 구성원의 간격도 고쳤다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(7차). 지적 7건: 높음 0, 중간 0, 낮음 2, 사소함 5. 이슈 숫자나 사용자 지정 링크가 있으면 좁은 폭의 상단 바에서 로고가 아래 줄로 떨어지던 것을 고치고(글자 메뉴가 말줄임된다), 로그인 잠금의 키와 시작 시점을 적은 문서를 코드에 맞췄다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(8차). 지적 10건: 높음 0, 중간 0, 낮음 2, 사소함 8. 상단 바의 한 줄 배치를 모든 폭으로 넓히고 사용자 지정 링크가 먼저 줄게 했다. 시험은 320px부터 1360px까지 열두 폭을 러시아어와 한국어로 잰다. 로그인 시도 제한 문서에 빠진 대상 둘을 더했다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(9차). 지적 9건: 높음 0, 중간 0, 낮음 2, 사소함 7. 상단 바의 검색란이 초점을 받아 넓어질 때 화면이 옆으로 밀리던 것을 고치고, 시험이 실제 아이콘 글꼴로 재게 했다. 상단 바의 배치 판단을 A-757로 기록했다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(10차). 지적 8건: 높음 0, 중간 0, 낮음 2, 사소함 6. 상단 바의 돋보기 단추를 천천히 누르면 검색되지 않던 것을 고쳤다. 일본어와 우즈베크어의 상단 바가 넘친다는 지적은 시험 마크업에 `project-header` 클래스가 빠져 생긴 것이어서 마크업을 실제와 맞추고 다섯 언어를 모두 재게 했다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(11차). 지적 6건: 높음 0, 중간 1, 낮음 5. 10차의 돋보기 수정이 검색란을 누르지 않은 상태에서 같은 결함을 만들어, 단추가 초점을 가져가지 않게 하는 방식으로 바꿨다. `shell.md`의 사용자 패널 설명을 지금 구조로 고쳤다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(12차). 지적 5건: 높음 0, 중간 0, 낮음 2, 사소함 3. GitHub로 옮기기 화면에서 햄버거 단추가 아무 일도 하지 않던 것을 고치고(A-758), `shell.md`에 남은 옛 핀 구조의 설명을 지웠다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(13차). 지적 9건: 높음 0, 중간 0, 낮음 1, 사소함 8. 옮기기 화면의 CSS 순서를 다른 화면과 맞추고 옛 핀 구조를 말하는 문서를 고쳤다. 쓰는 곳이 없는 `.pin` 스타일은 다른 쓰지 않는 스타일과 함께 선생님의 결정을 기다린다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(14차). 지적은 사소함 7건뿐이다. 바로가기 패널의 검색란이 안쪽 구역보다 9px 넓던 것과 옛 설명을 고쳤다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(15차). 지적은 사소함 3건이고 새로 생긴 것은 없다. 좁은 폭에서 바로가기 패널의 안쪽 구역이 테두리 2px만큼 넓던 것과 옛 설명을 고쳤다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(16차). 지적은 사소함 3건이다. 고치다가 바로가기 패널을 한 번 닫으면 폭이 2px 남아 다음에 햄버거를 두 번 눌러야 열리던 것을 찾아 함께 고쳤다. 시험 마크업에 `border-box`가 없어 잡지 못했다

## [2026-12-29] lint | 위 수정을 다시 리뷰했다(17차). 지적은 사소함 4건이다. 알림 화면에서 효과가 없던 패널 위치 코드를 지우고 주석과 문서를 맞췄다

## [2026-12-29] feat | 프로필에서 바꾼 이메일은 확인 메일의 링크를 연 뒤에 대표 이메일이 되게 했다(D-165, 전수 리뷰 08-2). H2와 CUBRID에서 관련 시험이 통과했다

## [2026-12-29] lint | 이메일 변경(D-165)을 리뷰했다. 지적 17건: 높음 0, 중간 2, 낮음 10, 사소함 5. 겹친 요청, 앞서 보낸 링크, 메일 서버가 없는 사이트, 확인 메일의 문구를 고치고, 대표 이메일을 바꾼 LDAP 사용자에게 새 계정이 생기던 것을 고쳤다(A-759). 메일 보안 장비가 링크를 미리 여는 경우는 선생님의 결정을 기다린다

## [2026-12-29] lint | 이메일 변경의 수정을 다시 리뷰했다(2차). 지적 14건: 높음 0, 중간 2, 낮음 8, 사소함 4. LDAP 연결이 로그인 ID를 물려받은 사람을 앞사람의 계정에 넣을 수 있던 것(커밋만 하고 배포하지 않았다)을 고치고(A-759), v1.6의 확인 토큰을 잘못 읽던 것과 감사 기록의 교착(A-760), 겹친 요청을 고쳤다

## [2026-12-29] lint | 이메일 변경의 수정을 다시 리뷰했다(3차). 지적 13건: 높음 0, 중간 2, 낮음 3, 사소함 8. 2차에서 기록 전에 바꾼 행을 먼저 쓰게 한 것으로는 기록한 뒤에 행을 바꾸는 곳의 교착이 남아, 기록을 커밋 직전에 모아 쓰게 바꿨다(A-760). LDAP 연결의 순서와 이메일이 없을 때의 처리도 고쳤다(A-759). A-756을 넣을 때부터 실패하던 `PushPolicyTest` 두 건은 시험이 요청 안의 기록 시점을 옛 방식으로 가정한 것이라 시험을 고쳤다. 감사 기록을 읽는 시험과 기록을 남기는 서비스의 시험 120개 클래스를 H2에서 돌렸다(6분 16초)

## [2026-12-29] lint | 이메일 변경의 수정을 다시 리뷰했다(4차). 지적 8건: 높음 0, 중간 1, 낮음 4, 사소함 3. 주소로 지우는 삭제문이 MariaDB, MySQL, MSSQL에서 관계없는 행까지 잠가 교착될 수 있는 것을 번호로 지우게 고쳤다(H2와 CUBRID에서는 재현되지 않으며, 추가한 시험을 CI가 다섯 DB에서 돌린다). 저장소를 만든 뒤 취소되면 디스크에 남는 것을 만들기, API, 포크에서 함께 고쳤다(A-761)

## [2026-12-29] lint | 이메일 변경의 수정을 다시 리뷰했다(5차). 지적 7건: 높음 0, 중간 0, 낮음 3, 사소함 4. 저장소 종류를 겹쳐 바꾸면 서로의 저장소를 지울 수 있던 것을 이름 잠금으로 막았다(A-761)

## [2026-12-29] lint | 이메일 변경의 수정을 다시 리뷰했다(6차). 지적 9건: 높음 0, 중간 0, 낮음 2, 사소함 7. 저장소 종류 변경이 이름 변경, 이전, 삭제와 겹치면 저장소를 잃거나 남기던 것을, 옮기거나 지우는 모든 작업이 지금 이름까지 잠그고 다시 확인하게 해 막았다(A-761). 저장소 종류 변경 화면의 문서를 지금 화면으로 고쳤다

## [2026-12-29] lint | 이메일 변경의 수정을 다시 리뷰했다(7차). 지적 10건: 높음 0, 중간 2, 낮음 3, 사소함 5. 6차에서 넣은 이름 잠금이 행을 바꾼 뒤에 걸려 삭제와 서로 기다리며 멈출 수 있던 것(배포하지 않았다)을, 아무것도 바꾸기 전에 잠그게 고쳤다(A-761). 위험 구역 화면의 문서를 지금 화면으로 고쳤다

## [2026-12-29] lint | 이메일 변경의 수정을 다시 리뷰했다(8차). 지적 9건: 높음 0, 중간 0, 낮음 1, 사소함 8. 조직 이름을 바꾸는 사이에 만들거나 이전한 프로젝트가 옛 조직 이름 아래에 남던 것을 막았다(A-761). 프로젝트와 조직 설정의 문서를 지금 사이드바로 고쳤다

## [2026-12-29] lint | 이메일 변경의 수정을 다시 리뷰했다(9차). 지적 9건: 높음 0, 중간 0, 낮음 4, 사소함 5. 조직 이름이 이미 바뀐 뒤 옛 이름으로 프로젝트를 두는 경우와 대소문자만 바뀐 경우를 막고, 이름을 기다리는 시간에 15초의 한도를 두었다(A-761)

## [2026-12-29] lint | 이메일 변경의 수정을 다시 리뷰했다(10차). 지적 5건: 높음 0, 중간 1, 낮음 0, 사소함 4. 9차에서 주인의 이름만 견주게 바꾸며 빠진 조직 번호의 확인을 되살렸다(A-761)

## [2026-12-29] lint | 이메일 변경의 수정을 다시 리뷰했다(11차). 지적은 사소함 4건뿐이다. 3건은 설명과 시험을 고쳤고, 권한 확인과 조직 조회 사이의 짧은 틈은 한계로 적었다(A-761)

## [2026-12-29] lint | 이메일 변경의 수정을 다시 리뷰했다(12차). 지적은 화면 문서의 사소함 1건뿐이고 코드와 시험에는 없다. 사이트 관리, 조직, 프로젝트의 화면 문서에 그 사이 바뀐 경우의 응답을 적었다

## [2026-12-29] lint | 위키에서 v2 소스의 줄 번호 약 4,800개를 지웠다(문서 47개). 코드가 바뀔 때마다 틀려져 근거가 되지 못했다. 파일 이름은 남겼고, 바뀌지 않는 v1.6 소스의 줄 번호도 남겼다

## [2026-12-29] cleanup | 쓰지 않는 스타일 규칙과 스크립트를 지웠다(A-762). 스타일 10개 파일에서 약 1,750줄이고 화면은 바뀌지 않는다

## [2026-12-29] fix | 이메일 확인 링크에 확인 단추를 넣고(D-166) 글자와 아이콘의 색을 접근성 기준에 맞췄다(A-763). 둘 다 선생님이 전후 화면을 보고 승인하셨다

## [2026-12-29] fix | 2026-11-11의 커밋 두 개(`3d5a057e3`, `86d98be88`)가 이 일지와 차이 장부에 덧붙이는 대신 덮어써서 그 앞의 기록이 사라진 것을 문서 대조에서 찾았다. 일지는 2026-10-22부터의 항목 451개를 Git 이력에서 그대로 되살렸다

## [2026-12-29] lint | 저장소의 모든 문서를 지금 코드와 대조했다. 화면, 기능, 설정, API, 구조, 이관, 로드맵, 백로그, 결정 기록 약 240개이고 이 일지는 그때의 기록이라 대상이 아니다. 끝난 일을 "대기"로, 고친 결함을 "재현"으로 적은 곳과 뒤의 결정으로 바뀌었는데 표시가 없던 곳이 많았다. 덮어써서 사라졌던 차이 장부(`differences-from-v16.md`)도 되살려 지금 상태로 고쳤다

## [2026-12-29] fix | 문서와 대조하며 찾은 코드의 결함 약 30건을 고쳤다(A-764~A-767). 이슈 메뉴를 꺼도 되던 요청, 코드를 구성원에게만 연 프로젝트에서 열려 있던 리뷰와 댓글, 요청 뒤에 사라지던 안내, 하위 경로 배포의 주소, 목록을 숨긴 사이트의 링크, Subversion 배포 키가 주요한 것이다

## [2026-12-29] lint | 위의 수정을 두 번 리뷰했다(13차, 14차). 지적은 15건(중간 1)과 13건(중간 2)이다. 코드 접근 규칙이 주소마다 따로 있어 공용 주소와 알림에서 빠진 것을 찾아, 규칙을 `AccessControl` 한 곳에 두었다(A-764)

## [2026-12-29] lint | 2026-11-06의 Mercurial 5단계 항목 가운데에 설계 문서(`mercurial-plan.md`) 전체가 잘못 붙어 있던 것을 뺐다. 문서는 원래 자리에 있다

## [2026-12-29] lint | 최종 리뷰 1회(코드 15차와 문서). 코드 지적은 9건(중간 1), 문서 지적은 48건(중간 6)이다. 흩어져 있던 코드 접근 판정을 `AccessControl.isCodeHidden`으로 모으고, 조직이 승인하지 않은 앱에는 구성원의 토큰이어도 숨긴 코드의 풀 리퀘스트를 보이지 않게 했다(A-764). 웹의 알림 목록도 지금 읽을 수 있는지 다시 본다. 깨진 JSON의 500을 400으로 고쳤다. 지금 상태를 말하는 문서에서 시험 건수 99곳을 뺐다(시험을 더할 때마다 틀려졌다)

## [2026-12-29] lint | 최종 리뷰 2회(16차). 지적 9건(중간 1, 낮음 6, 사소함 2)을 고쳤다. 새 커밋 알림도 코드를 볼 수 있는 사람에게만 보이고(`NotificationReaders`), 메뉴 값이 빈 프로젝트를 메일과 자동 링크도 화면처럼 꺼진 것으로 본다

## [2026-12-29] lint | 최종 리뷰 3회(17차). 지적은 낮음 3건, 사소함 3건이고 모두 고쳤다. 홈의 다른 주소를 기본 페이지로 저장했을 때의 끝없는 이동은, 주소를 해석해 가려내던 방식이 새 표기마다 되풀이되어, 홈에서 온 이동이 다시 홈에 오면 멈추는 방식으로 바꿨다

## [2026-12-29] lint | 최종 리뷰 4회(18차). 지적은 낮음 4건이고 모두 앞 회차의 수정에 관한 것이다. 홈의 다른 주소를 그대로 저장했으면 이동하지 않고, 다르게 적은 주소만 한 번 이동한 뒤 멈추게 했다

## [2026-12-29] lint | 최종 리뷰 5회(19차). 303을 따라가는 요청과 지울 때 남는 행을 저장소 전체에서 조사했다. 중간 1건, 낮음 4건, 사소함 2건이 나와 모두 고쳤다(A-768)

## [2026-12-29] lint | 최종 리뷰 6회(20차). 낮음 7건, 사소함 1건. 넘어간 요청의 까닭을 고르는 곳을 `failureMessage` 하나로 모으고 요청을 보내는 화면을 모두 대조했다(A-768)

## [2026-12-29] lint | 최종 리뷰 7회(21차). 낮음 3건, 사소함 1건. 풀 리퀘스트 병합 결과와 포크의 실패 문구, 화면 계약 문서의 실패 문구 설명을 고쳤다(A-768)

## [2026-12-29] lint | 최종 리뷰 8회(22차). 코드 지적은 없고 문서만 낮음 2건, 사소함 2건이다. 문서 24개에 되풀이한 설명을 `ui-contract/shell-scripts.md` 3.4절 한 곳으로 모으고 나머지는 그곳을 가리키게 했다

## [2026-12-29] lint | 최종 리뷰 9회(23차). 22차에서 새로 쓴 문장 3곳(낮음 2건, 사소함 1건)을 고쳤다. 코드는 바뀌지 않았다

## [2026-12-29] fix | 옛 토큰 범위 이관이 MariaDB에서 SQL 문법 오류로 실패하던 것을 고쳤다
- 커밋 `749a12430`의 GitHub CI에서 MariaDB만 `ScopeColumnMigratorTest` 4건이 실패했다(6,906건 중 4건, 48분 43초). PostgreSQL, MSSQL, Cubrid는 통과했다.
- 원인: 옛 토큰 표시가 없는 `device_authorization`을 읽는 SQL의 `cast(null as smallint)`를 MariaDB가 받지 않는다. 앞선 시험은 `api_token`에만 옛 열을 만들어 이 SQL이 실행되지 않았고, 기기 인증까지 시험을 넓히면서 드러났다.
- 수정: 형 변환 없이 `0`을 읽는다. 로컬 MariaDB에서 4건의 실패를 확인한 뒤 고쳤고, 관련 5건이 H2, MariaDB, PostgreSQL, MSSQL, Cubrid에서 모두 통과했다(DB마다 약 20초).

## [2026-12-29] build | CI를 수동으로 실행할 때 DB 하나만 고를 수 있게 했다
- 선생님 지시("mariadb만 돌면 되지. 뭘 다 돌려"). MariaDB에서만 실패한 것을 고친 뒤 나머지 DB까지 다시 돌릴 까닭이 없다.
- `gh workflow run ci.yml --ref next -f db=mariadb`로 실행하면 빌드와 MariaDB 시험만 돈다. 고르지 않은 수동 실행과 푸시, 풀 리퀘스트는 전과 같이 모든 작업을 돌린다.
- 고른 DB마다 동시 실행 묶음이 달라, DB 하나를 고른 실행이 진행 중인 전체 실행을 취소하지 않는다.

## [2026-12-29] lint | 최종 리뷰 10회(25차). MariaDB 수정과 함께 제품 코드가 직접 쓴 SQL 155곳을 6개 DB 기준으로 조사했다. 중간 1건, 낮음 3건
- 고친 것: (1) 옛 범위 열을 찾을 때 지금 데이터베이스만 본다. MariaDB에서 같은 서버의 다른 데이터베이스에 옛 열이 있으면 이관이 실패했다. (2) 이슈를 지울 때 알림 이벤트를 1,000개씩 나누어 지운다. MSSQL에서 이벤트가 2,100건을 넘으면 삭제가 실패했다. (3) CI의 동시 실행 묶음. 앞의 두 건은 각각 MariaDB와 MSSQL에서 시험의 실패를 확인한 뒤 고쳤다.
- 고치지 않은 것: GPG 키 정리 SQL이 MySQL에서 오류 1093으로 실패한다는 지적(중간)은 사실이 아니다. MySQL 5.7.44, 8.0.46, 8.4.13에서 실행해 오류 없이 고아 행만 지워지는 것을 확인했다.

## [2026-12-29] lint | 최종 리뷰 11회(26차). 낮음 1건, 사소함 1건. Cubrid 드라이버의 메타데이터 조회가 다른 사용자의 표를 섞어 돌려주는 문제를 모두 고쳤다
- Cubrid 드라이버의 `getColumns`와 `getTables`는 스키마 인자를 쓰지 않아, 읽을 권한이 있는 다른 사용자의 표까지 돌려준다. (1) 옛 토큰 범위의 이관이 다른 사용자의 열을 보고 실패했다(리뷰 지적). (2) 같은 유형을 찾다가, 다른 사용자에게만 있는 표가 있으면 사이트 데이터 가져오기 전체가 `Unknown class`로 실패하는 것을 찾았다. 둘 다 접속한 사용자의 표만 보게 했다.
- 가져올 때마다 Cubrid와 MSSQL에서 감사 기록 두 표의 다음 번호를 복원하지 못했다는 경고가 남았다. 번호를 애플리케이션이 정하는 표라 복원할 것이 없으므로 건너뛴다. 자료에는 영향이 없었다.
- 세 건 모두 시험의 실패를 확인한 뒤 고쳤다. `DataExchangeTest` 전체는 Cubrid(3분 10초)와 H2에서, 새 시험과 이관 시험은 5개 DB에서 통과했다.
- 이 묶음은 Cubrid와 MSSQL에 영향을 주는 코드도 바꾸었으므로 푸시한 뒤 CI의 모든 작업을 돌린다(선생님 지시 "아니 그러면 다 돌려야지").

## [2026-12-29] lint | 최종 리뷰 12회(27차). 낮음 1건, 사소함 4건을 모두 고쳤다. 제품 코드의 동작은 바뀌지 않았다
- 시험 도구의 테이블 목록도 Cubrid에서 다른 사용자의 테이블을 섞어 읽었다. 세 곳을 `SchemaMetadata.tableNames`로 모으고 소유자로 거른다(시험의 실패를 먼저 확인했다).
- 데이터 가져오기의 외래 키 시험이 가져오기 결과도 확인한다. 실행되지 않던 Cubrid 조건 한 줄을 지우고, `data-exchange.md`와 `cubrid-mssql-support.md`의 설명을 고쳤다.

## [2026-12-29] lint | 최종 리뷰 13회(28차). 낮음 1건, 사소함 3건을 모두 고쳤다. 제품 코드의 동작은 바뀌지 않았다
- 가져오기에서 Cubrid의 `smallint` 열에 `setShort`를 쓰던 처리를 지웠다. 자료형 이름을 `SMALLINT`로 비교했지만 Cubrid는 `SHORT`로 돌려주어 한 번도 실행되지 않았다. Cubrid 11.4에서 `setBoolean`과 `setInt`가 그대로 들어가는 것을 확인했다. 범위를 넘는 값은 오류로 거절된다.
- 실행되지 않던 예외 처리 한 곳을 지우고, 인덱스 방향 비교와 시험 DB 목록의 설명을 고쳤다. 데이터 가져오기 관련 시험은 H2(33초)와 Cubrid(3분 56초)에서 모두 통과했다.

## [2026-12-29] release | 최종 리뷰 14회(29차)에서 지적이 0건이 되어 2.0.0-rc3를 교체하고 yona.flask.moe에 배포했다
- CI 52445237596(커밋 `8cbf008cf`)의 작업 9개가 모두 통과했다. H2 28분 26초, PostgreSQL 30분 54초, MariaDB 41분 33초, Cubrid 44분 19초, MSSQL 46분 29초, 화면 스크립트 8분 36초.
- 태그 `v2.0.0-rc3`를 `8cbf008cf`로 옮기고 jar(SHA-256 `31289dac…7f4bd64`)와 컨테이너 이미지(`sha256:e02e1ddc…3a92f`, amd64와 arm64)와 릴리스 설명을 바꿨다. 공개된 jar와 두 플랫폼의 이미지에 든 jar가 같은 것을 다시 받아 확인했다.
- 배포 전에 운영 데이터베이스를 백업하고 PostgreSQL 16.16에 복원해 건수가 같은 것을 확인했다. 배포 뒤 상태 확인, 로그인 화면, 프로젝트 목록, 가입 차단(403), Git 복제가 정상이고 오류 로그는 없다.

## [2026-12-29] docs | rc3 릴리스 노트를 rc2와 비교한 내용으로 고치고, 문서와 위키의 기준 버전을 rc2에서 rc3로 바꿨다(선생님 지시)
- 릴리스 노트 앞에 비교표를 두고 Mercurial과 Subversion, 알림과 메일, LDAP과 가져오기 설정의 변경을 더했다. rc2 소스와 대조해 썼다. jar와 이미지는 바꾸지 않았다.
- GitHub 위키의 이전 안내를 `Yona v1.6에서 2.0.0-rc3로 이전하기`로 옮기고, 옛 주소에는 새 주소를 알리는 한 줄만 남겼다. `v2.0.0-rc3` 태그의 README와 rc2 릴리스 노트가 옛 주소를 가리킨다.
- 위키의 확인 기록은 공개된 rc3 jar로 다시 실행한 뒤 바꿨다: MCP(인증, 토큰 교환, 도구 25개, 405와 401), 관측성(상태 확인, 403, OTLP 세 신호), yona-cli 0.1.1의 전체 절차, 커밋 메시지의 `#1`이 이슈 타임라인에 남는 것.
- 배포와 결정의 날짜별 기록, 버전 비교 시험의 rc2는 사실 기록이라 그대로 둔다.

## [2026-12-30] docs | 서브 조직(X-66)의 결정 기록(D-167)과 명세를 썼다. 구현은 시작하지 않았다
- `next`에서 `yona2_1` 브랜치를 만들었다. GitLab, GitHub, Forgejo, Gitea를 조사했고 서브 조직이 있는 것은 GitLab뿐이다.
- 코드를 조사해 주소를 나누는 곳, 조직 구성원을 직접 읽는 파일 27개의 분류, 저장소 폴더의 충돌, 조직 팀(X-44)과의 이름 충돌을 명세에 적었다.
- 주소 해석은 기존 요청 경로를 고치지 않고 맨 앞에서 소유자를 한 조각으로 묶는 설계이다. 아직 시험하지 않았다.
- 선생님이 명세를 확정하시고, 구현은 조직 팀(X-44)을 먼저 하기로 정하셨다.

## [2026-12-30] docs | 조직 팀(X-44)의 범위를 줄여 D-84와 계획서를 고쳤다(선생님 결정)
- GitHub, GitLab, Forgejo의 팀 기능을 비교했다. GitLab에는 팀이 따로 없고 서브 그룹이 그 역할을 한다. Forgejo는 문서에 없는 것을 공개 API와 소스로 확인했다.
- 권한은 읽기, 쓰기, 관리의 세 단계이고 "조직의 모든 프로젝트" 지정을 더한다. 하위 팀, 비밀 팀, 규칙 묶음의 팀 대상은 미룬다.
- 남은 질문은 16개에서 6개로 줄었다. 구현은 시작하지 않았다.

## [2026-12-30] verify | 조직 팀(X-44)과 서브 조직(X-66)의 명세에서 추론으로 적은 부분을 확인하고 고쳤다(선생님 지시)
- 2.0.0-rc3 jar에서 소유자를 `company/backend`로 바꿔 시험했다. 소유자를 `%2F`로 묶으면 화면, 외부 REST, Git, Mercurial이 코드를 고치지 않고 동작한다. Subversion은 404이다.
- nginx는 설치 안내의 설정으로 `%2F`를 그대로 넘긴다. Apache는 `AllowEncodedSlashes NoDecode`와 `nocanon`이 필요하다.
- 고친 것: 코드를 구성원에게만 여는 설정이 Git에는 다르게 적용되는 것, `project_user`를 읽는 파일 수(25개에서 34개), 한글 팀을 멘션할 수 없는 것, 서브 조직 이름의 길이, yona-cli가 원격 주소를 읽는 방법.
- 팀의 세부 질문 6개는 권장안대로 확정되었다. 이어서 팀 이름의 공백 금지와, 팀으로 들어간 프로젝트를 "참여 중인 프로젝트"로 함께 보는 것을 정하셨다. 구현은 시작하지 않았다.

## [2026-12-30] docs | 팀 기능 단계 0(구성원 판정 모으기)의 상세 명세를 썼다
- `project_user`와 `organization_user`를 읽는 곳을 줄 단위로 읽어 접근 판정, 질의, 등록된 구성원의 셋으로 나눴다. "접근할 수 있는가"와 "등록되어 있는가"를 나누는 것이 핵심이다.
- 모든 단계의 진행 규칙(상세 명세, 먼저 실패하는 시험, Playwright 확인)을 계획서 5.1절에 적었다. 구현은 시작하지 않았다.

## [2026-12-30] docs | 2.1 로드맵(`roadmap-2.1.md`)을 만들어 단계와 이슈를 모두 항목으로 추적한다(선생님 지시)
- 팀 9단계, 서브 조직 9단계, 이슈 47개를 올렸다. "참여 중인 프로젝트"의 기준을 맞추는 것은 T4의 필수 항목(I-01)이다.
- 명세를 쓰며 "그대로 둔다"고만 적었던 것과 rc3까지에서 확인받지 못한 것도 항목으로 옮겼다. 포크할 때 코드 공개 설정이 복사되지 않는 것(I-08)은 이번에 찾았다.

## [2026-12-31] refactor | 팀 기능 단계 0(T0): 구성원 판정과 이름 확인을 한곳으로 모았다
- 시험 15개를 먼저 써서 모두 실패하는 것을 확인한 뒤 구현했다. 구조 시험이 찾은 파일은 명세의 표와 같았다. 기존 시험은 고치지 않았다.
- H2 216개 클래스 15분 32초, Cubrid 36개 클래스 2분 19초, 모두 통과했다.
- `e2e/membership.mjs`로 사용자 8명의 화면을 고치기 전(2.0.0-rc3 jar)과 후에 기록해 견줬다. 1,457개 항목에 차이가 없다. 넷씩 나누어 돌면 한 번에 3분 45초이다.
- "접근할 수 있는가"(`projectMember`)와 "등록되어 있는가"(`registeredInProject`)를 나눴다. 탈퇴와 가입 신청은 뒤의 것을 쓴다.

## [2026-12-31] feature | 팀 기능 단계 1(T1): 팀 테이블과 관리 규칙, 이름 충돌, 정리, 내보내기와 가져오기
- 시험을 먼저 써서 모두 실패하는 것을 확인했다: 스키마 3개, 서비스와 정리와 이름과 내보내기 29개, Playwright 장면 10개. 구현한 뒤 모두 통과했다.
- H2 291개 클래스 16분 55초, Cubrid 26개 클래스 7분 39초. 팀이 없을 때 화면 1,457개 항목의 차이는 0건이다.
- 동시 요청 시험은 구현 뒤에 썼고, 고친 줄을 잠시 빼서 확인했다. 진행 규칙을 어긴 것이라 상세 명세 10절에 적었다.
- `e2e/lib/server.mjs`에 서버가 도는 동안 H2를 읽는 `sql()`을 더했다. `membership.mjs`는 커밋 시각을 고정해 커밋 번호가 항상 같다.
- 팀의 권한은 아직 아무 일도 하지 않는다. T2에서 접근 제어에 더한다.

## [2026-12-31] feature | 팀 기능 단계 2(T2): 쓰기와 관리 권한, 코드를 구성원에게만 여는 설정을 Git에도 적용(D-168)
- 시험을 먼저 써서 모두 실패하는 것을 확인했다: 새 시험 17개, 기대값을 바꾼 시험 1개, Playwright 장면 9개. 구현한 뒤 모두 통과했다.
- H2 423개 클래스 21분 38초, Cubrid 32개 클래스 4분 48초. 팀이 없을 때 화면 1,457개 항목 가운데 3개가 D-168로 달라진다.
- 스레드의 언어를 되돌리지 않던 시험 2개를 고쳤다. 뒤에 도는 `SystemMailsTest`가 순서에 따라 실패했다.

## [2026-12-31] feature | 팀 기능 단계 3(T3): 읽기 팀, 포크의 공개 범위(D-169)
- 시험을 먼저 써서 모두 실패하는 것을 확인했다: 새 시험 12개, 기대값을 바꾼 시험 2개, Playwright 장면 7개. 구현한 뒤 모두 통과했다.
- H2 426개 클래스 21분 18초, Cubrid 23개 클래스 1분 59초. 화면 1,457개 항목 가운데 포크 화면 15개가 D-169로 달라진다.
- I-14(수정 화면)는 v1.6의 "원문 보기"임을 확인해 고치지 않았다. 선생님께 다시 여쭙는다.

## [2026-12-31] feature | 팀 기능 단계 4(T4): 팀 화면, 프로젝트의 팀 접근, 참여 중인 프로젝트의 한 정의(I-01)
- 시험을 먼저 써서 모두 실패하는 것을 확인했다: 새 시험과 고친 시험 21개, Playwright 장면 8개. 구현한 뒤 모두 통과했다.
- H2 468개 클래스 22분 39초, Cubrid 24개 클래스 2분 3초. 화면 1,457개 항목 가운데 74개가 명세대로 달라진다.
- 화면 비교에서 사이트 관리자가 이슈를 옮길 프로젝트를 고르지 못하게 된 것을 찾아 고쳤다.
- D-170(쓸 수 없는 단추와 주소를 숨긴다, "원문 보기"는 v1.6대로 둔다)을 기록하고 구현했다.

## [2026-12-31] feature | 팀 기능 단계 5(T5): 팀 멘션, 한글 이름, 알림과 링크의 한 규칙(D-171)
- 시험을 먼저 써서 모두 실패하는 것을 확인했다: 새 시험 13개, Playwright 장면 5개. 구현한 뒤 모두 통과했다.
- H2 501개 클래스 21분 55초, Cubrid 13개 클래스 1분 14초. 화면 1,457개 항목의 차이는 0건이다.
- 알림 수신자의 미리 보기로 비공개 프로젝트와 조직의 구성원을 알 수 있던 것을 막았다(I-73). v1.6도 같은 문제가 있다.
- D-172(코드 안의 이름, 리뷰의 요약 글, 고친 게시글)를 더했다. 시험 5개와 장면 3개가 실패한 뒤 통과했다.

## [2026-12-31] feature | 팀 기능 단계 6(T6): 팀에 리뷰 요청
- 시험을 먼저 써서 모두 실패하는 것을 확인했다: 새 시험 15개, Playwright 장면 5개. 구현한 뒤 모두 통과했다.
- H2 515개 클래스 22분, Cubrid 6분 33초. 화면 1,457개 항목의 차이는 0건이다.
- 팀을 지우는 요청과 겹치면 500이던 것(I-77)을 고쳤다.

## [2026-12-31] feature | 팀 기능 단계 7(T7): 팀의 외부 REST, `yona team`, Magpie(I-12)
- 시험을 먼저 써서 모두 실패하는 것을 확인했다: REST 시험 9개, yona-cli 시험 8개(하나는 우연히 통과해 고친 뒤 확인), 실제 명령과 화면을 함께 보는 장면 4개, Magpie의 확인. 구현한 뒤 모두 통과했다.
- H2 531개 클래스 22분 2초, Cubrid 9개 클래스 1분 9초. 화면 1,457개 항목의 차이는 0건이다.

## [2026-12-31] docs | 팀 기능 단계 8(T8): 쓰지 않는 함수 삭제, 이전 안내, 릴리스 노트, 계획서 정리
- 시험 3개가 실패하는 것을 확인한 뒤 고쳐 통과했다(I-15, I-17). 관련 시험 103개를 H2에서 돌려 통과했다.
- 릴리스 노트의 본문(I-18)을 쓰고 계획서의 조사 기록(I-13)을 정리했다. 쓰지 않는 함수 9개를 더 찾아 I-78로 올렸다.
- I-78: 쓰지 않는 함수 9개를 지웠다. 저장소 전체를 보는 시험을 먼저 써서 실패를 확인했고, 관련 시험 157개를 H2에서 통과했다. 시험이 2개를 더 찾아 I-79로 올렸다.
- I-79: 남은 2개도 지웠다. 시험의 예외를 없애 실패를 확인한 뒤 지웠다.

## [2026-12-31] fix | 2.1의 첫 코드 리뷰: 13건 가운데 10건을 고쳤다(I-80~I-85, I-88~I-90, I-92)
- 새 시험 9개와 Playwright 장면 3개가 실패하는 것을 확인한 뒤 고쳐 통과했다. H2의 관련 시험과 Cubrid 4개 클래스(6분)를 통과했다.
- 팀으로 들어온 사람을 이슈 공유와 가입 신청 알림에 넣을지(I-86, I-87), 쓰지 않는 `MembershipConditions.member`를 지울지(I-91)를 여쭙는다.
- D-173(I-86, I-87, I-91): 시험 3개와 Playwright 장면 1개가 실패한 뒤 구현해 통과했다. 이슈를 공유할 수 있는 곳은 공개 프로젝트뿐이다(v1.6과 같다).
- yona-cli의 리뷰 13건(I-93~I-105)을 고쳤다. 시험 5개와 실제 명령의 장면 1개가 실패한 뒤 통과했다. 모르는 하위 명령, 항목이 없는 `--json`, 비울 수 없는 옵션의 빈 값은 모든 명령에서 요청을 보내기 전에 거절한다.
- yona-cli의 두 번째 리뷰 14건(I-106~I-119)을 고쳤다. 시험 7개가 실패한 뒤 통과했다. README의 명령 표가 실제 명령과 같은지 시험이 지킨다.
- 2.1 전체의 두 번째 리뷰 14건(I-120~I-133)을 고쳤다. 시험 10개, Playwright 장면 3개, Magpie 확인 1개가 실패한 뒤 통과했다. H2의 관련 시험 262개를 통과했다.
- 위키의 머리말을 규약에 맞췄다(I-134, 44쪽). yona-cli의 세 번째 리뷰 14건(I-135~I-148)을 고쳤다. 시험 12개가 실패한 뒤 통과했다.
- yona-cli의 네 번째 리뷰 12건(I-149~I-160)을 고쳤다. 시험 9개가 실패한 뒤 통과했다.
- 2.1 전체의 세 번째 리뷰 8건(I-161~I-168)을 고쳤다. 시험 4개와 Playwright 장면 1개가 실패한 뒤 통과했다.
- 바로잡음: 이날 `dev.yona.`으로 시작하는 패키지 이름으로 고른 시험은 실행 도구의 결함으로 돌지 않았다(I-79의 OAuth, 두 번의 리뷰에서 고친 뒤의 팀과 알림). 도구를 고치고 그 패키지를 모두 돌려 67개 클래스 556개가 통과했다(H2, 2분 2초).
- yona-cli의 다섯 번째 리뷰 14건(I-169~I-182)을 고쳤다. 시험 10개가 실패한 뒤 통과했다. 서브 조직 단계의 I-26도 함께 끝났다.
- yona-cli의 여섯 번째 리뷰 18건(I-183~I-200)을 고쳤다. 시험 11개가 실패한 뒤 통과했다.
- 2.1 전체의 네 번째 리뷰 10건 가운데 8건을 고쳤다. 시험 6개와 Playwright 장면 2개가 실패한 뒤 통과했다. H2의 관련 시험 1,231개를 통과했다(6분 4초). I-204와 I-205는 결정을 기다린다.
- yona-cli의 일곱 번째 리뷰 12건(I-211~I-222)을 고쳤다. 시험 8개가 실패한 뒤 통과했다.
- yona-cli의 여덟 번째 리뷰 15건(I-223~I-237)을 고쳤다. 시험 9개가 실패한 뒤 통과했다. 판단은 A-777이다.
- yona-cli의 아홉 번째 리뷰 12건(I-238~I-249)을 고쳤다. 시험 8개가 실패한 뒤 통과했다. A-777을 고쳤다.

## [2026-12-31] feat | 본문을 고치며 새로 부른 사람에게 알린다 (D-174, I-204, I-205)

- 선생님이 권장안을 승인했다. 풀 리퀘스트의 본문과, REST로 고친 자기 게시글에서 새로 부른 사람에게만 알린다.
- 시험 4개(새 시험 2개, 알림 종류가 늘어 문구가 없던 기존 시험 2개)와 장면 2개가 실패한 뒤 통과했다. H2에서 관련 시험 756개를 5분 23초에 돌렸다.
- yona-cli의 열 번째 리뷰 11건(I-250~I-260)을 고쳤다. 시험 11개가 실패한 뒤 통과했다. 하위 경로가 다른 두 서버의 토큰을 실제 `git credential fill`로 확인했다. A-777을 고쳤다.
- D-174와 세 번째, 네 번째 리뷰의 수정을 Cubrid에서 확인했다. 관련 시험 351개가 4분 4초에 통과했다.
- yona-cli의 열한 번째 리뷰 10건(I-261~I-270)을 고쳤다. 시험 9개와 새 장면 1개(브라우저로 여는 주소에 화면이 있다. 풀 리퀘스트는 404였다)가 실패한 뒤 통과했다.

## [2026-12-31] fix | Yona의 다섯 번째 코드 리뷰 (I-271~I-276)

- 6건을 고쳤다. 시험 6개와 장면 4개가 실패한 뒤 통과했다. H2에서 관련 시험 1,289개를 4분 25초에 돌렸다.
- 프로젝트를 지울 때는 풀 리퀘스트, 프로젝트, 감사 기록의 순서로 잠근다. 권한을 주는 요청(조직, 프로젝트, 감사 기록)과 리뷰를 요청하는 요청(풀 리퀘스트, 조직, 프로젝트)과 순서가 맞는다.
- 같은 변경을 Cubrid에서도 확인했다. 관련 시험 310개가 3분 7초에 통과했다.
- yona-cli의 열두 번째 리뷰 7건(I-277~I-283)을 고쳤다. 시험 5개가 실패한 뒤 통과했다.

## [2026-12-31] fix | Yona의 여섯 번째와 yona-cli의 열세 번째 코드 리뷰 (I-284~I-299)

- Yona는 8건 가운데 7건을 고쳤다. 시험 3개와 장면 3개가 실패한 뒤 통과했다. README와 이슈 템플릿(I-285)은 결정을 기다린다.
- 위의 다섯 번째 리뷰 항목에서 프로젝트를 지울 때 감사 기록보다 먼저 잠근다고 적은 까닭은 틀렸다. 감사 기록은 커밋 직전에 쓰므로 순서와 관계없다. 맞는 까닭은 풀 리퀘스트, 프로젝트의 순서이다.
- yona-cli의 8건을 고쳤다. 시험 8개가 실패한 뒤 통과했다. Windows의 Git Bash(I-299)는 빌드만 확인했다.
- 구성원 표를 읽는 곳을 세는 구조 시험이 다섯 번째 리뷰의 커밋(7348cf382)부터 실패하고 있었다. 그때 `dev.yona.audit`의 시험을 고르지 않아 몰랐다. 목록을 고쳤고, 앞으로 라운드마다 `dev.yona.audit.*`를 함께 돌린다.
- yona-cli의 열네 번째 리뷰 10건(I-300~I-309)을 고쳤다. 시험 7개가 실패한 뒤 통과했다. README는 문서만 고쳤다.

## [2026-12-31] decision | README와 이슈 템플릿은 그대로 보인다 (D-175, I-285)

- 선생님이 권장안을 승인했다. 동작은 바꾸지 않았으므로 더한 시험 1개와 장면 1개는 지금의 동작을 지키는 것이고 처음부터 통과한다.

## [2026-12-31] fix | Yona의 일곱 번째와 yona-cli의 열다섯, 열여섯 번째 코드 리뷰 (I-310~I-339)

- Yona의 10건 가운데 8건을 고치고 1건(I-312)은 v1.6대로 두었다. I-318은 결정을 기다린다. 시험 5개와 장면 1개가 실패한 뒤 통과했다. 본문을 잠그기 전에 변환하는 것(I-311)과 성능(I-310, I-314)은 화면으로 볼 수 없어 장면이 없다.
- 고치다가 `_@이름_`을 부르지 않는 결함을 넣었고, 멘션 장면이 잡아 되돌렸다. 이 경우의 시험(I-85)은 이미 있었는데 그때 돌린 시험에 들지 않았다.
- H2에서 관련 시험 795개를 4분 8초에, 화면과 REST까지 2,350개를 6분 19초에 돌렸다.
- yona-cli의 열다섯 번째 8건은 시험 7개, 열여섯 번째 12건은 시험 11개가 실패한 뒤 통과했다.
- Cubrid에서 관련 시험 745개를 8분 28초에 돌려 744개가 통과했다. 실패한 하나(I-206의 질의 수)는 Cubrid에서 처음 돌았고 한도 40개에 딱 걸렸다. 한도를 60개로 고친 뒤 통과했다.
- yona-cli의 열일곱 번째 7건(I-340~I-346)과 직접 찾은 1건(I-347)을 고쳤다. 시험 7개가 실패한 뒤 통과했다.
- `e2e/cli-commands.mjs`를 더했다. yona-cli의 시험은 가짜 서버를 쓰므로, 명령 83개를 실제 서버에 돌려 정상 응답을 모두 받아들이는지 본다. 응답을 엄격히 확인하게 한 I-331과 I-343 뒤에도 모두 통과했다.
- yona-cli의 열여덟 번째 6건(I-348~I-353)을 고쳤다. 시험 6개가 실패한 뒤 통과했다.
- I-348의 시험은 처음에 잘못 만들어 고치기 전에도 통과했다. 서버가 먼저 인증을 물으면 토큰이 새지 않는데 그 경우만 보았다. 예전 명령을 따로 불러 새는 조건을 찾아 시험을 고쳤고, 저장소의 사본에 예전 방식을 넣어 실패하는 것을 확인했다.
- yona-cli의 열아홉 번째 10건 가운데 9건(I-354~I-362)을 고쳤다. 주석만 고친 2건을 뺀 7건의 시험 6개가 실패한 뒤 통과했다. I-357과 I-358의 시험은 처음에 훅의 종료 값 때문에 실패해, 사본에서 예전 방식이 의도한 이유로 실패하는 것을 다시 확인했다. I-363은 결정을 기다린다.

## [2026-12-31] cleanup | 쓰지 않는 템플릿 한 줄과 함수를 지웠다 (I-318, I-363)

- 선생님이 승인했다. 새 이슈 화면의 "마일스톤 없음" 줄과 yona-cli의 `ParseOwnerProject`를 지웠다. 그 시험은 실제로 쓰는 `parseRemote`와 `split`을 확인하도록 옮겼다.

## [2026-12-31] fix | Yona의 여덟 번째와 yona-cli의 스무 번째부터 스물네 번째까지 코드 리뷰 (I-364~I-406)

- Yona의 6건(I-364~I-369)을 고쳤다. 고치기 전에 시험과 장면이 실패하는 것을 보았으나, 본문을 잠그기 전에 변환하는 시험 가운데 일괄 변경은 고치기 전에도 통과해 실패를 확인하지 못했다.
- I-366은 처음에 조직, 프로젝트의 순서로 고쳤다. H2의 3,189개(10분 38초)는 통과했으나 Cubrid의 858개(8분 36초) 가운데 이 시험 하나가 실패했다. Cubrid는 조직의 행이 잠겨 있으면 그 조직의 프로젝트를 고치는 것도 기다린다. 그래서 프로젝트, 조직의 순서로 뒤집었다.
- 새 시험은 다른 요청이 프로젝트, 조직의 순서로 잠그는 동안 권한 주기, 리뷰 요청, 포크, 이름 바꾸기를 겹친다. H2에서 권한 주기, 리뷰 요청, 이름 바꾸기가 실패한 뒤 H2와 Cubrid에서 모두 통과했다. 포크는 고치기 전에도 실패하지 않았다. 조직 탈퇴, 계정 삭제, 팀 삭제는 고친 뒤에 더한 것이고 처음부터 통과한다.
- yona-cli의 I-370~I-398을 고쳤다. 새 시험이 실패한 뒤 통과했다.
- yona-cli의 스물네 번째 8건(I-399~I-406)은 같은 곳의 지적이 되풀이되어 구조를 바꿨다(A-782). 줄을 넣고 빼는 방식의 시험 8개는 새 구조의 시험으로 바꿨다. 새 구조의 시험은 고치기 전에 컴파일 오류로 끝나, 하나씩 실패하는 것은 확인하지 못했다. 나머지 네 가지의 시험은 의도한 이유로 실패한 뒤 통과했다. 실제 서버의 명령 83개도 통과했다.

## [2026-12-31] feat | 쓰이는 라벨을 지울 때 쓰이는 수를 보인다 (D-176, I-407)

- 시험 1개와 장면 1개가 실패한 뒤 통과했다. 팀 화면의 장면은 모두 13개이다.

## [2026-12-31] fix | yona-cli의 스물다섯 번째 코드 리뷰 (I-408~I-415)

- 8건 모두 A-782로 새로 만든 git 설정의 코드에 있었다. 전용 파일의 구조는 두고, 저장, 새 설정의 반영, 옛 줄 지우기의 순서로 바꿨다. 시험 5개가 실패한 뒤 통과했다.

## [2026-12-31] fix | yona-cli의 스물여섯 번째 코드 리뷰 (I-416~I-421)

- 선생님이 발생하기 극도로 힘든 상황과 경쟁 상황은 자제하라고 했다(로드맵의 규칙 6). 6건 가운데 I-420과 I-421을 제외하고 4건을 고쳤다. 시험 3개가 실패한 뒤 통과했고, README는 문서만 고쳤다.

## [2026-12-31] test | Yona의 여덟 번째 리뷰를 고친 뒤의 시험

- H2에서 관련 시험 3,205개를 10분 10초에, Cubrid에서 866개를 8분 31초에 돌려 모두 통과했다. 팀 장면 다섯 묶음(17, 14, 7, 7, 13개)도 모두 통과했다.

## [2026-12-31] fix | yona-cli의 스물일곱 번째 코드 리뷰 (I-422~I-429)

- 8건을 고쳤다. 주석과 README만 고친 2건을 뺀 6건의 시험이 실패한 뒤 통과했다. 별칭의 시험은 처음에 없는 옵션을 써서 엉뚱한 이유로 실패했으므로, 고친 시험이 예전 코드의 사본에서 의도한 이유로 실패하는 것을 다시 확인했다.
- 경쟁 상황 때문에 내 이슈를 거듭 읽던 코드와 그 시험 2개를 걷어냈다. 실제 서버의 명령 83개도 통과했다.

## [2026-12-31] fix | yona-cli의 스물여덟 번째 코드 리뷰 (I-430~I-443)

- 14건을 고쳤다. 주석과 문서만 고친 2건을 뺀 12건의 시험이 모두 의도한 이유로 실패한 뒤 통과했다. 복원의 기존 시험에는 `--yes`를 더했다. 실제 서버의 명령 83개도 통과했다. 판단은 A-783이다.

## [2026-12-31] fix | Yona의 아홉 번째 코드 리뷰 (I-444~I-448)

- 11건 가운데 코드의 4건을 고치고 문서와 주석의 7건을 하나로 묶어 고쳤다. 시험 4개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 댓글의 시험은 게시글의 요청 형식을 잘못 써서 고친 뒤에도 한 번 실패했고, 시험을 고쳤다.
- 팀 화면의 장면은 14개이다. 담당자 후보의 주소가 바뀌어 기존 시험 2개의 기대값을 고쳤다.

## [2026-12-31] cleanup | 극도로 드문 상황과 경쟁 상황에 대응하던 코드를 지웠다 (I-449)

- 선생님의 지시이다. Yona에서 본문을 잠그기 전에 변환하던 호출과 `MentionService.prepare`, 겹친 요청을 위한 잠금을 지우고, 그것만 보던 시험(`MentionLockTest`와 `TeamConcurrencyTest`의 5개)을 함께 지웠다. 앞의 항목에서 뒤집은 잠금의 순서(I-366)도 여기에 든다.
- yona-cli에서는 내 이슈를 거듭 읽던 코드와 git 설정의 도중 실패에 대비하던 코드를 지웠다.
- 팀을 바꿀 때 조직을 잠그고 권한을 다시 확인하는 코드는 선생님이 남기기로 했다. 지우면 내보낸 사람의 권한이 남을 수 있다.

## [2026-12-31] fix | yona-cli의 스물아홉 번째 코드 리뷰 (I-450~I-461)

- 20건 가운데 14건을 고치고, 드문 상황만을 위한 코드라는 6건은 그 코드와 시험을 지웠다. 새 시험 10개가 의도한 이유로 실패한 뒤 통과했다. 실제 서버의 명령 83개도 통과했다.

## [2026-12-31] fix | yona-cli의 서른 번째 코드 리뷰 (I-462~I-470)

- 9건을 고쳤다. 시험 9개가 의도한 이유로 실패한 뒤 통과했다. 실제 서버의 명령에 충돌이 있는 풀 리퀘스트를 더해 88개가 통과했다.

## [2026-12-31] test | 드문 상황의 코드를 지운 뒤의 시험 (I-449)

- H2에서 도메인과 화면과 REST의 시험 5,542개를 20분 38초에, Cubrid에서 820개를 13분 7초에 돌려 모두 통과했다.

## [2026-12-31] fix | Yona의 열 번째와 yona-cli의 서른한 번째 코드 리뷰 (I-471~I-489)

- 두 리뷰 모두 사소한 지적뿐이다. Yona의 9건을 고쳤다. 문구의 시험 2개가 실패한 뒤 통과했고, 나머지는 문서와 주석과 쓰지 않게 된 값이다. yona-cli의 10건 가운데 9건을 고쳤고 시험 8개가 실패한 뒤 통과했다. I-489는 결정을 기다린다.
- 실제 서버의 명령 88개와 팀 화면의 장면 14개가 통과했다.

## [2026-12-31] fix | Yona의 열한 번째와 yona-cli의 서른두 번째 코드 리뷰 (I-490~I-506)

- Yona의 7건을 고쳤다. 시험 3개와 장면 1개가 실패한 뒤 통과했고 4건은 문서이다. 장면의 탈퇴 단추는 옛 서버에서도 기대한 대로였고, 실패한 것은 보내는 프로젝트뿐이다. 탈퇴 단추는 시험으로 확인했다. 팀 화면의 장면은 15개이다.
- yona-cli의 14건을 고쳤다. 시험 10개가 실패한 뒤 통과했다. 실제 서버의 명령 88개도 통과했다.

## [2026-12-31] fix | Yona의 열두 번째와 yona-cli의 서른세 번째 코드 리뷰 (I-507~I-521)

- Yona의 8건 가운데 코드의 3건은 시험 3개가 실패한 뒤 통과했다. 담당자 후보를 찾는 질의가 433개에서 20개 미만이 되었다. 장면 1개가 옛 서버에서 실패하고 새 서버에서 통과했다. 팀 화면의 장면은 16개이다. 나머지는 문서와 주석이다.
- yona-cli의 10건을 고쳤다. 시험 7개가 실패한 뒤 통과했고 1건은 주석이다. 실제 서버의 명령 88개도 통과했다.

## [2026-12-31] fix | yona-cli의 서른네 번째 코드 리뷰 (I-522~I-527)

- 8건을 고쳤다. 새 시험 4개가 의도한 이유로 실패한 뒤 통과했다. `auth status`의 3건은 하나씩 고치지 않고, 다른 명령이 서버와 토큰을 고르는 함수를 그대로 쓰게 했다. git 2.46보다 낮은 컴퓨터에서 건너뛰는 것은 실제로 확인하지 못했다. 실제 서버의 명령 88개도 통과했다.

## [2026-12-31] fix | yona-cli의 서른다섯 번째와 Yona의 열세 번째 코드 리뷰 (I-528~I-540)

- yona-cli의 8건을 고쳤다. 시험 8개가 의도한 이유로 실패한 뒤 통과했다. LFS는 git에 주소가 전해지는 것까지만 확인했다.
- Yona의 7건을 고쳤다. 시험 2개와 장면 1개가 실패한 뒤 통과했다. 장면의 "할당된 이슈"는 그 팀에 쓰기 권한도 있어 옛 서버에서도 보였으므로, 읽기 팀의 경우는 시험으로만 확인했다. 기존 검색 시험의 조직원은 조직 관리자로 바꿨다. 팀 화면의 장면은 17개이다. 판단은 A-784이다.

## [2026-12-31] fix | Yona의 열네 번째와 yona-cli의 서른여섯 번째 코드 리뷰 (I-541~I-551)

- Yona의 12건 가운데 9건(I-544~I-548)을 고쳤다. 시험 3개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 18개이다. I-541~I-543은 결정을 기다린다.
- yona-cli의 6건을 고쳤다. 시험 3개가 실패한 뒤 통과했다. 실제 서버의 명령은 대괄호와 한글이 든 검색을 더해 89개가 통과했다.

## [2026-12-31] fix | yona-cli의 서른일곱 번째 코드 리뷰 (I-552~I-556)

- 6건을 고쳤다. 시험 5개가 의도한 이유로 실패한 뒤 통과했다. 실제 서버의 명령은 공개 프로젝트의 밖의 담당자를 더해 93개가 통과했다. 시험의 토큰은 기본 로그인과 같은 범위로 맞췄다.

## [2026-12-31] decision | 읽기 팀은 코드를 보기만 하고(D-178), 쓰지 않는 코드를 지웠다 (D-179, I-489, I-541~I-543)

- 선생님이 세 가지 권장안을 승인했다. 시험 2개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 장면은 처음에 브라우저가 죽어 섞인 결과가 나왔다. 시험용 jar가 `/tmp`의 사용자 한도를 채운 탓이라 옛 jar를 지우고 다시 돌렸다.
- H2에서 도메인, 접근, 화면, REST, SSH, 마크다운의 시험 5,913개를 22분 35초에, Cubrid에서 740개를 7분 40초에 돌려 모두 통과했다. 팀 장면 네 묶음(접근 17, 리뷰 7, REST 7, 멘션 14개)도 통과했다.

## [2026-12-31] fix | yona-cli의 서른여덟 번째 코드 리뷰 (I-557~I-563)

- 8건을 고쳤다. yona-cli의 시험 6개가 의도한 이유로 실패한 뒤 통과했다. 로그인 ID의 대소문자는 서버의 REST와 구성원을 추가하는 서비스에서 한꺼번에 고쳤다. 서버의 시험 1개가 실패한 뒤 통과했고, 실제 서버의 명령은 옛 서버에서 3개가 실패하고 새 서버에서 93개가 모두 통과했다.

## [2027-01-01] fix | Yona의 열다섯 번째와 yona-cli의 서른아홉 번째 코드 리뷰 (I-564~I-569)

- Yona의 4건을 고쳤다. 시험 2개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 19개이다. 나머지는 위키이다.
- yona-cli의 5건을 고쳤다. 시험 4개가 실패한 뒤 통과했다. 다른 사용자가 소유한 파일에 저장하는 것은 이 컴퓨터에서 시험하지 못했다. 실제 서버의 명령 93개가 통과했다.

## [2027-01-01] fix | Yona의 열여섯 번째와 yona-cli의 마흔 번째 코드 리뷰 (I-570~I-583)

- Yona의 9건을 고쳤다. 시험 6개와 장면 2개가 의도한 이유로 실패한 뒤 통과했다. REST로 기본 브랜치를 바꾸는 시험은 고친 뒤에 더했고, 실패는 옛 서버에서 돌린 장면으로 확인했다. 팀 화면의 장면은 21개이다.
- 관련 시험이 H2에서 5분 33초와 45초, Cubrid에서 3분 6초에 모두 통과했다.
- yona-cli의 7건을 고쳤다. 시험 6개는 고치기 전의 소스를 따로 복사한 곳에서 실패를 확인했다. 실제 서버의 명령 93개가 통과했다.

## [2027-01-01] fix | Yona의 열일곱 번째와 yona-cli의 마흔한 번째부터 마흔네 번째까지 코드 리뷰 (I-584~I-601)

- Yona의 8건 가운데 7건을 고치고 1건은 그대로 두기로 했다(A-785). 시험 4개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 22개이다. 글을 쓴 사람이면 볼 수 없어도 멘션의 후보로 나온다고 적은 기존 시험은 새 규칙에 맞춰 고쳤다.
- H2에서 시험 5,925개를 22분 42초에, Cubrid에서 752개를 8분 3초에 돌려 모두 통과했다.
- yona-cli의 14건을 고쳤다. 새 시험은 모두 실패한 뒤 통과했다. 다만 그룹을 되살리지 못한 것을 알리는 시험은 함수의 모양이 바뀌어 고친 뒤에 썼다. 실제 서버의 명령 93개는 마흔한 번째 리뷰를 고친 뒤에 통과했다.

## [2027-01-01] fix | Yona의 열여덟 번째와 yona-cli의 마흔다섯 번째 코드 리뷰 (I-602~I-609)

- Yona의 5건을 고쳤다. 시험 4개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 23개이다. 사람이 없는 팀이 멘션에 나온다고 적은 기존 시험은 팀에 사람을 넣어 고쳤다.
- 관련 시험 1,038개를 H2에서 3분 31초에 돌려 위의 한 개만 실패했고 고친 뒤 통과했다. Cubrid의 관련 시험은 3분 4초에 통과했다.
- yona-cli의 3건을 고쳤다. 시험 3개가 실패한 뒤 통과했고 실제 서버의 명령 93개가 통과했다.

## [2027-01-01] fix | Yona의 열아홉 번째와 yona-cli의 마흔여섯 번째 코드 리뷰 (I-610~I-617)

- Yona의 7건을 고쳤다. 시험 3개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 24개이다. 관련 시험은 H2에서 돌렸고, 데이터베이스 질의는 바꾸지 않아 Cubrid는 돌리지 않았다.
- yona-cli의 3건을 고쳤다. 첫 번째는 마흔다섯 번째 리뷰를 고치며 만든 결함이고, 그때 쓴 시험도 틀린 기대를 적고 있어 함께 고쳤다. 시험 3개가 실패한 뒤 통과했다.

## [2027-01-01] fix | Yona의 스무 번째와 yona-cli의 마흔일곱, 마흔여덟 번째 코드 리뷰 (I-618~I-631)

- 읽기만 할 수 있는 저장소의 브랜치를 지울 수 있던 결함(I-618)은 2.0.0-rc3에도 있어, 선생님의 결정으로 `next`에 먼저 고쳤다(`74b603627`). 시험 2개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 25개이다.
- 쓰지 않는 함수 두 개는 선생님의 승인을 받아 시험과 함께 지웠다. 관련 시험은 H2에서 4분 54초에 돌려 쓰지 않는 import 하나만 걸렸고 고친 뒤 통과했다. 질의는 바꾸지 않아 Cubrid는 돌리지 않았다.

## [2027-01-01] fix | Yona의 스물한 번째와 yona-cli의 마흔아홉 번째부터 쉰한 번째까지 코드 리뷰 (I-632~I-641)

- Yona의 4건을 고쳤다. 시험 2개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 26개이다. 장면은 처음에 사이트 관리자로 확인해 틀린 결과가 나왔고, 조직 관리자로 바꾸었다.
- 받는 쪽의 관리자가 보내는 브랜치를 바꾸던 기존 시험 8개는 그 사람을 포크의 구성원으로도 넣어 새 규칙에 맞췄다. 관련 시험 1,164개를 H2에서 7분 50초에 돌려 이 8개만 실패했고 고친 뒤 통과했다.
- yona-cli의 15건을 고쳤다. 쉰한 번째의 시험은 고치기 전의 소스를 따로 복사한 곳에서 실패를 확인했다.

## [2027-01-01] fix | Yona의 스물두 번째와 yona-cli의 쉰두, 쉰세 번째 코드 리뷰 (I-642~I-648)

- Yona의 2건을 고쳤다. 시험 1개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 27개이다.
- 보내는 브랜치를 바꾸는 결함(I-633)을 `next`에도 고쳤다(`289399911`). `e2e/branch-guard.mjs`의 네 번째 확인이 고치기 전의 서버에서 실패하고 고친 서버에서 통과했다.
- yona-cli의 9건을 고쳤다. 새 시험이 모두 실패한 뒤 통과했고, 실제 서버의 명령 93개는 쉰두 번째까지 고친 것으로 통과했다.

## [2027-01-01] fix | Yona의 스물세 번째와 yona-cli의 쉰네 번째 코드 리뷰 (I-649~I-656)

- Yona의 11건을 고쳤다. 제품은 4건이고 나머지는 위키와 주석이다. 시험 2개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 28개이다. H2의 관련 시험은 1분 43초에 통과했다.
- yona-cli의 5건을 고쳤다. 시험 5개가 실패한 뒤 통과했다.

## [2027-01-01] fix | Yona의 스물네 번째와 yona-cli의 쉰다섯 번째 코드 리뷰 (I-657~I-663)

- Yona의 6건을 고쳤다. 시험 3개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 29개이다. H2의 관련 시험은 4분 59초에 통과했다. 여러 팀의 권한이 섞이는 결함(I-584, I-602, I-632)이 되풀이되어, 코드에서 나온 리소스의 관리 권한은 `isProjectResourceAllowed`에서 한꺼번에 막았다.
- yona-cli의 4건 가운데 3건을 고쳤다. 나머지는 쓰지 않는 코드의 삭제라 선생님의 승인을 기다린다.

## [2027-01-01] fix | Yona의 스물다섯 번째와 yona-cli의 쉰여섯 번째 코드 리뷰 (I-664~I-669)

- Yona의 4건 가운데 3건을 고치고 1건은 v1.6과 같아 그대로 두었다(A-787). 시험 1개와 장면 1개(25번째, 새 규칙으로 바꾸었다)가 의도한 이유로 실패한 뒤 통과했다. 구성원이 아닌 저장소에서 보내던 기존 시험 2개는 보낼 수 있는 저장소로 바꾸었다. H2의 관련 시험 571개는 2분 43초가 걸렸다.
- yona-cli의 6건을 고쳤다. 시험 4개가 실패한 뒤 통과했다. 본문이 없는 답의 빈 줄은 단말기에서만 나와 시험을 쓰지 못했다.

## [2027-01-01] fix | Yona의 스물여섯 번째와 yona-cli의 쉰일곱 번째 코드 리뷰 (I-670~I-676)

- Yona의 4건 가운데 3건을 고쳤다. 시험 2개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 30개이다. 나머지 한 건(I-670)은 선생님의 결정을 기다린다.
- yona-cli의 4건을 고쳤다. 시험 2개가 실패한 뒤 통과했고, 파일 하나만 연결한 컨테이너(alpine)에서 실제로 저장되는 것을 확인했다.

## [2027-01-01] fix | yona-cli의 쉰여덟 번째 코드 리뷰 (I-677)

- 2건을 고쳤다. 시험 2개가 실패한 뒤 통과했다.

## [2027-01-01] fix | Yona의 스물일곱 번째와 yona-cli의 쉰아홉 번째 코드 리뷰 (I-678~I-684)

- Yona의 7건을 고쳤다. 가장 큰 것은 I-664를 고치며 남의 포크에서 온 풀 리퀘스트의 수정 화면을 막은 것이다. 서버의 시험만 보고 그 주소를 함께 쓰는 수정 화면을 확인하지 않았다. 시험 3개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 31개이다. H2의 관련 시험 690개는 2분 50초가 걸렸고, 주소를 적은 기존 시험 하나를 고쳤다.
- yona-cli의 6건을 고쳤다. 시험 4개가 실패한 뒤 통과했다.

## [2027-01-01] fix | yona-cli의 예순 번째 코드 리뷰 (I-685)

- 1건을 고쳤다. 시험 1개가 실패한 뒤 통과했다.

## [2027-01-01] fix | Yona의 스물여덟 번째와 yona-cli의 예순한 번째 코드 리뷰 (I-686~I-691)

- Yona의 3건을 고쳤다. 시험 2개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 관련 시험은 H2에서 1분 8초, Cubrid에서 3분 20초에 통과했다.
- yona-cli의 6건 가운데 5건을 고쳤다. 시험 4개가 실패한 뒤 통과했다. 하나는 처음에 우연히 통과해 다시 썼다. 나머지는 쓰지 않는 시험 도우미의 삭제라 선생님의 승인을 기다린다.

## [2027-01-01] docs | Yona의 스물아홉 번째와 yona-cli의 예순두 번째 코드 리뷰 (I-692~I-694)

- Yona의 6건은 제품의 동작이 아니라 위키, 주석, 시험이다. 시험은 이름을 고치고, 수정 권한은 있지만 코드를 볼 수 없는 조직 구성원을 더해 옛 규칙이면 실패하게 했다.
- yona-cli의 5건을 고쳤다. 시험 5개가 실패한 뒤 통과했다. 하위 모듈의 시험은 고치기 전의 소스를 따로 복사한 곳에서 실패를 확인했다.

## [2027-01-01] fix | Yona의 서른 번째와 yona-cli의 예순세 번째 코드 리뷰 (I-695~I-700)

- Yona의 12건은 모두 사소한 것이다. 제품은 2건이고 시험 2개와 장면 1개가 의도한 이유로 실패한 뒤 통과했다. 팀 화면의 장면은 32개이다. 나머지는 시험 하나와 위키, 주석이다.
- yona-cli의 4건을 고쳤다. 시험 4개가 실패한 뒤 통과했다. 토큰이 댓글로 올라가는 시험은 처음에 로그인하지 않은 채라 우연히 막혀, 저장된 로그인을 더해 다시 썼다.

## [2027-01-01] fix | yona-cli의 예순네 번째 코드 리뷰 (I-701)

- 3건과 같은 유형의 `--field`를 고쳤다. 시험 1개의 여덟 경우가 모두 실패한 뒤 통과했다.

## [2027-01-01] fix | yona-cli의 예순다섯 번째와 Yona의 서른한 번째 코드 리뷰 (I-702~I-704)

- yona-cli의 4건을 고쳤다. 시험 2개가 실패한 뒤 통과했다. 토큰이 새는 형태가 세 번 이어져, 오류를 내보내는 한곳에서 가리게 했다.
- Yona의 4건은 모두 사소한 것이다. 제품은 수정 화면 1건이고 시험 1개와 장면 1개가 실패한 뒤 통과했다. 나머지는 위키와 주석이다. 팀 화면의 장면은 33개이다.

## [2027-01-01] fix | Yona의 서른두 번째와 yona-cli의 예순여섯 번째 코드 리뷰 (I-705~I-709)

- Yona의 5건을 고쳤다. 중요한 것은 팀을 부른 글이 다른 프로젝트의 링크로 보이는 것 하나이다. 시험 2개(H2와 Cubrid), 멘션 장면 1개, 새 `e2e/branch-names.mjs`의 확인 2개가 실패한 뒤 통과했다. 멘션의 장면은 15개이다.
- yona-cli의 3건을 고쳤다. 시험 3개가 실패한 뒤 통과했다.

## [2027-01-01] fix | Yona의 서른세 번째와 yona-cli의 예순일곱 번째 코드 리뷰 (I-705, I-710~I-714)

- Yona의 5건을 고쳤다. 중요한 것은 README 글의 표시가 풀리는 것과 볼 수 없는 팀이 다른 프로젝트의 링크가 되는 것이다. 시험 5개와 장면 3개가 실패한 뒤 통과했다. 접근의 장면은 19개, 멘션의 장면은 16개이다.
- yona-cli의 2건을 고쳤다. 시험 2개가 실패한 뒤 통과했다.

## [2027-01-01] fix | Yona의 서른네 번째와 yona-cli의 예순여덟 번째 코드 리뷰 (I-715~I-718)

- Yona의 5건을 고쳤다. 중요한 것은 자기 팀을 부른 사람이 자기 댓글의 알림을 받는 것 하나이다. 시험 2개와 장면 2개가 실패한 뒤 통과했다.
- yona-cli의 3건을 고쳤다. 시험 2개가 실패한 뒤 통과했다.

## [2027-01-01] fix | Yona의 서른다섯 번째와 yona-cli의 예순아홉 번째 코드 리뷰 (I-719~I-721)

- Yona의 2건을 고쳤다. 시험 3개와 README 장면이 실패한 뒤 통과했다. 코드 메뉴를 끈 홈은 v1.6과 같아 그대로 둔다(A-791).
- yona-cli의 3건을 고쳤다. 시험 1개가 실패한 뒤 통과했다.

## [2027-01-01] fix | yona-cli의 입력 오류가 값을 되풀이하지 않는다 (I-722)

- 선생님 지적: 되풀이해 나오는 문제는 근본 원인을 고쳐야 한다. 오류가 입력을 되풀이하는 것이 원인이었고, 그 자리를 15곳에서 34곳으로 늘린 뒤 가리는 코드만 덧댔다. 되풀이를 없애고 가리던 코드를 지웠다. `echo_test.go`가 다시 생기지 않게 지킨다.

## [2027-01-01] refactor | 덧댄 코드를 지운다 (I-723~I-725)

- 선생님 지시: 근본 원인을 고쳤으면 덧댄 코드는 지운다. 그 코드가 다시 지적을 만든다. 팀 이름이 수십 자인 경우는 다루지 않는다.
- README 글의 본문은 `ReadmePosts`로만 읽고 `ReadmeBodyTest`가 지킨다. 표시를 풀 때 보이던 내용을 저장한다.
- 짧은 브랜치 이름을 견디던 비교 네 곳과 그 시험 2개, 장면 1개를 지웠다. 팀 화면의 장면은 32개이다.

## [2027-01-01] refactor | README 글의 본문을 한곳에 둔다 (I-726~I-730)

- 본문이 두 곳에 있는 것이 README 지적 일곱 건의 원인이었다. 저장소가 바뀌는 네 곳에서 맞추고 읽는 곳 여덟 군데의 처리를 지웠다. 병합과 기본 브랜치의 장면이 고치기 전 서버에서 실패한 뒤 통과했다. 접근의 장면은 20개이다.
- 일어나지 않는 경우를 위한 코드와 그 시험 2개를 지웠다.

## [2027-01-01] refactor | yona-cli의 쓰지 않는 코드를 지운다 (I-731, I-732)

- 코드와 시험 614줄을 지우고 58줄을 더했다. 시험은 모두 통과했다.

## [2027-01-01] fix | 서버를 다시 시작할 때의 README 처리를 고친다 (I-733~I-735)

- 시작할 때의 처리를 검증하는 시험은 트랜잭션 없이 돌아야 한다. 먼저의 시험은 트랜잭션 안에서 돌아 결함을 놓쳤다. 새 시험과 실제 서버의 재시작이 모두 실패한 뒤 통과했다.

## [2027-01-01] fix | README의 인코딩과 남은 확인을 고친다 (I-736~I-738)

- README를 읽는 함수가 둘이고 하나만 인코딩을 알아보는 것이 원인이었다. 시험 1개와 장면 1개가 실패한 뒤 통과했다.
- yona-cli는 시험 1개가 실패한 뒤 통과했다.

## [2027-01-01] refactor | 저장된 값을 바로잡는 목록을 하나로 합친다 (I-739~I-742)

- 서버를 시작할 때와 자료를 가져온 뒤가 같은 `StoredDataRepair`를 쓴다. 시험 2개가 실패한 뒤 통과했다.
- yona-cli는 시험 1개가 실패한 뒤 통과했다.

## [2027-01-01] fix | 저장소에서 README를 읽지 못하면 본문을 지우지 않는다 (I-743~I-745)

- Yona의 시험 2개와 yona-cli의 시험 1개가 실패한 뒤 통과했다.

## [2027-01-01] fix | 커밋의 링크와 README를 고르는 순서를 고친다 (I-746~I-748)

- 시험 3개와 장면 1개가 실패한 뒤 통과했다.

## [2027-01-01] fix | 본문이 바뀌었는지를 한곳에서 견준다 (I-749~I-751)

- 시험 1개가 실패한 뒤 통과했다. 게시글 한 곳에 덧댄 줄바꿈 처리를 지우고 여덟 곳이 같은 함수를 쓴다.
- yona-cli의 리뷰에서 사용자가 겪는 문제가 처음으로 없었다.

## [2027-01-01] fix | 알림의 줄바꿈과 README의 BOM을 고친다 (I-752, I-753)

- 시험 2개가 실패한 뒤 통과했다. yona-cli의 일흔여덟 번째 코드 리뷰는 지적이 없었다.

## [2027-01-01] decision | 리뷰를 마치고 남은 여섯 가지를 정한다 (D-180)

- Yona의 마흔다섯 번째와 yona-cli의 일흔여덟 번째 코드 리뷰는 지적이 없었다. 선생님이 남은 여섯 가지를 권장안대로 승인하셨다.
- `next`의 두 커밋을 GitHub에 푸시했다. CI 실행은 53081582205이다.
- 포크의 안내는 시험 1개와 장면 1개가 실패한 뒤 통과했다.

## [2027-01-01] verify | T8의 마지막 시험

- H2 전체 7,164개를 28분 57초에 돌렸다. 1개(러시아어와 우즈베크어의 이슈 용어)가 실패해 고쳤고, 그 시험과 감사 시험만 다시 돌려 통과했다. 29개는 건너뛰었다.
- Cubrid는 DB 관련 시험이 17분 46초에 모두 통과했다.
- 마지막 빌드로 팀의 장면 93개(접근 21, 멘션 17, 리뷰 7, API 7, 화면 34, 읽기 7), 재시작 확인 5개, yona-cli 명령 93개, Magpie 확인 69개가 모두 통과했다.
- `next`(289399911)의 CI 53081582205가 5개 DB를 포함해 모두 성공했다.
