import java.util.zip.ZipFile

buildscript {
	repositories { mavenCentral() }
	// svnkit-dav의 클래스 세 곳을 빌드 때 고치는 데 쓴다(아래 patchedDavClasses)
	dependencies { classpath("org.ow2.asm:asm:9.7") }
}

plugins {
	kotlin("jvm") version "2.4.10"
	kotlin("plugin.spring") version "2.4.10"
	kotlin("plugin.jpa") version "2.4.10"
	id("org.springframework.boot") version "4.1.4"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "dev.yona"

/**
 * 릴리스 버전을 정한다: `-PreleaseVersion=2.0.0`으로 지정한 값, 없으면 현재 커밋에 붙은 `v` 태그(`v2.0.0`)이다. 둘 다 없으면 `null`이다.
 * 서버는 jar에 기록된 이 버전을 저장소의 태그와 비교해 새 버전을 알리므로, 릴리스 jar가 개발 버전으로 남으면 자기 자신을 새 버전으로 알린다.
 */
fun releaseVersion(): String? {
	providers.gradleProperty("releaseVersion").orNull?.trim()?.removePrefix("v")?.takeIf { it.isNotEmpty() }?.let { return it }
	// git이 없거나 저장소가 아닌 곳(소스 압축 파일)에서도 빌드할 수 있어야 한다.
	return runCatching {
		val git = providers.exec {
			commandLine("git", "-C", projectDir.path, "describe", "--tags", "--exact-match", "--match", "v[0-9]*", "HEAD")
			isIgnoreExitValue = true
		}
		git.standardOutput.asText.get().trim().removePrefix("v").takeIf { git.result.get().exitValue == 0 && it.isNotEmpty() }
	}.getOrNull()
}

version = releaseVersion() ?: "2.0.0-SNAPSHOT"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}

repositories {
	mavenCentral()
	// Subversion(A-617): Jakarta 서블릿용 SVNKit은 SCM-Manager의 공개 저장소에만 있다. 다른 그룹이 섞여 오지 않도록 이 그룹으로만 한정한다.
	maven {
		url = uri("https://packages.scm-manager.org/repository/public/")
		content { includeGroup("sonia.svnkit") }
	}
	// 엔터프라이즈 SSO(X-16, D-80 2번): SAML 2를 처리하는 OpenSAML은 Maven Central에 없고 Shibboleth 프로젝트의 저장소에만 있다.
	// 다른 의존성이 이 저장소에서 섞여 오지 않도록 OpenSAML과 Shibboleth 그룹으로만 한정한다.
	maven {
		url = uri("https://build.shibboleth.net/maven/releases/")
		content {
			includeGroupByRegex("org\\.opensaml(\\..*)?")
			includeGroupByRegex("net\\.shibboleth(\\..*)?")
		}
	}
}

// ---------------------------------------------------------------------------------------------
// Subversion WebDAV(D-26, A-617): SVNKit의 DAV 서블릿(`DAVServlet`)은 v1.6과 같이 SCM-Manager가 포장한 `sonia.svnkit:svnkit-dav`를 쓰고, Jakarta
// 서블릿용 빌드(`-jakarta`)라서 변환 층이 필요 없다. 아래 패치한 클래스 세 개만 바꿔 넣은 jar를 클래스패스에 올린다.
// ---------------------------------------------------------------------------------------------

// 패치할 원본 jar이다. 이행 의존성(SVNKit 코어 등)은 아래 implementation으로 따로 받으므로 이 jar만 받는다
val svnDavOriginal = configurations.create("svnDavOriginal")

/**
 * 한글이나 공백이 든 프로젝트 이름의 저장소에서 커밋이 늘 실패하는 svnkit-dav 1.10(SCM-Manager 포장판 1.10.10 포함)의 불일치를 고친다(A-148).
 * 요청 본문이나 `Destination` 헤더의 주소를 `java.net.URI.getPath()`로 디코딩한 뒤, 퍼센트 인코딩한 저장소 컨텍스트
 * (`DAVResourceURI.getContext()`, `DAVRepositoryManager.getResourceContext()`)와 비교하는 곳이 세 군데 있다.
 * ASCII 이름에서는 같지만 `한글 프로젝트`는 `%ED%95%9C...`와 `한글 프로젝트`가 달라 `Unusable URI`나 `wrong context`로 거부된다.
 * 컨텍스트도 디코딩해서 비교하도록 호출 한 줄(`SVNEncodingUtil.uriDecode`)을 끼워 넣는다. 응답 주소를 만드는 곳은 인코딩한 컨텍스트가 맞으므로 건드리지 않는다.
 */
