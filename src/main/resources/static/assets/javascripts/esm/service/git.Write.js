/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

import { register } from "../namespace.js";
import { failureMessage, latestRequest } from "../util.js";

const Write = function(options){

    const vars = {};
    const elements = {};

    /**
     * initialize
     */
    function _init(options){
        _initVar(options);
        _initElement(options);
        _attachEvent();
        _initFileUploader();
    }

    /**
     * initialize variables
     */
    function _initVar(options) {
        vars.mergeResult = {};
        vars.isMerging = false;
        vars.beginMerge = latestRequest();
        vars.mergeResultURL = options.mergeResultURL;
        vars.isEditing = options.isEditing === true;
        vars.tplFileItem = $('#tplAttachedFile').text();
        vars.uploaderId = null;
    }

    /**
     * initialize element variables
     */
    function _initElement(options){
        elements.form  = $("form.nm");
        elements.title = $('#title');
        elements.body  = $('textarea[data-editor-mode="content-body"]');

        elements.fromProject = options.fromProject;
        elements.fromBranch  = options.fromBranch;
        elements.toProject   = options.toProject;
        elements.toBranch    = options.toBranch;
        elements.state       = options.state;

        elements.uploader = $("#upload");
        elements.numOfCommits = $("#numOfCommits");
        elements.commits = $("#__commits");
        elements.status = $("#status");
    }

    /**
     * attach event handlers
     */
    function _attachEvent(){
        elements.form.on("submit", _onSubmitForm);
        elements.title.on("keyup", _onKeyUpInput);
        elements.body.on("keyup", _onKeyUpInput);

        // onChangeProject
        elements.fromProject.on("change", _onChangeProject);
        elements.toProject.on("change", _onChangeProject);

        // onChangeBranch
        elements.fromBranch.on("change", _checkMergeResult);
        elements.toBranch.on("change", _checkMergeResult);

        $(document.body).on("click", "button.moreBtn", function(){
            $(this).next("pre.commitMsg.desc").toggleClass("hidden");
        });

        // 되살린 초안은 사용자가 쓴 글이므로 병합 결과의 본문으로 덮어쓰지 않는다
        const initialBody = elements.body.val();
        temporarySaveHandler(elements.body);
        vars.isDraftRestored = elements.body.val() !== initialBody;

        if(elements.state === "OPEN") {
            _checkMergeResult();
        }
    }

    /**
     * "keyup" event handler of inputTitle, inputBody.
     * Mark as user has typed on this input, and detach this event handler.
     * Ignore if the pressed key is ENTER.
     *
     * @param {Wrapped Event} evt
     */
    function _onKeyUpInput(evt){
        if(!$yona.isEnterKey(evt)){
            $(evt.target).data("isUserHasTyped", true)
                         .off("keyup", _onKeyUpInput);
        }
    }

    /**
     * Reload page with changed fromProjectId, toProjectId query string.
     *
     * @private
     */
    function _onChangeProject(){
        const data = _getFormValue();

        location.search = "?fromProjectId=" + data.fromProjectId + "&toProjectId=" + data.toProjectId;
    }

    /**
     * Request merge result with changed branch.
     * 브랜치를 거듭 바꾸면 요청이 겹치므로 마지막 요청의 응답만 화면과 제출 검사에 쓴다. 기다리는 동안에는 앞 브랜치의 결과로 제출하지 못한다.
     *
     * @private
     */
    async function _checkMergeResult(){
        const data = _getFormValue();
        const isLatest = vars.beginMerge();
        vars.mergeResult = {};
        vars.isMerging = !!(data.fromBranch && data.toBranch);

        if(!vars.isMerging){
            if(vars.isEditing){ // 지운 브랜치의 요청이다. 확인 중이라는 안내를 남기지 않는다
                _showMergeResult({"message": Messages("pullRequest.diff.noChanges"), "cssClass": "alert-info"});
            }
            NProgress.done();
            return;
        }

        _showMergeResult({"message" : Messages("pullRequest.is.merging")});

        NProgress.start();

        try {
            let resultHTML;
            try {
                resultHTML = await yona.http.ajax(vars.mergeResultURL, {
                    "data": data
                });
            } catch (failure) {
                if(isLatest()){
                    _onErrorMergeResult(failure);
                }
                return;
            }
            if(isLatest()){
                _onSuccessMergeResult(resultHTML);
            }
        } finally {
            if(isLatest()){
                vars.isMerging = false;
                NProgress.done();
            }
        }
    }

    /**
     * On success to load mergeResult
     * Fill element.commits and form field title/body.
     * and show result with parsing responded HTML.
     *
     * @param resultHTML
     * @private
     */
    function _onSuccessMergeResult(resultHTML){
        elements.commits.html(resultHTML);
        vars.mergeResult = _getMergeResultData();
        _showMergeResult(vars.mergeResult);
        _fillFormTitleBody(vars.mergeResult);
    }

    /**
     * Returns merge result data to show.
     * {@code container} relative data relies on views/git/partial_merge_result.scala.html
     *
     * @returns {{cssClass: string, message: *, isConflict: boolean, numOfCommits: Number, title: *, body: *}}
     * @private
     */
    function _getMergeResultData(){
        const container = $("#mergeResult");
        const data = {
            "cssClass"    : "alert-info",
            "message"     : Messages("pullRequest.diff.noChanges"),
            "isConflict"  : (container.attr("data-conflict") === "true"),
            "numOfCommits": parseInt(container.attr("data-commits"), 10),
            "title"       : container.attr("data-pullrequest-title"),
            "body"        : container.attr("data-pullrequest-body")
        };

        if(data.numOfCommits > 0){
            data.message  = data.isConflict ? Messages("pullRequest.is.not.safe") : Messages("pullRequest.is.safe");
            data.cssClass = data.isConflict ? "alert-danger" : "alert-success";
        }

        return data;
    }

    function _showMergeResult(mergeResult){
        elements.status.removeClass("alert-success alert-danger alert-info alert-warning")
                           .addClass(mergeResult.cssClass)
                           .html(mergeResult.message);

        elements.numOfCommits.html(mergeResult.numOfCommits || "");
    }

    /**
     * Fill form input title and body with merge result data
     * if user doesn't have typed. 초안을 되살린 본문은 채우지 않는다.
     *
     * @param data
     * @private
     */
    function _fillFormTitleBody(data){
        const isUserHasTyped = elements.title.data("isUserHasTyped") ||
                             elements.body.data("isUserHasTyped");

        if(!isUserHasTyped){
            elements.title.val(data.title);
            if(!vars.isDraftRestored){
                elements.body.val(data.body);
            }
        }
    }

    /**
     * On error occurs to get merge result.
     * Show error message and response status.
     *
     * @param res
     * @private
     */
    function _onErrorMergeResult(res){
        _showMergeResult({
            "message" : res.gated ? failureMessage(res) : Messages("pullRequest.error.newPullRequestForm", res.status, res.statusText),
            "cssClass": "alert-danger"
        });
        _fillFormTitleBody({"title":"", "body":""});
    }

    /**
     * "submit" event handler of the form.
     * Returns false if validate fails. 검사를 통과해 제출하면 초안을 지운다.
     *
     * @returns {Boolean}
     * @private
     */
    function _onSubmitForm(){
        if(!_validateForm()){
            return false;
        }

        // 기다리던 저장도 취소해야 응답을 기다리는 동안 초안이 되살아나지 않는다
        cancelAllDraftTimers();
        removeCurrentPageTemprarySavedContent();

        return true;
    }

    /**
     * Validate form before submit
     *
     * @returns {boolean}
     * @private
     */
    function _validateForm(){
        // 이미 만든 요청의 제목과 본문은 보낼 커밋이 없거나 병합을 확인하지 못해도 고친다. 병합되거나 닫힌 요청은 확인하지도 않는다
        if(vars.isMerging && !vars.isEditing){
            $yona.alert(Messages("pullRequest.is.merging"));
            return false;
        }

        // Check whether is commit exists to send
        if(!vars.mergeResult.numOfCommits && !vars.isEditing){
            $yona.alert(Messages("pullRequest.diff.noChanges"));
            return false;
        }

        // Show confirm dialog in case of conflict
        if(vars.mergeResult.isConflict && !vars.mergeResult.forceSubmit){
            $yona.confirm(Messages("pullRequest.ignore.conflict"), (data) =>{
                if(data.nButtonIndex === 1){
                    vars.mergeResult.forceSubmit = true;
                    elements.form.submit();
                }
            });
            return false;
        }

        // Check whether required field is empty
        // 수정 화면의 브랜치는 바꿀 수 없고, 지운 브랜치이면 비어 있다. 숨은 입력란이 원래 값을 보낸다
        const requiredField = vars.isEditing ? {"title": _getFormValue().title} : _getFormValue();

        for(const fieldName in requiredField){
            if(requiredField[fieldName].length === 0){
                $yona.alert(Messages("pullRequest." + fieldName + ".required"));
                return false;
            }
        }

        return true;
    }

    /**
     * initialize fileUploader
     */
    function _initFileUploader(){
        if(vars.uploaderId){
            vars.attachments.destroy();
            yona.Files.destroyUploader(vars.uploaderId);
            vars.uploaderId = null;
        }

        const oUploader = yona.Files.getUploader(elements.uploader, elements.body);

        if(oUploader){
            vars.uploaderId = oUploader.attr("data-namespace");
            vars.attachments = new yona.Attachments({
                "elContainer"  : elements.uploader,
                "elTextarea"   : elements.body,
                "sTplFileItem" : vars.tplFileItem,
                "sUploaderId"  : vars.uploaderId
            });
        }
    }

    function _getFormValue(){
        return {
            "title"      : (elements.title.val() || "").trim(),
            "fromProjectId": (elements.fromProject.val() || "").trim(),
            "toProjectId"  : (elements.toProject.val() || "").trim(),
            "fromBranch" : (elements.fromBranch.val() || "").trim(),
            "toBranch"   : (elements.toBranch.val() || "").trim()
        };
    }

    _init(options || {});
};

export default Write;

register("yona.git.Write", Write);
