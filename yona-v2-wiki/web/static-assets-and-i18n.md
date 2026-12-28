---
title: 정적 자원, LESS 빌드, 다국어 메시지
type: web
sources: [conf/routes:28-31, conf/messages, conf/messages.ko-KR, conf/messages.ja-JP, conf/messages.ru-RU, conf/messages.uz-UZ, build.sbt:83-84, app/assets/stylesheets/yobi.less, minify-js.sh, app/views/layout.scala.html:29-36]
updated: 2026-12-29
---

# 정적 자원, LESS 빌드, 다국어 메시지

이 글의 앞부분은 처음 옮길 때(2026-10-22)의 기록이다. 스타일은 그 뒤 SCSS로 바꿨고(아래 마지막 절), 스크립트와 라이브러리도 많이 바뀌었다. 달라진 곳에는 지금 상태를 덧붙였다.

화면이 v1.6과 같으려면 템플릿이 참조하는 CSS, JS, 이미지 경로와 메시지 키가 그대로 유효해야 한다. 이 단계에서 그 바탕을 옮겼다.

## 정적 자원 (`/assets/`)

| v1.6 | v2 |
|---|---|
| `public/` 폴더를 `GET /assets/:file`로 제공 (`conf/routes:31`) | `public/`을 `src/main/resources/static/assets/`에 그대로 복사. 지금은 `AssetFilter`와 `StaticAssets`가 v1.6과 같은 헤더(`Cache-Control: public, max-age=3600`, `ETag`, `Last-Modified`)로 제공한다 |
| `GET /favicon.ico`를 `images/favicon.ico`에 연결 (`conf/routes:30`) | `AssetFilter`가 `/favicon.ico`를 `static/assets/images/favicon.ico`로 제공 |

- `public/compiler.jar`(6.5MB)는 JS 번들을 만드는 Closure Compiler 도구라 처음에는 복사하지 않았다. 그러나 v1.6이 `/assets/compiler.jar`로 그대로 내려 주므로 같은 주소와 같은 본문으로 제공했다(v1.6 정적 자원 755개 대조, `tools/v16-diff/assets.py`). 번들 도구를 vite로 바꾼 뒤로는 쓰는 곳이 없어 지웠고 지금은 404이다(D-92, A-398).
- JS 번들(`yona-layout.js`, `yona-common.js`, `yona-lib.js`)은 v1.6도 `minify-js.sh`로 만든 결과물을 `public/javascripts/`에 저장소에 포함했으므로 그대로 복사했다. 지금은 `yona-layout.js`와 `yona-common.js` 둘이고, `build-tools/minify-js.sh`(vite, D-92)로 다시 만든다. 화면별 스크립트는 `javascripts/esm/`의 ES 모듈이다.
- 검증: `StaticAssetsTest` (레이아웃이 참조하는 CSS/JS, favicon, 404, 콘텐츠 형식, 캐시 헤더와 304).

## CSS는 LESS에서 컴파일한다 (지금은 SCSS이다)

v1.6은 `public/`에 CSS 결과물을 두지 않고, sbt-less가 빌드할 때 `app/assets/stylesheets/*.less`에서 `yobi.css`, `usermenu.css`, `filetype.css`를 만든다 (`build.sbt:83-84`: `_`로 시작하는 파일은 제외하는 `includeFilter`/`excludeFilter`). `less/font` 아래의 `colours`, `fonts`, `icons`도 같은 방식으로 따로 컴파일되어 `/assets/stylesheets/less/font/*.css`와 `.css.map`으로 내려가므로, 같은 파일들을 하위 폴더 기준 소스 맵으로 만든다.

v2도 처음에는 같은 방식이었다. 선생님께서 "Gradle 빌드에서 lessc 실행"을 선택하셨다(2026-10-22).

