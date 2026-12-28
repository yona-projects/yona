/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

import { register } from "../namespace.js";

const Write = function(htOptions){

    const htVar = {};
    const htElement = {};

    /**
     * initialize
     */
    function _init(htOptions){
        _initElement(htOptions || {});
        _initVar(htOptions || {});
        _attachEvent();

        _initFileUploader();
        htElement.welInputTitle.focus();
        htElement.welInputTitle.on('keydown', (e) => {
            if($yona.isEnterKey(e)) {
                e.preventDefault();
                htElement.welTextarea.focus();
            }
        });
    }

    /**
     * initialize variable
     */
    function _initVar(htOptions){
        htVar.sMode = htOptions.sMode || "new";
        htVar.sTplFileItem = htOptions.sTplFileItem || (htElement.welTplFileItem ? htElement.welTplFileItem.text() : "");
    }

    /**
     * initialize element variable
     */
    function _initElement(htOptions){
        htElement.welUploader = $(htOptions.elTarget || "#upload");
        htElement.welTextarea = $(htOptions.elTextarea || "#body");
        htElement.welTplFileItem = $('#tplAttachedFile');

        // Validate
        // 머리글의 검색 폼도 있으므로 본문 입력란이 든 폼만 고른다
        htElement.welForm = htElement.welTextarea.closest("form");
        htElement.welInputTitle = $("#title");
    }

    /**
     * attach event handler : for validate form
     */
    function _attachEvent(){
        htElement.welForm.submit(_onSubmitForm);

        temporarySaveHandler(htElement.welTextarea);

        htElement.welTextarea.on("focus", () =>{
            $(window).on("beforeunload", _onBeforeUnload);
        });
    }

    function _onBeforeUnload(){
        if($yona.getTrim(htElement.welTextarea.val()).length > 0){
            return Messages("post.error.beforeunload");
        }
    }

    /**
     * Validate form on submit
     */
    function _onSubmitForm(){
        if(htElement.welInputTitle.val() == ""){
            $yona.showAlert(Messages("post.error.emptyTitle"), () => {
                $("#title").focus();
            });
            return false;
        }

        $(window).off("beforeunload", _onBeforeUnload);

        // 기다리던 저장도 취소해야 응답을 기다리는 동안 초안이 되살아나지 않는다
        cancelAllDraftTimers();
        removeCurrentPageTemprarySavedContent();

        return true;
    }

    /**
     * initialize fileUploader
     */
    function _initFileUploader(){
        const oUploader = yona.Files.getUploader(htElement.welUploader, htElement.welTextarea);

        if(oUploader){
            (new yona.Attachments({
                "elContainer"  : htElement.welUploader,
                "elTextarea"   : htElement.welTextarea,
                "sTplFileItem" : htVar.sTplFileItem,
                "sUploaderId"  : oUploader.attr("data-namespace")
            }));
        }
    }

    _init(htOptions);
};

export default Write;

register("yona.board.Write", Write);
