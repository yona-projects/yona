/**
 * Yobi, Project Hosting SW
 *
 * Copyright 2013 NAVER Corp.
 * http://yobi.io
 *
 * @author Jihan Kim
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
import { saveRole } from "./member.Role.js";
import { sendOnce, serverUrl, statusMessage } from "../util.js";

const Member = function(htOptions){

    const htVar = {};
    const htElement = {};

    /**
     * initialize
     */
    function _init(htOptions){
        _initVar(htOptions);
        _initElement();
        _attachEvent();

        htElement.inputAddNewMember.focus();
    }

    /**
     * initialize variables
     */
    function _initVar(){
        htVar.sActionURL = htOptions.sActionURL;
        htVar.htData = htOptions.htData || {};
        htVar.rxContentRange = /items\s+([0-9]+)\/([0-9]+)/;

        htVar.oTypeahead = new yona.ui.Typeahead("#loginId", {
            "htData" : {
                "minLength" : 1,
                "updater" : _updater,
                "source" : _source,
                "render" : _render
            }
        });
    }

    /**
     * 목록에 그릴 항목 하나의 HTML이다. 서버가 준 `info`(아바타 이미지와 이름)를 보여 주며, 이미지 주소에는 서버의 하위 경로를 붙인다.
     */
    function _render(item) {
        const template = document.createElement("template");
        template.innerHTML = item;
        template.content.querySelectorAll("img").forEach((image) =>{ image.setAttribute("src", serverUrl(image.getAttribute("src"))); });
        return template.innerHTML;
    }

    function _updater(item) {
        // 고른 항목이 없으면 입력란을 비운다
        return htVar.htUserData?.[item]?.loginId;
    }

    /**
     * 자동 완성의 후보를 찾는다(`ui/Typeahead.js`의 `source`). 응답이 순서대로 오지 않을 수 있으므로 마지막 검색어의 것만 쓴다.
     *
     * @param {String} sQuery 검색어
     * @param {Function} fProcess 후보 배열을 받는 함수
     */
    function _source(sQuery, fProcess) {
        const nRequest = htVar.nRequest = (htVar.nRequest || 0) + 1;

        // 직전에 모두 받아 둔 후보는 그 검색어를 이어 친 동안 다시 쓴다
        if (htVar.bIsLastRangeEntire && sQuery.includes(htVar.sLastQuery)) {
            fProcess(htVar.htCachedUsers);
        } else {
            htVar.htData.query = sQuery;
            $yona.sendForm({
                "sURL"      : htVar.sActionURL,
                "htOptForm" : {"method":"get"},
                "htData"    : htVar.htData,
                "sDataType" : "json",
                "fOnLoad"   : function(oData, oStatus, oXHR){
                    if (nRequest !== htVar.nRequest) {
                        return;
                    }
                    const sContentRange = oXHR.getResponseHeader('Content-Range');

                    htVar.bIsLastRangeEntire = _isEntireRange(sContentRange);
                    htVar.sLastQuery = sQuery;

                    const userData = {};
                    const userInfos = [];
                    oData.forEach((user) => {
                        userData[user.info] = user;
                        userInfos.push(user.info);
                    });

                    // 화면에 앞 검색의 후보가 남아 있는 동안에도 고를 수 있어야 하므로 앞의 것을 지우지 않는다
                    htVar.htUserData = Object.assign(htVar.htUserData || {}, userData);
                    htVar.htCachedUsers = userInfos;
                    fProcess(userInfos);
                },
                "fOnError"  : function(){
                    fProcess([]); // 입력은 계속할 수 있어야 하므로 후보만 비운다
                }
            });
        }
    }

    /**
     * Return whether the given content range is an entire range for items.
     * e.g) "items 10/10"
     *
     * @param {String} sContentRange the value of Content-Range header from response
     * @return {Boolean}
     */
     function _isEntireRange(sContentRange){
         const aMatch = htVar.rxContentRange.exec(sContentRange || ""); // [1]=total, [2]=items
         return (aMatch) ? !(parseInt(aMatch[1], 10) < parseInt(aMatch[2], 10)) : true;
     }

    /**
     * initialize element variables
     */
    function _initElement(){
        htElement.waBtns = $(".btns");
        htElement.enrollAcceptBtns = $(".enrollAcceptBtn");
        htElement.memberListWrap = $('.members');
        htElement.formAddNewMember = $("#addNewMember");
        htElement.inputAddNewMember = $("#loginId");
    }

    /**
     * attach event handlers
     */
    function _attachEvent(){
        htElement.memberListWrap.on('click','[data-action="apply"]',_onClickApply);
        htElement.memberListWrap.on('click','[data-action="delete"]',_onClickDelete);
        htElement.enrollAcceptBtns.on("click", _onClickEnrollAcceptBtns);
        htElement.formAddNewMember.on("submit", _onSubmitAddNewMember);
    }

    /**
     * Submit event handler of addNewMember form.
     * Requests add new member with XHR instead of submitting form.
     *
     * @param evt
     * @returns {boolean}
     * @private
     */
    function _onSubmitAddNewMember(evt){
        // 핸들러가 false를 돌려줘야 기본 제출이 막히므로 요청은 안쪽 async 함수로 분리한다
        sendOnce(htElement.formAddNewMember[0], _addNewMember, true);

        evt.preventDefault();
        return false;
    }

    async function _addNewMember(){
        try {
            await yona.http.ajax(htElement.formAddNewMember.attr("action"), {
                "method"  : "post",
                "dataType": "json",
                "data"    : {
                    "loginId": htElement.inputAddNewMember.val()
                }
            });
        } catch (res) {
            $yona.notify(_reasonOf(res), 3000);
            return false;
        }
        location.reload();
    }

    /**
     * 구성원을 더하지 못한 이유이다. 검증에 걸린 응답은 `{"loginId": [문구]}`이고, 그 밖의 응답(권한 없음, 서버 오류)은 상태로 알린다.
     *
     * @param {Object} res 실패한 응답
     * @return {String}
     */
    function _reasonOf(res){
        try {
            return JSON.parse(res.responseText).loginId.pop() || statusMessage(res.status);
        } catch (e) {
            return statusMessage(res.status);
        }
    }

    /**
     * @param {Wrapped Event} weEvt
     */
    function _onClickEnrollAcceptBtns(weEvt){
        weEvt.preventDefault();
        const loginId = $(this).attr('data-loginId');
        $('#loginId').val(loginId);
        $('#addNewMember').submit();
    }

    /**
     * @param {Wrapped Element} weltArget
     */
    function _onClickDelete(){
        const sURL = $(this).attr("data-href");

        $yona.ajaxConfirm(Messages("project.member.deleteConfirm"),
            {
                "url"     : sURL,
                "method"  : "delete",
                "dataType": "html",
                "success" : _onSuccessDeleteMember,
                "error"   : _onErrorDeleteMember
            },
            "",
            {
                "aButtonLabels": [Messages("button.no"), Messages("button.yes")],
                "aButtonStyles": ["ybtn-default", "ybtn-danger"]
            });
    }

    function _onSuccessDeleteMember(sResult){
        const htData = JSON.parse(sResult);
        document.location.replace(htData.location);
    }

    /**
     * @param {Object} oXHR
     */
    function _onErrorDeleteMember(oXHR){
        let sErrorMsg;

        switch(oXHR.status){
            case 403:
                var sNeedle = Messages("project.member.ownerCannotLeave");
                sErrorMsg = (oXHR.responseText.indexOf(sNeedle) > -1) ? sNeedle : Messages("error.forbidden");
                break;

            case 404:
                sErrorMsg = Messages("project.is.empty");
                break;

            default:
                sErrorMsg = Messages("error.badrequest");
                break;
        }

        $yona.alert(sErrorMsg);
    }

    /**
     * @param {Wrapped Element} welTarget
     */
    function _onClickApply(){
        const sURL = $(this).attr("data-href");
        const sLoginId = $(this).attr("data-loginId");
        const sRoleId = $('input[name="roleof-' + sLoginId + '"]').val();

        if(typeof sRoleId == "undefined"){
            //console.log("cannot find Role Id");
            return false;
        }

        const welApply = $(this);

        saveRole(welApply, {
            "sURL"   : sURL,
            "htData" : {"id": sRoleId},
            "fOnError": function(oXHR){
                $yona.notify(statusMessage(oXHR.status));
            }
        });
    }

    _init(htOptions);
};

export default Member;

register("yona.project.Member", Member);
