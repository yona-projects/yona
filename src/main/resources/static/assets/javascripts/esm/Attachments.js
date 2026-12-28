/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

import { register } from "./namespace.js";
import { sendOnce, serverUrl } from "./util.js";

const Attachments = function(htOptions) {
    const htVar = {};
    let htElements = {};

    /**
     * initialize fileUploader
     *
     * @param {Hash Table} htOptions
     * @param {Variant} htOptions.elContainer
     * @param {Variant} htOptions.elTextarea
     * @param {String}  htOptions.sTplFileList
     * @param {String}  htOptions.sTplFileItem
     * @param {String}  htOptions.sResourceId
     * @param {String}  htOptions.sResourceType
     * @param {String}  htOptions.sUploaderID
     */
    function _init(htOptions){
        htOptions = htOptions || {};

        _initVar(htOptions);
        _initElement(htOptions);

        // Request attachments only if the container is specified.
        if (htVar.attachments) {
            _updateAttachments(htVar.attachments);
        } else if ((htVar.sResourceType && htVar.sResourceId) || htVar.attachments) {
            _requestList();
        }


        if(htOptions.sUploaderId){
            _attachUploaderEvent(htOptions.sUploaderId);
        }
    }

    /**
     * @param {Hash Table} htOptions
     */
    function _initVar(htOptions){
        const sFileLink = '<a href="{{fileHref}}" class="vmiddle" target="_blank"><i class="yobicon-paperclip"></i><span class="filename">{{fileName}}</span><span class="filesize">({{fileSizeReadable}})</span></a>';
        const sFileDownloadLink = '<a href="{{fileHref}}?action=download" class="download ybtn ybtn-mini" title="' + Messages("button.download") + ' {{fileName}}"><i class="yobicon-download"></i></a>';
        htVar.sTplFileList = htOptions.sTplFileList || '<ul class="attaches wm">';
        htVar.sTplFileItem = htOptions.sTplFileItem || '<li class="attach">'+ sFileDownloadLink + sFileLink + '</li>';
        htVar.sResourceId = htOptions.sResourceId; // ResId: Optional
        htVar.sResourceType = htOptions.sResourceType; // ResType: Required
    }

    /**
     * @param {Hash Table} htOptions
     */
    function _initElement(htOptions){

        // parentForm
        htElements.welToAttach = htOptions.targetFormId || $(htOptions.elContainer);
        const sTagName = htOptions.sTagNameForTemporaryUploadFiles || "temporaryUploadFiles";
        htElements.welTemporaryUploadFileList = $('<input type="hidden" name="'+sTagName+'">');
        htElements.welToAttach.prepend(htElements.welTemporaryUploadFileList);
        htVar.aTemporaryFileIds = [];

        // welContainer
        htElements.welContainer = $(htOptions.elContainer);
        htElements.welContainer.data("isYobiAttachment", true);
        htVar.sResourceId = htVar.sResourceId || htElements.welContainer.data('resourceId');
        htVar.sResourceType = htVar.sResourceType || htElements.welContainer.data('resourceType');

        if (!htVar.attachments) {
            htVar.attachments = htElements.welContainer.data('attachments');
        }

        // welTextarea (Optional)
        htElements.welTextarea  = $(htOptions.elTextarea);

        // attached files list
        htElements.welFileList  = htElements.welContainer.find("ul.attached-files");
        htElements.welFileListHelp = htElements.welContainer.find("p.help");

        // -- help messages for additional uploader features
        const htEnv = yona.Files.getEnv();
        htElements.welHelpDroppable = htElements.welContainer.find(".help-droppable");
        htElements.welHelpPastable  = htElements.welContainer.find(".help-pastable");
        htElements.welHelpDroppable[htEnv.bDroppable ? "show" : "hide"]();
        htElements.welHelpPastable[htEnv.bPastable ? "show" : "hide"]();
    }

    /**
     * 이벤트 핸들러 설정
     * attach Uploader custom event handlers
     *
     * @param {String} sUploaderId
     */
    function _attachUploaderEvent(sUploaderId){
        yona.Files.attach({
            "beforeUpload"  : _onBeforeUpload,
            "uploadProgress": _onUploadProgress,
            "successUpload" : _onSuccessUpload,
            "errorUpload"   : _onErrorUpload,
            "pasteFile"     : _onPasteFile,
            "pasteMarkdownTable"  : _onPasteMarkdownTable,
            "dropFile"      : _onDropFile
        }, sUploaderId);
    }

    /**
     * 붙인 업로더 이벤트 처리기를 모두 뗀다.
     *
     * @param {String} sUploaderId
     */
    function _detachUploaderEvent(sUploaderId){
        yona.Files.detach({
            "beforeUpload"  : _onBeforeUpload,
            "uploadProgress": _onUploadProgress,
            "successUpload" : _onSuccessUpload,
            "errorUpload"   : _onErrorUpload,
            "pasteFile"     : _onPasteFile,
            "pasteMarkdownTable"  : _onPasteMarkdownTable,
            "dropFile"      : _onDropFile
        }, sUploaderId);
    }

    /**
     * beforeUpload single file
     *
     * @param {File} htOptions.oFile
     * @param {Number} htOptions.nSubmitId
     */
    function _onBeforeUpload(htOptions){
        _appendFileItem({
            "vFile"     : (htOptions.oFile.files ? htOptions.oFile.files[0] : htOptions.oFile), // Object
            "bTemporary": true
        });
    }

    /**
     * @param {Hash Table} htData
     * @param {Variant} htData.vFile
     * @param {Boolean} htData.bTemporary
     *
     * @return {Number}
     */
    function _appendFileItem(htData){
        if(typeof htData.vFile === "undefined"){
            return 0;
        }

        let welItem;
        let nFileSize = 0;
        const aWelItems = [];
        const aFiles = (htData.vFile instanceof Array) ? htData.vFile : [htData.vFile]; // 배열 변수로 단일화

        aFiles.forEach((oFile) => {
            welItem = _getFileItem(oFile, htData.bTemporary);

            if(typeof oFile.id !== "undefined" && oFile.id !== ""){
                welItem.addClass("complete");

                if(htElements.welTextarea.length > 0){
                    welItem.click(_onClickListItem);
                }
            } else {
                welItem.attr("id", oFile.nSubmitId);
                welItem.css("opacity", "0.2");
                welItem.data("progressBar", welItem.find(".progress > .bar"));
            }

            aWelItems.push(welItem);
            nFileSize += parseInt(oFile.size, 10);
        });

        if(aWelItems.length > 0){
            if(htElements.welFileList.length === 0){
                htElements.welFileList = $(htVar.sTplFileList);
                htElements.welContainer.append(htElements.welFileList);
            }
            htElements.welFileList.show();
            htElements.welFileListHelp.show();

            htElements.welFileList.append(aWelItems);
        }

        return nFileSize;
    }

    /**
     * Create uploaded file item HTML element using template string
     *
     * @param {Hash Table} htFile
     * @param {Boolean} bTemp
     *
     * @return {Wrapped Element}
     */
    function _getFileItem(htFile, bTemp) {
        const welItem = $yona.render(htVar.sTplFileItem, {
            "fileId"  : htFile.id,
            "fileName": htFile.name,
            "fileHref": serverUrl(htFile.url),
            "fileSize": htFile.size,
            "fileSizeReadable": $yona.formatFileSize(htFile.size),
            "mimeType": htFile.mimeType
        });

        _showMimetypeIcon(welItem, htFile.mimeType);

        if(bTemp){
            welItem.addClass("temporary");
        }
        return welItem;
    }

    /**
     * @param {Number} nSubmitId
     * @param {Object} oRes
     */
    function _updateFileItem(nSubmitId, oRes){
        const welItem = $("#" + nSubmitId);
        const welItemExists = htElements.welFileList.find('[data-id="' + oRes.id + '"]');

        if(welItemExists.length > 0){
            welItem.remove();
            _blinkFileItem(welItemExists);
            return false;
        }

        welItem.attr({
            "data-id"  : oRes.id,
            "data-href": serverUrl(oRes.url),
            "data-name": oRes.name,
            "data-mime": oRes.mimeType
        });

        // 파일 이름은 올린 사람이 정한 글이므로 글자로만 넣는다
        welItem.find(".name").text(oRes.name);
        welItem.find(".size").text($yona.formatFileSize(oRes.size));

        welItem.click(_onClickListItem);
    }

    function _blinkFileItem(welItem, sBlinkColor){
        let sBgColor;

        sBlinkColor = sBlinkColor || "#f36c22";
        sBgColor = welItem.css("background");
        welItem.css("background", sBlinkColor);

        setTimeout(() =>{
            welItem.css("background", sBgColor);
        }, 500);
    }

    // 응답의 번호는 숫자이고 요소에서 읽은 번호는 글자일 수 있으므로 목록에는 글자로만 담고 글자로 찾는다
    function _addUploadFileIdToListAndForm(vFileId) {
        const sFileId = String(vFileId);
        if(htVar.aTemporaryFileIds.indexOf(sFileId) === -1) {
            htVar.aTemporaryFileIds.push(sFileId);
            htElements.welTemporaryUploadFileList.val(htVar.aTemporaryFileIds.join(","));
        }
    }

    function _removeDeletedFileIdFromListAndForm(vFileId) {
        const nIndex = htVar.aTemporaryFileIds.indexOf(String(vFileId));
        if( nIndex !== -1){
            htVar.aTemporaryFileIds.splice(nIndex, 1);
            htElements.welTemporaryUploadFileList.val(htVar.aTemporaryFileIds.join(","));
        }
    }

    /**
     * On success to submit temporary form created in onChangeFile()
     *
     * @param {Hash Table} htData
     * @param {Number} htData.nSubmitId
     * @param {Object} htData.oRes
     * @return
     */
    function _onSuccessUpload(htData){
        const oRes = htData.oRes;
        const nSubmitId = htData.nSubmitId;

        // Validate server response
        // v1.6은 검증 전에 아이디를 등록했고, 오류 처리기에 인자를 둘로 나눠 넘겨 `htData.oRes`를 읽다 TypeError가 났다(C006, C074, C181)
        if(!(oRes instanceof Object) || !oRes.name || !oRes.url){
            return _onErrorUpload({"nSubmitId": nSubmitId, "oRes": oRes || {}});
        }
        _addUploadFileIdToListAndForm(oRes.id);

        if(_updateFileItem(nSubmitId, oRes) !== false){
            _setProgressBar(nSubmitId, 100);
        }

        const aFileItemQuery = [
            "#" + htData.nSubmitId,
            '.attached-file[data-id="' + htData.oRes.id + '"]'
        ];

        const welFileItem = $(aFileItemQuery.join(", "));
        const sTempLink = _getTempLinkText(htData.nSubmitId);
        const sRealLink = _getLinkText(welFileItem);
        _replaceLinkInTextarea(sTempLink, sRealLink);

        _showMimetypeIcon(welFileItem, htData.oRes.mimeType);
    }

    /**
     * uploadProgress event handler
     *
     * @param {Hash Table} htData
     * @param {Number} htData.nSubmitId
     * @param {Number} htData.nPercentComplete
     */
    function _onUploadProgress(htData){
        _setProgressBar(htData.nSubmitId, htData.nPercentComplete);
    }

    /**
     * Set Progress Bar status
     *
     * @param {Number} nSubmitId
     * @param {Number} nProgress
     */
    function _setProgressBar(nSubmitId, nProgress) {
        const welItem = $("#" + nSubmitId);
        welItem.data("progressBar").css("width", nProgress + "%");

        if(nProgress*1 === 100){
            welItem.css("opacity", "1");
            setTimeout(() =>{
                welItem.addClass("complete");
            }, 1000);
        }
    }

    /**
     * On error to submit temporary form created in onChangeFile().
     *
     * @param {Hash Table} htData
     * @param {Number} htData.nSubmitId
     * @param {Object} htData.oRes
     */
    function _onErrorUpload(htData){
        $("#" + htData.nSubmitId).remove();

        if(htElements.welFileList.children().length === 0){
            htElements.welFileList.hide();
            htElements.welFileListHelp.hide();
        }

        $yona.notify(Messages("common.attach.error.upload", htData.oRes.status, htData.oRes.statusText));
        // v1.6은 `.png`를 붙여 지워서 삽입한 임시 주석(접미 없음)이 남았다(C005)
        _clearLinkInTextarea(_getTempLinkText(htData.nSubmitId));
    }

    /**
     * On Click attached files list
     *
     * @param {Wrapped Event} weEvt
     */
    function _onClickListItem(weEvt){
        const welTarget = $(weEvt.target);
        const welItem = $(weEvt.currentTarget);

        if(welTarget.hasClass("btn-delete")){
            _deleteAttachedFile(welItem);
        } else {
            _insertLinkToTextarea(welItem);
        }
    }

    /**
     * @param {Wrapped Element} welItem
     */
    function _deleteAttachedFile(welItem){
       const sURL = welItem.attr("data-href");

        sendOnce(welItem[0], () => yona.Files.deleteFile({
           "sURL"   : sURL,
           "fOnLoad": function(){
                _removeDeletedFileIdFromListAndForm(welItem.data("id"))
                _clearLinkInTextarea(welItem);
                welItem.remove();

                if(htElements.welFileList.children().length === 0){
                    htElements.welFileList.hide();
                    htElements.welFileListHelp.hide();
                }
            },
            "fOnError": function(oRes){
                $yona.notify(Messages("common.attach.error.delete", oRes.status, oRes.statusText));
            }
       }));
    }

    /**
     * @param {Variant} vLink
     */
    function _insertLinkToTextarea(vLink){
        const welTextarea = htElements.welTextarea;

        if(welTextarea.length === 0){
            return false;
        }

        const nPos = welTextarea.prop("selectionStart");
        const sText = welTextarea.val();
        const sLink = (typeof vLink === "string") ? vLink : _getLinkText(vLink);

        welTextarea.val(sText.substring(0, nPos) + sLink + sText.substring(nPos));
        _setCursorPosition(welTextarea, nPos + sLink.length);
    }

    /**
     * @return {Boolean} true if sMimeType is supported by HTML5 video element
     */
    function isHtml5Video(sMimeType) {
        return ["video/mp4", "video/ogg", "video/webm"]
            .indexOf((sMimeType || "").trim().toLowerCase()) >= 0;
    }

    /**
     * Show a icon matches sMimeType on welFileItem
     */
    function _showMimetypeIcon(welFileItem, sMimeType) {
        if (isHtml5Video(sMimeType)) {
            welFileItem.children('i.mimetype').addClass('yobicon-video2').show();
        }
    }

    /**
     * @param {Wrapped Element} welItem
     * @return {String}
     */
    function _getLinkText(welItem){
        const sMimeType = welItem.attr("data-mime");
        const sFileName = welItem.attr("data-name");
        const sFilePath = welItem.attr("data-href");

        const sLinkText = '[' + sFileName + '](' + sFilePath + ') ';

        if (sMimeType.substr(0,5) === "image") {
            return '!' + sLinkText;
        } else if (isHtml5Video(sMimeType)) {
            const elVideo = $(`<video class="video-js" data-setup='{}'>`)
                .attr('controls', true)
                .append($('<source>')
                    .attr('src', sFilePath)
                    .attr('type', sMimeType))[0];

            // 파일 이름이 든 링크 글자를 DOM에 넣으면 이름의 HTML이 실행되므로 글자로 이어 붙인다
            return elVideo.outerHTML + sLinkText;
        } else {
            return sLinkText;
        }
    }

    /**
     * @param sFilename
     * @returns {string}
     * @private
     */
    function _getTempLinkText(sFilename){
        return "<!--_" + sFilename + "_-->";
    }

    /**
     * @param {Variant} vLink
     */
    function _clearLinkInTextarea(vLink){
        const welTextarea = htElements.welTextarea;
        if(welTextarea.length === 0){
            return false;
        }

        const sLink = (typeof vLink === "string") ? vLink : _getLinkText(vLink);
        _rewriteText(welTextarea, (sText) => sText.split(sLink).join('').split(sLink.trim()).join(''));
    }

    /**
     * @param sLink1
     * @param sLink2
     * @private
     */
    function _replaceLinkInTextarea(sLink1, sLink2){
        const welTextarea = htElements.welTextarea;
        if(welTextarea.length === 0){
            return false;
        }

        _rewriteText(welTextarea, (sText) => sText.split(sLink1).join(sLink2));
    }

    /**
     * 입력란의 글을 바꾸고 커서를 쓰던 글자 옆에 그대로 둔다. 올리기와 삭제의 답은 글을 쓰는 중에 올 수 있다.
     *
     * @param {Wrapped Element} welTextarea
     * @param {function(String): String} fRewrite 글을 받아 바꾼 글을 돌려주는 함수
     */
    function _rewriteText(welTextarea, fRewrite){
        const sText = welTextarea.val();
        const sNewText = fRewrite(sText);
        if(sNewText === sText){
            return;
        }

        const sBeforeCursor = fRewrite(sText.substring(0, _getCursorPosition(welTextarea)));
        welTextarea.val(sNewText);
        _setCursorPosition(welTextarea, sBeforeCursor.length);
    }

    /**
     * @param welTextarea
     * @param nPos
     * @private
     */
    function _setCursorPosition(welTextarea, nPos){
        const elTextarea = welTextarea.get(0);

        if(elTextarea.setSelectionRange){
            elTextarea.setSelectionRange(nPos, nPos);
        } else if(elTextarea.createTextRange){
            const oRange = elTextarea.createTextRange();
            oRange.collapse(true);
            oRange.moveEnd("character", nPos);
            oRange.moveStart("character", nPos);
            oRange.select();
        }
    }

    /**
     * @param welTextarea
     * @return {Number}
     * @private
     */
    function _getCursorPosition(welTextarea){
        return welTextarea.prop("selectionStart");
    }

    /**
     * @param htData
     * @private
     */
    function _onPasteFile(htData){
        _insertLinkToTextarea(_getTempLinkText(htData.nSubmitId));
    }

    function _onPasteMarkdownTable(htData){
        const welTextarea = htElements.welTextarea;

        if(welTextarea.length === 0){
            return false;
        }

        const nPos = welTextarea.prop("selectionStart");
        const sText = welTextarea.val();

        welTextarea.val(sText.substring(0, nPos) + htData.markdownTableText + sText.substring(nPos));
        _setCursorPosition(welTextarea, nPos + htData.markdownTableText.length);
    }

    /**
     * @param htData
     * @private
     */
    function _onDropFile(htData){
        const oFiles = htData.oFiles;
        const nLength = oFiles.length;
        const elTarget = htData.weEvt.target;

        if(elTarget.tagName.toLowerCase() === "textarea"){
            for(let i =0; i < nLength; i++){
                _insertLinkToTextarea(_getTempLinkText(oFiles[i].nSubmitId));
            }
        }
    }

    /**
     * request attached file list
     */
    function _requestList(){
        yona.Files.getList({
            "fOnLoad"      : _updateAttachments,
            "sResourceType": htVar.sResourceType,
            "sResourceId"  : htVar.sResourceId
        });
    }

    /**
     * @param {Object} oRes
     */
    function _updateAttachments(oRes) {
        _appendFileItem({
            "vFile"     : oRes.attachments, // Array
            "bTemporary": false
        });

        if(typeof htVar.sResourceId === "undefined"){
            _appendFileItem({
                "vFile"     : oRes.tempFiles,   // Array
                "bTemporary": true
            });
        }
    }

    function _destroy(){
        if(htOptions.sUploaderId){
            _detachUploaderEvent(htOptions.sUploaderId);
        }

        // truncate HTMlElement references
        for(const sKey in htElements){
            htElements[sKey] = null;
        }
        htElements = null;
    }

    // call initiator
    _init(htOptions || {});

    // return public interface
    return {
        "destroy": _destroy
    };
};

// 옛 전역 이름으로도 부를 수 있게 등록한다
register("yona.Attachments", Attachments);
