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
import { onPageLeave } from "../core/page.js";

/** 문서에 거는 처리기의 이름 공간이다. 목록을 거를 때마다 이 모듈이 다시 시작하므로 앞의 것을 떼고 건다. */
const DOCUMENT_CLICK = "click.massUpdate";
let leaveRegistered = false;

/** 문서와 전역 단축키에 건 것을 모두 뗀다. 사이드바로 다른 화면에 가도 문서는 그대로이므로 남기면 안 된다. */
function detachGlobalHandlers(){
    $(document).off(DOCUMENT_CLICK);
    yona.ShortcutKey.detach("CTRL+A");
}

const MassUpdate = function(htOptions){

    const htVar = {};
    const htElement = {};

    /**
     * initialize
     */
    function _init(htOptions){
        _initVar(htOptions || {});
        _initElement(htOptions || {});
        _attachEvent();
        _markStuckWhileScrolling();
    }

    /**
     * 막대 줄이 `position: sticky`로 화면 위쪽에 붙어 있는 동안 `stuck` 클래스를 켠다.
     * CSS는 붙었는지를 알 수 없어, 줄이 붙기 전 자연스러운 위치가 화면 맨 위에 닿았는지 본다(A-301).
     * 예전에는 스크롤과 창 크기 변경마다 `getBoundingClientRect()`를 읽었고, 지금은 `IntersectionObserver`가 알려 준다(D-124, 동작 차이 10번).
     *
     * `stuck`이 붙으면 줄의 패딩이 바뀌어 높이가 달라지므로 줄 자신을 관찰하면 떨림이 생긴다. 그래서 줄 바로 위에 높이 0의 표지를 두고
     * 그것을 관찰한다. 표지의 윗변이 화면 위로 올라가(1px 안쪽 기준) 사라지면 줄이 붙은 것이다.
     */
    function _markStuckWhileScrolling(){
        const $row = $('.filter-wrap.mass-update-sticky');
        if($row.length === 0){
            return;
        }
        const sentinel = document.createElement('div');
        sentinel.setAttribute('aria-hidden', 'true');
        sentinel.style.cssText = 'height:0;margin:0;padding:0;border:0;';
        $row[0].parentNode.insertBefore(sentinel, $row[0]);
        const observer = new IntersectionObserver((entries) =>{
            const entry = entries[entries.length - 1];
            $row.toggleClass('stuck', !entry.isIntersecting && entry.boundingClientRect.top <= 0);
        }, {"rootMargin": "-1px 0px 0px 0px", "threshold": [0, 1]});
        observer.observe(sentinel);
    }

    /**
     * initialize variables except element
     */
    function _initVar(htOptions){
        htVar.nTotalPages = htOptions.nTotalPages || 1;
        htVar.sIssueCheckBoxesSelector = htOptions.sIssueCheckBoxesSelector;
        htVar.sIssueCheckedBoxesSelector = htVar.sIssueCheckBoxesSelector + ':checked';
        htVar.sActionURL = htOptions.sURL;
        htVar.htExclusiveLabels = {};
        htVar.detachingLabelName = htOptions.welDetachingLabel.data('name') + '[]';

        // 상태는 드롭다운이 아니라 "닫기"/"다시 열기" 단추(`[data-mass-state]`)로 바꿨다. 옛 드롭다운 요소가 있으면 그대로 쓴다.
        htVar.oState     = (htOptions.welState && $(htOptions.welState).length) ? new yona.ui.Dropdown({"elContainer": htOptions.welState}) : null;
        htVar.oAssignee  = new yona.ui.Dropdown({"elContainer": htOptions.welAssignee});
        htVar.oMilestone = new yona.ui.Dropdown({"elContainer": htOptions.welMilestone});
        htVar.oAttachingLabel = new yona.ui.Dropdown({"elContainer": htOptions.welAttachingLabel});
        htVar.oDetachingLabel = new yona.ui.Dropdown({"elContainer": htOptions.welDetachingLabel});
    }

    /**
     * initialize element
     */
    function _initElement(htOptions){
        htElement.welContainer  = $(".inner");
        htElement.welBtnAdvance = $(".btn-advanced");
        htElement.welPagination = $(htOptions.elPagination || "#pagination");

        htElement.welMassUpdateForm = htOptions.welMassUpdateForm;
        htElement.welMassUpdateButtons = htOptions.welMassUpdateButtons;
        htElement.waCheckboxes  = $(htOptions.sIssueCheckBoxesSelector);

        htElement.welBtnAttachingLabel = $(htOptions.welAttachingLabel).find("button");
        htElement.welBtnDetachingLabel = $(htOptions.welDetachingLabel).find("button");
        htElement.welAttachLabels = $('#attach-label-list');
        htElement.welDetachLabels = $('#delete-label-list');
    }

    /**
     * attach event handlers
     */
    function _attachEvent(){
        // massUpdate dropdowns
        if(htVar.oState){
            htVar.oState.onChange(_onChangeUpdateField);
        }
        htVar.oMilestone.onChange(_onChangeUpdateField);
        htVar.oAssignee.onChange(_onChangeUpdateField);
        htVar.oAttachingLabel.onChange(_onChangeAttachingLabelField);
        htVar.oDetachingLabel.onChange(_onChangeUpdateField);

        $(document).off(DOCUMENT_CLICK);
        if(!leaveRegistered){
            leaveRegistered = true;
            onPageLeave(() =>{
                leaveRegistered = false;
                detachGlobalHandlers();
            });
        }

        // 상태 단추: 누르면 state 값을 담아 선택한 이슈 모두를 제출한다
        $(document).on(DOCUMENT_CLICK, '[data-mass-state]', function(){
            _addFormField(htElement.welMassUpdateForm, 'state', $(this).data('mass-state'));
            _onChangeUpdateField();
        });

        // 선택 해제
        $(document).on(DOCUMENT_CLICK, '[data-mass-clear]', function(weEvt){
            weEvt.preventDefault();
            $(htVar.sIssueCheckBoxesSelector).prop('checked', false);
            _onCheckIssue();
        });

        // massUpdate checkboxes
        htElement.waCheckboxes.change(_onCheckIssue);
        if($(htVar.sIssueCheckedBoxesSelector).length > 0){ // if already checked box exists
            _onCheckIssue();
        }

        // 전체 선택 체크박스는 없앴다(A-526). 이슈를 하나 이상 고르면 도구줄의 "모두 선택" 링크로, 또는 Ctrl+A로 모든 이슈를 고른다.
        $(document).on(DOCUMENT_CLICK, '[data-mass-select-all]', function(weEvt){
            weEvt.preventDefault();
            _selectAll();
        });
        yona.ShortcutKey.attach("CTRL+A", (htInfo) =>{
            if(!htInfo.bFormInput){
                htInfo.weEvt.preventDefault();
                _selectAll();
                return false;
            }
        });
    }

    /**
     * Add a hidden input element into the given form.
     */
    function _addFormField(welForm, sName, sValue) {
        $('<input>').attr({
            'type': 'hidden',
            'name': sName,
            'value': sValue
        }).appendTo(welForm);
    }

    /**
     * When check an issue, enable Mass Update dropdowns if only one or
     * more issues are checked, otherwise disable them.
     */
    function _onCheckIssue(){
        const waChecked = $(htVar.sIssueCheckedBoxesSelector);
        const bDisabled = (waChecked.length === 0);

        htElement.welMassUpdateButtons.attr('disabled', bDisabled);
        _renderSelection(waChecked);

        if(bDisabled){
            _restoreLabelList();
        } else {
            _makeLabelListByChecked(waChecked);
        }
    }

    /**
     * 목록의 모든 이슈를 고른다.
     */
    function _selectAll(){
        $(htVar.sIssueCheckBoxesSelector).prop('checked', true).change();
        _onCheckIssue();
    }

    /**
     * 선택 개수와 도구줄 표시를 갱신한다. 하나도 고르지 않으면 `.mass-update-wrap`의 `has-selection`이 없어 단추들이 숨고(CSS),
     * 고르면 "N개 선택됨"과 함께 나타난다. 선택한 이슈가 열려 있으면 "닫기", 닫혀 있으면 "다시 열기"를 보이고 섞여 있으면 둘 다 보인다.
     *
     * @param {Wrapped Array} waChecked
     */
    function _renderSelection(waChecked){
        const nCount = waChecked.length;
        $('.mass-update-wrap').toggleClass('has-selection', nCount > 0);
        $('.mass-count').text(nCount);
        $('[data-mass-select-all]').prop('hidden', nCount >= $(htVar.sIssueCheckBoxesSelector).length);

        let bOpen = false, bClosed = false;
        waChecked.each((i, el) =>{
            const sState = String($(el).data('issue-state') || '').toLowerCase();
            if(sState === 'closed'){
                bClosed = true;
            } else {
                bOpen = true;
            }
        });
        $('[data-mass-state="CLOSED"]').prop('hidden', !bOpen);
        $('[data-mass-state="OPEN"]').prop('hidden', !bClosed);
    }

    /**
     * Restore labels list
     */
    function _restoreLabelList(){
        htElement.welAttachLabels.find('li').show();
        htElement.welDetachLabels.find('li').show();
    }

    /**
     * Make label list by checked issue item
     *
     * @param {Wrapped Array} waChecked
     */
    function _makeLabelListByChecked(waChecked){
        const htLabels = _getLabelsByChecked(waChecked);

        _restoreLabelList();
        _setAttachLabelList(htLabels, waChecked.length);
        _setDetachLabelList(htLabels);
    }

    /**
     * set AttachLabels list
     * make list without labels on checked issue
     *
     * @param {Hash Table} htLabels
     * @param {Number} nLength Numbers of checked issues
     */
    function _setAttachLabelList(htLabels, nLength){
        let sCategory, sLabelId, aCategoryIds, htLabel;
        let bVisible = false;

        // Reset
        htVar.htExclusiveLabels = {};

        for(sCategory in htLabels){
            for(sLabelId in htLabels[sCategory]){
                htLabel = htLabels[sCategory][sLabelId];

                if(htLabel.issues.length === nLength){
                    htElement.welAttachLabels.find('[data-value="' + sLabelId + '"]').hide();
                }

                if(htLabels[sCategory][sLabelId].exclusive){
                    aCategoryIds = htVar.htExclusiveLabels[htLabels[sCategory][sLabelId].categoryId] || [];
                    aCategoryIds.push(sLabelId);
                    htVar.htExclusiveLabels[htLabels[sCategory][sLabelId].categoryId] = aCategoryIds;
                }
            } // end-for-label

            bVisible = _getLabelCategoryVisibility(htElement.welAttachLabels, sCategory) || bVisible;
        } // end-for-category

        // v1.6은 `htLabels.hasOwnProperty()`에 인자가 없어 항상 false라 단추가 늘 켜져 있었다(C011).
        // 위의 반복은 체크한 이슈가 가진 라벨의 분류만 훑는다. 라벨이 없는 이슈만 골라도 프로젝트에 붙일 라벨이 있으면 단추는 켜져야 하므로,
        // 켜짐 여부는 목록 전체에서 숨겨지지 않은 라벨이 하나라도 남았는지로 정한다.
        bVisible = htElement.welAttachLabels.find('li').filter((i, el) => typeof $(el).data("value") !== "undefined" && $(el).css("display") !== "none").length > 0;
        htElement.welBtnAttachingLabel.attr("disabled", !bVisible);
    }

    /**
     * Hide category itself if all items are invisible
     *
     * @param {Wrapped Element} welList Target Label List
     * @param {String} sCategory CategoryName
     *
     * @return {Boolean} Returns does category visible
     */
    function _getLabelCategoryVisibility(welList, sCategory){
        let welItem;
        let bHidden = true;
        // 분류 이름에 따옴표가 있어도 선택자가 깨지지 않도록 속성 값을 직접 비교한다
        const waCategoryItems = welList.find('li').filter((i, el) => $(el).attr("data-category") === sCategory);

        waCategoryItems.each((i, el) =>{
            welItem = $(el);

            if(typeof welItem.data("value") !== "undefined"){
                bHidden = bHidden && (welItem.css("display") === "none");
            }
        });

        if(bHidden){
            waCategoryItems.hide();
        }

        return !bHidden;
    }

    /**
     * set DetachLabels list
     * make list with labels on checked issue
     * make detaching button disabled if no labels on checked issue
     *
     * @param {Hash Table} htLabels
     */
    function _setDetachLabelList(htLabels){
        const aHTML = [];
        let sCategory, sLabelId, htLabel;
        const sTpl = $("#labelListItem").text();

        // Category
        for(sCategory in htLabels){
            // 분류 이름은 사용자가 정한 글자이므로 이스케이프해서 넣는다(HTML이 든 이름이 실행되던 저장형 XSS)
            aHTML.push($yona.tmpl('<li class="disabled" data-category="${category}"><span>${category}</span></li>', {"category": $yona.escapeHtml(sCategory)}));

            // Label
            for(sLabelId in htLabels[sCategory]){
                htLabel = htLabels[sCategory][sLabelId];
                aHTML.push($yona.tmpl(sTpl, {
                    "id"      : $yona.escapeHtml(htLabel.id),
                    "category": $yona.escapeHtml(htLabel.category),
                    "name"    : $yona.escapeHtml(htLabel.name)
                }));
            }

            aHTML.push('<li class="divider"></li>');
        }

        if(aHTML.length > 0){
            htElement.welDetachLabels.html(aHTML.join("\n"));
        } else {
            htElement.welBtnDetachingLabel.attr("disabled", true);
        }
    }

    /**
     * Get labels by checked issue item
     *
     * @param {Wrapped Array} waChecked
     * @return {Hash Table}
     */
    function _getLabelsByChecked(waChecked){
        const htLabels = {};
        let welCheck, sIssueLabels, aIssueLabels, aLabel;
        let sCategory, sLabelId, sLabelName, sCategoryId, bExclusiveCategory;

        waChecked.each((i, el) =>{
            welCheck = $(el);
            sIssueLabels = welCheck.data("issueLabels");

            if(!sIssueLabels){
                return;
            }

            sIssueLabels.split("|").forEach((sLabel) =>{
                if(sLabel === ""){
                    return;
                }

                aLabel = sLabel.split(",");
                sCategory  = aLabel[0];
                sLabelId   = aLabel[1];
                sLabelName = aLabel[2];
                sCategoryId = aLabel[3];
                bExclusiveCategory = (aLabel[4] === 'true');

                htLabels[sCategory] = htLabels[sCategory] || {}; // category
                htLabels[sCategory][sLabelId] = htLabels[sCategory][sLabelId] || {"id":sLabelId, "name":sLabelName, "category":sCategory, "categoryId":sCategoryId, "exclusive":bExclusiveCategory}; // label
                htLabels[sCategory][sLabelId].issues = htLabels[sCategory][sLabelId].issues || []; // issues to count
                htLabels[sCategory][sLabelId].issues.push(welCheck.data("issue-id"));
            });
        });

        return htLabels;
    }

    /**
     * When change the value of any field in the Mass Update form, submit
     * the form and request to update issues.
     */
    function _onChangeUpdateField(){
        let nCnt = 0;
        const welForm = htElement.welMassUpdateForm;
        const sItemId = _getCurrentItemIdByScrollTop();

        if(sItemId){
            welForm.attr("action", htVar.sActionURL + "#" + sItemId);
        }

        $(htVar.sIssueCheckedBoxesSelector).each(function(){
            _addFormField(
                welForm,
                'issues[' + (nCnt++) + '].id',
                $(this).data('issue-id')
            );
        });

        welForm.submit();
    }

    function _getCurrentItemIdByScrollTop(){
        const nScrollTop = $(window).scrollTop();
        const sItemId = $(".post-item").filter((i,el) =>{
            return ($(el).offset().top > nScrollTop);
        }).first().prev().attr("id");

        return sItemId;
    }


    function _onChangeAttachingLabelField(sLabelId){
        const aDetachLabels = htVar.htExclusiveLabels[htElement.welAttachLabels.find('[data-value="' + sLabelId + '"]').data('category')] || [];
        for(let i = 0; i < aDetachLabels.length; i++) {
            if(sLabelId !== aDetachLabels[i]){
                _addFormField(
                    htElement.welMassUpdateForm,
                    htVar.detachingLabelName,
                    aDetachLabels[i]
                );
            }
        }

        _onChangeUpdateField.apply(this, arguments);
    }

    _init(htOptions);
};

export default MassUpdate;

register("yona.issue.MassUpdate", MassUpdate);
