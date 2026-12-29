/**
 * Yobi, Project Hosting SW
 *
 * Copyright 2014 NAVER Corp.
 * http://yobi.io
 *
 * @author Changsung Kim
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
import { failureMessage, sendOnce } from "../util.js";

const Global = function(htOptions){
    const htElement = {};

    /**
     * initialize
     */
    function _init() {
        _initElement();
        _attachEvent();
    }

    /**
     * initialize element variables
     */
    function _initElement() {
        htElement.welBtnEnroll  = $("#enrollBtn");
    }

    /**
     * attach event handlers
     */
    function _attachEvent() {
        htElement.welBtnEnroll.on('click',_onClickBtnEnroll);
    }

    /**
     * @param {Wrapped Event} weEvt
     */
    function _onClickBtnEnroll(weEvt){
        const sURL = $(this).attr('href');
        sendOnce(this, () => yona.http.ajax(sURL, {
            "method" : "post",
            "success": function(){
                document.location.reload();
            },
            "error": function(oXHR){
                $yona.notify(failureMessage(oXHR, "error.internalServerError"));
            }
        }), true);

        weEvt.preventDefault();
        return false;
    }

    _init(htOptions || {});
};

export default Global;

register("yona.organization.Global", Global);
