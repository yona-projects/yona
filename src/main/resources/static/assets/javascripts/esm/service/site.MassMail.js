/**
 * Yobi, Project Hosting SW
 *
 * Copyright 2013 NAVER Corp.
 * http://yobi.io
 *
 * @author Yi EungJun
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
import { failureMessage } from "../util.js";

const MassMail = function(htOptions){

    const htVar = {};
    const htElement = {};

    /**
     * initialize
     */
    function _init(htOptions){
        const htOpt = htOptions || {};
        _initVar(htOpt);
        _initElement(htOpt);
        _attachEvent();
    }

    /**
     * initialize variables
     */
    function _initVar(htOptions){
        htVar.sURLProjects = htOptions.sURLProjects;
        htVar.sURLMailList = htOptions.sURLMailList;
    }

    /**
     * initialize element variables
     */
    function _initElement(htOptions){
        // projects
        htElement.welInputProject = $('#input-project');
        htElement.welSelectedProjects = $('#selected-projects');
        htElement.welBtnSelectProject = $('#select-project');
        htElement.welBtnWriteEmail = $('#write-email');
        htElement.welProjectList = $('#project-list-wrap')
    }

    /**
     * attach event handlers
     */
    function _attachEvent(){
        htElement.welInputProject.keypress(_onKeyPressInputProject);
        htElement.welBtnSelectProject.click(_onClickSelectProject);
        htElement.welBtnWriteEmail.click(_onClickWriteEmail);
        new yona.ui.Typeahead(htElement.welInputProject, {
            "sActionURL": htVar.sURLProjects
        });

        $('.mess-mail-wrap').on('click','[data-toggle="mail-type"]',_clickMailTypeLabel)
    }

    function _clickMailTypeLabel() {
        const sAction = $(this).data('action');
        htElement.welSelectedProjects.html("");
        htElement.welProjectList[sAction]();
        _updateSelectedCount();

    }

    /**
     * Launch a mail client to write an email.
     */
    function _onClickWriteEmail() {
        // Get project names from labels in #selected-projects div.
        const sMailingType = $('[name=mailingType]:checked').val();
        let waProjectSpan, aProjects;
        if (sMailingType == 'all') {
            aProjects = {'all': 'true'}
        } else {
            waProjectSpan = $('#selected-projects > .badge');
            aProjects = [];
            for (let i = 0; i < waProjectSpan.length; i++) {
                aProjects.push(waProjectSpan[i].childNodes[0].nodeValue.trim());
            }
        }

        // site-F9: v1.6은 프로젝트를 고르지 않고 "메일 쓰기"를 눌러도 수신자가 없는 `mailto:`를 열었다. 안내하고 보내지 않는다.
        if (sMailingType != 'all' && aProjects.length === 0) {
            $yona.alert(Messages("site.massMail.noRecipient"));
            return;
        }

        // Send a request contains project names to get email addresses and
        // launch user's mail client with them using mailto scheme.
        _setLoading(htElement.welBtnWriteEmail, true);

        $yona.sendForm({
            "sURL"      : htVar.sURLMailList,
            "htOptForm": {"method":"POST"},
            "htData"    : aProjects,
            "sDataType" : "json",
            // site-F9: 없는 프로젝트처럼 요청이 실패하면 v1.6은 단추가 "처리 중"인 채로 남았다. 안내하고 단추를 되돌린다.
            "fOnError"  : function(oXHR) {
                _setLoading(htElement.welBtnWriteEmail, false);
                $yona.alert(failureMessage(oXHR, "error.badrequest"));
            },
            "fOnLoad"   : function(data) {
                if (data.length === 0) {
                    _setLoading(htElement.welBtnWriteEmail, false);
                    $yona.alert(Messages("site.massMail.noRecipient"));
                    return;
                }
                const form = $('<form>');
                let mailto = 'mailto:';
                for (let i = 0; i < data.length; i++) {
                    mailto += data[i] + ',';
                }
                form.attr('method', 'POST');
                form.attr('action', mailto);
                form.attr('enctype', 'text/plain');
                // v1.6은 문서에 붙이지 않은 폼을 제출해 최신 브라우저에서 메일 창이 열리지 않았다(C026)
                form.hide().appendTo(document.body);
                form.submit();
                form.remove();
                _setLoading(htElement.welBtnWriteEmail, false);
            }
        });
    }

    /**
     * 단추를 "처리 중" 상태로 바꾸거나 되돌린다.
     * Bootstrap 4에서 상태 단추(`button('loading')` 호출)가 없어져서 같은 동작을 직접 한다(X-38d): 원래 글을 보관하고
     * `data-loading-text`로 바꾸며 비활성으로 만든다.
     *
     * @param {Wrapped Element} welButton 대상 단추
     * @param {Boolean} bLoading true이면 처리 중, false이면 원래대로
     */
    function _setLoading(welButton, bLoading){
        if(bLoading){
            welButton.data("resetText", welButton.html());
            welButton.html(welButton.attr("data-loading-text"));
            welButton.addClass("disabled").attr("disabled", "disabled");
        } else {
            welButton.html(welButton.data("resetText"));
            welButton.removeClass("disabled").removeAttr("disabled");
        }
    }

    /**
     * Add a project, which user types in #input-project element, into
     * #selected-projects div.
     */
    function _onClickSelectProject() {
        _appendProjectLabel(htElement.welInputProject.val());
        htElement.welInputProject.val("");
        return false;
    }

    /**
     * Same as _onClickSelectProject but triggered by pressing enter.
     *
     * @param {Object} oEvent
     */
    function _onKeyPressInputProject(oEvent) {
        if ($yona.isEnterKey(oEvent)) {
            _appendProjectLabel(htElement.welInputProject.val());
            htElement.welInputProject.val("");
            return false;
        }
    }

    /**
     * Make a project label by given name.
     *
     * @param {String} sName
     */
    function _createProjectLabel(sName) {
        const fOnClickUnselect = function() {
            welProject.remove();
            _updateSelectedCount();
        };

        // 입력값을 HTML로 해석하지 않고 글자로 넣는다. v1.6은 이스케이프 없이 이어 붙였다(C027)
        var welProject = $('<span class="badge bg-info project-chip"></span>').text(sName + " ")
            .append($('<a href="javascript:void(0)">x</a>')
            .click(fOnClickUnselect));

        return welProject;
    }

    /**
     * Append the given projects on #selected-projects div to show them.
     *
     * @param {Object} htProjects
     */
    function _appendProjectLabel(sTags) {
        if (!sTags || sTags.trim() === "") { return; }
        htElement.welSelectedProjects.append(_createProjectLabel(sTags.trim()));
        _updateSelectedCount();
    }

    /**
     * 고른 프로젝트 수를 "선택한 프로젝트" 안내에 반영한다(A-594).
     */
    function _updateSelectedCount() {
        $('#selected-count').text($('#selected-projects > .badge').length);
    }

    _init(htOptions);
};

export default MassMail;

register("yona.site.MassMail", MassMail);
