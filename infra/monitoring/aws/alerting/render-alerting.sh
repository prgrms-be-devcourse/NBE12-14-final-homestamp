#!/usr/bin/env bash
# 알림 provisioning 파일을 만든다(up.sh가 부르고, 로컬 시험도 같은 것을 쓴다). 웹훅 값은 출력하지 않는다
# 사용: render-alerting.sh <출력 폴더> <APP_ALERTS on|off> <ALERT_TEST 0|1> <present|absent> [웹훅 파일]
set -euo pipefail
OUT=$1 APP=$2 TEST=$3 STATE=$4 HOOK_FILE=${5:-}
HERE=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$OUT"; rm -f "$OUT"/*.yaml
paused=true; [ "$APP" = on ] && paused=false
sed "s/__APP_PAUSED__/$paused/" "$HERE/rules.yaml.tmpl" > "$OUT/rules.yaml"
# 시험이 끝나면 파일만 빼서는 규칙이 남으므로(파일 provisioning) 지우라고 적는다
if [ "$TEST" = 1 ]; then cp "$HERE/test-rule.yaml" "$OUT/test-rule.yaml"
else printf 'apiVersion: 1\ndeleteRules:\n  - orgId: 1\n    uid: hs-synthetic-test\n' > "$OUT/test-rule-off.yaml"; fi
case $STATE in
present)
  [ -s "$HOOK_FILE" ] || { echo "웹훅 파일이 비었어요"; exit 1; }
  url=$(head -n1 "$HOOK_FILE")
  case $url in *'"'*|*'\'*|*' '*) echo "웹훅 형식이 이상해서 연락처를 만들지 않아요"; exit 1;; esac
  umask 077
  { printf 'apiVersion: 1\ncontactPoints:\n  - orgId: 1\n    name: homestamp-slack\n    receivers:\n'
    printf '      - uid: hs-slack\n        type: slack\n        disableResolveMessage: false\n        settings:\n'
    printf '          url: "%s"\n' "$url"
    cat "$HERE/policies.yaml.part"; } > "$OUT/contact-slack.yaml"
  echo "알림 연락처: 있음(값은 출력하지 않음)";;
absent)
  # 웹훅 폐기: 정책을 기본으로 돌린 뒤(연락처를 가리키지 않게) 연락처를 지운다. 규칙은 평가만 하고 보내지 않는다
  printf 'apiVersion: 1\nresetPolicies:\n  - 1\ndeleteContactPoints:\n  - orgId: 1\n    uid: hs-slack\n' > "$OUT/contact-off.yaml"
  echo "알림 연락처: 없음(있던 연락처는 지움, 규칙은 평가만)";;
*) echo "present|absent만"; exit 1;;
esac
