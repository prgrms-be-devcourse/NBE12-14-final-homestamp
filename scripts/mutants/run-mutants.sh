#!/usr/bin/env bash
# 불변식 테스트가 일부러 넣은 버그를 잡는지 본다(docs/guides/불변식-버그-넣기.md).
# 버그마다: 코드 한 곳을 바꾼다 → 지정한 테스트만 돌린다 → 원래대로 되돌린다.
# 테스트가 실패하면 "잡음", 통과하면 "놓침"이다. 놓친 버그가 남은 테스트 일이다.
#
# 쓰는 법: bash scripts/mutants/run-mutants.sh [M1 M2 ...]   (빼면 전부)
# 결과: back/build/mutants/result.tsv 와 버그마다 로그
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BACK="$ROOT/back"
OUT="$BACK/build/mutants"
mkdir -p "$OUT"

M=src/main/java/com/chilsuitjo/back

# ID | 지키는 불변식 | 바꿀 파일(back 기준) | 바꿀 글 | 바꾼 글 | 돌릴 테스트(--tests, 공백으로 여럿)
MUTANTS=(
  "M1|1|src/main/resources/db/migration/V1__init_schema.sql|CREATE TRIGGER trg_action_append_only |-- CREATE TRIGGER trg_action_append_only |*ActionContentDigestSchemaTest *AppendOnlyTruncateSchemaTest *AppendOnlyRowSchemaTest"
  "M2|2|$M/proposal/rule/ProposalTransitions.java|if (!isCounterpart(waiting, action.actorSide())) {|if (false && !isCounterpart(waiting, action.actorSide())) {|*ProposalTransitionsTest *RepairProposalApiTest"
  "M3|3|$M/repair/rule/RepairTransitions.java|return now.withProgress(RepairStatus.CLOSE_WAIT, action.actorSide(), null);|return now.withProgress(RepairStatus.DONE, null, ClosedBy.BOTH);|*RepairTransitionsTest *RepairProgressApiTest"
  "M4|4|$M/notification/service/DeliveryResultPoller.java|if (outcome != null && outcome.failed()) {|if (outcome != null && outcome.failed()) { waitStart.reached(notice, observedAt);|*DeliveryResultPollerTest *SolapiConnectionTest *UnconfirmedWorkerTest"
  "M5|6|$M/settlement/rule/SettlementSheet.java|openDeduct = Math.addExact(openDeduct, item.open().amount());|agreedDeduct = Math.addExact(agreedDeduct, item.open().amount());|*SettlementSheetTest *SettlementSheetApiTest"
  "M6|18|$M/repair/rule/RepairSight.java|if (shared != null && at.isAfter(shared)) {|if (false && shared != null && at.isAfter(shared)) {|*RepairSightTest *RepairDetailApiTest *RepairListApiTest"
  "M7|19|$M/settlement/rule/SettlementTransitions.java|if (facts != null|if (false && facts != null|*SettlementTransitionsTest *SettlementFinishApiTest"
  "M8|동시성|$M/room/repository/RoomRecordRepository.java|@Lock(LockModeType.PESSIMISTIC_WRITE)|// @Lock(LockModeType.PESSIMISTIC_WRITE)|*RepairProposalApiTest *SettlementApiTest *ActionPipelineTest *DbTimeoutApiTest *JpaActionWriterTest"
)

GRADLE="./gradlew"
[[ "${OS:-}" == "Windows_NT" ]] && GRADLE="./gradlew.bat"

want=("$@")
selected() {
  [[ ${#want[@]} -eq 0 ]] && return 0
  local w
  for w in "${want[@]}"; do [[ "$w" == "$1" ]] && return 0; done
  return 1
}

restore() {
  [[ -n "${CURRENT:-}" ]] && git -C "$BACK" checkout -q -- "$CURRENT"
  CURRENT=""
}
trap restore EXIT INT TERM

if ! git -C "$BACK" diff --quiet -- src/main; then
  echo "src/main에 커밋하지 않은 변경이 있어 멈춥니다(되돌리기가 그 변경까지 지우지 않게)." >&2
  exit 2
fi

printf 'id\t불변식\t결과\t초\t테스트\n' >"$OUT/result.tsv"
for row in "${MUTANTS[@]}"; do
  IFS='|' read -r id inv file from to tests <<<"$row"
  selected "$id" || continue
  path="$BACK/$file"
  count=$(FROM="$from" perl -0ne '$c = () = /\Q$ENV{FROM}\E/g; print $c' "$path")
  if [[ "$count" != "1" ]]; then
    echo "$id: 바꿀 글이 ${count}번 있어 건너뜁니다($file)" >&2
    printf '%s\t%s\t%s\t-\t%s\n' "$id" "$inv" "자리없음" "$tests" >>"$OUT/result.tsv"
    continue
  fi

  CURRENT="$file"
  FROM="$from" TO="$to" perl -0pi -e 's/\Q$ENV{FROM}\E/$ENV{TO}/' "$path"

  args=()
  for t in $tests; do args+=(--tests "$t"); done
  echo "== $id (불변식 $inv): $tests"
  start=$(date +%s)
  (cd "$BACK" && "$GRADLE" test "${args[@]}" --rerun --console=plain) >"$OUT/$id.log" 2>&1
  code=$?
  secs=$(($(date +%s) - start))
  restore

  if [[ $code -ne 0 ]] && grep -q "tests completed, .* failed" "$OUT/$id.log"; then
    result="잡음"
  elif [[ $code -ne 0 ]]; then
    result="빌드실패"
  else
    result="놓침"
  fi
  echo "   → $result (${secs}초)"
  printf '%s\t%s\t%s\t%s\t%s\n' "$id" "$inv" "$result" "$secs" "$tests" >>"$OUT/result.tsv"
done

echo
column -t -s $'\t' "$OUT/result.tsv" 2>/dev/null || cat "$OUT/result.tsv"