val davContextPatches = listOf(
	// 클래스, 고칠 메서드, 결과를 디코딩할 호출의 소유 클래스 끝, 호출 이름
	listOf("org/tmatesoft/svn/core/internal/server/dav/DAVPathUtil", "simpleParseURI", "/DAVResourceURI", "getContext"),
	listOf("org/tmatesoft/svn/core/internal/server/dav/handlers/DAVMergeHandler", "execute", "/DAVRepositoryManager", "getResourceContext"),
	listOf("org/tmatesoft/svn/core/internal/server/dav/handlers/DAVCopyMoveHandler", "execute", "/DAVRepositoryManager", "getResourceContext")
)

val patchedDavClasses = tasks.register("patchedDavClasses") {
	val outputDir = layout.buildDirectory.dir("svn-dav/patched")
	inputs.files(svnDavOriginal)
	outputs.dir(outputDir)
	doLast {
		ZipFile(svnDavOriginal.singleFile).use { zip ->
			for ((className, methodName, ownerSuffix, callName) in davContextPatches) {
				val reader = org.objectweb.asm.ClassReader(zip.getInputStream(zip.getEntry("$className.class")).readBytes())
				val writer = org.objectweb.asm.ClassWriter(reader, 0)
				var patched = 0
				reader.accept(object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9, writer) {
					override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): org.objectweb.asm.MethodVisitor {
						val visitor = super.visitMethod(access, name, descriptor, signature, exceptions)
						if (name != methodName) return visitor
						return object : org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9, visitor) {
							override fun visitMethodInsn(opcode: Int, owner: String, mname: String, mdesc: String, isInterface: Boolean) {
								super.visitMethodInsn(opcode, owner, mname, mdesc, isInterface)
								if (owner.endsWith(ownerSuffix) && mname == callName) {
									patched++
									super.visitMethodInsn(
										org.objectweb.asm.Opcodes.INVOKESTATIC, "org/tmatesoft/svn/core/internal/util/SVNEncodingUtil",
										"uriDecode", "(Ljava/lang/String;)Ljava/lang/String;", false
									)
								}
							}
						}
					}
				}, 0)
				check(patched == 1) { "$className.$methodName 에서 $callName 호출을 하나 찾아야 한다(찾은 수: $patched). svnkit-dav 버전이 바뀌었는지 확인한다." }
				outputDir.get().file("$className.class").asFile.also { it.parentFile.mkdirs() }.writeBytes(writer.toByteArray())
			}
		}
	}
}

val svnDavClasses = tasks.register<Jar>("svnDavClasses") {
	description = "svnkit-dav jar에서 컨텍스트 비교를 고친 클래스 세 개를 바꿔 넣은 jar를 만든다."
	archiveFileName = "svnkit-dav-classes.jar"
	destinationDirectory = layout.buildDirectory.dir("svn-dav")
	dependsOn(patchedDavClasses)
	from(layout.buildDirectory.dir("svn-dav/patched"))
	from(zipTree(svnDavOriginal.elements.map { it.single().asFile })) {
		davContextPatches.forEach { exclude("${it[0]}.class") }
		includeEmptyDirs = false
	}
}

// 보안 점검(A-620, A-621)에서 알려진 취약점이 나온 라이브러리를 고쳐진 버전으로 올린다. 스프링 부트가 관리하는 버전은 속성을 재정의한다.
// Tomcat(인증과 HTTP/2 우회 등 치명 4건), Jackson 2와 3(이차 시간 파싱과 정규식 지연 DoS 7건), MariaDB 커넥터(4건).
// OpenTelemetry(`tracestate` 파싱 CPU 소모, 보통)는 스프링 부트가 정한 1.62.0에 고정한다. API만 올리면 1.62 기준의 계측 모듈과 어긋나(`ConfigUtil` 없음) 시험이 깨진다.
// 후속 작업: 계열 전체(API와 SDK 1.67.0, `api-incubator` 1.67.0-alpha, 계측 모듈 2.33.1)를 함께 올리면 된다(`architecture/security-review-2026-11.md`).
extra["tomcat.version"] = "11.0.25"
extra["jackson-bom.version"] = "3.1.7"
extra["jackson-2-bom.version"] = "2.21.7"
extra["mariadb.version"] = "3.5.11"

