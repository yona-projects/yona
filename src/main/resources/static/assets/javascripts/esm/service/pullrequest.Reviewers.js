/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp.
 * https://yona.io
 **/

/**
 * 풀 리퀘스트 보기의 리뷰어 칸(추가 항목 X-27, decisions.md D-37).
 *
 * 수정 권한이 있으면 리뷰를 요청할 사람을 원격 검색 선택 상자(`#review-request`)로 고르는 즉시 Ajax로 요청하고, 대기 중인 사람 옆의 취소 단추(`.review-cancel`)와
 * 리뷰한 사람 옆의 다시 요청 단추(`.review-rerequest`)도 Ajax로 보낸다. 성공하면 알림창(toast)으로 알리고 화면을 다시 불러오지 않고
 * 리뷰 영역(`#review-area`)과 타임라인만 새로 읽어 바꾼다.
 *
 * 주소는 `#review-request`의 데이터 속성(`data-request-url`, `data-candidates-url`, `data-timeline-url`)과 단추의 `data-url`, `data-reviewer`에 있다.
 */

import { contentReplaced } from "../content.js";
import { latestRequest, sendOnce } from "../util.js";
import { refreshTimeline } from "./pullrequest.Timeline.js";

// ES 모듈은 문서 분석이 끝난 뒤 DOMContentLoaded 전에 실행된다. 아래 처리기는 문서 전체(`document`)나 준비 완료 시점에 단다.
function formatter(result) {
    // 이름과 아이디는 사용자가 정한 글자이므로 이스케이프해서 넣는다
    const esc = (value) => $yona.escapeHtml(value);
    if (!result.avatarUrl) {
        return '<div>' + esc(result.name) + '</div>';
    }
    return '<div class="usf-group" title="' + esc(result.name) + ' ' + esc(result.loginId) + '">' +
        '<span class="avatar-wrap smaller"><img src="' + esc(result.avatarUrl) + '" width="20" height="20"></span>' +
        '<strong class="name">' + esc(result.name) + '</strong>' +
        '<span class="loginid">' + esc(result.loginId) + '</span></div>';
}
function failed(xhr) {
    $yona.notify(Messages("error.failedTo", Messages("pullRequest.review.area.title"), xhr.status, xhr.statusText));
}

/** 거듭 읽을 때 앞 요청의 늦은 응답이 새 리뷰 영역을 덮지 않게 한다. */
const beginReview = latestRequest();

/** 변경 뒤 리뷰 영역과 타임라인만 다시 읽는다. */
function refresh(timelineUrl) {
    const isLatest = beginReview();
    yona.http.get(window.location.href, (html) => {
        if (!isLatest()) {
            return;
        }
        // 읽어 온 문서는 DOMParser로 읽어 스크립트를 실행하지 않는다. `#review-area`가 없으면(로그인 화면 등) 바꾸지 않고, 선택 상자도 그대로이므로 다시 묶지 않는다
        const fresh = new DOMParser().parseFromString(html, "text/html").querySelector("#review-area");
        if (fresh) {
            fresh.querySelectorAll("script").forEach((script) => { script.remove(); });
            $("#review-area").html(fresh.innerHTML);
            contentReplaced($("#review-area")[0]);
            bindRequestBox();
        }
    });
    refreshTimeline(timelineUrl);
}

/** 요청을 보내고 성공하면 [done]을, 실패하면 알린 뒤 [undo]를 부른다. */
async function send(url, data, done, undo) {
    try {
        await yona.http.ajax(url, {method: "POST", dataType: "json", contentType: "application/json", data: JSON.stringify(data || {})});
    } catch (xhr) {
        failed(xhr);
        undo?.();
        return;
    }
    done();
}

function timelineUrl() {
    return $("#review-request").data("timeline-url");
}

function bindRequestBox() {
    const $box = $("#review-request");
    if (!$box.length) {
        return;
    }
    $box.select2({
        minimumInputLength: 1,
        allowClear: true,
        ajax: yona.ui.Select2.userSearch($box.data("candidates-url"), false),
        templateResult: yona.ui.Select2.userTemplate(formatter),
        templateSelection: yona.ui.Select2.userTemplate(formatter),
        escapeMarkup: function (m) { return m; }
    });
    $box.on("change", (evt) => {
        const loginId = $box.val();
        if (!loginId) {
            return;
        }
        send($box.data("request-url"), {reviewer: loginId}, () => {
            $yona.notify(Messages("pullRequest.review.request.done"), 3000);
            refresh(timelineUrl());
        }, () => { yona.ui.Select2.restoreValue($box, loginId, null); }); // 비워야 같은 사람을 다시 고를 수 있다
    });
}

$(() => {
    if (!$("#review-area").length) {
        return;
    }
    bindRequestBox();

    // 취소와 다시 요청 단추는 영역을 다시 읽어도 동작하도록 문서에 위임한다
    $(document).on("click", "#review-area .review-cancel", function () {
        sendOnce(this, () => send($(this).data("url"), {}, () => {
            $yona.notify(Messages("pullRequest.review.request.cancelled"), 3000);
            refresh(timelineUrl());
        }));
    });
    $(document).on("click", "#review-area .review-rerequest", function () {
        sendOnce(this, () => send($(this).data("url"), {reviewer: $(this).data("reviewer")}, () => {
            $yona.notify(Messages("pullRequest.review.request.done"), 3000);
            refresh(timelineUrl());
        }));
    });
});
