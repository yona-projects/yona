/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

import { register } from "../namespace.js";
import { sendOnce } from "../util.js";

// 파비콘 배지 도우미는 ES 모듈(esm/ui/Favicon.js)이라 문서 분석 중에는 아직 없다. 처음 쓸 때 만든다.
let favicon = null;

function getFavicon(){
    if(!favicon){
        favicon = new yona.ui.Favicon({
            position: 'up',
            bgColor: '#4183c4'
        });
    }
    return favicon;
}

function detectPageChange(url){
    let issueBodyChecksum = $("#issueBodyChecksum").val();
    let numOfComments = $("#numOfComments").val();
    const issueUpdateDate = $("#issueUpdateDate").val();

    const duration = 3000;

    runIntervalAction(detectChange, duration);

    ////////////////////////////////

    function runIntervalAction(fn, duration) {
        if (duration > 60 * 5 * 1000) {
            duration = 60 * 5 * 1000; // 5 min
        } else {
            duration = duration * 1.2
        }
        setTimeout(() =>{
            sendOnce(fn, fn); // 응답이 간격보다 늦으면 이번 차례는 건너뛴다. 겹치면 같은 변경을 두 번 알린다
            runIntervalAction(fn, duration);
        }, duration);
    }

    async function detectChange(){
        let data;
        try {
            data = await yona.http.ajax({
                method: "POST",
                url: url,
                contentType: "application/json",
                data: JSON.stringify({
                    issueBodyChecksum: issueBodyChecksum,
                    numOfComments: numOfComments,
                    lastUpdateDate: issueUpdateDate
                }),
            });
        } catch (failure) {
            return; // 예전에도 실패 처리기가 없어 조용히 넘어갔다
        }
        const added = data.numOfComments - numOfComments;
        if (added !== 0) {
            numOfComments = data.numOfComments;   // 지워진 만큼 기준도 낮춰야 그 뒤의 새 댓글을 알 수 있다
        }
        if (added === 1) {
            notifyChange(Messages("issue.changed.newComment", $yona.escapeHtml(data.commentAuthorName)));
        } else if (added > 1) {
            notifyChange(Messages("issue.changed.newComments"));
        }

        if (data.issueBodyChanged) {
            issueBodyChecksum = data.issueBodyChecksum;
            notifyChange(Messages("issue.changed.updated"));
        }
    }

    /** 바뀐 내용을 새로 고침 링크와 함께 알리고 탭 아이콘에 배지를 단다. */
    function notifyChange(title) {
        $yona.notify(`<a href="javascript:location.reload(true)" class="reload-page-link">${Messages("issue.changed.reload")}</a>`, 0, title);
        getFavicon().badge('N');
    }
}

// 템플릿의 인라인 스크립트와 다른 모듈이 전역 이름으로 부른다
register("detectPageChange", detectPageChange);