// `lz4-java`(SVNKit의 svndiff2 압축이 쓴다)는 원 프로젝트가 더 이상 고쳐지지 않아 취약점 7건(CVE-2025-12183, CVE-2025-66566 등)이 열려 있다. 같은 패키지(`net.jpountz.lz4`)를 쓰는
// 유지되는 포크(`at.yawk.lz4:lz4-java`)로 바꾼다. 클라이언트가 보낸 압축 데이터를 풀기 때문에 SSH와 DAV의 커밋 경로에 닿는다(A-620).
configurations.all {
	resolutionStrategy.dependencySubstitution {
		substitute(module("org.lz4:lz4-java")).using(module("at.yawk.lz4:lz4-java:1.14.1")).because("원 프로젝트의 취약점 7건, 유지되는 포크에서 고쳐졌다")
		// 엑셀 내보내기 라이브러리(jxl)가 끌고 오는 log4j 1.2.14(치명 6건, 1.x는 수명이 끝났다)를 같은 API의 보안 수정 포크로 바꾼다
		substitute(module("log4j:log4j")).using(module("ch.qos.reload4j:reload4j:1.2.26")).because("log4j 1.x의 치명 취약점 6건, 드롭인 포크에서 고쳐졌다")
	}
}

// v1.6의 H2 파일(H2 1.3)을 읽는 변환기(tools/h2-export) 시험이 쓰는 옛 H2 jar이다. 시험 클래스패스의 H2 2.x와 충돌하므로 하위 프로세스에서만 쓴다.
val h2Legacy = configurations.create("h2Legacy")

// Spring AI의 버전은 Spring Boot BOM이 관리하지 않으므로 그 BOM을 명시적으로 import한다(X-6, D-72).
dependencyManagement {
	imports {
		mavenBom("org.springframework.ai:spring-ai-bom:2.0.1")
	}
	// Apache MINA SSHD(X-3 내장 SSH 서버, X-7 hg4j)의 두 모듈은 같은 버전이어야 한다. Spring의 버전 관리가 sshd-core만 고정해, hg4j가 직접 요구하는
	// sshd-common이 따로 올라가 둘이 어긋났다. hg4j가 시험한 2.20.1로 맞춘다.
	dependencies {
		dependency("org.apache.sshd:sshd-core:2.20.1")
		dependency("org.apache.sshd:sshd-common:2.20.1")
	}
}

// Mockito의 인라인 목 제작기는 ByteBuddy 에이전트가 필요하다. JDK 21부터 실행 중에 에이전트를 불러오면 경고가 나고(JEP 451) 앞으로 기본으로 막히므로,
// 시험 JVM을 시작할 때 `-javaagent`로 미리 싣는다(Mockito 공식 안내).
val mockitoAgent = configurations.create("mockitoAgent")

