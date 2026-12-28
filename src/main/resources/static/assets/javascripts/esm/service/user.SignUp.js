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
import { debounce } from "../util.js";

const SignUp = function(htOptions){

    const htVar = {};
    const htElement = {};

    /**
     * initialize
     */
    function _init(htOptions){
        _initElement();
        _initVar(htOptions);

        _initFormValidator();
        _attachEvent();
    }

    /**
     * initialize elements
     */
    function _initElement(){
        htElement.welInputPassword  = $('#password');
        htElement.welInputPassword2 = $('#retypedPassword');
        htElement.welInputEmail     = $('#email');
        htElement.welInputLoginId   = $('#loginId');
        htElement.welInputLoginId.focus();

        htElement.welForm = $("form[name=signup]");

    }

    /**
     * initialize variables
     */
    function _initVar(htOptions){
        // 서버 규칙(`LoginIdRules`)과 같게 한글을 허용한다. v1.6의 화면은 한글을 거부했지만 서버는 받아 직접 요청으로만 한글 아이디가 만들어졌다(usersec-F3)
        htVar.rxLoginId = /^[a-zA-Z0-9가-힣-]+([_.][a-zA-Z0-9가-힣-]+)*$/;
        htVar.sLogindIdCheckUrl = htOptions.sLogindIdCheckUrl;
        htVar.sEmailCheckUrl = htOptions.sEmailCheckUrl;
    }

    /**
     * attach event
     */
    function _attachEvent(){
        htElement.welInputLoginId.on('focusout', _onBlurInputLoginId);
        htElement.welInputEmail.on('focusout', _onBlurInputEmail);
        htElement.welInputPassword.on('keyup', _onValidInputPassword);
        htElement.welInputPassword2.on('keyup', _onValidInputPasswordCheck);
    }

    function _onBlurInputLoginId(){
        const welInput = $(this);
        const sLoginId = $yona.getTrim(welInput.val()).toLowerCase();
        welInput.val(sLoginId);

        if(_onValidateLoginId(sLoginId) === false){
            showErrorMessage(welInput, Messages("validation.allowedCharsForLoginId"));
            return false;
        }

        if(sLoginId != ""){
            doesExists($(this), htVar.sLogindIdCheckUrl);
        }
    }

    function _onBlurInputEmail(){

        const welInput = $(this);

        if((welInput.val() || "").trim() !== ""){
            doesExists(welInput, htVar.sEmailCheckUrl);
        }
    }

    const _onValidInputPassword = debounce(() => checkPassword(), 300);

    function checkPassword() {
      hideErrorMessage(htElement.welInputPassword);

      if((htElement.welInputPassword.val() || "").length < 8) {
        showErrorMessage(htElement.welInputPassword, Messages("validation.tooShortPassword"));
      }

      checkPasswordConfirm();
    }

    // v1.6은 두 칸이 타이머 하나를 나눠 써서 번갈아 입력하면 앞선 검사가 취소되었다(C025). 확인 칸은 자기 지연 호출을 쓴다
    const _onValidInputPasswordCheck = debounce(() => checkPasswordConfirm(), 200);

    function checkPasswordConfirm() {
      hideErrorMessage(htElement.welInputPassword2);

      if (htElement.welInputPassword2.val() !== htElement.welInputPassword.val()) {
        showErrorMessage(htElement.welInputPassword2, Messages("validation.passwordMismatch"));
      }
    }

    /**
     * 이미 쓰고 있는 값인지 묻는다. 답이 왔을 때 입력란의 값이 물어본 값과 다르면 그 답은 쓰지 않는다.
     *
     * @param {Wrapped Element} welInput
     * @param {String} sURL
     */
    async function doesExists(welInput, sURL){
        const sValue = welInput.val();
        let htData;
        try {
            htData = await yona.http.ajax({
                // usersec-F4: v1.6은 값을 그대로 이어 붙여 `+`가 공백으로 읽혔다. 인코딩해서 보낸다.
                "url": sURL + encodeURIComponent(sValue)
            });
        } catch (failure) {
            return; // 예전에도 실패 처리기가 없어 조용히 넘어갔다
        }
        if(welInput.val() !== sValue){
            return;
        }
        if(htData.isExist === true){
            showErrorMessage(welInput, Messages("validation.duplicated"));
        } else if (htData.isReserved == true) {
            showErrorMessage(welInput, Messages("validation.reservedWord"));
        } else {
            hideErrorMessage(welInput);
        }
    }

    /**
     * initialize yona.ui.FormValidator
     * @require validate.js
     */
    function _initFormValidator(){
        const aRules = [
            {"name": 'loginId',         "rules": 'required|callback_check_loginId'},
            {"name": 'email',           "rules": 'required|valid_email'},
            {"name": 'password',        "rules": 'required|min_length[8]'},
            {"name": 'retypedPassword', "rules": 'required|matches[password]'}
        ];

        htVar.oValidator = new yona.ui.FormValidator('signup', aRules, _onFormValidate);
        htVar.oValidator.registerCallback('check_loginId', _onValidateLoginId);

        // set error message
        htVar.oValidator.setMessage('check_loginId', Messages("validation.allowedCharsForLoginId"));
        htVar.oValidator.setMessage('required',      Messages("validation.required"));
        htVar.oValidator.setMessage('min_length',    Messages("validation.tooShortPassword"));
        htVar.oValidator.setMessage('matches',       Messages("validation.passwordMismatch"));
        htVar.oValidator.setMessage('valid_email',   Messages("validation.invalidEmail"));
    }

    /**
     * login id validation
     * @param {String} sLoginId
     * @return {Boolean}
     */
    function _onValidateLoginId(sLoginId){
        return htVar.rxLoginId.test(sLoginId);
    }

    /**
     * on validate form
     * @param {Array} aErrors
     */
    function _onFormValidate(aErrors){
        let welTarget;

        aErrors.forEach((htError) =>{
            welTarget = htElement.welForm.find("input[name=" + htError.name + "]");
            if(welTarget){
                showErrorMessage(welTarget, htError.message);
            }
        });
    }

    function showErrorMessage(welInput, sMessage){
        $yona.showPopover(welInput, {
            "placement": "left",
            "content": sMessage
        });
    }

    function hideErrorMessage(welInput){
        $yona.hidePopover(welInput);
    }

    _init(htOptions || {});
};

export default SignUp;

register("yona.user.SignUp", SignUp);
