/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

import { register } from "../namespace.js";

function yonaIssueSharerModule(findUsersByloginIdsApiUrl, findSharableUsersApiUrl, updateSharingApiUrl, message){
  const userOf = function(state){ return yona.ui.Select2.userOf(state); };

  function formatter(result){
    if(!result.avatarUrl){
      return "<div>" + $yona.escapeHtml(result.name) + "</div>";
    }

    // Template text. Also you can use predefined template: $("#tplSelect2FormatUser").text()
    const tplUserItem = "<div class='usf-group' title='${name} ${loginId}'>" +
        "<strong class='name'>${name}</strong>";

    const formattedResult = $yona.tmpl(tplUserItem, {
      "avatarURL": $yona.escapeHtml(result.avatarUrl),
      "name"     : $yona.escapeHtml(result.name),
      "loginId"  : $yona.escapeHtml(result.loginId)
    });

    return formattedResult;
  }

  function matcher(params, data){
    const term = (params.term || "").trim().toLowerCase();
    if(term === ""){
      return data;
    }

    const formattedResult = (data.text || "").toLowerCase();
    const loginId = (typeof data.loginId !== "undefined") ? data.loginId.toLowerCase() : "";

    return ((loginId.indexOf(term) > -1) || (formattedResult.indexOf(term) > -1)) ? data : null;
  }

  const $issueSharer = $("#issueSharer");
  $issueSharer.select2({
    minimumInputLength: 1,
    ajax: yona.ui.Select2.userSearch(findSharableUsersApiUrl),
    templateResult: yona.ui.Select2.userTemplate(formatter),
    templateSelection: yona.ui.Select2.userTemplate(formatter),
    matcher: matcher,
    escapeMarkup: function (m) { return m; } // we do not want to escape markup since we are displaying html in results
  });

  // the select tag has preselected options that point to the sharers' loginIds.
  // this resolves those loginIds to user objects so that each sharer has a type (3.x initSelection)
  const selectedLoginIds = ($issueSharer.val() || []).join(",");
  if (selectedLoginIds !== "") {
    (async () => {
      let data;
      try {
        data = await yona.http.ajax(findUsersByloginIdsApiUrl+ "?query=" + selectedLoginIds, {
          dataType: "json"
        });
      } catch (failure) {
        return; // 예전에도 실패 처리기가 없어 조용히 넘어갔다
      }
      if(data && data.length > 0) {
        yona.ui.Select2.selectUsers($issueSharer, data);
      }
    })();
  }

  /** 저장하지 못했으면 알리고 고르기 전으로 되돌린다. 그대로 두면 바뀐 것처럼 보인다 */
  function restore(failure, changes){
    $yona.notify(Messages("error.failedTo", message, failure.status, failure.statusText));
    yona.ui.Select2.revertChanges($issueSharer, changes);
    showSharerCount();
  }

  function showSharerCount(){
    $(".issue-sharer-count").text(($issueSharer.val() || []).length);
  }

  $issueSharer.on("select2:selecting", async (selected) => {
    const chosen = userOf(selected.params.args.data);
    const data = { sharer: {loginId: chosen.loginId, type: chosen.type}, action: 'add'};

    if(updateSharingApiUrl){
        let response;
        try {
            response = await yona.http.ajax(updateSharingApiUrl, {
                method: "POST",
                dataType: "json",
                contentType: "application/json",
                data: JSON.stringify(data)
            });
        } catch (failure) {
            restore(failure, { added: [{ id: selected.params.args.data.id }], removed: [] });
            return;
        }
        $yona.notify(response.action + ": " + $yona.escapeHtml(response.sharer), 3000);
    }
  });

  $issueSharer.on("select2:unselecting", async (selected) => {
    const removed = userOf(selected.params.args.data);
    const data = { sharer: {loginId: removed.loginId, type: removed.type}, action: 'delete'};

    if(updateSharingApiUrl){
      let response;
      try {
        response = await yona.http.ajax(updateSharingApiUrl, {
          method: "POST",
          dataType: "json",
          contentType: "application/json",
          data: JSON.stringify(data)
        });
      } catch (failure) {
        restore(failure, { added: [], removed: [{ id: selected.params.args.data.id }] });
        return;
      }
      $yona.notify(response.action + ": " + $yona.escapeHtml(response.sharer), 3000);
    }
  });

  $issueSharer.on('change', showSharerCount);
}

// 템플릿의 인라인 스크립트와 다른 모듈이 전역 이름으로 부른다
register("yonaIssueSharerModule", yonaIssueSharerModule);