dependencies {
	// OpenSAML이 끌고 오는 Guava 33.0.0의 알려진 취약점(역직렬화 DoS)을 고친 버전으로 올린다
	constraints {
		implementation("com.google.guava:guava:33.7.2-jre") { because("CVE-2026-102554") }
	}
	// Guava 33.0.0은 `checker-qual`을 끌고 왔지만 33.7.2는 `jspecify`로 바꿔 끌고 오지 않는다. Hibernate가 추론하는 타입에 붙은 타입 어노테이션
	// (`UnknownKeyFor`, `NonNull`, `Initialized`)을 코틀린 컴파일러가 찾아야 하므로 컴파일에만 명시한다. 증분 컴파일에서는 드러나지 않고 전체 컴파일(CI)에서만 실패한다.
	compileOnly("org.checkerframework:checker-qual:3.49.5")
	testCompileOnly("org.checkerframework:checker-qual:3.49.5")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.springframework.boot:spring-boot-starter-thymeleaf")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	// OpenAPI 문서와 Swagger UI(X-31, D-50). Spring Boot 4.1 계열을 기준으로 만든 버전이다
	implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.2.0")
	implementation("org.springframework.boot:spring-boot-starter-security")
	// LDAP 접속과 검색은 스프링 시큐리티의 LDAP 부품(접속 원천과 검색 템플릿)을 쓴다(로드맵 X-43, decisions.md D-132)
	implementation("org.springframework.security:spring-security-ldap")
	implementation("org.springframework.boot:spring-boot-starter-mail")
	// 관측성(X-10, D-64): 상태 확인(Actuator)과 OTLP로 보내는 지표, 추적, 로그(OpenTelemetry). 수집기 주소가 없으면 내보내지 않는다
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
	// 로그를 OTLP로 내보내는 Logback 연결(appender). 수집기 주소가 있을 때만 `otlp-logs` 프로파일로 로그 설정에 붙는다(X-10 C4)
	implementation("io.opentelemetry.instrumentation:opentelemetry-logback-appender-1.0:2.28.1-alpha")
	// 데이터 가져오기의 이어 올리기(TUS 규약) 서버(X-53, decisions.md D-144)
	implementation("me.desair.tus:tus-java-server:1.0.0-3.3")
	// 받은 메일 수신(IMAP IDLE, UID 조회)에 쓰는 IMAP 전용 클래스. 스타터는 실행 시점에만 포함한다
	implementation("org.eclipse.angus:angus-mail")
	// 내부 주소를 막은 웹훅 전송(GuardedWebhookClient). JDK의 HttpClient는 이름을 푸는 방법을 바꿀 수 없어 검사한 주소로만 연결하게 하지 못한다.
	// SAML 2 모듈이 이미 끌고 오는 라이브러리이고 버전은 Spring Boot가 정한다
	implementation("org.apache.httpcomponents.client5:httpclient5")
	implementation("org.jetbrains.kotlin:kotlin-reflect")

	// Git 저장소 처리(D-15). v1.6의 4.5.0을 Java 25에서 쓸 수 있는 7.x로 올렸다.
	implementation("org.eclipse.jgit:org.eclipse.jgit:7.8.0.202609011348-r")
	implementation("org.eclipse.jgit:org.eclipse.jgit.http.server:7.8.0.202609011348-r")
	implementation("org.eclipse.jgit:org.eclipse.jgit.archive:7.8.0.202609011348-r")

	// Mercurial 저장소 처리(X-7, D-86). 순수 Java 구현이라 외부 hg 실행 파일이 필요 없다. 1.1.1 이상이어야 병합 커밋 진입점이 있다.
	// 1.1.3: LFS 가져오기 수정(로컬 경로 소스의 bundle2 광고, lfs requirement)과 `setLfsServing`, `TagCommand` 정렬이 들어 있다.
	// hg4j 1.2.0(Apache-2.0): Maven Central 좌표로 받는다. 아래 세 의존은 hg4j가 요구하는 라이브러리를 이 프로젝트에서 직접 고정한 것이다.
	implementation("io.github.search5.hg4j:hg4j:1.2.0")
	implementation("org.jspecify:jspecify:1.0.0")
	implementation("com.github.luben:zstd-jni:1.6.0-1")
	implementation("org.tukaani:xz:1.12")

	// GPG 서명 검증(X-4, D-65). 사용자가 등록한 공개키로 검증하므로 서버 로컬 키링을 읽는 JGit의 gpg.bc 모듈은 쓰지 않고 BouncyCastle을 직접 쓴다
	implementation("org.bouncycastle:bcpg-jdk18on:1.87")
	implementation("org.bouncycastle:bcprov-jdk18on:1.87")
	// SAML SP 키쌍의 자체 서명 인증서를 만든다(X-16, D-80 19번)
	implementation("org.bouncycastle:bcpkix-jdk18on:1.87")
	// X-3: 내장 SSH 서버(`yona.ssh.mina.enabled`)와 공개키 형식 읽기. 시스템 sshd와는 무관하다(D-66).
	implementation("org.apache.sshd:sshd-core:2.20.1")
	// 2단계 인증(X-2, D-69)의 QR 코드를 만든다. 화면에는 인라인 SVG로 내보내므로 핵심 라이브러리만 쓴다
	implementation("com.google.zxing:core:3.5.3")
	// 2단계 인증의 보안 키(WebAuthn, 패스키) 검증이다. 두 번째 단계로만 쓴다(X-2, D-69)
	implementation("com.yubico:webauthn-server-core:2.10.1")
	// OAuth2 인가 서버(X-1, D-71). Spring Security가 인가 코드, PKCE, 토큰 교환을 맡고 저장소와 클라이언트 조회는 직접 구현한다
	implementation("org.springframework.security:spring-security-oauth2-authorization-server")
	// 엔터프라이즈 SSO(X-16, D-80 1번): OIDC(`oauth2Login`)와 SAML 2(`saml2Login`)는 스프링 시큐리티 모듈이 검증을 맡는다. SSO 전용 필터 체인에서만 쓴다
	implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
	implementation("org.springframework.security:spring-security-saml2-service-provider")
	// MCP 서버(X-6, D-72): 프로토콜(Streamable HTTP 전송, 도구 목록과 호출)은 Spring AI 스타터가 맡는다
	implementation("org.springframework.ai:spring-ai-starter-mcp-server-webmvc")

	// 서버 측 마크다운 렌더링: marked.js 실행(아래 Nashorn), 결과 정화(OWASP)와 HTML 후처리(jsoup)
	// v1.6이 쓰던 marked.js를 그대로 실행하는 JavaScript 엔진(JDK 15에서 빠진 Nashorn의 독립 배포판, 결정 D-17 되돌림 A-151)
	implementation("org.openjdk.nashorn:nashorn-core:15.4")
	// v1.6이 변환 실패 때 원문을 감싸는 데 쓴 `StringEscapeUtils.escapeHtml`(commons-lang 2.x)
	implementation("commons-lang:commons-lang:2.6")
	implementation("com.googlecode.owasp-java-html-sanitizer:owasp-java-html-sanitizer:20261110.1")
	implementation("org.jsoup:jsoup:1.23.2")
	// Subversion 저장소 처리(D-13)와 WebDAV(D-26). SCM-Manager가 Jakarta 서블릿용으로 다시 포장한 SVNKit 1.10.10이다(A-617).
	// Maven Central의 svnkit-dav는 javax 서블릿용 war로만 있어 변환 층과 바이트코드 패치가 필요했다.
	svnDavOriginal("sonia.svnkit:svnkit-dav:1.10.10-scm2-jakarta@jar")
	implementation(files(svnDavClasses))
	implementation("sonia.svnkit:svnkit:1.10.10-scm2-jakarta")
	// 받은 HTML 메일의 본문 정리(v1.6 `CreationViaEmail.postprocessForHTML`이 쓰던 라이브러리)
	implementation("com.googlecode.htmlcompressor:htmlcompressor:1.5.2")
	implementation("org.apache.tika:tika-core:3.3.3")
	// v1.6과 같은 엑셀(xls) 라이브러리. 이슈 목록 내보내기에 쓴다.
	implementation("net.sourceforge.jexcelapi:jxl:2.6.12")
	implementation("com.googlecode.juniversalchardet:juniversalchardet:1.0.3")
	implementation("com.github.ben-manes.caffeine:caffeine")

	runtimeOnly("com.h2database:h2")
	runtimeOnly("org.postgresql:postgresql")
	runtimeOnly("org.mariadb.jdbc:mariadb-java-client")
	// Cubrid 11.4와 MSSQL 지원(X-46, D-85). Cubrid 방언은 커뮤니티 방언 모듈에 있다. 공개된 최신 Cubrid 드라이버는 11.3.x이다.
	runtimeOnly("com.microsoft.sqlserver:mssql-jdbc:12.10.2.jre11")
	runtimeOnly("org.cubrid:cubrid-jdbc:11.3.2.0053")
	implementation("org.hibernate.orm:hibernate-community-dialects")

	testImplementation("com.unboundid:unboundid-ldapsdk:7.0.3")
	// 받은 메일(IMAP) 테스트용 인메모리 메일 서버
	testImplementation("com.icegreen:greenmail:2.1.3")
	testImplementation("org.springframework.boot:spring-boot-starter-test")
	mockitoAgent("org.mockito:mockito-core") { isTransitive = false }
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-test")
	testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")

	// v1.6이 패스워드 해시에 쓰던 Shiro와 결과가 같은지 교차 검증하기 위한 참조 구현이다(운영 코드는 쓰지 않는다).
	testImplementation("org.apache.shiro:shiro-core:1.13.0")

	// PostgreSQL과 MariaDB는 Testcontainers로 검증한다. 컨테이너는 재사용(reuse)해 실행 사이에도 유지한다.
	testImplementation("org.testcontainers:testcontainers:2.0.5")
	testImplementation("org.testcontainers:testcontainers-postgresql:2.0.5")
	testImplementation("org.testcontainers:testcontainers-mariadb:2.0.5")
	testImplementation("org.testcontainers:testcontainers-mssqlserver:2.0.5")
	testImplementation("org.cubrid:testcontainers-cubrid:0.1.0")
	// v1.6의 H2 파일을 읽는 변환기(`tools/h2-export`)의 시험에 쓴다
	h2Legacy("com.h2database:h2:1.3.176@jar")
}

