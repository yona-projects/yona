import { onContent } from "./content.js";
import { serverUrl } from "./util.js";

// 댓글 수정 폼의 첨부이다. 타임라인을 다시 읽으면 폼이 새로 그려지므로 새 영역에도 건다
onContent((root) => {
    const $root = $(root);

    /** 첨부를 지운다. 서버가 지운 뒤에 본문의 링크와 목록에서 빼고, 실패하면 그대로 두고 알린다. */
    async function deleteAttachment() {
        const $this = $(this);
        const $parent = $this.parent(".attached-file-marker");
        const id = $this.data("id");
        const filename = $parent.attr("data-name");
        const url = $parent.data("href");
        const mimeType = $parent.data("mime");
        let linkStr = "[" + filename + "](" + url + ")";

        if (mimeType.startsWith("image")) {
            linkStr = "!" + linkStr;
        }

        const $form = $this.parent().closest("form");
        const $textarea = $form.find("textarea");
        const $attachfiles = $form.find(".temporaryUploadFiles");

        $this.prop("disabled", true); // 답을 기다리는 동안 거듭 누르지 못하게 한다
        try {
            await yona.http.post(url);
        } catch (failure) {
            $this.prop("disabled", false);
            $yona.notify(Messages("common.attach.error.delete", failure.status, failure.statusText));
            return;
        }

        $attachfiles.val($attachfiles.val().split(",").filter((item) => {
            return item != id;
        }).join(","));
        $textarea.val($textarea.val().split(linkStr).join(""));
        $parent.remove();
    }

    $root.find(".attached-file-marker").on("click", ".btn-delete", deleteAttachment);
    $root.find(".file-upload__input").on("change", function (e) {
        const $attachmentInput = $(this);
        const files = Array.from(this.files);
        if (files.length === 0) {
            return;
        }
        // 고른 파일은 아래에서 따로 올린다. 입력에 남겨 두면 폼을 저장할 때 한 번 더 보내고, 같은 파일을 다시 고를 수 없다
        this.value = "";
        NProgress.start();

        let caretPos = getCaretPos($attachmentInput);
        let doneCount = 0;

        for (let i = 0; i < files.length; i++) {
            const formData = new FormData();
            formData.append("filePath", files[i]);

            // 파일마다 요청이 동시에 나가고 끝난 순서대로 처리되던 동작을 지키려고, 반복문 안에서 await하지 않고 파일마다 따로 실행한다
            (async () => {
                try {
                    const data = await yona.http.ajax({
                        url: (window.yonaContextPath || '') + '/files',
                        type: 'POST',
                        cache: false,
                        contentType: false,
                        processData: false,
                        data: formData
                    });
                    const $parentForm = $attachmentInput.parent().closest("form");

                    buildTemporaryUploadedFileCards($parentForm, data);
                    caretPos = insertLinkIntoTextarea($parentForm.find("textarea"), data, caretPos);
                } catch (failure) {
                    notifyUploadFailure(failure);
                } finally {
                    doneCount++;
                    if (doneCount === files.length) {
                        NProgress.done();
                    }
                }
            })();
        }
    });

    /** 끌고 있는 것이 파일인지 본다. 글자나 링크를 끄는 동작은 브라우저에 맡긴다. */
    function isDraggingFiles(e) {
        return Array.from(e.originalEvent.dataTransfer.types).includes("Files");
    }

    let rememberBorder = "";
    $root.find(".textarea-box")
        .on("dragenter", "textarea", function (e) {
            if (!isDraggingFiles(e)) {
                return;
            }
            e.stopPropagation();
            e.preventDefault();
            rememberBorder = $(this).css("border");
            $(this).css("border", "1px dashed orange");
        })
        .on("dragover", "textarea", (e) => {
            if (!isDraggingFiles(e)) {
                return;
            }
            e.stopPropagation();
            e.preventDefault();
        })
        .on("drop", "textarea", function (e) {
            if (!isDraggingFiles(e)) {
                return;
            }
            e.stopPropagation();
            e.preventDefault();

            const dt = e.originalEvent.dataTransfer;
            const files = dt.files;

            $(this).css("border", rememberBorder);

            const attachmentInput = $(this).parent().closest("form").find(".file-upload__input");
            attachmentInput[0].files = files;
            attachmentInput.trigger("change");
        })
        .on("dragleave", "textarea", function (e) {
            if (!isDraggingFiles(e)) {
                return;
            }
            $(this).css("border", rememberBorder);
        })
        .on("paste", "textarea", function (event) {
            const items = (event.clipboardData || event.originalEvent.clipboardData).items;
            const $attachmentInput = $(this).parent().closest("form").find(".file-upload__input");
            let caretPos = getCaretPos($attachmentInput);

            for (const index in items) {
                const item = items[index];

                if (item.kind === 'file' && item.type.indexOf("image") === 0) {
                    NProgress.start();
                    const formData = new FormData();
                    formData.append('filePath', item.getAsFile(), generateFileName());

                    // 붙여넣은 이미지마다 요청이 동시에 나가던 동작을 지키려고 반복문 안에서 await하지 않는다
                    (async () => {
                        try {
                            const data = await yona.http.ajax((window.yonaContextPath || '') + '/files', {
                                type: 'POST',
                                contentType: false,
                                processData: false,
                                data: formData
                            });
                            const $parentForm = $attachmentInput.parent().closest("form");

                            buildTemporaryUploadedFileCards($parentForm, data);
                            caretPos = insertLinkIntoTextarea($parentForm.find("textarea"), data, caretPos);
                        } catch (failure) {
                            notifyUploadFailure(failure);
                        } finally {
                            NProgress.done();
                        }
                    })();

                }
            }
        });

    /** 올리지 못한 이유를 응답의 상태로 알린다. 응답이 아닌 오류는 프로그램의 결함이므로 콘솔에 남긴다. */
    function notifyUploadFailure(failure) {
        if (failure instanceof Error) {
            console.error(failure);
        }
        $yona.notify(Messages("common.attach.error.upload", failure.status || 0, failure.statusText || "error"));
    }

    function getCaretPos($attachmentInput) {
        return $attachmentInput.parent().closest("form").find("textarea")[0].selectionStart;
    }

    function buildTemporaryUploadedFileCards($parentForm, data) {
        const attachmentFileListArea = $parentForm.find(".attachment-files");

        setTemporaryUploadFileIds($parentForm.find(".temporaryUploadFiles"), data.id);
        // v1.6은 업로드마다 삭제 핸들러를 더해 삭제 요청이 거듭 나갔다(C007). 떼고 다시 단다
        attachmentFileListArea.append(getAttachmentCard(data))
            .off("click", ".btn-delete", deleteAttachment)
            .on("click", ".btn-delete", deleteAttachment);
    }

    function getAttachmentCard(data) {
        // 파일 이름은 올린 사람이 정한 글이므로 HTML 문자열에 잇지 않고 글자와 속성으로 넣는다
        return $('<div class="attached-file attached-file-marker">')
            .attr({"data-mime": data.mimeType.trim(), "data-name": data.name, "data-href": serverUrl(data.url)})
            .append(
                $('<strong class="name">').text(data.name), "\n",
                $('<span class="size">').text($yona.formatFileSize(data.size)), "\n",
                $('<button type="button" class="btn-transparent btn-delete">&times;</button>').attr({"data-id": data.id, "aria-label": Messages("button.delete")}));
    }

    function setTemporaryUploadFileIds($attachmentFiles, fileId) {
        if ($attachmentFiles.val() === "") {
            $attachmentFiles.val(fileId);
        } else {
            const splitIds = $attachmentFiles.val().split(",");
            // v1.6은 문자열 배열에 숫자 아이디를 찾아 항상 거짓이었다(C008)
            if (!splitIds.includes(String(fileId))) {
                $attachmentFiles.val(splitIds.concat(fileId).join(","));
            }
        }
    }

    function generateFileName() {
        const now = new Date();
        return  now.getSeconds() + "" + now.getMilliseconds() + '-' + now.getFullYear() + '-' + (now.getMonth() + 1)
            + '-' + now.getDate() + '-' + now.getHours() + '-' + now.getMinutes() + ".png";
    }

    function insertLinkIntoTextarea($textarea, data, caretPos) {
        const textAreaTxt = $textarea.val();
        let txtToAdd = "[" + data.name + "](" + serverUrl(data.url) + ")";
        if (data.mimeType.startsWith("image")) {
            txtToAdd = "!" + txtToAdd;
        }

        txtToAdd = " " + txtToAdd;

        if (textAreaTxt.length > 0 && caretPos === 0) {
            caretPos = textAreaTxt.length;
        }

        $textarea.val(textAreaTxt.substring(0, caretPos) + txtToAdd + textAreaTxt.substring(caretPos));

        return caretPos + txtToAdd.length;
    }
});
