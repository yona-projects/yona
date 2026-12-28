#!/bin/bash
# v2를 다시 빌드해 지금 데이터 그대로 다시 띄운다. 빌드에 실패하면 떠 있는 서버를 그대로 둔다. `servers.sh redeploy-v2`와 같다.
exec "$(dirname "$0")/servers.sh" redeploy-v2