kotlin {
	compilerOptions {
		freeCompilerArgs.addAll("-Xjsr305=strict")
	}
}

allOpen {
	annotation("jakarta.persistence.Entity")
	annotation("jakarta.persistence.MappedSuperclass")
	annotation("jakarta.persistence.Embeddable")
}

tasks.withType<Test> {
	useJUnitPlatform()
	jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-javaagent:${mockitoAgent.asPath}") })
	// 통합 테스트는 설정이 다른 스프링 컨텍스트를 테스트 클래스마다 따로 캐시한다. 컨텍스트가 30개를 넘으면서 기본 힙(512MB)이 모자라
	// 컨텍스트 로딩이 연쇄 실패했으므로 힙을 넉넉히 잡는다.
	maxHeapSize = "3g"
	// 통합 테스트가 사용할 DB를 `-Dyona.it.db=h2|postgres|mariadb|mssql|cubrid`로 고른다(기본값 h2).
	systemProperty("yona.it.db", System.getProperty("yona.it.db") ?: "h2")
	// 변환기 시험(H2ExportToolTest)이 옛 H2 jar의 경로를 받는다
	doFirst { systemProperty("yona.test.h2legacy", h2Legacy.singleFile.absolutePath) }
	// 실제 LDAP 서버(OpenLDAP, ApacheDS)에 대한 호환성 시험은 `tools/ldap-compat/run.sh`가 서버를 띄운 뒤 `-Dyona.ldap.compat=true`로 켠다. 꺼져 있으면 건너뛴다
	System.getProperties().stringPropertyNames().filter { it.startsWith("yona.ldap.compat") }.forEach { systemProperty(it, System.getProperty(it)) }
	// Cubrid는 스프링 컨텍스트 하나(테이블 약 170개)가 공간을 많이 쓰므로 캐시하는 컨텍스트 수를 줄인다(X-46). 다른 데이터베이스는 기본값(32)을 쓴다.
	if (System.getProperty("yona.it.db") == "cubrid") systemProperty("spring.test.context.cache.maxSize", "8")
	testLogging {
		events("failed")
		exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.SHORT
	}
}

