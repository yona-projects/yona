/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp.
 * https://yona.io
 **/

/**
 * 풀 리퀘스트 보기의 타임라인(`#comments`)을 다룬다. 담당자와 라벨(`pullrequest.Meta.js`), 리뷰어(`pullrequest.Reviewers.js`)가 바뀐 뒤 함께 쓴다.
 */

import { register } from "../namespace.js";
import { onContent, contentReplaced } from "../content.js";

/**
 * 타임라인의 줄을 서버에서 다시 읽어 바꾼다. 이벤트가 하나도 없어 목록이 없으면 새로 만든다.
 *
 * @param {string} [url] 타임라인 조각의 주소. 없으면 아무것도 하지 않는다
 */
export function refreshTimeline(url) {
    if (!url) {
        return;
    }
    yona.http.get(url, (html) => {
        let $comments = $("#comments");
        if (!$comments.length) {
            $comments = $('<ul class="comments" id="comments"></ul>').appendTo(".board-comment-wrap");
        }
        $comments.html(html);
        contentReplaced($comments[0]);
    });
}

// 라벨 이벤트의 글자색을 배경색에 맞춘다. 밝은 라벨에서도 글자가 보이게 한다
onContent((root) => {
    $("#comments .event > .label").filter((i, label) => root.contains(label)).each((i, label) => {
        const $label = $(label);
        $label.removeClass("dimgray white").addClass($yona.getContrastColor($label.css("background-color")));
    });
});

register("yona.pullrequest.Timeline", { refreshTimeline });
