/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

import { register } from "./namespace.js";
import { onContent } from "./content.js";
import { failureKey } from "./util.js";

const Comment = (function(){
    const htElement = {};

    /**
     * initialize
     * @param {Hash Table} htOptions
     */
    function _init(htOptions){
        _initElement(htOptions || {});
        _attachEvent();
    }

    /**
     * initialize element variables
     */
    function _initElement(htOptions) {
        htElement.welContainer = $(htOptions.sContainer || '#comments');
        htElement.welDeleteModal = $(htOptions.sDeleteModal || '#comment-delete-modal');
        htElement.welDeleteConfirmBtn = $(htOptions.sDeleteConfirm || '#comment-delete-confirm');
    }

    /**
     * attach event handler
     */
    function _attachEvent() {
        htElement.welContainer.on('click', '[data-toggle="comment-delete"]', _openDeleteModal);
        htElement.welDeleteConfirmBtn.on('click', _onClickDeleteConfirm);
        htElement.welContainer.on('click', '[data-toggle="comment-edit"]', _toggleEditForm);
        htElement.welContainer.on('click', '.ybtn-cancel', _toggleEditForm);

        // 타임라인을 다시 읽으면 수정 폼이 새로 그려지므로 새 영역에도 건다
        onContent((root) => {
            $(root).find('[id^=comment-editform-]').each((i, item) => {
                temporarySaveHandler($(item).find('textarea'), false);
            });
        });
    }

    /**
     * 삭제 확인창의 "예" 단추: 삭제 단추를 눌렀을 때 정해 둔 주소로 삭제를 요청한다
     */
    function _onClickDeleteConfirm(weEvt) {
        weEvt.preventDefault();
        weEvt.stopPropagation();
        yona.Request.send('delete', htElement.deleteUrl).then((result) => {
            if (!result.ok) {
                // 확인 창이 떠 있으면 알림이 가려진다
                bootstrap.Modal.getOrCreateInstance(htElement.welDeleteModal[0]).hide();
                $yona.alert(Messages(failureKey(result.status)));
            }
        });
    }

    function _toggleEditForm(){
        const commentId = $(this).data("commentId");

        const $editForm = $('#comment-editform-' + commentId).toggle();
        $('#comment-body-' + commentId).toggle();
        $("[data-bs-toggle='popover']").each(function(){ bootstrap.Popover.getOrCreateInstance(this); });
        // 고치는 동안에는 그 댓글의 답글 단추를 숨긴다
        // 마우스를 올려 나타나던 중이거나 차례를 기다리는 효과가 남아 있으면 숨긴 뒤에 다시 나타나므로 먼저 비운다
        $editForm.closest(".comment").find(".add-a-comment").stop(true, true).toggle($editForm.css("display") === "none");
        autosize.update($('textarea'));
    }

    /**
     * open delete modal
     */
    function _openDeleteModal() {
        htElement.deleteUrl = $(this).data('requestUri');
        bootstrap.Modal.getOrCreateInstance(htElement.welDeleteModal[0]).show();
    }

    return {
        "init"  : _init,
    };
})();

register("yona.Comment", Comment);
