/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp.
 * https://yona.io
 **/

/**
 * 풀 리퀘스트 보기의 담당자와 라벨 선택(추가 항목 X-14, decisions.md D-34).
 *
 * 이슈 화면처럼 선택하는 즉시 Ajax로 보내고 화면을 다시 불러오지 않는다. 알림창(toast)으로 알리고 타임라인만 다시 불러온다.
 * - 담당자: `yona.issue.Assginee.js`와 같은 원격 검색 선택 상자(후보는 프로젝트 단위 API). 지우면 담당자를 해제한다.
 * - 라벨: `yona.issue.View.js`의 일괄 변경처럼 붙인 라벨과 뗀 라벨의 번호만 보낸다.
 *
 * 생성 폼(`data-mode="form"`)에서는 아직 풀 리퀘스트가 없으므로 선택 상자만 꾸미고 고른 값은 폼과 함께 보낸다.
 *
 * 주소는 `#pr-meta`의 데이터 속성(`data-assignees-url`, `data-labels-url`, `data-timeline-url`, `data-candidates-url`)에 있다.
 */

import { contentReplaced } from "../content.js";

// ES 모듈은 문서 분석이 끝난 뒤 DOMContentLoaded 전에 실행된다. 아래 처리기는 문서 전체(`document`)나 준비 완료 시점에 단다.
function formatter(result) {
    if (!result.avatarUrl) {
        return '<div>' + $yona.escapeHtml(result.name) + '</div>';
    }
    const tplUserItem = $("#tplSelect2FormatUser").text() || '<div class="usf-group" title="{{name}} {{loginId}}">' +
        '<span class="avatar-wrap smaller"><img src="{{avatarURL}}" width="20" height="20"></span>' +
        '<strong class="name">{{name}}</strong>' +
        '<span class="loginid">{{loginId}}</span></div>';
    return $yona.render(tplUserItem, {"avatarURL": result.avatarUrl, "name": result.name, "loginId": result.loginId});
}

function matcher(params, data) {
    const term = (params.term || "").trim().toLowerCase();
    if (term === "") {
        return data;
    }
    const loginId = (typeof data.loginId !== "undefined") ? data.loginId.toLowerCase() : "";
    return ((loginId.indexOf(term) > -1) || ((data.text || "").toLowerCase().indexOf(term) > -1)) ? data : null;
}

/** 바뀐 선택 항목들의 `id`만 모은다. 없으면 `undefined`이다. */
function idsOf(items) {
    const ids = items.map((item) => { return item.id; }).filter(Boolean);
    return ids.length > 0 ? ids : undefined;
}

$(() => {
    const $meta = $("#pr-meta");
    if (!$meta.length) {
        return;
    }
    const formMode = $meta.data("mode") === "form";
    const urls = {
        assignees: $meta.data("assignees-url"),
        labels: $meta.data("labels-url"),
        timeline: $meta.data("timeline-url"),
        candidates: $meta.data("candidates-url")
    };

    /** 변경 뒤 타임라인 줄만 다시 불러오고 라벨 상자의 글자색을 다시 맞춘다. */
    function refreshTimeline() {
        yona.http.get(urls.timeline, (html) => {
            let $comments = $("#comments");
            if (!$comments.length) {
                $comments = $('<ul class="comments" id="comments"></ul>').appendTo(".board-comment-wrap");
            }
            $comments.html(html);
            $comments.find(".event > .label").each(function () {
                const $label = $(this);
                $label.removeClass("dimgray white").addClass($yona.getContrastColor($label.css("background-color")));
            });
            contentReplaced($comments[0]);
        });
    }

    function failed(title, xhr) {
        $yona.notify(Messages("error.failedTo", title, xhr.status, xhr.statusText));
    }

    // 담당자
    const $assignee = $("#assignee");
    if ($assignee.length) {
        $assignee.select2({
            minimumInputLength: 0,
            allowClear: true,
            ajax: yona.ui.Select2.userSearch(urls.candidates),
            templateResult: yona.ui.Select2.userTemplate(formatter),
            templateSelection: yona.ui.Select2.userTemplate(formatter),
            matcher: matcher,
            escapeMarkup: function (m) { return m; }
        });

        let savedAssignee = $assignee.val();
        $assignee.on("change", async () => {
            if (formMode) { return; }
            const loginId = $assignee.val();
            let response;
            try {
                response = await yona.http.ajax(urls.assignees, {
                    method: "POST",
                    dataType: "json",
                    contentType: "application/json",
                    data: JSON.stringify({assignees: loginId ? [loginId] : []})
                });
            } catch (xhr) {
                failed(Messages("issue.assignee"), xhr);
                yona.ui.Select2.restoreValue($assignee, loginId, savedAssignee);
                return;
            }
            savedAssignee = loginId;
            $yona.notify(Messages("issue.assignee") + ": " + (response.assignee ? $yona.escapeHtml(response.assignee.name) : Messages("issue.noAssignee")), 3000);
            refreshTimeline();
        });
    }

    // 라벨
    $("#labelIds").on("change", async (evt) => {
        if (formMode) { return; }
        const data = {};
        const changes = yona.ui.Select2.selectionChanges(evt.target);
        const added = idsOf(changes.added);
        const removed = idsOf(changes.removed);
        if (added) { data.attachingLabelIds = added; }
        if (removed) { data.detachingLabelIds = removed; }
        try {
            await yona.http.ajax(urls.labels, {method: "POST", dataType: "json", traditional: true, data: data});
        } catch (xhr) {
            failed(Messages("issue.update.labelIds"), xhr);
            yona.ui.Select2.revertChanges(evt.target, changes);
            return;
        }
        $yona.notify(Messages("issue.update.labelIds"), 3000);
        refreshTimeline();
    });
});
