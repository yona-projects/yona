---
title: 프로젝트 설정 (GET settingform, POST setting)
type: web
sources: [app/controllers/ProjectApp.java:160-166, app/controllers/ProjectApp.java:235-330, app/views/project/setting.scala.html, app/views/project/partial_settingmenu.scala.html, app/models/Project.java:236-242, app/models/Project.java:676-700, app/models/ProjectMenuSetting.java:56-64, app/utils/LogoUtil.java, app/playRepository/GitRepository.java:851-863, app/playRepository/GitRepository.java:1843-1863, app/playRepository/GitRepository.java:1917-1950]
updated: 2027-01-01
---

# 프로젝트 설정

프로젝트를 고칠 수 있는 사용자만 쓸 수 있다(`@IsAllowed(UPDATE)`, 프로젝트 자체는 관리자와 조직 관리자). 관리자가 아닌 구성원과 익명은 403이다(비공개 프로젝트이면 익명에게는 로그인 화면이 403으로 나온다).

## 폼 (`GET /:user/:project/settingform`)

- 제목 `Project settings - 소유자/이름`, 왼쪽에 설정 사이드바(설정, 구성원, 팀, 규칙 묶음, 배포 키, LFS, 이슈 라벨, 웹훅, 위험 구역). 팀은 조직의 프로젝트에만 있고([팀 화면](teams.md)), 규칙 묶음과 배포 키, LFS는 지원하는 저장소 종류에만 있다. 현재 주소의 항목이 `active`이다. 가입 신청이 있으면 구성원 항목에 개수 배지가 붙는다. v1.6의 이전, 삭제, 저장소 종류 변경 메뉴는 위험 구역 하나로 합쳤고(A-535), 저장소 종류 변경 구역은 코드 메뉴가 꺼져 있으면 숨긴다.
- 로고 영역(현재 로고, 안내, 파일 선택), 이름(이전 위치가 있으면 안내), 설명.
- 공개 범위 라디오: 공개, (조직 프로젝트만) 그룹 공개, 비공개.
- 이슈 템플릿 편집 링크: Git과 Mercurial에서 프로젝트 관리자와 사이트 관리자에게만(A-565).
- Git 프로젝트만: 기본 브랜치 선택(브랜치만, 현재 기본 브랜치 선택됨). Mercurial은 `default` 고정이라 바꿀 수 없다(D-147).
- Git과 Mercurial: 병합 방식(허용할 방식과 기본 방식, D-41), 새 커밋이 올라오면 오래된 승인을 해제할지(D-35). 기본 브랜치와 승인 해제 칸은 코드 메뉴가 꺼져 있으면 숨긴다. v1.6의 리뷰어 수 사용 여부와 기본 리뷰어 수는 없애고 규칙 묶음의 필요한 승인 수로 옮겼다(D-45, D-46).
- 코드 접근을 구성원으로 제한할지 라디오. 제한해도 `README.md`와 `ISSUE_TEMPLATE.md`의 내용은 프로젝트를 읽는 모두에게 보이므로 내부 정보를 적지 않는다(D-175).
- 메뉴 체크박스 7개(코드, 이슈, 풀 리퀘스트, 리뷰, 마일스톤, 게시판, 위키. 풀 리퀘스트는 Git과 Mercurial만).

## 저장 (`POST /:user/:project/setting`, multipart)

검증이 실패하면 `400`으로 같은 폼을 **원래 값으로** 다시 보여 주고(v1.6 템플릿이 입력값이 아니라 프로젝트의 현재 값을 그린다) 안내를 알림으로 띄운다. 성공하면 `303`으로 `/:user/:이름/settingform`(바뀐 이름)에 돌아간다.

### 검증과 안내

