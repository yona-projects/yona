/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

import { releaseIfStayed, savesFinished } from "./util.js";

// ES 모듈은 문서 분석이 끝난 뒤 DOMContentLoaded 전에 실행되며, 아래 준비 완료 처리기는 그때 등록되어 문서가 준비되면 돈다.
$(() =>{

    "use strict";

    const elements = {};

    /**
     * Initialize
     */
    function init(){
        _initElement();
        _attachEvent();
    }

    /**
     * Initialize element variables
     * @private
     */
    function _initElement(){
        elements.commentForm = $("#comment-form");
        elements.textarea = elements.commentForm.find("textarea");
    }

    /**
     * Attach event handlers
     */
    function _attachEvent(){
        elements.commentForm.submit(onSubmitCommentForm);
        $(window).on("keydown",  onKeydownWindow);
        $(window).on("beforeunload", onBeforeUnloadWindow);
        temporarySaveHandler(elements.textarea);
    }

    /**
     * Handles submit event of commentForm
     *
     * @returns {boolean}
     */
    function onSubmitCommentForm(event){
        event.preventDefault();
        const that = this;

        if(isOnSubmit()){
            return false;
        }

        if(isCommentBodyEmpty()){
            stopSubmit(); // "댓글 쓰고 이슈 닫기"였으면 그 표시를 지운다
            notifyEmptyBody();
            return false;
        }

        elements.commentForm.data("onsubmit", true);

        NProgress.start();

        const timer = elements.submitTimer = setTimeout(async () => {
            // 라벨 같은 저장이 끝나지 않았는데 등록하면 브라우저가 그 요청을 끊거나 이탈을 묻는다
            const isSaved = await savesFinished();
            if(elements.submitTimer !== timer){
                return; // 기다리는 동안 Esc로 그만두었다
            }
            if(!isSaved){
                stopSubmit(); // 저장하지 못했다는 알림을 볼 수 있게 화면을 옮기지 않는다
                return;
            }
            if(isCommentBodyEmpty()){
                stopSubmit(); // 기다리는 동안 글을 지웠다
                notifyEmptyBody();
                return;
            }
            // 실제로 올릴 때만 초안을 지우고 저장하지 않게 한다. 빈 글이라 막히거나 Esc로 그만두었으면 계속 쓸 수 있어야 한다
            removeCurrentPageTemprarySavedContent();
            elements.textarea.off("keyup.draft");
            elements.isDraftOff = true;
            cancelAllDraftTimers();
            releaseIfStayed(() => {
                if(elements.submitTimer === timer){ // Esc로 그만두고 다시 등록했으면 그 등록을 멈추지 않는다
                    stopSubmit();
                }
            });
            that.submit();
        }, 300);
    }

    function notifyEmptyBody(){
        $yona.notify(Messages("post.comment.empty"), 3000);
        elements.textarea.focus();
    }

    /** 제출을 그만두고 다시 쓰고 등록할 수 있게 한다. 이슈의 상태까지 바꾸려던 것이면 그 표시도 지워 다음 등록이 상태를 바꾸지 않게 한다. */
    function stopSubmit(){
        clearTimeout(elements.submitTimer);
        elements.submitTimer = null;
        NProgress.done();
        elements.commentForm.data("onsubmit", false);
        elements.commentForm.find("[name=withStateTransition]").val("");
        if(elements.isDraftOff){
            elements.isDraftOff = false;
            temporarySaveHandler(elements.textarea, false);
        }
    }

    /**
     * Returns true if comment body is empty
     * Space characters(\s) will be excluded from count string length.
     *
     * @returns {boolean}
     */
    function isCommentBodyEmpty(){
        return !(elements.textarea.val().trim().length);
    }

    /**
     * Returns true if comment form is marked as "onsubmit"
     *
     * @returns {*}
     */
    function isOnSubmit(){
        return elements.commentForm.data("onsubmit");
    }

    /**
     * Handles keydown event of window
     * 등록을 누른 뒤 Esc를 누르면 아직 보내지 않은 제출을 그만두고 진행 표시를 걷는다. 이미 보낸 요청은 브라우저가 Esc로 취소한다.
     *
     * @param evt
     */
    function onKeydownWindow(evt){
        if (isEscapeKeyPressed(evt) && isOnSubmit()){
            stopSubmit();
        }
    }

    /**
     * Handles beforeunload event of window
     * In case of commentBody is not empty, show confirm to exit page.
     * Browser will shows confirm dialog with returned message string.
     */
    function onBeforeUnloadWindow(){
        if(!isCommentBodyEmpty() && !isOnSubmit()){
            return Messages("common.comment.beforeunload.confirm");
        }
    }

    /**
     * Returns whether ESC has pressed from event
     *
     * @param weEvt
     * @returns {boolean}
     */
    function isEscapeKeyPressed(evt){
        return $yona.isEscapeKey(evt);
    }

    init();
});
