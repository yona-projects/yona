

// ES 모듈은 문서 분석이 끝난 뒤 DOMContentLoaded 전에 실행되며, 아래 준비 완료 처리기는 그때 등록되어 문서가 준비되면 돈다.
$(() => {
    $(".subtask-message").on("click", function () {
        const subtaskWrap = $(".subtask-wrap");
        subtaskWrap.toggle();
        if(subtaskWrap.is( ":visible" )){
            $(this).addClass("option-on");
        } else {
            $(this).removeClass("option-on");
        }
        const subtaskInputFields = subtaskWrap.find("select");
        subtaskInputFields.each(function(){
            this.disabled = !this.disabled;
        });
    });

    const initialProject = $("#targetProjectId");
    // 첫 선택지가 현재 프로젝트이다. 입력이 틀려 다시 그린 폼에서는 다른 프로젝트가 골라져 있을 수 있다
    const initialProjectId = initialProject.find("option:first").val();
    const parentId = $("#parentId");
    // 다른 프로젝트로 옮기면 부모를 고를 수 없으므로 선택 상자를 끄고 감춘다
    const toggleParent = (selectable) => {
        parentId.prop("disabled", !selectable || initialProject.prop("disabled"));
        parentId.closest(".subtask-parent").toggle(selectable);
    };
    toggleParent(initialProject.val() === initialProjectId);

    let chosenParent = parentId.val();
    initialProject.on("change", (selected) =>{
        const targetProjectName = selected.target.selectedOptions[0].innerText;
        if($(selected.target).val() === initialProjectId){
            toggleParent(true);
            parentId.val(chosenParent);
            parentId.trigger('change.select2');
        } else {
            if (!parentId.prop("disabled")) chosenParent = parentId.val();
            parentId.val(parentId.find("option:first").val());
            toggleParent(false);
            parentId.trigger('change.select2');
            $yona.notify(Messages("issue.subtask.willMove", $yona.escapeHtml(targetProjectName)), 4000);
        }
    });
});
