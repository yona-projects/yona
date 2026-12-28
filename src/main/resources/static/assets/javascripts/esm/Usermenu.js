import { latestRequest, sendOnce } from "./util.js";

// ES 모듈은 문서 분석이 끝난 뒤 DOMContentLoaded 전에 실행되며, 아래 준비 완료 처리기는 그때 등록되어 문서가 준비되면 돈다.
$(() => {
    /* Set side navigation */
    // Also, see index.scala.html for home page menu sliding actions !!
    const $sidebar = $("#mySidenav");
    const viewSize = window.parent === window ? $(window).width() : $(window.parent).width();
    const PIXEL_CRITERIA_FOR_SMALL_DEVICE = 720;  // Criteria to distinguish small devices
    const SIDE_BAR_DEFAULT_WIDTH = "360px";
    const OPEN_STATE_KEY = "shallWeOpenLeftNavigation"; // v1.6와 같은 키이다(열림 "true", 닫힘 "false")
    const ACTIVE_TAB_KEY = "sidebarActiveMenu";         // v1.6와 같은 키이다(마지막에 고른 탭의 li 클래스)
    const TAB_NAMES = ["myOrganizationList", "myProjectList", "myRecentIssueList"]; // 처음에는 첫 번째 탭이 켜져 있다

    /** 별을 바꾸면 그 앞에 읽기 시작한 즐겨찾기 목록은 낡은 것이 되므로 쓰지 않는다. */
    const beginStars = latestRequest();

    if ($(".gnb-usermenu-dropdown").length !== 0) {
        (async () => {
            let data;
            try {
                data = await yona.http.get(UsermenuUrl);
            } catch (failure) {
                // 목록을 읽지 못해도 아바타 단추와 바깥 클릭 닫기와 F 키는 걸어 둔다. 예전에는 여기서 끝나 단추가 아무 일도 하지 않았다(shell-F7)
                console.log("Usermenu loading failed: " + failure);
                iniNaviUserMenu();
                return;
            }
            $("#usermenu-tab-content-list").html(data);
            iniNaviUserMenu();
            afterUsermenuLoaded();
        })();
    }

    afterUsermenuLoaded();

    function iniNaviUserMenu() {
        $(document).on("keypress.openFavorite", function openFavoriteMenuWithShortcutKey(event) {
            if (isShortcutKeyPressed(event)) {
                event.preventDefault();
                openSidebar($sidebar);
                updateStar();
            }
        });

        $("#main").on("click.main", (event) => {
            if ($sidebar.hasClass("open") && $(event.target).parents("#mySidenav").length == 0) {
                closeSidebar($sidebar);
            }
        });

        // 지난 화면에서 열어 둔 채로 넘어왔다면 이어서 연다(작은 화면은 화면 전체를 덮으므로 이어 열지 않는다)
        if (recall(OPEN_STATE_KEY) === "true" && viewSize > PIXEL_CRITERIA_FOR_SMALL_DEVICE) {
            openSidebar($sidebar, true);
            updateStar();
        }

        $("[data-shell-switcher]").on("click.usermenu", (event) => {
            event.stopPropagation();
            if ($sidebar.hasClass("open")) {
                closeSidebar($sidebar);
            } else {
                openSidebar($sidebar);
                updateStar();
            }
        });
    }

    function afterUsermenuLoaded() {
        restoreActiveTab();

        // 탭을 고르면 기억하고, 새로고침 아이콘은 화면을 다시 읽는다(v1.6 sidebar.scala.html)
        $(".nav-tabs .myOrganizationList, .nav-tabs .myProjectList, .nav-tabs .myRecentIssueList").off("click.rememberTab").on("click.rememberTab", function () {
            const name = TAB_NAMES.find((n) => this.classList.contains(n));
            if (name) remember(ACTIVE_TAB_KEY, name);
        });
        $(".refresh-button").off("click.refresh").on("click.refresh", () => window.location.reload());

        // used for new project list ui
        $(".right-menu").off("click.tab").on("click.tab", ".myProjectList, a[href='#recentlyVisited'], a[href='#createdByMe'], a[href='#watching'], a[href='#joinmember']", () => {
            updateStar();
            setTimeout(function focusToProjectSearchInput() {
                const $projectSearch = $('.project-search');
                const $orgSearch = $('.org-search');
                if (viewSize > PIXEL_CRITERIA_FOR_SMALL_DEVICE) {
                    $projectSearch.focus();
                }
                if (!$projectSearch.val()) {
                    $projectSearch.val($orgSearch.val());
                }
                $orgSearch.val("");
            }, 200);

        });

        $('.myOrganizationList').off("click.orgList").on("click.orgList", function focusToOrgSearchInput() {
            setTimeout(() => {
                const $projectSearch = $('.project-search');
                const $orgSearch = $('.org-search');
                if (viewSize > PIXEL_CRITERIA_FOR_SMALL_DEVICE) {
                    $orgSearch.focus();
                }
                $orgSearch.val($projectSearch.val());
                $projectSearch.val("");
            }, 200);
        });

        // search by keyword
        $(".search-input")
            .off("input.search keydown.moveCursorFromInputform")
            .on("input.search", function () {
                // 어떤 방법으로 지우든 검색어가 비면 모두 보인다
                const value = $(this).val().toLowerCase().trim();
                $(".user-li, .org-li").each(function () {
                    $(this).toggle($(this).text().toLowerCase().includes(value));
                });
            })
            .on("keydown.moveCursorFromInputform", (e) => {
                if ($yona.isEscapeKey(e)) {
                    $('.project-search').blur();
                    closeSidebar($sidebar);
                }
            });

        $(".project-list > .star-project, .project-breadcrumb > .user-project-list")
            .off("click.toggleProjectFavorite")
            .on("click.toggleProjectFavorite", function toggleProjectFavorite(e) {
                e.stopPropagation();
                toggleStar($(this), UsermenuToggleFavoriteProjectUrl + $(this).data("projectId"));
            });

        // A-498(R-150 수정): 이슈 번호(data-issue-id)가 있는 별에만 연결한다. 내 이슈 화면의 "즐겨 찾는 이슈" 필터 라벨도 같은 클래스인데
        // 번호가 없어, 예전에는 눌러도 POST /user/favoriteIssues/undefined가 400이 되고 필터가 걸리지 않았다.
        $(".favorite-issue[data-issue-id]")
            .off("click.toggleProjectFavorite")
            .on("click.toggleProjectFavorite", function toggleProjectFavorite(e) {
                e.stopPropagation();
                toggleStar($(this), UsermenuToggleFavoriteIssueUrl + $(this).data("issueId"), (data) => { $yona.notify(Messages(data.message), 3000); });
            });

        $(".user-ul > .user-li, .project-ul > .user-li")
            .off("click.project")
            .on("click.project", function (e) {
                e.preventDefault();
                e.stopPropagation();

                const location = $(this).data('location');
                if (e.metaKey || e.ctrlKey || e.shiftKey) {
                   return window.location = location;
                }

                if (window.self.name !== 'mainFrame') {
                    if ($("#mainFrame").length > 0) {
                        window.open(location, 'mainFrame');
                    } else {
                        window.open(location, '_blank');
                    }
                } else {
                    window.open(location, 'mainFrame');
                }

                $(".user-ul > .user-li, .project-ul > .user-li").removeClass("selected");
                $(this).addClass("selected");
            });

        $(".org-list > .star-org")
            .off("click.org")
            .on("click.org", function toggleOrgFavorite(e) {
                e.stopPropagation();
                toggleStar($(this), UsermenuToggleFoveriteOrganizationUrl + $(this).data("organizationId"));
            });


        $(".all-orgs")
            .off("click.allOrgs")
            .on("click.allOrgs", function () {
                $(this).closest("li").find(".hide").toggle("fast");
            });

        $(".sub-project-counter").each(function () {
            const $this = $(this);
            const counter = $this.closest(".org-li").find(".project-ul > .user-li").length || "";

            $this.text(counter);
        });
    }

    /**
     * 즐겨찾기 요청이 실패했을 때 알림창에 보일 이유를 돌려준다. 서버 응답이 JSON(`{"reason": ...}`)이면 `reason`이고, JSON이 아닌
     * 짧은 글(400의 `Wrong project id` 등)이면 그 글을 쓴다. HTML이나 아주 긴 본문(로그인하지 않은 403, 500 화면)이면 본문 대신 상태 문구를 쓴다.
     * v1.6은 `JSON.parse`를 바로 불러 JSON이 아닌 응답이면 예외가 나서 알림창도 뜨지 않고 아무 반응이 없었다(shell-F20, issue-F3).
     *
     * @param {{responseText?: string, statusText?: string, status?: number}} failure 실패한 요청
     * @returns {string} 알림창에 보일 이유
     */
    function failureReason(failure) {
        const text = (failure && failure.responseText) || "";
        try {
            const reason = JSON.parse(text).reason;
            if (reason !== undefined && reason !== "") return reason;
        } catch (e) { /* JSON이 아니다. 아래에서 본문이나 상태 문구를 쓴다 */ }
        if (text && text.length <= 200 && text.indexOf("<") < 0) return text;
        return String((failure && (failure.statusText || failure.status)) || "");
    }

    function isShortcutKeyPressed(event) {
        const sKey = (event.originalEvent || event).key;
        return (!event.metaKey && (sKey === "f" || sKey === "ㄹ"))     // keypress의 key => f, ㄹ(한글 자모 U+3139)
            && $(':focus').length === 0;                        // avoid already somewhere focused state
    }

    /** 저장소에 쓰고 읽는다. 저장소를 쓸 수 없는 환경(비공개 창 등)에서도 화면은 동작해야 하므로 실패는 무시한다. */
    function remember(key, value) {
        try { localStorage.setItem(key, value); } catch (ignored) { /* 기억만 못 할 뿐이다 */ }
    }

    function recall(key) {
        try { return localStorage.getItem(key); } catch (ignored) { return null; }
    }

    // 맥락 사이드바가 있는 화면은 덮는 패널(`#mySidenav`)을 치우므로(shell/shortcuts.ts) 여닫을 것도 기억할 것도 없다
    function closeSidebar($sidebar) {
        if ($sidebar.length === 0) {
            return;
        }
        // jQuery의 width()는 테두리 폭을 더해 적으므로(닫아도 2px이 남는다) css()로 적는다
        $sidebar.removeClass("open").css({ width: "0", border: "none" });
        remember(OPEN_STATE_KEY, "false"); // A-491: v1.6의 `shallWeOpenLeftNavigation`처럼 열림 상태를 기억한다
    }

    function openSidebar($sidebar, restoring = false) {
        if ($sidebar.length === 0) {
            if (!restoring) openShortcuts();
            return;
        }
        $sidebar.addClass("open"); // 닫힌 패널은 CSS가 숨긴다. 검색란에 초점을 주기 전에 붙인다
        // 720px is a criteria to distinguish small devices
        if (!restoring) remember(OPEN_STATE_KEY, "true");
        if (viewSize > PIXEL_CRITERIA_FOR_SMALL_DEVICE) {
            $sidebar.css({ width: SIDE_BAR_DEFAULT_WIDTH, border: "1px solid #ccc" });
            if (!restoring) $(".search-input").focus(); // 화면을 열 때 이어서 열 때는 입력란이 포커스를 빼앗지 않게 한다
        } else {
            $sidebar.css({ width: "100vw", border: "1px solid #ccc" });
        }
        // A-490: 패널은 본문 위에 덮이므로 본문 열 너비(.main-stream)를 줄이지 않는다.
    }

    /**
     * 사이드바 안에 옮겨 둔 바로가기를 보이고 검색란에 초점을 준다. 바로가기는 사이드바의 선택 단추로 보기를 바꿔야 나타나고(shell/shortcuts.ts),
     * 접힌 사이드바와 좁은 화면의 닫힌 서랍 안에서는 보이지 않으므로 먼저 연다.
     */
    function openShortcuts() {
        const name = recall(ACTIVE_TAB_KEY);
        const button = document.querySelector(`[data-shell-switch="${TAB_NAMES.includes(name) ? name : TAB_NAMES[0]}"]`);
        if (!button) {
            return;
        }
        if (document.documentElement.getAttribute("data-sidebar") === "collapsed" && window.matchMedia("(min-width: 992px)").matches) {
            document.querySelector("[data-shell-sidebar-toggle]")?.click();
        }
        const sidebar = button.closest("nav.shell-sidebar");
        if (sidebar && window.matchMedia("(max-width: 991.98px)").matches) {
            // 서랍은 다 열리면 자신에게 초점을 옮기므로 그 뒤에 검색란으로 옮긴다
            sidebar.addEventListener("shown.bs.offcanvas", () => { $(".search-input").focus(); }, { once: true });
            bootstrap.Offcanvas.getOrCreateInstance(sidebar).show();
        }
        button.click();
        $(".search-input").focus();
    }

    /** 마지막에 고른 탭을 활성으로 만든다. 기억한 값이 없으면 서버가 그린 처음 상태(즐겨찾기)를 그대로 둔다. */
    function restoreActiveTab() {
        const name = recall(ACTIVE_TAB_KEY);
        if (!TAB_NAMES.includes(name)) return;
        // 본문 화면의 탭도 `.nav-tabs`이므로 바로가기 메뉴 안에서만 고른다
        const $tabs = $(".right-menu > .nav-tabs");
        $tabs.find("li > a.active").removeClass("active");
        $tabs.find("." + name + " > a").addClass("active");
        // 바깥 탭(즐겨찾기, 프로젝트, 최근 읽은 이슈)만 바꾼다. 안쪽 하위 탭(최근 방문 등)의 active까지 지우면 목록 줄이 숨는다.
        $("#usermenu-tab-content-list > .tab-pane.active").removeClass("active");
        $("#" + name).addClass("active");
    }

    /** 별 단추의 모양과 화면 읽기 도구에 알리는 상태(`aria-pressed`)를 함께 바꾼다. */
    function showStar($star, starred) {
        $star.attr("aria-pressed", String(starred)).find("i").toggleClass("starred", starred);
    }

    /**
     * 즐겨찾기를 뒤집고 서버가 답한 상태를 별에 보인다. 답이 오기 전에 다시 누른 것은 보내지 않는다.
     *
     * @param {jQuery} $star 누른 별
     * @param {string} url 뒤집기 주소
     * @param {function(object)} [done] 성공했을 때 응답을 받아 할 일
     */
    function toggleStar($star, url, done) {
        sendOnce($star[0], async () => {
            beginStars();
            let data;
            try {
                data = await yona.http.post(url);
            } catch (failure) {
                $yona.alert(Messages("common.updateFailed", $yona.escapeHtml(failureReason(failure))));
                return;
            }
            beginStars();
            showStar($star, !!data.favored);
            done?.(data);
        });
    }

    // This method intended to sync sub tab list of projects
    async function updateStar() {
        const isLatest = beginStars();
        let data;
        try {
            data = await yona.http.get(UsermenuGetFoveriteProjectsUrl);
        } catch (failure) {
            return; // 실패하면 별 표시를 그대로 둔다(예전에도 .fail 처리기가 없었다)
        }
        if (!isLatest()) {
            return;
        }
        $(".star-project").each(function () {
            showStar($(this), data.projectIds.includes($(this).data("projectId")));
        });
    }

});
