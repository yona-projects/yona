/**
 * Yobi, Project Hosting SW
 *
 * Copyright 2014 NAVER Corp.
 * http://yobi.io
 *
 * @author Keesun Baik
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
import { failureMessage, releaseIfStayed } from "../util.js";

const NO_CONTENT = 204;

const ChangeVCS = function(options){
            
    const elements = {};
    let isSending = false;
    
    /**
     * initialize
     */
    function _init(options){
        _initElement(options);
        _attachEvent(options);
    }
    
    /**
     * initialize element variables
     */
    function _initElement(optinos){
        elements.btnChangeVCSExec = $("#btnChangeVCSExec");
        elements.confirmName = $("#vcsConfirmName");
        elements.modal = $("#alertChangeVCS");
        elements.targetVCS = $("input[name=targetVcs]");
    }

    /**
     * attach event handlers
     */
    function _attachEvent(options){
        elements.confirmName.on("input", syncExecButton);
        // 확인 창을 열 때마다 입력을 비우고 "예"를 끈다
        elements.modal.on("show.bs.modal", () => { elements.confirmName.val(""); syncExecButton(); });
        elements.btnChangeVCSExec.on("click", () => {
            if(!isSending && elements.confirmName.val() === options.sProjectName){ changeVCS(); }
        });
        elements.targetVCS.on("change", () =>{ showTexts(options.oTexts || {}); });
    }

    /** 선택한 종류이다. 라디오가 없는 화면이면 비어 있다 */
    function selectedTarget(){
        return elements.targetVCS.filter(":checked").val();
    }

    /**
     * 선택한 종류에 맞게 안내와 확인 문구를 갈아 끼운다
     */
    function showTexts(texts){
        const target = selectedTarget();
        const text = texts[target];
        if(!text){ return; }
        $(".vcs-description").text(text.description);
        $(".vcs-requestion").text(text.requestion);
    }
    

    /**
     * 확인 창의 "예" 단추는 `owner/name`을 정확히(대소문자 포함) 입력했을 때만 켠다(A-538, GitHub 방식).
     * 서버 요청 계약은 그대로이고 화면에서만 한 번 더 확인한다. 요청을 보낸 뒤에는 답이 올 때까지 꺼 두어 두 번 보내지 않는다.
     */
    function syncExecButton(){
        elements.btnChangeVCSExec.prop("disabled", isSending || elements.confirmName.val() !== options.sProjectName);
    }

    function changeVCS() {
        const ajaxOptions = {
            "method" : "post",
            "success": function(res, status, xhr){
                releaseIfStayed(() =>{ isSending = false; syncExecButton(); });
                // default action below:
                const location = xhr.getResponseHeader("Location");

                if(xhr.status === NO_CONTENT && location){
                    document.location.href = location;
                } else {
                    document.location.reload();
                }
            },
            "error": function(oXHR){
                isSending = false;
                syncExecButton();
                bootstrap.Modal.getOrCreateInstance(document.querySelector("#alertChangeVCS")).hide();
                $yona.alert(failureMessage(oXHR, "project.changeVCS.error"));
            }
        };
        // 바꿀 종류를 고르게 한 화면이면 고른 종류를 보낸다. 없으면 v1.6처럼 번갈아 바꾼다
        if(elements.targetVCS.length){
            ajaxOptions.data = {"targetVcs": selectedTarget()};
        }
        isSending = true;
        syncExecButton();
        yona.http.ajax(options.sTransferURL, ajaxOptions);
    }

    _init(options || {});
};

export default ChangeVCS;

register("yona.project.ChangeVCS", ChangeVCS);
