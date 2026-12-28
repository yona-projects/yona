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
import { fromNow } from "../dates.js";
import { decodeSafely, encodePath, latestRequest, opensNewTab, serverUrl, statusMessage } from "../util.js";

const Browser = function(htOptions){

    const htVar = {};
    const htElement = {};

    /**
     * @param {Hash Table} htOptions
     */
    function _init(htOptions){
        _initVar(htOptions);
        _initElement(htOptions);

        if(htElement.welFileView.length > 0){
            // 파일 보기
            _initShowFile();
        } else {
            // 폴더 목록
            _initDepthedList();
            _attachEvent();

            $(window).trigger("hashchange");
        }
    }

    /**
     * initialize variables
     *
     * @param {Hash Table} htOptions
     */
    function _initVar(htOptions){
        htVar.sProjectName = htOptions.sProjectName;
        htVar.sMetaInfoURL = htOptions.sMetaInfoURL;
        htVar.sBasePathURL = htOptions.sBasePathURL;
        htVar.elStyle = document.styleSheets[0];
        htVar.sTplListItem = $("#tplFileListItem").text();
        htVar.rxSub = /text\/x-(.+)-source/;
        htVar.rxScala = /\.scala\.html$/i;
        htVar.sPath = htOptions.sInitialPath;
        htVar.nFontSize = 12;
        htVar.aWelList = [];
        htVar.aPathQueue = [];
        htVar.fBeginPath = latestRequest();
        htVar.aMarkdownExtension = ['markdown', 'mdown', 'mkdn', 'mkd', 'md', 'mdwn'];
    }

    /**
     * initialize element variables
     */
    function _initElement(htOptions){
        htElement.welFileView = $(".file-wrap[data-type=file]");
        htElement.welShowFile = $("#showFile"); // fileInfo
        htElement.welShowCode = $("#showCode"); // aceEditor
        htElement.welCodeVal  = $("#codeVal");
        htElement.welBreadCrumbs = $("#breadcrumbs");
        htElement.welBranches = $("#branches");
    }

    function _initDepthedList(){
        const waFileWrap = $("div.list-wrap[data-listpath]");

        waFileWrap.each((i, elList) =>{
            const welList = $(elList);
            const sListPath = welList.attr("data-listpath");
            const welTarget = _findByAttr("data-path", sListPath);

            welList.data("content", sListPath);
            welList.data("depth", i+1);
            welList.addClass("depth-" + (i+1));
            _setIndentByDepth(i+1);

            welTarget.after(welList);
        });
        $(".list-wrap").show();

        _setCurrentPathBold(htVar.sPath);
    }

    function _attachEvent(){
        $('.code-viewer-wrap').click(_onClickWrap);
        $(window).on("hashchange", _onHashChange);
        htElement.welBranches.on("change", _onChangeBranch);
    }

    function _onChangeBranch(weEvt){
        location.href = weEvt.target.value;
    }

    /**
     * @param {Wrapped Event} weEvt
     */
    function _onClickWrap(weEvt){
        const elTarget = weEvt.target;
        const welTarget = $(elTarget);

        if(!opensNewTab(weEvt) && elTarget.tagName.toLowerCase() === 'a' && welTarget.data("type") === "folder"){
            const sPreviousHash = document.location.hash;
            document.location.hash = encodePath(welTarget.attr("data-targetpath"));

            if(document.location.hash === sPreviousHash){
                $(window).trigger("hashchange");
            }

            weEvt.preventDefault();
            weEvt.stopPropagation();
            return false;
        }
    }

    /**
     * 속성 값이 [sValue]와 같은 요소를 찾는다. 경로(주소 해시나 파일 이름)를 선택자 문자열에 이어 붙이면 따옴표나 대괄호가 든 경로에서
     * 선택자 오류가 나므로 속성 값을 직접 비교한다. 평범한 경로에서는 `[속성="값"]` 선택자와 같은 요소를 돌려준다.
     *
     * @param {String} sAttr 속성 이름(data-path 등)
     * @param {String} sValue
     * @return {Wrapped Array}
     */
    function _findByAttr(sAttr, sValue){
        return $("[" + sAttr + "]").filter((i, el) => el.getAttribute(sAttr) === sValue);
    }

    /**
     * 주소 해시에서 폴더 경로를 읽는다. 폴더 링크에 붙는 `#cb-<경로>` 앵커는 접두어 `cb-`를 벗겨 경로로 읽는다.
     * 다만 `cb-`로 시작하는 폴더가 화면에 실제로 있으면 접두어가 아니라 폴더 이름이다.
     *
     * @return {String} 퍼센트 인코딩을 푼 폴더 경로. 해시가 없으면 빈 문자열
     */
    function _getHashPath(){
        const sHash = decodeSafely(document.location.hash.substring(1));

        if(sHash.indexOf("cb-") === 0 && _findByAttr("data-targetpath", sHash).length === 0){
            return sHash.substr(3);
        }

        return sHash;
    }

    function _onHashChange(){
        if(document.location.hash.length < 1){
            return false;
        }

        const sTargetPath = _getHashPath();
        const welList = _findByAttr("data-listpath", sTargetPath);
        const bAnchor = (sTargetPath !== decodeSafely(document.location.hash.substring(1)));

        let sCheckPath = "";
        htVar.fIsLatestPath = htVar.fBeginPath();
        htVar.aPathQueue = [];
        const bWaiting = htVar.aWelList.some((welWaiting) => welWaiting.is(welList));
        _showFolderLists(); // 읽던 경로를 그만두어도 이미 읽은 목록은 보인다

        sTargetPath.split("/").forEach((sPath) =>{
            sCheckPath = (sCheckPath === "") ? sPath : (sCheckPath + "/" + sPath);
            htVar.aPathQueue.push(sCheckPath);
        });
        _updateBreadcrumbs(htVar.aPathQueue);

        if(welList.length > 0){
            NProgress.done(); // 읽던 폴더의 답은 늦게 와도 진행 표시를 끝내지 않는다
            // 앵커로 들어왔을 때 이미 그려진 목록과 방금 보이게 한 목록은 접지 않는다
            if(!bAnchor && !bWaiting){
                welList.toggle();
            }
            _setCurrentPathBold(sTargetPath);
        } else {
            _requestFolderList();
        }

    }

    /** 경로의 끝까지 읽을 때까지 감춰 둔 목록을 보인다. */
    function _showFolderLists(){
        htVar.aWelList.forEach((welList) =>{
            welList.css("display", "block");
        });
        htVar.aWelList = [];
    }

    function _requestFolderList(){
        if(htVar.aPathQueue.length === 0){
            NProgress.done();
            _showFolderLists();
            return false;
        }

        const sTargetPath = htVar.aPathQueue.shift();
        const welTarget = _findByAttr("data-targetpath", sTargetPath);

        if(_isListExistsByPath(sTargetPath)){
            _requestFolderList();
        } else {
            _appendFolderList(welTarget, sTargetPath);
        }
    }

    /**
     * 폴더의 목록을 읽어 넣고 경로의 다음 폴더로 이어 간다. 답을 기다리는 사이 다른 폴더를 눌렀으면 목록만 넣는다.
     *
     * @param {Wrapped Element} welTarget
     * @param {String} sTargetPath
     */
    function _appendFolderList(welTarget, sTargetPath){
        const fIsLatestPath = htVar.fIsLatestPath;
        const sURL = _getCorrectedPath(htVar.sMetaInfoURL, encodePath(sTargetPath));
        const nParentDepth = welTarget.closest(".list-wrap").data("depth") || 0;
        const nNewDepth = nParentDepth + 1;
        _setIndentByDepth(nNewDepth);

        NProgress.start();
        yona.http.ajax(sURL, {
            "success": function(oRes){
                if(!_isListExistsByPath(sTargetPath)){
                    _insertFolderList(sTargetPath, nNewDepth, oRes.data, fIsLatestPath());
                }
                if(!fIsLatestPath()){
                    return; // 진행 표시는 지금 읽는 폴더가 끝낸다
                }

                if(htVar.aPathQueue.length > 0){
                    _requestFolderList();
                    return;
                }

                _setCurrentPathBold(sTargetPath);
                _showFolderLists();
                NProgress.done();
            },
            "error"  : function(oXHR){
                if(fIsLatestPath()){
                    _showFolderLists();
                    NProgress.done();
                }
                $yona.notify(statusMessage(oXHR.status));
            }
        });
    }

    /**
     * 읽은 목록을 폴더 줄 다음에 넣는다.
     *
     * @param {String} sTargetPath
     * @param {Number} nDepth
     * @param {Hash Table} htData 서버가 준 파일 목록
     * @param {Boolean} bWaiting 경로의 폴더를 모두 읽을 때까지 숨겨 둘지
     */
    function _insertFolderList(sTargetPath, nDepth, htData, bWaiting){
        const welList = $('<div class="list-wrap"></div>').attr("data-listPath", sTargetPath);

        welList.data("depth", nDepth);
        welList.addClass("depth-" + nDepth);
        welList.css("display", bWaiting ? "none" : "block");
        welList.html(_getListHTML(htData, sTargetPath));
        _findByAttr("data-path", sTargetPath).filter(".listitem").after(welList);

        if(bWaiting){
            htVar.aWelList.push(welList);
        }
    }

    /**
     * @param sTargetPath
     * @returns {boolean}
     * @private
     */
    function _isListExistsByPath(sTargetPath){
        return (_findByAttr("data-listpath", sTargetPath).length > 0);
    }

    /**
     * @param {Hash Table} htData
     * @param {String} sTargetPath
     * @return {Array}
     */
    function _getListHTML(htData, sTargetPath){
        const aHTML = [];

        // 폴더 먼저/ 파일 나중 순으로 만들기
        const htSortedData = _getSortedList(htData);
        const aProcessOrder = ["folder", "file"];

        aProcessOrder.forEach((sType) =>{
            if(htSortedData[sType] instanceof Array){
                htSortedData[sType].forEach((htFile) =>{
                    htFile = _getFileInfoForTpl(htFile, sTargetPath);
                    aHTML.push($yona.tmpl(htVar.sTplListItem, _escapeFileInfo(htFile)));
                });
            }
        });
       return aHTML;
    }

    /**
     * @param {Hash Table} htData
     * @return {Hash Table}
     */
    function _getSortedList(htData){
        let sType;
        let htFileInfo; // 모듈은 엄격 모드라 선언 없는 대입이 오류이다(옛 코드는 전역을 만들었다)
        const htListByType = {};

        // 타입별로 정리
        for(const sFileName in htData){
            htFileInfo = htData[sFileName];
            htFileInfo.fileName = sFileName;
            sType = htFileInfo.type;

            htListByType[sType] = htListByType[sType] || [];
            htListByType[sType].push(htData[sFileName]);
        }

        return htListByType;
    }

    /**
     * 템플릿에 넣을 값 중 파일 이름과 경로처럼 저장소에서 온 글자를 이스케이프한 복사본을 돌려준다.
     * `avatarImg`, `commitMsg`, `commitDate`는 이미 만든 HTML이거나 이스케이프된 값이라 그대로 둔다.
     * 파일 이름에 `<img src=x onerror=...>` 같은 글자가 있어도 마크업이 되지 않게 하려는 것이다.
     *
     * @param {Hash Table} htFile
     * @return {Hash Table}
     */
    function _escapeFileInfo(htFile){
        const htEscaped = Object.assign({}, htFile);
        ["fileName", "listPath", "targetPath", "path", "fileClass", "type", "commitUrl"].forEach((sKey) =>{
            if(typeof htEscaped[sKey] === "string"){
                htEscaped[sKey] = $yona.escapeHtml(htEscaped[sKey]);
            }
        });
        return htEscaped;
    }

    /**
     * 목록 한 줄의 템플릿에 넣을 값을 만든다.
     *
     * @param {Hash Table} htFile 서버가 준 파일이나 폴더의 정보
     * @param {String} sTargetPath 목록을 펼친 폴더의 경로
     * @return {Hash Table}
     */
    function _getFileInfoForTpl(htFile, sTargetPath){
        // 계정을 알 수 없는 작성자의 그림에는 주소를 달지 않는다
        const sAuthorLink = (htFile.userLoginId) ? ' href="' + $yona.escapeHtml((window.yonaContextPath || '') + '/' + encodeURIComponent(htFile.userLoginId)) + '"' : '';

        htFile.commitDate = (typeof htFile.createdDate !=='undefined') ? fromNow(new Date(htFile.createdDate)) : '';
        htFile.fileClass = (htFile.fileName ==='..') ? 'updir' : (htFile.type === "folder" ? 'dynatree-ico-cf' : 'dynatree-ico-c');
        htFile.avatarImg = (typeof htFile.avatar !== 'undefined') ? '<a' + sAuthorLink + ' class="avatar-wrap smaller"><img src="' + $yona.escapeHtml(serverUrl(htFile.avatar)) + '"></a>' : '';
        htFile.commitMsg = $yona.htmlspecialchars(htFile.msg || '');
        htFile.listPath = sTargetPath;
        htFile.targetPath = _getCorrectedPath(sTargetPath, htFile.fileName);
        htFile.path = _getCorrectedPath(htVar.sBasePathURL, encodePath(htFile.targetPath));

        if(htFile.type === "folder"){
            htFile.path += "#cb-" + encodePath(htFile.targetPath);
        }

        return htFile;
    }

    /**
     * @param {String} sPath
     * @param {String} sFileName
     * @return {String}
     */
    function _getCorrectedPath(sPath, sFileName){
        return sPath + (sPath.substr(-1) === "/" ? "" : "/") + sFileName;
    }

    /**
     * @param {String} sPath
     */
    function _setCurrentPathBold(sPath){
        const welCurrent = _findByAttr("data-path", sPath);

        if(welCurrent.length > 0){
            $(".currentPath").removeClass("currentPath");
            welCurrent.addClass("currentPath");
        }
    }

    /**
     * @param {Number} nDepth
     */
    function _setIndentByDepth(nDepth){
        nDepth = parseInt(nDepth, 10);
        htVar.aAddedDepth = htVar.aAddedDepth || [];

        // 중복 방지용
        if(htVar.aAddedDepth.indexOf(nDepth) === -1){
            htVar.aAddedDepth.push(nDepth);
            _addCSSRule('.depth-' + nDepth + ' .filename', 'padding-left:' + (20 * nDepth) + 'px');
        }
    }

    /**
     * @param {String} sSelector
     * @param {String} sRule
     */
    function _addCSSRule(sSelector, sRule){
        const elStyle = htVar.elStyle;

        if(elStyle.addRule){ // Chrome, IE
            elStyle.addRule(sSelector, sRule);
        } else if(htVar.elStyle.insertRule){ // Firefox
            elStyle.insertRule(sSelector + ' { ' + sRule + ' }', elStyle.cssRules.length);
        }
    }

    function _initShowFile(){
        if(htElement.welShowCode.length > 0){
            _initCodeView(); // 코드보기
        } else if(htElement.welShowFile.length > 0){
            _beautifyFileSize(); // 파일정보
        }
    }

    /**
     * @require common/yona.Common.js
     */
    function _beautifyFileSize(){
        // v1.6는 `welShowfile`(소문자 f)을 읽어 TypeError가 났다(C022, C113-1)
        htElement.welShowFile.find(".filesize").each((i, el) =>{
            const welTarget = $(el);
            welTarget.html($yona.formatFileSize(welTarget.text()));
        });
    }

    /**
     * @param {String} sCode
     * @param {String} sMode
     */
    function _initCodeView(){
        
        if(_isMarkdownExtension(htVar.sPath)) {

            htElement.welFileView.removeClass('file-wrap');

            htElement.welCodeVal
                .removeClass('hidden')
                .addClass('markdown-wrap codebrowser-markdown');
        } else {

            if(!htVar.oEditor){
                htVar.oEditor = _getEditor("showCode");
            }

            // Use explicit MIME Type if the server told which language is used to write the source code.
            // or the client should guess it.
            const sMimeType = htElement.welShowCode.data("mimetype");
            const aMatch = sMimeType.match(htVar.rxSub);
            const sMode = (aMatch ? aMatch[1] : _getEditorModeByPath(htVar.sPath)) || "text";

            htVar.oSession.setMode("ace/mode/" + sMode);
            htVar.oSession.setValue(htElement.welCodeVal.text());
            setTimeout(_resizeEditor, 50);
        }
    }

    /**
     * @param {String} sContainer
     * @return {Object}
     */
    function _getEditor(sContainer){
        const oAce = ace.edit(sContainer);
        oAce.setTheme("ace/theme/clouds");
        oAce.setHighlightActiveLine(false);
        oAce.setReadOnly(true);
        oAce.setFontSize(htVar.nFontSize);
        oAce.setShowPrintMargin(false);

        // EditSession
        htVar.oSession = oAce.getSession();

        return oAce;
    }

    function _isMarkdownExtension(sPath) {
        const sExt =  getExt(basename(htVar.sPath));
        return htVar.aMarkdownExtension.includes(sExt);
    }

    /**
     * @param {String} sPath
     * @return {String}
     */
    function _getEditorModeByPath(sPath){
        const sExt = getExt(basename(sPath));
        return ext2mode(sExt);
    }

    /**
     * @param {String} sExt
     * @return {Variant}
     */
    function ext2mode(sExt){
        sExt = sExt.toLowerCase();

        htVar.htExtMap = htVar.htExtMap || {
            "actionscript": ["as", "actionscript"],
            "assembly_x86": ["a", "a86"],
            "ada": ["ada"],
            "batchfile": ["bat"],
            "coffee": ["coffee"],
            "c_cpp": ["c", "cp", "cpp", "c__", "cxx"],
            "csharp": ["cs"],
            "css": ["css"],
            "d": ["d"],
            "diff": ["diff"],
            "dart": ["dart"],
            "erlang": ["erl"],
            "html": ["html", "htm"],
            "ini": ["ini", "config"],
            "jade": ["jade"],
            "java": ["java"],
            "javascript": ["js"],
            "json": ["json"],
            "jsp": ["jsp"],
            "latex": ["dtx", "tex"],
            "less": ["less"],
            "makefile": ["mk", "emakrfile", "emakerfile"],
            "markdown": ["md", "readme", "license"],
            "php": ["php","php3","php4","php5","php6","phps","inc"],
            "python": ["py"],
            "r": ["r"],
            "ruby": ["rb", "ruby"],
            "sh": ["sh"],
            "svg": ["svg"],
            "scala": ["scala"],
            "sql": ["sql"],
            "text": ["txt", "gitignore", "sbt"],
            "vbscript": ["vbs"],
            "xml": ["xml"],
            "yaml": ["yaml", "yml"]
        };

        for(const sMode in htVar.htExtMap){
            if(htVar.htExtMap[sMode].indexOf(sExt) > -1){
                return sMode;
            }
        }

        return false;
    }

   /**
     * @param {String} sPath
     * @return {String}
     */
    function basename(sPath){
        return sPath.split("/").pop();
    }

    /**
     * @param {String} sFilename
     * @return {String}
     */
    function getExt(sFilename){
        return htVar.rxScala.test(sFilename) ? "scala" : sFilename.split(".").pop();
    }

    function _resizeEditor(){
        let nLineHeight = htVar.oEditor.renderer.lineHeight;
        nLineHeight = (nLineHeight === 1) ? (htVar.nFontSize + 4) : nLineHeight;

        const newHeight = (htVar.oSession.getScreenLength() * nLineHeight) + htVar.oEditor.renderer.scrollBar.getWidth();
        htElement.welShowCode.height(newHeight);
        htVar.oEditor.resize();
    }

    /**
     * @param {Array} aPathQueue
     */
    function _updateBreadcrumbs(aPathQueue){
        // 폴더 이름은 저장소에서 온 글이므로 글자로만 넣는다
        const aCrumbs = aPathQueue.map((sPath) =>
            $("<a>").attr("href", _getCorrectedPath(htVar.sBasePathURL, encodePath(sPath))).text(basename(sPath)));

        htElement.welBreadCrumbs.empty().append($("<a>").attr("href", htVar.sBasePathURL).text(htVar.sProjectName), aCrumbs);

        const $newFileLink = $("#new-file-link");
        const path = _getHashPath();

        // 'New File' Button supports only git repositories.
        if ($newFileLink[0]) {
            const newPath = updateQueryStringParameter($newFileLink.attr("href"), "path", encodePath(path) + "/");
            $newFileLink.attr("href", newPath);
        }
    }

    /**
     * 주소의 질의에서 [key]의 값을 바꾼다. 없으면 더한다.
     *
     * @param {String} uri
     * @param {String} key
     * @param {String} value 이미 인코딩한 값
     * @return {String}
     */
    function updateQueryStringParameter(uri, key, value) {
        const re = new RegExp("([?&])" + key + "=.*?(&|$)", "i");
        const separator = uri.indexOf('?') !== -1 ? "&" : "?";
        if (uri.match(re)) {
            return uri.replace(re, (sMatch, sBefore, sAfter) => sBefore + key + "=" + value + sAfter);
        }
        else {
            return uri + separator + key + "=" + value;
        }
    }

    _init(htOptions || {});
};

export default Browser;

register("yona.code.Browser", Browser);
