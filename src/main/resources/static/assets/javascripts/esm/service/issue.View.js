/**
 *  Yona, 21st Century Project Hosting SW
 *  <p>
 *  Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 *  https://yona.io
 **/

import { register } from "../namespace.js";
import { isValidDate } from "../dates.js";
import { contentReplaced } from "../content.js";
import { saveInOrder, sendOnce } from "../util.js";

const View = function(options){

    const vars = {};
    const elements = {};

    /**
     * Initialize
     * @param {Hash Table} options
     */
    function _init(options){
        _initElement(options || {});
        _initVar(options || {});
        _attachEvent();

        _initFileUploader();
        _initFileDownloader();
        _initCommentAndCloseButton();

    }

    /**
     * Initialize HTML Element variables
     *
     * @private
     */
    function _initElement(options){
        elements.uploader = $("#upload");
        elements.textarea = $('textarea[data-editor-mode="comment-body"]');

        elements.btnWatch = $('#watch-button');
        elements.issueInfoWrap = $(".issue-info");
        elements.dueDateStatus = elements.issueInfoWrap.find(".duedate-status");

        elements.timelineWrap = $("#timeline");
        elements.timelineList = elements.timelineWrap.find(".timeline-list");

        elements.dueDate = $("#issueDueDate");

        elements.btnVoteComment = $(options.btnVoteComment || '[data-request-type="comment-vote"]');
    }

    /**
     * Initialize variables
     *
     * @param options
     * @private
     */
    function _initVar(options){
        vars.issueId = options.issueId;
        vars.urls = options.urls;
        vars.nextState = options.nextState;
        vars.tplFileItem = $('#tplAttachedFile').text();

        // 정보창을 열 때의 값이다. 저장하지 못하면 서버에 저장된 값으로 되돌린다
        vars.initialValues = new Map();
        vars.save = saveInOrder(_restoreField);
        elements.issueInfoWrap.find("[data-toggle=select2], [data-toggle=calendar]").each((i, field) =>{
            vars.initialValues.set(field, $(field).val());
        });

        // for auto-update
        vars.isTimelineUpdating = false;
        vars.isTimelineStale = false;
        vars.isTextareaOnFocused = false;
        vars.timelineHTML = elements.timelineList.html();
        vars.timelineItems = _countTimelineItems();

        // for comment-and-close
        vars.nextState = options.nextState;
    }

    /**
     * Attach event handler
     */
    function _attachEvent(){
        // Watch button
        elements.btnWatch.on("click", _onClickBtnWatch);

        // Vote button on comment
        elements.timelineWrap.on("click", '[data-request-type="comment-vote"]', _onClickCommentVote);

        // Update issue info
        elements.issueInfoWrap.on("change", "[data-toggle=select2]", _onChangeIssueInfo);
        elements.issueInfoWrap.on("change", "[data-toggle=calendar]", _onChangeDueDate);

        // Detect textarea events for autoUpdate timeline
        elements.textarea.on({
           "focus": _onFocusCommentTextarea,
           "blur" : _onBlurCommentTextarea
        });
    }

    function _onClickCommentVote(){
        sendOnce(this, () => yona.http.ajax($(this).data("requestUri"), {
            "method"  : "post",
            "success" : function(){
                location.reload();
            },
            "error" : function(res){
                // 댓글이 없거나 추천할 수 없으면 서버가 메시지 키를 글자로 준다. 권한 오류의 HTML 화면 등 그 밖의 본문은 보이지 않는다
                if(/^[\w-]+(\.[\w-]+)+$/.test(res.responseText || "")){
                    $yona.notify(Messages(res.responseText), 3000);
                } else {
                    _notifyFailure(Messages("common.comment.vote"), res);
                }
            }
        }), true);
    }

    /**
     * 요청이 실패했음을 응답의 상태와 함께 알린다.
     *
     * @param {String} title 하려던 일
     * @param {Object} res 실패한 응답
     * @private
     */
    function _notifyFailure(title, res){
        $yona.notify(Messages("error.failedTo", title, res.status, res.statusText));
    }

    /**
     * on change dueDate input field
     *
     * @param evt
     * @private
     */
    function _onChangeDueDate(evt){
        const element = $(this);
        const dueDate = (element.val() || "").trim();

        // if dueDate is not empty and invalid
        if(dueDate && !isValidDate(dueDate)){
            $yona.notify(Messages("issue.error.invalid.duedate"), 3000);
            element.focus();
            return;
        }

        if(element.data("oval") !== element.val()){
            element.data("oval", element.val());
        }

        _requestUpdateIssue(evt, (res) =>{
            // 마감일을 지우거나 닫힌 이슈라 서버가 메시지를 주지 않으면(null) 비운다. v1.6은 "(null)"을 그대로 보였다(issue-F8)
            elements.dueDateStatus.html(res.dueDateMsg == null ? "" : "(" + res.dueDateMsg + ")");
            if (res.isOverDue) {
                elements.dueDateStatus.addClass("overdue");
            } else {
                elements.dueDateStatus.removeClass("overdue");
            }
        });
    }

    /**
     * "change" event handler of issue info select2 fields.
     *
     * @param evt
     * @private
     */
    function _onChangeIssueInfo(evt){
        _requestUpdateIssue(evt);
    }

    /**
     * Send request to update issue info
     * like as assignee.id, milestone.id and labelIds.
     *
     * @param evt
     * @param callback
     * @private
     */
    async function _requestUpdateIssue(evt, callback){
        const field = $(evt.target);
        const fieldName = field.data("fieldName") || field.prop("name");
        const fieldValue = field.val();
        const labelChanges = (fieldName === "labelIds") ? yona.ui.Select2.selectionChanges(evt.target) : null;
        const changes = labelChanges ? yona.ui.Select2.changeEntries(labelChanges)
            : [{"key": field[0], "value": fieldValue, "before": vars.initialValues.get(field[0])}];

        // Send request to update issueInfo
        let res;
        try {
            res = await vars.save(changes, () => yona.http.ajax(vars.urls.massUpdate, {
                "method"  : "post",
                "dataType": "json",
                "data"    : _getUpdateIssueRequestData(fieldName, fieldValue, labelChanges)
            }));
        } catch (failure) {
            _notifyFailure(Messages("issue.update." + fieldName), failure);
            return;
        }

        _updateTimeline();

        $yona.notify(Messages("issue.update." + fieldName), 3000);

        if(typeof callback === "function"){
            callback(res, fieldName, fieldValue, evt);
        }
    }

    /**
     * 저장하지 못한 변경을 정보창에서 되돌린다. 그대로 두면 저장된 것처럼 보이고, 라벨은 다음 변경 때에도 서버에 보내지지 않는다.
     *
     * @param {HTMLElement|String} key 되돌릴 입력란. 라벨이면 라벨 번호이다
     * @param savedValue 서버에 저장된 값. 라벨이면 붙어 있는지이다
     * @param failedValue 저장하지 못한 값
     * @private
     */
    function _restoreField(key, savedValue, failedValue){
        if(typeof key === "string"){
            yona.ui.Select2.revertChanges(elements.issueInfoWrap.find("[name=labelIds]"), savedValue ? {"added": [], "removed": [{"id": key}]} : {"added": [{"id": key}], "removed": []});
            return;
        }

        const field = $(key);
        if(field.is("select")){
            yona.ui.Select2.restoreValue(field, failedValue, savedValue);
        } else if(field.val() === failedValue){
            field.val(savedValue).data("oval", savedValue);
        }
    }

    /**
     * Returns request data to update issue info.
     *
     * @param fieldName
     * @param fieldValue
     * @param {{added: Array, removed: Array}|null} labelChanges
     * @returns {Hash Table}
     * @private
     */
    function _getUpdateIssueRequestData(fieldName, fieldValue, labelChanges){
        const requestData = {"issues[0].id": vars.issueId};

        if(labelChanges){
            requestData["attachingLabelIds"] = _getIdProps(labelChanges.added);
            requestData["detachingLabelIds"] = _getIdProps(labelChanges.removed);
        } else {
            requestData[fieldName] = fieldValue;
        }

        if(fieldName === "dueDate"){
            requestData["isDueDateChanged"] = true;
        }

        return requestData;
    }

    /**
     * Returns "id" properties of given object.
     * If {@code source} is array, extract "id" property of each object in the array.
     *
     * @param source
     * @returns {Array}
     * @private
     */
    function _getIdProps(source){
        const result = [];

        if(source instanceof Array){
            source.forEach((obj) =>{
                if(obj && obj.id){
                    result.push(obj.id);
                }
            });
        } else if(source && source.id){
            result.push(source.id);
        }

        return (result.length > 0) ? result : undefined;
    }

    /**
     * "focus" event handler of textarea
     * _onLoadTimeline references {@code vars.isTextareaOnFocus}
     * to hold steady scroll position from textarea
     *
     * @private
     */
    function _onFocusCommentTextarea(){
        vars.isTextareaOnFocused = true;
    }

    /**
     * "blur" event handler of textarea
     *
     * @private
     */
    function _onBlurCommentTextarea(){
        vars.isTextareaOnFocused = false;
    }

    /**
     * "click" event handler of watch/unwatch button.
     * Toggles watch/unwatch issue.
     *
     * @param evt
     * @private
     */
    function _onClickBtnWatch(evt){
        const button = $(evt.target);
        const watching = button.data("watching");
        const url = watching ? vars.urls.unwatch : vars.urls.watch;

        sendOnce(evt.currentTarget, () => yona.http.post(url).then(() =>{
            button.data("watching", !watching)
                .toggleClass('ybtn-watching')
                .html(Messages(!watching ? "issue.unwatch" : "issue.watch"))
                .blur();

            $yona.notify(Messages(watching ? "issue.unwatch.start" : "issue.watch.start"), 3000);
        }, (failure) =>{ _notifyFailure(Messages(watching ? "issue.unwatch" : "issue.watch"), failure); }));
    }

    /**
     * Initialize fileUploader
     *
     * @private
     */
    function _initFileUploader(){
        const oUploader = yona.Files.getUploader(elements.uploader, elements.textarea);

        if(oUploader){
            (new yona.Attachments({
                "elContainer"  : elements.uploader,
                "elTextarea"   : elements.textarea,
                "sTplFileItem" : vars.tplFileItem,
                "sUploaderId"  : oUploader.attr("data-namespace")
            }));
        }
    }

    /**
     * Initialize fileDownloader
     *
     * @param target
     * @private
     */
    function _initFileDownloader(target){
        (target || $(".attachments")).each((i, container) =>{
            if(!$(container).data("isYobiAttachment")){
                (new yona.Attachments({"elContainer": container}));
            }
        });
    }

    /**
     * 타임라인을 다시 읽는다. 읽는 중에 다시 부르면 먼저 보낸 요청의 응답에 새 변경이 없을 수 있으므로 끝난 뒤 한 번 더 읽는다.
     *
     * @private
     */
    async function _updateTimeline(){
        if(vars.isTimelineUpdating){
            vars.isTimelineStale = true;
            return;
        }

        vars.isTimelineUpdating = true;

        try {
            let resultHTML;
            try {
                resultHTML = await yona.http.get(vars.urls.timeline);
            } catch (failure) {
                return; // 실패해도 아래 finally에서 갱신 중 표시만 풀면 된다(예전에도 실패 처리기가 없었다)
            }
            _onLoadTimeline(resultHTML);
        } finally {
            vars.isTimelineUpdating = false;
            if(vars.isTimelineStale){
                vars.isTimelineStale = false;
                _updateTimeline();
            }
        }
    }

    /**
     * Render issue timeline on load HTML
     *
     * @param resultHTML
     * @private
     */
    function _onLoadTimeline(resultHTML){
        clearTimeout(vars.timelineTimer); // 앞서 읽어 바꾸려던 내용보다 지금 읽은 것이 새것이다
        if(resultHTML === vars.timelineHTML){ // update only HTML has changed
            _unfixTimelineHeight();
            return;
        }

        _fixTimelineHeight();

        const timelineList = _getRenderedTimeline(resultHTML);

        vars.timelineTimer = setTimeout(() =>{
            if(!_replaceTimeline(timelineList)){
                _unfixTimelineHeight();
                return;
            }
            vars.timelineHTML = resultHTML;

            const isChanged = (vars.timelineItems !== _countTimelineItems());
            const isTimelineChangedOnTyping = vars.isTextareaOnFocused && isChanged;

            const scrollGap = isTimelineChangedOnTyping ?
                (elements.textarea.offset().top - $(document).scrollTop()) : 0;

            _unfixTimelineHeight();

            if(isTimelineChangedOnTyping){
                $(document).scrollTop(elements.textarea.offset().top - scrollGap);
            }
        }, 500);
    }

    /**
     * 타임라인을 [timelineList]로 바꾸고 새 요소를 초기화한다.
     * 사용자가 열어 두었거나 고친 입력 폼은 새로 그린 것 대신 원래 요소를 옮겨 넣어 쓰던 글, 올린 파일, 처리기를 지킨다.
     *
     * @param {jQuery} timelineList 아직 문서에 붙이지 않은 새 타임라인
     * @returns {boolean} 바꾸었는지. 쓰던 폼의 댓글이 새 타임라인에 없으면(그 사이 지워짐) 글을 잃지 않도록 바꾸지 않는다
     * @private
     */
    function _replaceTimeline(timelineList){
        const editing = _findEditingForms().map((form) =>{
            const selector = form.id ? "#" + form.id : "#" + $(form).closest(".comment").attr("id") + " .child-comment-input-form";
            return {"form": form, "fresh": timelineList.find(selector)};
        });
        if(editing.some((item) => item.fresh.length === 0)){
            return false;
        }

        const focused = document.activeElement;
        const isFocusInForm = editing.some((item) => item.form.contains(focused));
        const selection = isFocusInForm ? [focused.selectionStart, focused.selectionEnd] : null;

        // 수정 폼을 열면 본문이 숨으므로 새 본문도 같은 상태로 맞춘다
        editing.forEach((item) =>{
            if(item.form.id){
                const bodySelector = "#" + item.form.id.replace("comment-editform-", "comment-body-");
                timelineList.find(bodySelector).css("display", elements.timelineList.find(bodySelector).prop("style").display);
            }
        });

        // 떼어 두지 않으면 jQuery가 옛 타임라인을 지우면서 폼의 처리기도 지운다
        editing.forEach((item) =>{ $(item.form).detach(); });
        elements.timelineList.replaceWith(timelineList);
        elements.timelineList = timelineList;
        contentReplaced(timelineList[0]);
        editing.forEach((item) =>{ item.fresh.replaceWith(item.form); });

        if(isFocusInForm){
            focused.focus({"preventScroll": true});
            if(typeof selection[0] === "number"){
                focused.setSelectionRange(selection[0], selection[1]);
            }
        }
        return true;
    }

    /**
     * 타임라인에서 사용자가 쓰고 있는 폼(댓글 수정, 대댓글)을 찾는다. 열려 있거나 처음 내용과 달라진 것이다.
     *
     * @returns {Array<HTMLElement>}
     * @private
     */
    function _findEditingForms(){
        return elements.timelineList.find("[id^=comment-editform-], .child-comment-input-form").get().filter((form) =>{
            // `value`는 줄바꿈이 항상 LF이지만 `defaultValue`는 innerHTML로 넣은 CRLF를 그대로 가지므로 맞춰 비교한다
            const isChanged = Array.from(form.querySelectorAll("textarea"))
                .some((textarea) => textarea.value !== textarea.defaultValue.replace(/\r\n?/g, "\n"));
            return isChanged || $(form).css("display") !== "none";
        });
    }

    /**
     * fix timeline height with current height
     *
     * @private
     */
    function _fixTimelineHeight(){
        elements.timelineWrap.height(elements.timelineWrap.height());
    }

    /**
     * unfix timeline height
     *
     * @private
     */
    function _unfixTimelineHeight(){
        elements.timelineWrap.height("");
        vars.timelineItems = _countTimelineItems();
    }

    /**
     * Get issue timeline element which filled with specified HTML String
     *
     * @param sHTML
     * @returns {*}
     * @private
     */
    function _getRenderedTimeline(timelineHTML){
        const timelineList = elements.timelineList.clone();
        timelineList.html(timelineHTML);

        _initFileDownloader(timelineList.find(".attachments"));
        yona.Markdown.enableMarkdown(timelineList.find("[markdown]"));

        return timelineList;
    }

    /**
     * Count items in timeline
     * for detect timeline has updated
     *
     * @returns {*}
     * @private
     */
    function _countTimelineItems(){
        return elements.timelineList.find("ul.comments > li").length;
    }

    /**
     * Add "comment & close" like button at comment form
     * 상태를 바꿀 수 없는 사용자에게는 서버가 nextState를 비워 보내며, 그때는 단추를 보이지 않는다
     *
     * @private
     */
    function _initCommentAndCloseButton(){
        if(!vars.nextState){
            return;
        }

        const commentForm = $("#comment-form");
        const dynamicCommentBtn = $("#dynamic-comment-btn");
        const withStateTransitionInput = $("<input type='hidden' name='withStateTransition'>");

        commentForm.prepend(withStateTransitionInput);

        dynamicCommentBtn.removeClass("hidden");
        dynamicCommentBtn.html(Messages("button.nextState." + vars.nextState));
        dynamicCommentBtn.on("click", (evt) =>{
            if(elements.textarea.val().length > 0){
                withStateTransitionInput.val("true");
                commentForm.submit();
            } else {
                withStateTransitionInput.val("");
                // 상태를 바꾸는 요청이라 GET 이동이 아니라 POST로 보낸다. 서버가 보기 화면으로 보내므로 끝나면 새로 고친다(issue-F7)
                sendOnce(evt.currentTarget, () => yona.http.post(vars.urls.nextState).then(() => { location.reload(); },
                    (failure) => { _notifyFailure(Messages("button.nextState." + vars.nextState), failure); return false; }), true);
            }
        });

        elements.textarea.on("keyup", () =>{
            if(elements.textarea.val().length > 0){
                dynamicCommentBtn.html(Messages("button.commentAndNextState." + vars.nextState));
            } else {
                dynamicCommentBtn.html(Messages("button.nextState." + vars.nextState));
            }
        });

        // if yona.ShortcutKey exists
        if(yona.ShortcutKey){
            yona.ShortcutKey.attach("CTRL+SHIFT+ENTER", (htInfo) =>{
                if(htInfo.welTarget.is(elements.textarea)){
                    dynamicCommentBtn.click();
                }
            });
        }
    }


    // initialize
    _init(options || {});
};

export default View;

register("yona.issue.View", View);
