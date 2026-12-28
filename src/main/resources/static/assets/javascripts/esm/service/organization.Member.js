/**
 * Yobi, Project Hosting SW
 *
 * Copyright 2013 NAVER Corp.
 * http://yobi.io
 *
 * @author Changsung Kim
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
import { serverUrl } from "../util.js";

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
        return htVar.htUserData[item].loginId;
    }

    /**
     * For more information, See "source" option at
     * http://twitter.github.io/bootstrap/javascript.html#typeahead
     *
     * @param {Function} fProcess
     */
    function _source(sQuery, fProcess) {
        // 직전에 모두 받아 둔 후보는 그 검색어를 이어 친 동안 다시 쓴다
        if (htVar.bIsLastRangeEntire && sQuery.includes(htVar.sLastQuery)) {
            fProcess(htVar.htCachedUsers);
        } else {
            htVar.htData.query = sQuery;
            $yona.sendForm({
                "sURL"        : htVar.sActionURL,
                "htOptForm"    : {"method":"get"},
                "htData"    : htVar.htData,
                "sDataType" : "json",
                "fOnLoad"    : function(oData, oStatus, oXHR){
                    let sContentRange = oXHR.getResponseHeader('Content-Range');

                    htVar.bIsLastRangeEntire = _isEntireRange(sContentRange);
                    htVar.sLastQuery = sQuery;

                    const userData = {};
                    const userInfos = [];
                    oData.forEach((user) => {
                        userData[user.info] = user;
                        userInfos.push(user.info);
                    });

                    htVar.htUserData = userData;
                    htVar.htCachedUsers = userInfos;
                    fProcess(userInfos);
                    sContentRange = null;
                },
                "fOnError"    : function(){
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

        htElement.welAlertDelete = $("#alertDeletion");
    }

    /**
     * attach event handlers
     */
    function _attachEvent(){
        htElement.memberListWrap.on('click','[data-action="apply"]',_onClickApply);
        htElement.memberListWrap.on('click','[data-action="delete"]',_onClickDelete);

        htElement.enrollAcceptBtns.click(_onClickEnrollAcceptBtns);

        $('#loginId').focus();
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

        // DELETE 메소드로 AJAX 호출
        // v1.6은 삭제 링크를 누를 때마다 핸들러를 더해, 취소한 뒤 다른 구성원을 지우면 이전 구성원의 주소로도 DELETE가 나갔다(C024, C174, C113-3).
        // 같은 이름 공간의 핸들러를 떼고 다시 달아 마지막에 고른 구성원 하나만 지운다
        $("#deleteBtn").off("click.deleteMember").on("click.deleteMember", () =>{
            yona.http.ajax(sURL, {
                "method"  : "delete",
                "dataType": "html",
                "success" : _onSuccessDeleteMember,
                "error"   : _onErrorDeleteMember
            });
        });

        _showConfirmDeleteMember(sURL);
    }

    function _onSuccessDeleteMember(sResult){
        const htData = JSON.parse(sResult);
        document.location.replace(htData.location);
    }

    /**
     * @param {Object} oXHR
     */
    function _onErrorDeleteMember(oXHR){
        $yona.alert(_errorMessage(oXHR));
        bootstrap.Modal.getOrCreateInstance(htElement.welAlertDelete[0]).hide();
    }

    /**
     * 실패한 응답을 사용자에게 보일 안내 문구로 바꾼다.
     *
     * @param {Object} oXHR
     * @return {String}
     */
    function _errorMessage(oXHR){
        let sErrorMsg;

        switch(oXHR.status){
            case 403:
                var sNeedle = Messages("project.member.ownerCannotLeave");
                sErrorMsg = (oXHR.responseText.indexOf(sNeedle) > -1) ? sNeedle : Messages("error.forbidden");
                break;

            case 404:
                sErrorMsg = Messages("organization.member.unknownOrganization");
                break;

            default:
                sErrorMsg = Messages("error.badrequest");
                break;
        }

        return sErrorMsg;
    }

    /**
     * 역할 변경이 실패했을 때 드롭다운의 라벨과 값을 서버가 가진 원래 역할(`data-selected`)로 되돌린다.
     * v1.6은 실패해도 안내가 없고 라벨이 바뀐 채로 남아 실제와 다르게 보였다(organization-F2).
     *
     * @param {Wrapped Element} welApply 눌렀던 역할 항목의 링크
     */
    function _restoreRole(welApply){
        const welGroup = welApply.closest(".btn-group");
        const welOriginal = welGroup.find("li[data-selected='true']");
        if(welOriginal.length === 0){
            return;
        }
        welGroup.find(".d-label").html(welOriginal.find("a").html()).find(".dropdown-item").removeClass("dropdown-item");
        welGroup.find("li").removeClass("active");
        welOriginal.addClass("active");
        welGroup.find("input[type='hidden']").val(welOriginal.attr("data-value"));
    }

    /**
     * @param {String} sURL
     */
    function _showConfirmDeleteMember(sURL){
        bootstrap.Modal.getOrCreateInstance(htElement.welAlertDelete[0]).show();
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

        // send request
        $yona.sendForm({
            "sURL"   : sURL,
            "htData" : {"id": sRoleId},
            "fOnError": function(oXHR) {
                $yona.alert(_errorMessage(oXHR));
                _restoreRole(welApply);
            },
            "fOnLoad" : function(oData, oStatus, oXHR) {
                if (oXHR.responseText != "") {
                    const htData = JSON.parse(oXHR.responseText);
                    document.location.replace(htData.location);
                }
            }
        });
    }

    _init(htOptions);
};

export default Member;

register("yona.organization.Member", Member);
