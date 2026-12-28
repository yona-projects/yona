/**
 * Yona, 21st Century Project Hosting SW
 * <p>
 * Copyright Yona & Yobi Authors & NAVER Corp. & NAVER LABS Corp.
 * https://yona.io
 **/

import { register } from "../namespace.js";
import { saveInOrder } from "../util.js";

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
        // 답을 기다리는 사이 뺀 공유자를 되살리지 않는다
        const selected = $issueSharer.val() || [];
        yona.ui.Select2.selectUsers($issueSharer, data.filter((user) => selected.includes(user.loginId)));
      }
    })();
  }

  // 저장하지 못했으면 서버에 저장된 상태로 되돌린다. 그대로 두면 바뀐 것처럼 보인다
  const save = saveInOrder((id, shared) => {
    yona.ui.Select2.revertChanges($issueSharer, shared ? { added: [], removed: [{ id }] } : { added: [{ id }], removed: [] });
    showSharerCount();
  });

  function showSharerCount(){
    $(".issue-sharer-count").text(($issueSharer.val() || []).length);
  }

  /**
   * 공유자를 더하거나 뺀 것을 저장하고 결과를 알린다.
   *
   * @param {Object} item 고른 항목(select2의 자료 객체)
   * @param {boolean} shared 더했으면 참, 뺐으면 거짓
   */
  async function update(item, shared){
    if(!updateSharingApiUrl){
      return;
    }
    const user = userOf(item);
    const data = { sharer: {loginId: user.loginId, type: user.type}, action: shared ? 'add' : 'delete' };
    let response;
    try {
      response = await save([{ key: String(item.id), value: shared, before: !shared }], () => yona.http.ajax(updateSharingApiUrl, {
        method: "POST",
        dataType: "json",
        contentType: "application/json",
        data: JSON.stringify(data)
      }));
    } catch (failure) {
      $yona.notify(Messages("error.failedTo", message, failure.status, failure.statusText));
      return;
    }
    $yona.notify(response.action + ": " + $yona.escapeHtml(response.sharer), 3000);
  }

  $issueSharer.on("select2:selecting", (selected) => { update(selected.params.args.data, true); });
  $issueSharer.on("select2:unselecting", (selected) => { update(selected.params.args.data, false); });

  $issueSharer.on('change', showSharerCount);
}

// 템플릿의 인라인 스크립트와 다른 모듈이 전역 이름으로 부른다
register("yonaIssueSharerModule", yonaIssueSharerModule);
