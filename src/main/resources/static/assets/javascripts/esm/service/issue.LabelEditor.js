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

import { register } from "../namespace.js";
import { sendOnce } from "../util.js";

const LabelEditor = function(options){

    const vars = {};
    const elements = {};

    /**
     * Initialize
     *
     * @param options
     * @private
     */
    function _init(options){
        _initElement(options);
        _initVar(options);
        _attachEvent();
        _buildCategoryList();
    }

    /**
     * Initialize element variables
     *
     * @param options
     * @private
     */
    function _initElement(options){

        elements.list = $(options.list);
        elements.form = $(options.form);
        elements.formInput = elements.form.find('input,button[type=submit]');
        elements.inputCategory = elements.form.find('input[name="category"]');
        elements.inputName = elements.form.find('input[name="name"]');
        elements.inputColor = elements.form.find('input[name="color"]');
        elements.colorsWrap = elements.form.find("div.label-preset-colors");

        elements.editCategoryForm = $(options.editCategoryForm);
        elements.editCategoryName = elements.editCategoryForm.find("[name=name]");
        elements.editCategoryExclusive = elements.editCategoryForm.find("[name=isExclusive]");

        elements.editLabelForm = $(options.editLabelForm);
        elements.editLabelCategory = elements.editLabelForm.find('[name="category.id"]');
        elements.editLabelName = elements.editLabelForm.find("[name=name]");
        elements.editLabelColor = elements.editLabelForm.find("[name=color]");
        elements.editLabelColorsWrap = elements.editLabelForm.find("div.label-preset-colors");
        elements.editLabelChip = elements.editLabelForm.find(".edit-label-chip");
    }

    /**
     * Initialize variables
     *
     * @param options
     * @private
     */
    function _initVar(options){
        vars.listURL = options.listURL;
        vars.actionURL = elements.form.prop("action");
        vars.categories = [];

        // 분류 이름 자동 완성: 한 글자 이상 쓰면 최대 8개를 보여 준다(v1.6의 BS2 typeahead 기본값). 배열은 나중에 항목을 더해도 반영된다.
        new yona.ui.Typeahead(elements.inputCategory, { "htData": { "source": vars.categories, "minLength": 1, "maxItems": 8 } });
    }

    /**
     * Attach event handlers
     *
     * @private
     */
    function _attachEvent(){
        // new label form
        elements.form.on("submit", _onSubmitForm);
        elements.form.on("click", ".btn-preset-color", _onClickBtnPresetColor);
        elements.inputCategory.on("keypress", _preventSubmitWhenEnterKeyPressed);
        elements.inputName.on("focus", _onFocusInputName);
        elements.inputColor.on({
            "keyup": _onKeyUpInputColor,
            "blur" : _onBlurInputColor,
            // 색상 선택기(type=color)는 키를 치지 않고 고르므로 input 이벤트로 이름 입력란 색을 바로 따라가게 한다(A-557)
            "input": _onInputInputColor
        });

        // label list
        elements.list.on("click", "[data-delete-uri]", _onClickBtnDeleteLabel);
        elements.list.on("click", "[data-update-uri]", _onClickBtnEditLabel);
        elements.list.on("click", "[data-category-update-uri]", _onClickBtnEditCategory);

        // edit category form
        elements.editCategoryForm.on("click", ".btnSubmit", () => { sendOnce(elements.editCategoryForm[0], _onClickBtnSubmitEditCategory, true); });

        // edit label form
        elements.editLabelForm.on("click", ".btnSubmit", _onClickBtnSubmitEditLabel);
        elements.editLabelForm.on("click", ".btn-preset-color", _onClickBtnPresetColorOnEditForm);
        elements.editLabelColor.on({
            "keyup": _onKeyUpEditColor,
            "blur" : _onBlurEditColor,
            // 색상 선택기(type=color)로 고를 때 현재 색 칩이 바로 따라가게 한다(A-558)
            "input": _onKeyUpEditColor
        });
        // 이름을 고치면 칩의 글자도 바로 바뀐다
        elements.editLabelName.on("input", () => { _updateEditLabelChip(elements.editLabelColor.val()); });
    }

    /**
     * Build category list array from HTML data.
     * for check is new category, and Typeahead source of inputCategory.
     *
     * @private
     */
    function _buildCategoryList(){
        $("div[data-category-name]").each((i, item) =>{
            // `.data()`는 숫자처럼 생긴 이름을 숫자로 바꾸므로 속성을 그대로 읽는다
            const categoryName = $(item).attr("data-category-name");

            if(vars.categories.indexOf(categoryName) < 0){
                vars.categories.push(categoryName);
            }
        });
    }

    /**
     * false when enter key pressed
     * @private
     */
    function _preventSubmitWhenEnterKeyPressed(evt){
        if(_isEnterKeyPressed(evt)){
            evt.preventDefault();
            return false;
        }
    }

    /**
     * Returns whether the pressed key is ENTER
     * from given Event.
     *
     * @param evt
     * @returns {boolean}
     * @private
     */
    function _isEnterKeyPressed(evt){
        return $yona.isEnterKey(evt);
    }

    /**
     * "submit" event handler of form
     * After Validate form before submit, send request via $.ajax
     *
     * @returns {boolean}
     * @private
     */
    function _onSubmitForm(){
        if(!_isFormValid()){
            return false;
        }

        const categoryName = (elements.inputCategory.val() || "").trim();

        // if categoryName is new, and no option determined,
        // show confirm before submit
        if(_isNewCategory(categoryName) && typeof vars.isNewCategoryExclusive === "undefined"){
            _submitFormAfterConfirmNewCategoryOption(categoryName);
            return false;
        }

        // send request to add label
        const requestData = {
            "labelName"   : (elements.inputName.val() || "").trim(),
            "labelColor"  : _getRefinedHexColor((elements.inputColor.val() || "").trim()),
            "categoryName": categoryName,
            "categoryIsExclusive": vars.isNewCategoryExclusive
        };
        sendOnce(elements.form[0], () => _requestAddLabel(requestData), true);

        // remove category option after each request
        delete vars.isNewCategoryExclusive;
        return false;
    }

    /**
     * Returns whether is form valid
     * and shows error if invalid.
     *
     * @returns {boolean}
     * @private
     */
    function _isFormValid(){
        if(elements.inputCategory.val().length === 0 ||
            elements.inputName.val().length === 0 ||
            elements.inputColor.val().length === 0){
            $yona.alert(Messages("label.failedTo", Messages("label.add")) + "\n" + Messages("label.error.empty"));
            return false;
        }

        if(_getRefinedHexColor(elements.inputColor.val()) === false){
            $yona.alert(Messages("label.failedTo", Messages("label.add")) + "\n" + Messages("label.error.color", $yona.escapeHtml(elements.inputColor.val())));
            return false;
        }

        return true;
    }

    /**
     * Returns whether is specified {@code categoryName} exists
     *
     * @param categoryName
     * @returns {boolean}
     * @private
     */
    function _isNewCategory(categoryName){
        return (vars.categories.indexOf(categoryName) < 0);
    }

    /**
     * Submit the form after user choose option for create new category.
     *
     * @param categoryName
     * @private
     */
    function _submitFormAfterConfirmNewCategoryOption(categoryName){
        $yona.confirm(Messages("label.category.new.confirm", $yona.escapeHtml(categoryName)), (evt) =>{
                vars.isNewCategoryExclusive = (evt.nButtonIndex === 1);
                elements.form.submit();
            }, "", {
                "aButtonStyles":["confirm-button-vertical", "confirm-button-vertical"],
                "aButtonLabels":[Messages("label.category.option.multiple"), Messages("label.category.option.single")]
            }
        );
    }

    function _showError(res, messageKey){
        if(res.responseText){
            try{
                const error = JSON.parse(res.responseText);
                let errorText = Messages("label.failedTo", Messages(messageKey));

                for(const key in error){
                    errorText += "\n" + error[key];
                }

                $yona.alert(errorText);
            }catch(e){
                $yona.alert(Messages("error.failedTo", Messages(messageKey), res.status, res.statusText));
            }
        }else{
            $yona.alert(Messages("error.failedTo", Messages(messageKey), res.status, res.statusText));
        }
    }

    /**
     * Send request to add label with given data
     * called from _onSubmitForm.
     *
     * @param requestData
     * @returns {Promise<false|undefined>} 더하지 못했으면 false
     * @private
     */
    async function _requestAddLabel(requestData){
        if(_isLabelExists(requestData.categoryName, requestData.labelName)){
            $yona.alert(Messages("label.error.duplicated"));
            return false;
        }

        let res;
        try {
            res = await yona.http.ajax(vars.actionURL, {
                "method": "post",
                "data"  : requestData
            });
        } catch (failure) {
            _showError(failure, "label.add");
            return false;
        }

        if (res instanceof Object){
            _addLabelIntoCategory(res);
            elements.inputName.val("").focus();
            return;
        }

        $yona.alert(Messages("label.error.creationFailed"));
        return false;
    }

    /**
     * Returns whether the label exists which is specified category and name.
     *
     * @param categoryName
     * @param labelName
     * @returns {boolean}
     * @private
     */
    function _isLabelExists(categoryName, labelName){
        return _getCategoryElement(categoryName).find("[data-label-name]")
            .is((i, el) => el.getAttribute("data-label-name") === labelName);
    }

    /**
     * Add specified label into category.
     * 분류 이름을 자동 완성 후보에 더하고 목록을 새로 읽는다.
     *
     * @param label
     * @private
     */
    function _addLabelIntoCategory(label){
        if(_isNewCategory(label.category)){
            vars.categories.push(label.category);
        }

        _reloadLabelList();
    }

    /**
     * Refresh element.list as PJAX style after add label.
     *
     * @private
     */
    function _reloadLabelList(){
        document.location.reload(true);
    }

    /**
     * "focus" event handler of inputName
     *
     * Shows preset color buttons, and fills inputColor with color code if it is empty.
     * Random color if entered category name is not exists before,
     * or color of first item in category if the category exists.
     *
     * @private
     */
    function _onFocusInputName(){
        elements.colorsWrap.show();

        const categoryName = elements.inputCategory.val().trim();
        const labelColor = _isNewCategory(categoryName) ? _getRandomColorCodeInPreset()
                                                      : _getFirstItemColorInCategory(categoryName);

        if(_isInputColorUnset()){
            elements.inputColor.val(labelColor);
            _updateInputBySelectedColor(elements.inputName, elements.inputColor, labelColor);
        }
    }

    /**
     * 새 라벨의 색이 아직 정해지지 않았는지 알려 준다. 텍스트 입력은 비어 있을 때이고, 색상 선택기(type=color)는 값이 늘 있으므로
     * 사용자가 고르기 전(견본을 누르거나 선택기를 움직이기 전)일 때이다(A-557).
     */
    function _isInputColorUnset(){
        if(elements.inputColor.attr("type") === "color"){
            return elements.inputColor.data("picked") !== true;
        }
        return elements.inputColor.val().length === 0;
    }

    /**
     * "input" event handler of inputColor (색상 선택기로 색을 고를 때)
     *
     * @private
     */
    function _onInputInputColor(){
        elements.inputColor.data("picked", true);
        _updateInputBySelectedColor(elements.inputName, elements.inputColor, elements.inputColor.val());
    }

    /**
     * Returns random color code in preset colors.
     *
     * @private
     * @returns {String}
     */
    function _getRandomColorCodeInPreset(){
        const presetColors = elements.colorsWrap.find(".btn-preset-color");
        const randomIndex = Date.now() % presetColors.length;
        const color = presetColors.get(randomIndex).style.backgroundColor;

        return _getRefinedHexColor(color);
    }

    /**
     * Returns background-color of first .issue-label in specified {@code categoryName}
     *
     * @param categoryName
     * @returns {String}
     * @private
     */
    function _getFirstItemColorInCategory(categoryName){
        const targetItem = _getCategoryElement(categoryName).find(".issue-label:first");
        const color = targetItem.css("background-color");

        return _getRefinedHexColor(color);
    }

    /**
     * "click" event handler of preset color button
     *
     * @param evt
     * @private
     */
    function _onClickBtnPresetColor(evt){
        const targetButton = $(evt.target);
        const targetColor = _getRefinedHexColor(targetButton.css('background-color'));

        elements.inputColor.val(targetColor);
        elements.inputColor.data("picked", true);
        elements.inputColor.focus();
        elements.colorsWrap.find(".btn-preset-color").removeClass("active");
        targetButton.addClass("active");

        _updateInputBySelectedColor(elements.inputName, elements.inputColor, targetColor);
    }

    /**
     * "blur" event handler of inputColor
     *
     * @private
     */
    function _onBlurInputColor(){
        const typedColor = elements.inputColor.val();

        if(typedColor.length < 1){
            return;
        }

        if(!_isValidColorExpr(typedColor)){
            $yona.alert(Messages("label.error.color", $yona.escapeHtml(typedColor)), () =>{
                elements.inputColor.focus();
            });
            return;
        }

        _updateInputBySelectedColor(elements.inputName,
                                    elements.inputColor,
                                    _getRefinedHexColor(typedColor));
    }

    function _onKeyUpInputColor(){
        if(!_isValidColorExpr(elements.inputColor.val())){
            return;
        }

        _updateInputBySelectedColor(elements.inputName,
                                    elements.inputColor,
                                    elements.inputColor.val());
    }

    /**
     * Get color code in HEX.
     * Returns false if given color expression is cannot be covered by RGBColor.
     *
     * @require common/yona.Common.js
     * @param color
     * @returns {*}
     * @private
     */
    function _getRefinedHexColor(color){
        return $yona.getHexColor(color || "");
    }

    /**
     * Update inputColor and inputName style with given color expression
     *
     * @require common/yona.Common.js
     * @param color
     * @private
     */
    function _updateInputBySelectedColor(inputName, inputColor, color){
        if(!color){
            return;
        }

        // 수정 모달은 이름 입력란을 칠하지 않고 옆의 현재 색 칩만 갱신한다(A-558)
        if(inputName.closest(".edit-label-form").length){
            _updateEditLabelChip(color);
            return;
        }

        // 텍스트 입력은 왼쪽 25px를 색 미리보기로 칠한다. 색상 선택기는 자기 색을 보이므로 그림자를 입히지 않는다(A-557).
        if(inputColor.attr("type") !== "color"){
            inputColor.css("cssText", _getPrefixedCSSText("box-shadow: inset 25px 0 0 " + color + " !important"));
        }
        inputName.css("background-color", color);
        inputName.removeClass("dimgray white").addClass($yona.getContrastColor(color));
    }

    /**
     * Returns CSS Text prefixed with -moz-, -webkit-.
     *
     * @param cssText
     * @returns {string}
     * @private
     * @example
     *
     * _getPrefixedCSSText('text-shadow: 1px 1px 0 #000');
     *
     * // Returns string below:
     * // text-shadow: 1px 1px 0 #000; -moz-text-shadow: 1px 1px 0 #000; -webkit-text-shadow: 1px 1px 0 #000;
     */
    function _getPrefixedCSSText(cssText){
        const result = [];
        const prefixes = ["", "-moz-", "-webkit-"];

        prefixes.forEach((prefix) =>{
            result.push(prefix + cssText);
        });

        return result.join(";");
    }

    /**
     * "click" event handler of label delete button
     * Show confirm to delete and send request to remove label.
     * 쓰이는 라벨이면 이슈, 게시글, 풀 리퀘스트의 수를 함께 보인다(D-176).
     *
     * @param evt
     * @private
     */
    function _onClickBtnDeleteLabel(evt){
        const { usedIssues, usedPosts, usedPulls } = evt.target.dataset;
        const used = [usedIssues, usedPosts, usedPulls].some((count) => Number(count) > 0);

        $yona.confirm(Messages("label.confirm.delete"), (data) =>{
            if(data.nButtonIndex === 1){
                sendOnce(evt.target, () => _requestRemoveLabel(evt.target));
            }
        }, used ? Messages("label.confirm.delete.used", usedIssues, usedPosts, usedPulls) : "");
    }

    /**
     * Send AJAX request to remove label with specified delete button
     *
     * @param target
     * @private
     */
    async function _requestRemoveLabel(target){
        const targetButton = $(target);

        try {
            await yona.http.ajax(targetButton.data("deleteUri"), {
                "method": "post",
                "data"  : {"_method": "delete"}
            });
        } catch (failure) {
            // v1.6은 실패 처리기가 없어 눌러도 아무 반응이 없었다(project-F18). 다른 요청과 같은 오류 알림을 띄우고 행은 그대로 둔다.
            _showError(failure, "button.delete");
            return;
        }
        _removeLabel(targetButton.attr("data-category-name"), targetButton.data("labelId"));
    }

    /**
     * Remove specified label from list
     *
     * @param categoryName
     * @param labelId
     * @private
     */
    function _removeLabel(categoryName, labelId){
        $('tr[data-label-id="' + labelId + '"]').remove();

        if(_isEmptyCategory(categoryName)){
            _removeCategory(categoryName);
        }
    }

    /**
     * Returns whether given category is empty in list.
     *
     * @param categoryName
     * @returns {boolean}
     * @private
     */
    function _isEmptyCategory(categoryName){
        return (_getCategoryElement(categoryName).find("tr[data-label-id]").length === 0);
    }

    /**
     * Remove specified category from list
     *
     * @param categoryName
     * @private
     */
    function _removeCategory(categoryName){
        _getCategoryElement(categoryName).remove();
    }

    /**
     * Returns category wrapper jQuery HTMLElement
     * This function used when to remove category, determine the category is empty
     * or other DOM traversal/manipulations.
     *
     * @param categoryName
     * @returns {*|jQuery|HTMLElement}
     * @private
     */
    function _getCategoryElement(categoryName){
        // 이름에 따옴표가 있어도 선택자가 깨지지 않도록 속성 값을 직접 비교한다
        return $("div.category-wrap").filter((i, el) => el.getAttribute("data-category-name") === categoryName);
    }

    /**
     * "click" event handler of edit category button.
     * Shows modal dialog element.editCategoryForm with .data() of clicked button.
     *
     * @param evt
     * @private
     */
    function _onClickBtnEditCategory(evt){
        const target = $(evt.currentTarget);

        elements.editCategoryForm.data(target.data());
        elements.editCategoryName.val(target.attr("data-category-name"));
        elements.editCategoryForm.find("[name=isExclusive]").val(target.data("categoryIsExclusive") + "").trigger("change.select2");
        bootstrap.Modal.getOrCreateInstance(elements.editCategoryForm[0]).show();
    }

    /**
     * "click" event handler of submit button on edit category form.
     * Send update category request to "categoryUpdateUri".
     * 실패하면 고치던 값을 다시 쓸 수 있게 창을 닫지 않는다.
     *
     * @private
     */
    async function _onClickBtnSubmitEditCategory(){
        const requestData = {
            "id"  : elements.editCategoryForm.data("categoryId"),
            "name": (elements.editCategoryName.val() || "").trim(),
            "isExclusive": elements.editCategoryExclusive.val(),
            "project.id" : elements.editCategoryForm.data("projectId")
        };

        NProgress.start();

        try {
            try {
                await yona.http.ajax(elements.editCategoryForm.data("categoryUpdateUri"), {
                    "method": "put",
                    "data"  : requestData
                });
            } catch (failure) {
                _showError(failure, "label.category.edit");
                return false;
            }
            bootstrap.Modal.getOrCreateInstance(elements.editCategoryForm[0]).hide();
            _reloadLabelList();
        } finally {
            NProgress.done();
        }
    }

    /**
     * 수정 모달의 현재 색 칩을 갱신한다. 칩은 이름 글자와 색을 보이고, 글자색은 바탕색에 맞춰 고른다.
     *
     * @param color 칩 바탕색
     * @private
     */
    function _updateEditLabelChip(color){
        const chip = elements.editLabelChip;
        if(!chip.length || !color){
            return;
        }

        chip.text((elements.editLabelName.val() || "").trim());
        chip.css("background-color", color);
        chip.removeClass("dimgray white").addClass($yona.getContrastColor(color));
    }

    /**
     * "click" event handler of edit label button.
     * Shows modal dialog element.editLabelForm with .data() of clicked button.
     *
     * @param evt
     * @private
     */
    function _onClickBtnEditLabel(evt){
        const target = $(evt.currentTarget);

        elements.editLabelForm.data(target.data()).data("labelName", target.attr("data-label-name"));
        elements.editLabelName.val(target.attr("data-label-name"));
        // 색상 선택기는 #rrggbb만 받으므로 저장된 색을 그 형식으로 맞춘다
        elements.editLabelColor.val(_getRefinedHexColor(target.data("labelColor")) || target.data("labelColor"));
        elements.editLabelCategory.val(target.data("categoryId")).trigger("change.select2");
        bootstrap.Modal.getOrCreateInstance(elements.editLabelForm[0]).show();

        _updateInputBySelectedColor(elements.editLabelName,
                                    elements.editLabelColor,
                                    target.data("labelColor"));
    }

    /**
     * "click" event handler of submit button on edit label form.
     * Send update label request to "labelUpdateUri".
     *
     * @private
     */
    function _onClickBtnSubmitEditLabel(){
        const requestData = {
            "name" : (elements.editLabelName.val() || "").trim(),
            "color": (elements.editLabelColor.val() || "").trim(),
            "category.id": elements.editLabelCategory.val()
        };

        // Check is label with same name exists on new category
        const categoryName = elements.editLabelCategory.select2("data")[0].text;
        const initialLabelName = elements.editLabelForm.data("labelName");
        const isLabelNameChanged = (requestData.name != initialLabelName);

        if(isLabelNameChanged && _isLabelExists(categoryName, requestData.name)){
            _popoverMessageOn(Messages("label.error.duplicated.in.category", categoryName), elements.editLabelName);
            return false;
        }

        // Check is entered color valid
        if(!_isValidColorExpr(requestData.color)){
            _popoverMessageOn(Messages("label.error.color", requestData.color), elements.editLabelColor);
            return false;
        }

        sendOnce(elements.editLabelForm[0], () => _updateLabel(requestData), true);
    }

    /**
     * 라벨 수정 요청을 보내고 결과에 따라 목록을 새로 읽거나 오류를 보인다. 실패하면 고치던 값을 다시 쓸 수 있게 창을 닫지 않는다.
     * 앞의 핸들러가 `return false`로 기본 동작을 막기도 하므로 `async`로 만들지 않고 이 함수로 분리했다.
     *
     * @param requestData
     * @private
     */
    async function _updateLabel(requestData){
        NProgress.start();

        try {
            try {
                await yona.http.ajax(elements.editLabelForm.data("updateUri"), {
                    "method": "put",
                    "data"  : requestData
                });
            } catch (failure) {
                _showError(failure, "label.edit");
                return false;
            }
            bootstrap.Modal.getOrCreateInstance(elements.editLabelForm[0]).hide();
            _reloadLabelList();
        } finally {
            NProgress.done();
        }
    }

    /**
     * "click" event handler of preset color buttons on editLabel form.
     *
     * @param evt
     * @private
     */
    function _onClickBtnPresetColorOnEditForm(evt){
        const targetButton = $(evt.target);
        const targetColor = _getRefinedHexColor(targetButton.css('background-color'));

        elements.editLabelColor.focus();
        elements.editLabelColor.val(targetColor);
        elements.editLabelColorsWrap.find(".btn-preset-color").removeClass("active");
        targetButton.addClass("active");

        _updateInputBySelectedColor(elements.editLabelName,
                                    elements.editLabelColor,
                                    targetColor);
    }

    /**
     * "blur" event handler of color input on editLabel form.
     *
     * @private
     */
    function _onBlurEditColor(){
        const refinedColor = _getRefinedHexColor(elements.editLabelColor.val());

        _updateInputBySelectedColor(elements.editLabelName,
                                    elements.editLabelColor,
                                    refinedColor);
    }

    function _onKeyUpEditColor(){
        if(!_isValidColorExpr(elements.editLabelColor.val())){
            return;
        }

        _updateInputBySelectedColor(elements.editLabelName,
                                    elements.editLabelColor,
                                    elements.editLabelColor.val());
    }

    /**
     * Returns whether given color expression is valid
     *
     * @param colorExpr
     * @returns {boolean}
     * @private
     */
    function _isValidColorExpr(colorExpr){
        // As RGBColor.js is too generous to validate HEX color expression,
        // Check length of colorExpr if it starts with '#' which means HEX.
        if(colorExpr.indexOf('#') === 0 &&
            !(colorExpr.length === 4 || colorExpr.length === 7)){
            return false;
        }

        return !!$yona.getHexColor(colorExpr);
    }

    /**
     * Show {@code message} bottom of {@code element}
     *
     * @param message
     * @param element
     * @private
     */
    function _popoverMessageOn(message, element){
        $yona.showPopover(element, {
            "placement": "bottom",
            "content"  : message
        });
    }

    _init(options || {});
};

export default LabelEditor;

register("yona.issue.LabelEditor", LabelEditor);