- `build-tools/less/package.json`이 Less **1.7.5**를 고정한다. sbt-less 1.0.4가 쓰던 Less 1.x 계열에 맞춘 선택이다.
- Gradle 작업 `installLess`(`npm ci`) -> `compileLess`가 `build/generated/less/static/assets/stylesheets/`에 CSS를 만들고 `processResources`가 클래스패스에 포함한다. 생성된 CSS는 저장소에 두지 않는다.
- 빌드 환경에 Node와 npm이 필요하다(지금도 같다).
- 소스는 v1.6의 `app/assets/stylesheets/`를 그대로 썼다.

참고: `~/yona-convert/legacy_yobi.css`(v1.6 계열 서버가 만든 CSS)와 비교하면 약 116행이 다르다(`.pin-*` 규칙 등). 그 파일은 이 저장소의 `yobi.less`와 다른 시점의 소스에서 만들어진 것으로 보여 기준으로 삼지 않았다. 이 저장소의 LESS를 Less 1.7.5로 컴파일한 결과를 기준으로 했다.

## 다국어 메시지

`conf/messages`(영어 기본), `messages.ko-KR`, `messages.ja-JP`, `messages.ru-RU`, `messages.uz-UZ`를 `src/main/resources/messages.properties`, `messages_ko_KR.properties` 등으로 복사했다. 그때는 파일 내용을 바꾸지 않았고, 그 뒤 추가 기능의 키를 다섯 언어에 더하고 결함이 있는 문구를 고쳤다. 더한 키는 `MessageParityTest`의 `addedKeys`에 올린다.

| 항목 | Play 2.3 | Spring 설정 |
|---|---|---|
| 형식 | 인자가 없는 메시지도 `MessageFormat`으로 해석한다. 작은따옴표는 `''`로 쓴다 | `spring.messages.always-use-message-format=true` |
| 번역이 없을 때 | 기본 메시지(영어) | `spring.messages.fallback-to-system-locale=false` (끄지 않으면 서버의 시스템 로캘로 대체된다) |
| 인코딩 | UTF-8 | `spring.messages.encoding=UTF-8` |
| 파일 이름 | `messages.ko-KR` | `messages_ko_KR.properties` |

검증: `MessagesTest` (영어/한국어/일본어/러시아어/우즈베크어 로딩, 인자 치환, `''` 해석, 대체 동작).

## 이후 채운 부분

- 언어 결정 규칙: `LocaleConfig`가 `Accept-Language` 헤더를 우선순위대로 보고 설정 `yona.langs`에서 고른다. 언어 쿠키(`PLAY_LANG`)는 읽지 않는다. 로그인한 사용자의 `lang`은 `PreferredLanguageInterceptor`가 요청의 언어로 갱신한다.
- 메시지 키 대조: `MessageParityTest`가 v1.6 번들과 같은 키를 가지는지, 템플릿이 참조하는 키가 번들에 있는지 확인한다.

## 스타일 빌드 변경: LESS에서 SCSS로 (X-38c, A-287, A-288)

Bootstrap 4 전환(D-53)과 함께 자체 스타일을 SCSS로 다시 썼다. 위의 LESS 설명(`build-tools/less`, `installLess`, `compileLess`, Less 1.7.5)은 이 시점부터 아래로 바뀐다.

- `build-tools/sass/package.json`이 dart-sass 1.69.7을 고정하고 `installSass`(`npm ci`), `compileSass`가 `build/generated/sass/static/assets/stylesheets/`에 CSS와 소스 맵을 만든다.
- 소스는 `app/assets/stylesheets/{bootstrap,yobi,usermenu,filetype}.scss`와 `scss/*.scss`(부분 파일), `scss/font/*.scss`이다. 원본 `.scss`도 `/assets/stylesheets/`에서 내려 주고 소스 맵이 가리킨다.
- LESS와 SCSS의 CSS를 규칙 단위로 대조해 같음을 확인했다(`e2e`가 아니라 일회성 대조, 결과는 A-287).
