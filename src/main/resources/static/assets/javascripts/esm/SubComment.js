

import { onContent } from "./content.js";

// 댓글과 대댓글이다. 타임라인을 다시 읽으면 댓글이 새로 그려지므로 새 영역에도 건다
onContent((root) =>{
    const $root = $(root);

    // timeline label text color adjusting
    $root.find(".event > .badge").each(function() {
        const $this = $(this);
        $this.removeClass("dimgray white")
            .addClass($yona.getContrastColor($this.css('background-color')))
    });

    // Releated with one line sub-comment feature
    $root.find(".add-a-comment").on("click", function(e){
        const parent = $(this).parents(".comment");

        // Show input form
        parent.find(".child-comment-input-form").toggle();

        // 누를 때마다 처리기가 쌓이지 않도록 이름 공간으로 먼저 떼고 붙인다(R-143)
        parent.find("textarea").off(".subcomment").on('keydown.subcomment', function(e) {
            // Enter to submit: Ctrl+Enter(Windows, Linux)와 Cmd+Enter(Mac).
            // v1.6은 없는 속성 `e.Control`을 썼고 `keypress`에 걸어 Ctrl+Enter가 동작하지 않았다. 또 Chromium은 Ctrl이나 Cmd를 누른 Enter에는 `keypress`를
            // 내지 않고 Firefox도 Cmd+Enter에는 내지 않으므로(실제 키 입력으로 확인) `keydown`에서 처리한다.
            if ((e.metaKey || e.ctrlKey) && $yona.isEnterKey(e)) {
                $(this).parents('form').submit();
                return false;
            }
        }).on('keyup.subcomment', (e) => {
            // Cancel input. `visibility`는 건드리지 않는다: 다시 "대댓글 추가"를 눌러 `toggle()`이 `display`만 되돌려도 입력란이 보이게 한다(R-143)
            if ($yona.isEscapeKey(e)) {
                $(".child-comment-input-form").css("display", "none");
                $(".add-a-comment").show();
            }
        }).focus();
    });

    $root.find(".comment").on("mouseenter tab", function () {
        const $this = $(this);
        if(!$this.find(".textarea-box > textarea").is(":visible")) {
            $this.find(".add-a-comment").fadeIn(300);
            $this.find(".new-issue-by").fadeIn(300);
            $this.find(".share-link").fadeIn(300);
        }
    }).on("mouseleave", function () {
        $(this).find(".add-a-comment").fadeOut(300);
        $(this).find(".new-issue-by").fadeOut(300);
        $(this).find(".share-link").fadeOut(300);
    });

    // Releated with one line sub-comment feature
    $root.find(".subcomment-author").each(function addAuthorToLastParagraphOfOnelineComment(index, el){
        // append Author and addtionals to mardkown rendered contents
        const $el = $(el);
        // Remove spaces
        const trimmed = $el.html().replace(/\s\s+/g, ' ');
        // Find parent element
        const $closest = $el.closest('.contents');
        const normalTextRenderedParagraph = $closest.find('p').last();

        // Remove unused author and addtional text
        $el.remove();
        if(normalTextRenderedParagraph.length === 0){
            $closest.append(trimmed);
        } else {
            normalTextRenderedParagraph.append(trimmed);
        }
    });
});
