/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

import { register } from "./namespace.js";
import { debounce, refreshMessage } from "./util.js";

/** 입력란마다 마지막으로 보낸 조회의 번호이다. 초점이 들어올 때마다 처리기를 새로 걸므로 입력란을 기준으로 센다. */
const lastRequests = new WeakMap();

function findNotiReceiversHandler($textarea, url) {
    const MAX_DISPLAY = 10
    const DEBOUNCE_DURATION = 1000;

    findNotiReceivers();

    // 초점이 들어올 때마다 부르므로 앞의 처리기를 떼고 건다
    $textarea.off('keyup.receiverList').on('keyup.receiverList', debounce(() => findNotiReceivers(), DEBOUNCE_DURATION));

    async function findNotiReceivers() {
        const parentCommentId = $textarea.closest("form").find(".parentCommentId").val()
        // 늦게 온 앞 조회의 응답이 새 목록을 덮지 않도록 마지막 조회의 응답만 쓴다
        const requestNumber = (lastRequests.get($textarea[0]) || 0) + 1;
        lastRequests.set($textarea[0], requestNumber);
        const isLast = () => lastRequests.get($textarea[0]) === requestNumber;

        let data;
        try {
            data = await yona.http.ajax({
                method: "POST",
                url: url,
                contentType: "application/json",
                data: JSON.stringify({ comment: $textarea.val(), parentCommentId: parentCommentId || "" }),
            });
        } catch (jqXHR) {
            if (isLast()) {
                $yona.showAlert(refreshMessage(jqXHR));
            }
            return;
        }
        NProgress.done();
        // v1.6는 `&&`라 응답이 비어 있으면 오히려 오류가 났다(C009)
        if (!isLast() || !data || !data.receivers) {
            return;
        }

        sortByName(data.receivers)

        // 이름은 사용자가 정한 글이므로 글자로만 넣는다
        const receivers = data.receivers.slice(0, MAX_DISPLAY).map((user) =>
            $("<span>").attr("title", `${user.name} @${user.loginId}`).text(user.pureNameOnly));
        if (data.receivers.length > MAX_DISPLAY) {
            receivers.push($("<span>").text(`+${data.receivers.length - MAX_DISPLAY}`));
        }

        // Display notification receivers
        $textarea.closest("form").find(".notification-receiver-list").empty().append(receivers);
    }

    function sortByName(receivers) {
        receivers.sort((a, b) => {
            const nameA = a.name.toUpperCase(); // ignore upper and lowercase
            const nameB = b.name.toUpperCase(); // ignore upper and lowercase
            if (nameA < nameB) {
                return -1;
            }
            if (nameA > nameB) {
                return 1;
            }
            return 0;
        });
    }
}


function unbindFindNotiReceiversHandler($textarea) {
    $textarea.off('keyup.receiverList')
}

// 템플릿의 인라인 스크립트가 전역 이름으로 부른다
register("findNotiReceiversHandler", findNotiReceiversHandler);
register("unbindFindNotiReceiversHandler", unbindFindNotiReceiversHandler);
