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

// 이 파일은 같은 이름에 함수와 정적 멤버를 등록하는 구조라 본문은 그대로 두고 ES 모듈 태그로 불러온다(전역 $yona가 먼저 준비되어 있다).
/**
 * @example
 * var oDialog = new yona.ui.Dialog("#yobiDialog")
 * oDialog.show("메시지");
 *
 * @require bootstrap.Modal(bootstrap.bundle.min.js)
 */
(function(ns){

    const oNS = $yona.createNamespace(ns);
    oNS.container[oNS.name] = function(sContainer, htOptions){

        const htVar = {};
        const htElement = {};

        /**
         * @param {String} sContainer
         * @param {Hash Table} htOptions
         */
        function _init(sContainer, htOptions){
            _initVar(htOptions);
            _initElement(sContainer);
            _attachEvent();
        }

        /**
         * @param htOptions
         * @private
         */
        function _initVar(htOptions){
            htVar.sDefaultButton = '<button type="button" class="ybtn ybtn-info" data-bs-dismiss="modal">' + Messages("button.confirm") + '</button>';
            htVar.sTplCustomButton = '<button type="button" class="ybtn ${class}">${text}</button>';
            htVar.bAutoFocusOnLastButton = (typeof htOptions.bAutoFocusOnLastButton !== "undefined") ? htOptions.bAutoFocusOnLastButton : true;
        }

        /**
         * @param {String} sContainer
         */
        function _initElement(sContainer){
            htElement.welContainer = $(sContainer).clone();
            htElement.welMessage = htElement.welContainer.find(".msg");
            htElement.welDescription = htElement.welContainer.find(".desc");
            htElement.welButtons = htElement.welContainer.find(".buttons");
            new bootstrap.Modal(htElement.welContainer[0]);
        }

        function _attachEvent(){
            htElement.welContainer.on("shown.bs.modal", _onShownDialog);
            htElement.welContainer.on("hidden.bs.modal", _onHiddenDialog);
            htElement.welContainer.on("click", "button.ybtn", _onClickButton);
        }

        /**
         * @param {String} sMessage
         */
        function showDialog(sMessage, sDescription, htOptions){
            htVar.fOnAfterShow = htOptions.fOnAfterShow;
            htVar.fOnAfterHide = htOptions.fOnAfterHide;
            htVar.fOnClickButton = htOptions.fOnClickButton;
            htVar.bAnswered = false;

            // 커스텀 버튼 옵션이 있으면 버튼을 생성하고, 아니면 기본 버튼만 제공한다
            const sButtonHTML = htOptions.aButtonLabels ?
                _getCustomButtons(htOptions) : htVar.sDefaultButton;

            htElement.welButtons.html(sButtonHTML);
            htElement.welMessage.html($yona.nl2br(sMessage));
            htElement.welDescription.html($yona.nl2br(sDescription || ""));
            bootstrap.Modal.getOrCreateInstance(htElement.welContainer[0]).show();
        }

        /**
         * @param htOptions
         * @returns {string}
         * @private
         */
        function _getCustomButtons(htOptions){
            const aButtonsHTML = [];
            const aButtonLabels = htOptions.aButtonLabels;
            const aButtonStyles = htOptions.aButtonStyles || [];

            for(let i = 0, nLength = aButtonLabels.length; i < nLength; i++){
                aButtonsHTML.push($yona.tmpl(htVar.sTplCustomButton, {
                    "text" : aButtonLabels[i],
                    "class": aButtonStyles[i] || (aButtonStyles.length === 0 && i === nLength-1 ? "ybtn-primary" : "ybtn-default")
                }));
            }

            return aButtonsHTML.join("");
        }

        /**
         * 누른 단추를 처리기에 알리고 창을 닫는다. 닫히는 동안 단추를 또 누르면 같은 요청이 두 번 나가므로 다시 열 때까지는 받지 않는다.
         *
         * @param weEvt
         * @private
         */
        function _onClickButton(weEvt){
            if(htVar.bAnswered){
                return false;
            }
            htVar.bAnswered = true;
            if(typeof htVar.fOnClickButton === "function"){
                const bResult = htVar.fOnClickButton({
                    "weEvt"       : weEvt,
                    "nButtonIndex": $(this).index()
                });

                // fOnClickButton 이 false 를 반환하는 경우
                if(bResult === false){
                    htVar.bAnswered = false;
                    return false;
                }
            }
            hideDialog();
        }

        function hideDialog(){
            bootstrap.Modal.getOrCreateInstance(htElement.welContainer[0]).hide();
        }

        function _onShownDialog(){
            if(typeof htVar.fOnAfterShow == "function"){
                htVar.fOnAfterShow();
            }

            if(htVar.bAutoFocusOnLastButton){
                htElement.welButtons.find(".ybtn-primary:last,button:last").focus();
            }
        }

        function _onHiddenDialog(){
            htElement.welMessage.html("");

            if(typeof htVar.fOnAfterHide == "function"){
                htVar.fOnAfterHide();
            }
        }

        _init(sContainer, htOptions || {});

        return {
            "show": showDialog,
            "hide": hideDialog
        };
    };

})("yona.ui.Dialog");
