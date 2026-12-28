/**
 * Yobi, Project Hosting SW
 *
 * Copyright 2013 NAVER Corp.
 * http://yobi.io
 *
 * @author JiHan Kim
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { register } from "../namespace.js";
import { contentReplaced } from "../content.js";

const View = function(htOptions){

    const htVar = {};
    const htElement = {};

    /**
     * initialize
     * @param {Hash Table} htOptions
     */
    function _init(htOptions){
        _initVar(htOptions);
        _initElement(htOptions);
        _attachEvent();

        _initFileUploader();
        _initFileDownloader();
        _setStateUpdateTimer();
    }

    /**
     * initialize variables except HTML Element
     */
    function _initVar(htOptions){
        htVar.sTplFileItem = $('#tplAttachedFile').text();
        htVar.bCommentable = htOptions.bCommentable;
        htVar.sWatchUrl = htOptions.sWatchUrl;
        htVar.sUnwatchUrl = htOptions.sUnwatchUrl;

        htVar.sStateUrl = htOptions.sStateUrl;
        htVar.bStateUpdating = false;
        htVar.nStateUpdateTimer = null;
        htVar.nStateUpdateInterval = htOptions.nStateUpdateInterval || 10000; // 10sec
    }

    /**
     * initialize HTML Element variables
     */
    function _initElement(htOptions){
        htElement.welUploader = $("#upload");
        htElement.welTextarea = $('textarea[data-editor-mode="content-body"]');
        htElement.welAttachments = $(".attachments");
        htElement.welBtnWatch = $('#watch-button');
        htElement.welComment = $('#comments');
        htElement.welBtnHelp = $('#helpBtn');
        htElement.welMsgHelp = $('#helpMessage');
        htElement.welState = $("#state");
        htElement.welBtnAccept = $("#btnAccept");

        // 처음 그려진 상태와 비교한다. 첫 응답에서 같은 내용을 다시 그리면 펼쳐 둔 충돌 해결 안내가 닫힌다
        htVar.sStateHTML = _normalizeState(htElement.welState.html() || "");
    }

    /**
     * attach event handlers
     */
    function _attachEvent(){
        htElement.welBtnHelp.click((e) =>{
            e.preventDefault();
            htElement.welMsgHelp.toggle();
        });

        htElement.welBtnWatch.click((weEvt) => {
            const welTarget = $(weEvt.target);
            const bWatched = (welTarget.attr("data-watching") === "true");

            $yona.sendForm({
                "sURL": bWatched ? htVar.sUnwatchUrl : htVar.sWatchUrl,
                "fOnLoad": function(){
                    welTarget
                        .attr("data-watching", !bWatched)
                        .toggleClass('ybtn-watching')
                        .html(Messages(!bWatched ? "project.unwatch" : "project.watch")).blur();
                        
                    $yona.notify(Messages(bWatched ? "pullRequest.unwatch.start" : "pullRequest.watch.start"), 3000);
                }
            });
        });

        $("button.more").click(function(){
            $(this).next("pre").toggleClass("hidden");
        });

        $("a#toggle").click((weEvt) =>{
            weEvt.preventDefault();
            $("#outdatedCommits").toggle();
        });

        htElement.welComment.on('click','[data-toggle="more"]', function(){
          $(this).parent().next('p.desc').toggleClass('hide');
        });

        if (htVar.bCommentable) {
            yona.CodeCommentBox.init({
                fCallbackAfterHideCommentBox: function(welCommentBox) {
                    $('ul#comments').after(welCommentBox);
                },
                welDiff: htOptions.htDiff
            });
        }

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

    /**
     * initialize fileDownloader
     */
    function _initFileDownloader(){
        htElement.welAttachments.each((n, elContainer) =>{
            if(!$(elContainer).data("isYobiAttachment")){
                if(!$(elContainer).data("isYobiAttachment")){
                    (new yona.Attachments({"elContainer": elContainer}));
                }
            }
        });
    }

    /**
     * 상태 조각을 비교할 모양으로 바꾼다. 들여쓰기 차이와 `yona.Request`가 단추에 붙이는 손 모양 스타일은 내용이 아니므로 뺀다.
     *
     * @param {String} sHTML
     * @return {String}
     */
    function _normalizeState(sHTML){
        const elTemplate = document.createElement("template");
        elTemplate.innerHTML = sHTML;
        elTemplate.content.querySelectorAll("[data-request-method]").forEach((el) =>{ el.removeAttribute("style"); });
        return elTemplate.innerHTML.replace(/\s+/g, " ").replace(/> </g, "><").trim();
    }

    /**
     * update pullRequest state
     */
    async function _updateState(){
        if(htVar.bStateUpdating){
            return;
        }

        htVar.bStateUpdating = true;

        try {
            let oRes;
            try {
                oRes = await yona.http.get(htVar.sStateUrl);
            } catch (failure) {
                return; // 실패해도 다음 주기에 다시 시도한다(예전에도 실패 처리기가 없었다)
            }
            const sResult = oRes.html;

            // update state only HTML has changed
            const sStateHTML = _normalizeState(sResult);
            if(sStateHTML !== htVar.sStateHTML){
                htVar.sStateHTML = sStateHTML;
                htElement.welState.html(sResult);
                contentReplaced(htElement.welState[0]);
            }

            // update visiblitity of actrow buttons
            htElement.welBtnAccept.css("display", oRes.isConflict ? "none" : "inline-block");
            // 병합 방식 드롭다운(`#btnMergeOptions`)도 같은 상자 안에 있으므로 충돌이면 상자 전체를 숨긴다(수락 단추만 숨기면 방식 목록이 남아 열린다)
            $("#merge-box").css("display", oRes.isConflict ? "none" : "inline-block");
        } finally {
            htVar.bStateUpdating = false;
        }
    }

    /**
     * 풀 리퀘스트 상태를 일정 간격으로 자동 갱신한다.
     *
     * v1.6의 `yona.Interval`이 하던 "사용자 입력이 60초 동안 없으면 타이머를 멈추고,
     * 입력이 다시 오면 재개한다"는 규칙을 이 화면 안으로 옮긴 것이다(S-02, A-416).
     * 타이머는 계속 돌되 마지막 입력 후 60초가 지났으면 요청을 보내지 않고 건너뛴다.
     * 입력(scroll, mousedown, mousemove, keypress)이 오면 다음 간격 시각부터 다시 요청한다.
     */
    function _setStateUpdateTimer(){
        const nIdleLimit = 60000; // 60sec
        let nLastInput = Date.now();

        function onUserInput(){
            nLastInput = Date.now();
        }
        ["scroll", "mousedown", "mousemove", "keypress"].forEach((sType) =>{
            window.addEventListener(sType, onUserInput, {"passive": true});
        });

        if(htVar.nStateUpdateTimer != null){
            clearInterval(htVar.nStateUpdateTimer);
        }

        htVar.nStateUpdateTimer = setInterval(() =>{
            if(Date.now() - nLastInput >= nIdleLimit){
                return;
            }
            if(htVar.bStateUpdating !== true){
                _updateState();
            }
        }, htVar.nStateUpdateInterval);
    }

    _init(htOptions || {});
};

export default View;

register("yona.git.View", View);