// ---------------------------------------------------------------------------------------------
// SCSS 컴파일(로드맵 X-38c, decisions.md D-53, A-287): v1.6은 sbt-less가 빌드 시점에 `app/assets/stylesheets/*.less`로 CSS를 만들었다.
// Bootstrap 4로 옮기며 자체 스타일을 SCSS로 다시 썼고, 같은 방식으로 dart-sass(`build-tools/sass`, npm)를 실행해 `/assets/stylesheets/*.css`로 제공한다.
// ---------------------------------------------------------------------------------------------

val sassToolDir = layout.projectDirectory.dir("build-tools/sass")
val sassSourceDir = layout.projectDirectory.dir("app/assets/stylesheets")
val sassOutputDir = layout.buildDirectory.dir("generated/sass")

/** `_`로 시작하지 않는 최상위 SCSS 파일이 CSS 하나로 컴파일된다(v1.6 `build.sbt`의 includeFilter/excludeFilter와 같다). */
val sassEntries = listOf("bootstrap", "yobi", "usermenu", "filetype")

/** 하위 폴더의 SCSS도 따로 CSS로 컴파일해 내려 준다(`/assets/stylesheets/scss/font/icons.css` 등, v1.6의 `less/font`에 해당). */
val sassNestedEntries = listOf("scss/font/colours", "scss/font/fonts", "scss/font/icons")

val installSass = tasks.register<Exec>("installSass") {
	description = "SCSS 컴파일러(npm sass)를 설치한다."
	workingDir = sassToolDir.asFile
	commandLine("npm", "ci", "--no-audit", "--no-fund")
	inputs.files(sassToolDir.file("package.json"), sassToolDir.file("package-lock.json"))
	outputs.dir(sassToolDir.dir("node_modules"))
}

