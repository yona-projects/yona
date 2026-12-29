/**
 * Yobi, Project Hosting SW
 *
 * Copyright 2014 NAVER Corp.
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

import { sendOnce } from "./util.js";

// ES 모듈은 문서 분석이 끝난 뒤 DOMContentLoaded 전에 실행되며, 아래 준비 완료 처리기는 그때 등록되어 문서가 준비되면 돈다.
$(() =>{
    "use strict";

    const htElement = {};
    const clientErrorStatus = /^4[0-9][0-9]$/
    const serverErrorStatus = /^5[0-9][0-9]$/
    const networkErrorStatus = 0;

    function _init(){
        // do this except in loginForm, signUpForm
        if(location.pathname.startsWith($("#loginDialog").attr("data-users-path") || "/users/")){
            return;
        }

        _initElement();
        _attachEvent();
    }

    function _initElement(){
        htElement.welDialog = $("#loginDialog");
        htElement.welForm = htElement.welDialog.find("form");
        htElement.welInputId = htElement.welDialog.find("input[name='loginIdOrEmail']");
        htElement.welInputPw = htElement.welDialog.find("input[name='password']");
        htElement.welInputRememberMe = htElement.welDialog.find("input[name='rememberMe']");
        htElement.welLoginStep = htElement.welDialog.find(".login-step");
        htElement.welTwoFactorStep = htElement.welDialog.find(".two-factor-step");
        htElement.welSecurityKeyStep = htElement.welDialog.find(".security-key-step");
        htElement.welInputCode = htElement.welDialog.find("input[name='code']");
        htElement.welInputRememberDevice = htElement.welDialog.find("input[name='rememberDevice']");
        htElement.welLoginError = htElement.welDialog.find(".error");
        htElement.welLoginErrorMsg = htElement.welLoginError.find(".error-message");
    }

    function _attachEvent(){
        $(document.body).on('click', '[data-login="required"]', _showDialog);
        htElement.welForm.on('submit', _onSubmitForm);
        htElement.welDialog.on('click', '.security-key-use', function(){ sendOnce(this, _useSecurityKey, true); });
    }

    function _showDialog(weEvt){
        if(_isInputElement(weEvt.target)){
            $(weEvt.target).blur();
        }

        _showFirstStep();
        htElement.welLoginError.hide();
        htElement.welInputPw.val("");
        htElement.welInputId.val("");

        bootstrap.Modal.getOrCreateInstance(htElement.welDialog[0]).show();
        htElement.welInputId.focus();

        weEvt.preventDefault();
        weEvt.stopPropagation();
        return false;
    }

    function _isInputElement(el){
        return (["INPUT", "TEXTAREA"].indexOf(el.tagName.toUpperCase()) > -1);
    }

    // Two-step verification: the password step answers {"twoFactor": true}, then the popup asks for the code.
    function _showFirstStep(){
        htElement.welTwoFactorStep.hide();
        htElement.welLoginStep.show();
        htElement.welInputCode.val("");
    }

    // Security key (WebAuthn) as the second step. It uses the same attempt counter as the code input.
    async function _useSecurityKey(){
        const welButton = htElement.welSecurityKeyStep.find(".security-key-use");
        htElement.welLoginError.hide();
        // jQuery의 then은 .fail을 가진 약속을 돌려줬지만 yona.http.then은 일반 Promise라서 await와 try/catch로 쓴다(거절 값은 xhr 또는 인증 오류이다)
        try{
            const sOptions = await yona.http.post(welButton.data("options-uri"), null, null, "text");
            const sCredential = await YonaWebAuthn.authenticate(sOptions);
            await yona.http.post(welButton.data("submit-uri"), {
                "credential": sCredential,
                "rememberDevice": htElement.welInputRememberDevice.is(":checked")
            }, null, "json");
        }catch(htResult){
            const sKey = htResult && htResult.responseJSON && htResult.responseJSON.message;
            _showDialogError(Messages(sKey || "user.twoFactor.invalid"));
            return false;
        }
        document.location.reload();
    }

    function _showTwoFactorStep(bSecurityKey){
        if(bSecurityKey && window.YonaWebAuthn && YonaWebAuthn.supported()){
            htElement.welSecurityKeyStep.show();
        } else {
            htElement.welSecurityKeyStep.hide();
        }
        htElement.welLoginError.hide();
        htElement.welLoginStep.hide();
        htElement.welTwoFactorStep.show();
        htElement.welInputCode.focus();
    }

    function _onSubmitForm(weEvt){
        // 핸들러가 false를 돌려줘야 기본 제출이 막히므로 요청은 안쪽 async 함수로 분리한다
        sendOnce(weEvt.currentTarget, _submitLogin, true);

        weEvt.preventDefault();
        weEvt.stopPropagation();
        return false;
    }

    async function _submitLogin(){
        const bCodeStep = htElement.welTwoFactorStep.is(":visible");
        let htResult;
        try {
            htResult = await yona.http.ajax(bCodeStep ? htElement.welForm.data("two-factor-action") : htElement.welForm.attr("action"), {
                "type": "post",
                "dataType": "json",
                "data": bCodeStep ? {
                    "code": htElement.welInputCode.val(),
                    "rememberDevice": htElement.welInputRememberDevice.is(":checked")
                } : {
                    "loginIdOrEmail" : htElement.welInputId.val(),
                    "password": htElement.welInputPw.val(),
                    "rememberMe": htElement.welInputRememberMe.is(":checked")
                }
            });
        } catch (htFailure) {
            // If the value of readyState is UNSET(zero), it will be viewed as 'Network Error'
            if(htFailure.readyState == networkErrorStatus){
                _showDialogError(Messages("user.login.failed.network"));
            }else if(htFailure.responseText && htFailure.responseText.length > 0){
                try{
                    const responseObject = JSON.parse(htFailure.responseText);
                    _showDialogError(Messages(responseObject.message));
                }catch (err){
                    _getErrorMessageByStatus(htFailure.status);
                }
            }else{
                _getErrorMessageByStatus(htFailure.status);
            }
            return false;
        }
        if(htResult && htResult.twoFactor){
            _showTwoFactorStep(htResult.securityKey);
            return false; // 화면을 떠나지 않고 같은 폼으로 코드를 받는다
        }
        document.location.reload();
    }

    function _getErrorMessageByStatus(status) {
        switch(true){
            case clientErrorStatus.test(status):
                _showDialogError(Messages("user.login.failed.client"));
                break;
            case serverErrorStatus.test(status):
                _showDialogError(Messages("user.login.failed.server"));
                break;
            default:
                _showDialogError(Messages("user.login.failed"));
                break;
        }
    }

    function _showDialogError(sMessage){
        htElement.welLoginErrorMsg.html(sMessage);
        htElement.welLoginError.show();
        htElement.welDialog.effect("shake", {"distance": 2}, 200);
        (htElement.welTwoFactorStep.is(":visible") ? htElement.welInputCode : htElement.welInputId).focus();
    }

    _init();
});
