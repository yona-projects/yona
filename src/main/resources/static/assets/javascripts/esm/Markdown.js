/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

import { register } from "./namespace.js";
import { CONTENT_REPLACED } from "./content.js";

const Markdown = (function(htOptions){

    const htVar = {};

    /** 영역마다 마지막으로 보낸 미리보기 요청의 순번이다. */
    const renderSequences = new WeakMap();

    /**
     * initialize
     * @param {Hash Table} htOptions
     */
    function _init(htOptions){
        htOptions = htOptions || {};

        _initVar(htOptions);
        _enableMarkdown(htOptions.aTarget);
    }

    /**
     * initialize variables
     * @param {Hash Table} htOptions
     */
    function _initVar(htOptions){
        htVar.sMarkdownRendererUrl = htOptions.sMarkdownRendererUrl;

        // highlight.js 11에서 없어진 옛 PHP 별칭(v1.6의 9.11 팩은 php3부터 php6까지 알았다)을 다시 등록한다
        if(window.hljs && hljs.registerAliases && !hljs.getLanguage("php5")){
            hljs.registerAliases(["php3", "php4", "php5", "php6"], {"languageName": "php"});
        }

        htVar.htMarkedOption = {
            "gfm"       : true,
            "tables"    : true,
            "pedantic"  : false,
            "sanitize"  : false,
            "smartLists": true,
            "langPrefix": '',
            "highlight" : function(sCode, sLang) {
                if(sLang) {
                    try {
                        return hljs.highlight(sCode, {"language": sLang.toLowerCase()}).value;
                    } catch(oException) {
                        console.log(oException.message);
                    }
                }
            }
        };
    }

    /**
     * Render as Markdown document
     *
     * @require lib/marked.js, lib/marked-yona.js
     * @require highlight.js
     * @param {String} sText
     * @return {String}
     */
    function _renderMarkdown(sText) {
        return $yona.xssClean(marked.parse(sText, htVar.htMarkedOption));
    }

    /**
     * Replace auto-link
     * @param welTarget
     * @param sContentBody
     * @private
     */
    function _replaceAutoLink(welTarget, sContentBody){
        if(htVar.sMarkdownRendererUrl){
            _render(welTarget, sContentBody);
        }
    }

    /**
     * 서버에서 마크다운을 HTML로 바꿔 영역에 넣는다. 응답의 순서가 바뀌어도 마지막 요청의 결과만 보이고, 그 요청이 실패하면 알린다.
     *
     * @param {Wrapped Element} welTarget
     * @param {String} sContentBody
     */
    function _render(welTarget, sContentBody) {
        const elTarget = welTarget.get(0);
        const nSequence = (renderSequences.get(elTarget) || 0) + 1;
        renderSequences.set(elTarget, nSequence);
        const isLatest = () => renderSequences.get(elTarget) === nSequence;

        const source = {
            "body": sContentBody,
            "breaks": (welTarget.hasClass('readme-body') ? false : true)
        };

        yona.http.ajax(htVar.sMarkdownRendererUrl,{
            "type": "post",
            "contentType":"application/json; charset=utf-8",
            "data": JSON.stringify(source),
            "error": function(oXHR){
                if(isLatest()){
                    $yona.notify(Messages("error.failedTo", Messages("common.editor.preview"), oXHR.status, oXHR.statusText));
                }
            },
            "success": function(data){
                if(!isLatest()){
                    return;
                }
                welTarget.html(data);
                $('pre code').each((i, block) => {
                    hljs.highlightElement(block);
                });
            }
        });
    }

    /**
     * set Markdown Viewer
     *
     * @param {Wrapped Element} welTarget is not <textarea> or <input>
     */
    function _setViewer(welTarget){
        const sMarkdownText = welTarget.text();
        const sContentBody  = (sMarkdownText) ? _renderMarkdown(sMarkdownText) : welTarget.html();
        $('.markdown-loader').remove();
        welTarget.html(sContentBody).removeClass('markdown-before');
    }

    /**
     * set Markdown Editor
     *
     * @param {Wrapped Element} welTextarea
     */
    function _setEditor(welTextarea){
        const elContainer = welTextarea.parents('[data-toggle="markdown-editor"]').get(0);

        if(!elContainer){
            return false;
        }

        $(elContainer).on("click", 'a[data-mode="preview"]', (weEvt) =>{
            const welPreview = $(weEvt.delegateTarget).find("div.markdown-preview");
            const sContentBody = welTextarea.val();

            _replaceAutoLink(welPreview, sContentBody);

            welPreview.css({"min-height": welTextarea.height() + 'px'});
        });

        welTextarea.on("keydown.tabkey-event-handler", function(e) {
            const $this = $(this);
            if (e.shiftKey && e.key === 'Tab') {
                e.preventDefault();
                _untab($this.get(0));
            } else if ( e.key === 'Tab' ) {
                e.preventDefault();
                _tab($this.get(0));
            }
        });
    }

    /**
     * enableMarkdown on target elements
     *
     * @param {String} sQuery Selector string for targets
     */
    function _enableMarkdown(sQuery){
        const waTarget = $(sQuery || "[markdown]"); // TODO: markdown=true

        waTarget.each((nIndex, elTarget) =>{
            _isEditableElement(elTarget) ? _setEditor($(elTarget)) : _setViewer($(elTarget));
        });
    }

    /**
     * Returns that specified element is editable
     *
     * @param {HTMLElement} elTarget
     * @return {Boolean}
     */
    function _isEditableElement(elTarget){
        const sTagName = elTarget.tagName.toUpperCase();
        return (sTagName === "TEXTAREA" || sTagName === "INPUT" || elTarget.contentEditable == "true");
    }

    // public interface
    return {
        "init"  : _init,
        "enableMarkdown": _enableMarkdown,
        "render" : _render
    };
})();

// 문서가 열릴 때는 `common/markdown.html`이 전체에 색을 입히고, 그 뒤에 바꿔 끼운 영역의 코드 블록은 여기서 입힌다
document.addEventListener(CONTENT_REPLACED, (event) => {
    if (window.hljs) {
        event.detail.root.querySelectorAll("pre code:not(.hljs)").forEach((block) => { hljs.highlightElement(block); });
    }
});

// 옛 전역 이름으로도 부를 수 있게 등록한다
register("yona.Markdown", Markdown);
