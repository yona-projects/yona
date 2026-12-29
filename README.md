<a name="korean"></a>[[English]](#english)

[![Build Status](https://travis-ci.org/yona-projects/yona.svg?branch=master)](https://travis-ci.org/yona-projects/yona)
![Downloads Status](https://img.shields.io/github/downloads/yona-projects/yona/total.svg)


<img src='src/main/resources/static/assets/images/yona_logo.png' width='300px'>

##### 21세기 협업 개발 플랫폼

- DEMO: [http://repo.yona.io](http://repo.yona.io)
(데모 서버는 2023년 6월 30일 종료합니다. [관련 안내](https://github.com/yona-projects/yona/issues/785))
- Official Site: [http://yona.dev](http://yona.dev)

Yona?
--
- Git 저장소 기능이 내장된 설치형 이슈트래커
- Naver, Naver Labs 를 비롯하여 게임회사, 통신회사 고객센터, 공공기관, 투자사, 학교, 기업등에서 수년 간 실제로 사용되어 왔고 개선되어 온(Real world battled) 애플리케이션입니다

주요기능
---
- 서비스 종료나 데이터 종속 걱정없는 설치형
- 프로젝트 기반의 유연한 이슈트래커와 게시판
   - 편리한 프로젝트간 이슈 이동
   - 서브 태스크 이슈
   - 본문 변경이력 보기
   - 이슈 템플릿 기능
- 자체 내장된 코드 저장소
   - Git/SVN/Mercurial 선택 가능
   - 온라인 수정 및 커밋 지원
   - 프로젝트 멤버만 코드에 접근 가능 기능 등
- 블럭기반 코드리뷰 
   - 코드 블럭 및 리뷰 스레드 지원
   - 리뷰 점수 지원
- 그룹 기능
   - 그룹 이슈 및 게시글 통합관리
   - 그룹 프로젝트, 그룹 멤버
- 한글 기반
   - 프로젝트 이름 및 그룹 이름에 한글을 사용가능
- LDAP을 비롯한 SAML, OIDC 지원
   - LDAP 장애시에도 사용가능한 기능 제공
- 다른 제품이나 서비스로의 마이그레이션 기능 제공
   - Github/Github Enterprise, 또 다른 Yona 인스턴스, Redmine 등

등을 비롯하여 일상적인 업무에서 SW 개발 전반에 필요한 다양한 기능을 포함하고 있습니다.

추가 읽을거리
---
- [왜 Yona를 써야 하나요? (Why Yona?)](https://repo.yona.io/yona-projects/yona/post/3)
- [기본 워크플로우](https://repo.yona.io/yona-projects/yona-help/post/2)


라이선스
--
Yona는 Apache 2.0 라이선스로 제공됩니다.

**이어지는 설치 및 실행, 백업 등등에 대한 자세한 설명은 [Wiki](https://github.com/yona-projects/yona/wiki)에 따로 세분화되어 정리되어 있습니다.**

Yona 설치 및 실행
===

Yona 배포판
---
현재 Yona는 버전별 배포판을 [릴리즈 메뉴](https://github.com/yona-projects/yona/releases)를 통해 제공하고 있습니다.

- 설정 유형에 따라 MariaDB, PostgreSQL, Cubrid 11.4, SQL Server를 지원합니다.(권장 DB는 MariaDB 또는 PostgreSQL 입니다)
- `yona-v2.0.0.jar` 와 같은 형식으로 파일로 배포
- DB 설치에 약간의 시간이 필요하지만 안정적으로 운영이 가능
- H2 방식으로 사용할 경우 USB 등에 담아서 이동해가면서 사용하거나 작업후 통째로 zip으로 묶어서 들고 다니는 것이 가능함
- H2 방식은 대규모 사이트에서 사용하기에는 적합하지 않음. 참고: [Yona가 MariaDB를 기본 DB로 사용하게 된 이유](https://repo.yona.io/yona-projects/yona/post/4)

Yona 설치
---
- [Yona 2.0 설치하기](https://github.com/yona-projects/yona/wiki/Yona-2.0-%EC%84%A4%EC%B9%98%ED%95%98%EA%B8%B0): 시스템 설치, 컨테이너 배포, Helm 배포

#### Docker를 이용한 설치
[Docker](https://www.docker.com/)를 이용해 설치하실분은 [pokev25](https://github.com/pokev25) 님의 https://github.com/pokev25/docker-yona 를 이용해주세요. 

#### Amazon AWS 에 설치 
https://okdevtv.com/mib/yona 에서 가이드를 볼 수 있습니다. by [Kenu](https://www.facebook.com/kenu.heo)님

Yona 실행 및 업그레이드/백업 및 복구/문제 해결
---
- [Yona 2.0 설치하기](https://github.com/yona-projects/yona/wiki/Yona-2.0-%EC%84%A4%EC%B9%98%ED%95%98%EA%B8%B0): 서비스 등록과 시작, 메일과 SSH 설정, 백업, 문제 해결
- [Yona 2.0 업그레이드 하기](https://github.com/yona-projects/yona/wiki/Yona-2.0-%EC%97%85%EA%B7%B8%EB%A0%88%EC%9D%B4%EB%93%9C-%ED%95%98%EA%B8%B0)
- [v1.6에서 2.0으로 이전하기](https://github.com/yona-projects/yona/wiki/Yona-v1.6%EC%97%90%EC%84%9C-2.0.0-rc3%EB%A1%9C-%EC%9D%B4%EC%A0%84%ED%95%98%EA%B8%B0)


소스코드를 직접 내려 받아서 빌드하거나 자신만의 배포판을 만들기
---
자신의 입맛에 맛게 코드를 직접 수정해서 작업하거나 코드를 기여하고 싶을 경우에는 코드 저장소로부터 코드를 직접 내려받아서 빌드/실행하는 것도 가능합니다.
[소스코드를 직접 내려 받아서 실행하기](https://repo.yona.io/yona-projects/yona/post/5)를 참고해 주세요

서버 관련 설정들
---
- [Yona 2.0 설치하기](https://github.com/yona-projects/yona/wiki/Yona-2.0-%EC%84%A4%EC%B9%98%ED%95%98%EA%B8%B0)의 설정 파일 절을 참고해 주세요.

Google Analytics
---
- 기본적으로는 Google Analytics 가 활성화 되어 함께 배포됩니다. 
- 설치형으로 제공되는 Yona의 특성상 제품이 지속적으로 개발/유지되기 위해서는 사용자들이 현재 어느정도 내려받아서 사용하고 있는지에 대한 정보가 필요합니다.
- 만약 이부분에 대해 도움을 주기 곤란한 경우 설정 파일(`application.properties`)에 아래 항목을 적습니다.
```
yona.send-yona-usage=false
```

마이그레이션
---
- 기본적으로 Yona 에서 Github/Github Enterprise 로 이전하는 기능을 제공합니다.
    - [Yona에서 Github으로 이사가는 방법](https://repo.yona.io/yona-projects/yona-help/post/4)
    - [설정](https://github.com/yona-projects/yona/blob/master/conf/application.conf.default#L297)
- [Yona Export](https://github.com/yona-projects/yona-export)
    - 프로젝트 로컬 백업
    - Yona 에서 다른 Yona 인스턴스로 이전 지원
       - 일명 '출장용 Yona 기능'이라고도 할 수 있는 하는 기능입니다. 
          - DB내장형 경량 Yona인, [Yona H2 Embedded 버전]을 사용해서 출장/파견 나가서 작업하다가 작업 완료후에 Export 받아서 본점 Yona에 Import 하는 것이 v1.6.0부터 가능합니다.
    - Export 파일 포맷만 일치시킨다면 어떤 소스로부터도 마이그레이션이나 이동이 가능합니다


Contribution
---
- 코드 기여의 기준이 되는 브랜치는 `main`입니다.
- 저장소를 fork 한 다음 `main` 브랜치를 기준으로 작업하신다음 `main` 브랜치로 pull request를 보내주세요.
  - `next`브랜치는 내부 개발용입니다. 어떠한 기능들이 추가되고 있는지 현장을 보고 싶으시면 `next`브랜치를 참고해주세요.
- 코드리뷰 후 merge 되면 Yona Author로 파일에 기록됩니다. 

<br/>

<a name="english"></a>[[한국어]](#korean)


Yona
=======
Yona is a web-based project hosting software.

What you can do with Yona:
--
Yona is designed to increase the speed and efficiency of team work and team development.

- Issue tracker
   - Issues can be transferred to other projects
   - Issues' change histories can be viewed
- Bulletin board
- Embedded Git/SVN/Mercurial respository features 
- Pull requests & Block-based code review
- Online Commits
- LDAP support
- SAML, OIDC Support
- Migration to/from other services or Yona instances
     - Github/Github Enterprise, Redmine, Yona

Requirements
---
- Java 25+
- System Memory 2Gb+ (Recommendation: 4Gb+)

Distribution
---
Currently, There are two distribution types.

#### MariaDB/PostgreSQL/Cubrid/SQL Server
- Recommended Database
- It takes a little effort to install DB, but it guarantees stable operation

#### Embedded H2 DB
- Portable version that can be downloaded and run immediately. 
  - Setting a DB is not required.
  - Also, can run the software directly from a USB device
- Suitable for small teams (under 500 users).

How to install
---
- [Install Yona 2.0](https://github.com/yona-projects/yona/wiki/Yona-2.0-%EC%84%A4%EC%B9%98%ED%95%98%EA%B8%B0) (Korean): system, container and Helm installation


If you want to use [Docker](https://www.docker.com/), See https://github.com/pokev25/docker-yona by [pokev25](https://github.com/pokev25)


Start/Upgrade/Backup/Trouble Shootings
---
- [Install Yona 2.0](https://github.com/yona-projects/yona/wiki/Yona-2.0-%EC%84%A4%EC%B9%98%ED%95%98%EA%B8%B0) (Korean): service setup, mail and SSH settings, backup and troubleshooting
- [Upgrade Yona 2.0](https://github.com/yona-projects/yona/wiki/Yona-2.0-%EC%97%85%EA%B7%B8%EB%A0%88%EC%9D%B4%EB%93%9C-%ED%95%98%EA%B8%B0) (Korean)
- [Move from v1.6 to 2.0](https://github.com/yona-projects/yona/wiki/Yona-v1.6%EC%97%90%EC%84%9C-2.0.0-rc3%EB%A1%9C-%EC%9D%B4%EC%A0%84%ED%95%98%EA%B8%B0) (Korean)

Server Settings
---
- See the configuration file section of [Install Yona 2.0](https://github.com/yona-projects/yona/wiki/Yona-2.0-%EC%84%A4%EC%B9%98%ED%95%98%EA%B8%B0) (Korean).

Migration
---
- [Yona Export](https://github.com/yona-projects/yona-export)
    - Local backup
    - Move projects to another Yona instance
    - If you can match the format, anything can be imported into Yona
- Github/Github Enterprise migration
    - [See here](https://github.com/yona-projects/yona/blob/master/conf/application.conf.default#L297)
    
Google Analytics
---
- Distributed Yona includes Google Analytics
- This data is used for making us to improve Yona
- If you want to disable this for any reason, add the following option to the configuration file (`application.properties`).
```
yona.send-yona-usage=false
```

Contribution
---
- The branch for contributions is `main`.
- At first, fork the repository, then work on the `main` branch. And send a pull request to the `main` branch.
   - The `next` branch is for internal development. If you want to see what features are being added, please refer to the `next` branch.


License
--
Copyright Yona Authors, NAVER Corp. and NAVER LABS under the Apache License, Version 2.0