val compileSass = tasks.register("compileSass") {
	description = "SCSS 소스를 /assets/stylesheets 아래의 CSS로 컴파일한다."
	dependsOn(installSass)
	inputs.dir(sassSourceDir)
	outputs.dir(sassOutputDir)
	doLast {
		// 지우거나 이름을 바꾼 스타일의 옛 산출물이 jar에 남지 않도록 매번 비우고 다시 만든다.
		sassOutputDir.get().asFile.deleteRecursively()
		val outDir = sassOutputDir.get().dir("static/assets/stylesheets").asFile
		outDir.mkdirs()
		val sass = sassToolDir.file("node_modules/.bin/sass").asFile
		// v1.6는 LESS 원본도 `/assets/stylesheets/` 아래에서 그대로 내려 주었다(소스 맵이 가리킨다). SCSS 원본도 같게 내려 주며,
		// 소스 맵의 `sources`가 제공되는 주소를 가리키도록 복사한 원본으로 컴파일한다.
		sassSourceDir.asFile.walkTopDown().filter { it.isFile && it.extension == "scss" }.forEach {
			val target = File(outDir, it.relativeTo(sassSourceDir.asFile).path)
			target.parentFile.mkdirs()
			it.copyTo(target, overwrite = true)
		}
		(sassEntries + sassNestedEntries).forEach { entry ->
			val name = entry.substringAfterLast('/')
			val entryOut = File(outDir, entry.substringBeforeLast('/', "")).also { it.mkdirs() }
			val source = File(outDir, "$entry.scss")
			// 소스 맵(`name.css.map`)을 함께 만들고 CSS 끝에 `/*# sourceMappingURL=name.css.map */`를 붙인다(v1.6 sbt-less와 같다).
			// 가져오기(`@import`)의 기준 폴더는 스타일 폴더이다.
			val result = ProcessBuilder(
				sass.absolutePath, "--quiet", "--load-path=${outDir.absolutePath}", "--source-map", "--source-map-urls=relative",
				source.absolutePath, File(entryOut, "$name.css").absolutePath
			)
				.redirectErrorStream(true)
				.start()
			val output = result.inputStream.bufferedReader().readText()
			check(result.waitFor() == 0) { "$name.scss 컴파일 실패:\n$output" }
		}
	}
}

// 새 UI 스크립트는 TypeScript로 쓴다(D-139). 원본은 `static/` 밖(`src/main/frontend/ts`)에 두고 산출물만 `/assets/javascripts/esm/` 아래로 싣는다.
// 산출물은 커밋하지 않고 빌드 때 만든다. Node는 이미 Sass 때문에 필요하다.
val tsToolDir = layout.projectDirectory.dir("build-tools/ts")
val tsSourceDir = layout.projectDirectory.dir("src/main/frontend/ts")
val tsOutputDir = layout.buildDirectory.dir("generated/ts")

val installTs = tasks.register<Exec>("installTs") {
	description = "TypeScript 컴파일러(npm typescript)를 설치한다."
	workingDir = tsToolDir.asFile
	commandLine("npm", "ci", "--no-audit", "--no-fund")
	inputs.files(tsToolDir.file("package.json"), tsToolDir.file("package-lock.json"))
	outputs.dir(tsToolDir.dir("node_modules"))
}

val compileTs = tasks.register<Exec>("compileTs") {
	description = "src/main/frontend/ts의 TypeScript를 형 검사하고 /assets/javascripts/esm/ 아래의 JS로 컴파일한다."
	dependsOn(installTs)
	workingDir = tsToolDir.asFile
	commandLine(tsToolDir.file("node_modules/.bin/tsc").asFile.absolutePath, "-p", "tsconfig.json")
	inputs.dir(tsSourceDir)
	inputs.file(tsToolDir.file("tsconfig.json"))
	outputs.dir(tsOutputDir)
	// 지운 모듈의 옛 산출물이 남지 않도록 매번 비우고 다시 만든다.
	doFirst { delete(tsOutputDir) }
}

tasks.named<ProcessResources>("processResources") {
	from(compileSass)
	from(compileTs)
}

// 실행 중인 버전을 알 수 있게 빌드 정보(`META-INF/build-info.properties`)를 만든다. 업데이트 확인이 현재 버전으로 쓴다.
springBoot {
	// 이관용 진입점(`V16ConfigMain`)도 `main`을 갖고 있어 시작 클래스를 명시한다. 이관 스크립트가 PropertiesLauncher로 그쪽을 따로 부른다.
	mainClass.set("dev.yona.YonaApplicationKt")
	buildInfo()
}