| 순서 | 검사 | 안내 메시지 |
|---|---|---|
| 1 | 공개 범위나 불리언 값이 잘못됨, 이름이 비었음 | `error.validation` |
| 1 | 병합 방식을 하나도 허용하지 않거나 기본 방식이 허용한 것이 아님 | `project.merge.description` |
| 1 | 설명이 255자를 넘음 | `project.description.tooLong` |
| 1 | 기본 브랜치가 저장소에 없는 브랜치 | `error.notfound.branch` |
| 2 | 같은 소유자에 같은 이름이 이미 있음(대소문자 무시, 자기 자신 제외). 조직의 팀이 쓰는 이름 | `project.name.duplicate`. 팀이면 `project.name.duplicate.team` |
| 3 | 로고가 있고 확장자가 jpg, jpeg, png, gif, bmp가 아님 | `project.logo.alert` |
| 3 | 로고가 5MB(5,120,000바이트) 초과 | `project.logo.fileSizeAlert` |
| 4 | 이름이 형식 위반이면 `project.name.alert`, 예약어(`.`, `..`, `.git`, `.wiki`로 끝나는 이름)이면 `project.name.reserved.alert`, 너무 길면 `project.name.tooLong` | (앞의 안내를 덮어쓴다) |

안내는 마지막에 정한 하나만 남는다(v1.6의 `flash` 키가 하나라서). v1.6은 이름이 비어 있거나 공개 범위, 불리언, 숫자 값이 잘못된 경우 안내 없이 거부했다.

### 저장 순서와 효과

이름이나 기본 브랜치를 바꾸는 저장은 아무것도 바꾸기 전에 지금 이름과 새 이름을 잠근다. 그 사이 다른 요청이 프로젝트의 이름, 주인, 저장소 종류를 바꿨으면 `400`(안내 `project.changedMeanwhile`), 외부 REST는 `409`로 거절한다(A-761). 다른 작업이 끝나지 않아 15초 안에 시작하지 못한 때도 같다.

1. 로고를 골랐으면 프로젝트의 기존 첨부(로고)를 모두 지우고 새로 저장한다. 파일을 고르지 않았으면(파일 이름이 빈 값) 바꾸지 않는다.
2. 기본 브랜치를 받았으면 저장소의 `HEAD`를 그 참조로 바꾼다(Git만). 트랜잭션이 취소되면 되돌린다.
3. 이름이 바뀌면(대소문자까지 다를 때) 이전 위치를 기록하고 저장소 디렉터리를 옮긴다. 이전 위치(소유자, 이름, 시각)는 **이전 기록이 없거나 마지막 변경이 25시간 이상 지났을 때만** 새로 기록하고, 그 안에 다시 바꾸면 처음의 이전 위치를 유지한다(v1.6의 `getStandardHours() > 24`). 디렉터리를 옮기지 못하면 예외이고 트랜잭션이 취소된다.
4. 받은 항목만 저장한다: 이름, 설명, 공개 범위, 코드 접근 제한, 승인 해제, 허용하는 병합 방식과 기본 병합 방식. 보내지 않은 항목은 그대로 둔다.
5. 메뉴 설정: **체크하지 않은 메뉴는 꺼진다**(SVN 프로젝트는 풀 리퀘스트 체크박스를 그리지 않으므로 저장하면 꺼진다. v1.6과 같다).
6. 이름이 바뀌었으면 이 프로젝트를 즐겨찾기한 행의 소유자와 이름을 새 값으로 바꾼다.
7. 바뀐 항목이 있으면 감사 기록(`project.settings_changed`)을 남긴다.

## v1.6과 달라진 점

- v1.6은 요청 파라미터를 `Project` 전체에 묶어서 폼이 보내지 않는 `owner`, `vcs`, `siteurl`이나 다른 프로젝트의 `id`도 요청으로 바꿀 수 있었다(권한이 있는 관리자 한정). v2는 폼이 보내는 항목만 받고 프로젝트는 주소로 정한다([../decisions.md](../decisions.md) A-24).

## 검증

`ProjectSettingTest`(접근, 폼, 저장, 검증, 로고, 보안).
