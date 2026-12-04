// 문자 아웃박스 적체·복구를 시간 줄로 남긴다(부하 중·보류 해제 뒤). 로컬 시험 DB·가짜 솔라피 전용. 실행법은 README.md "아웃박스 적체·복구"
// 사용: node infra/load/outbox-watch.mjs <작업 폴더>  → <작업 폴더>/outbox-watch.csv, 끝에 요약
//   INTERVAL  재는 간격(초, 기본 1) · DUR 최대 시간(초, 기본 1800)
//   UNTIL_IDLE=1  대기(PENDING)·보내는 중(SENDING)이 0인 판이 3번 이어지면 끝낸다(보류 해제 뒤 복구 시간 재기)
//   FAKE      가짜 솔라피 주소(기본 http://127.0.0.1:18998, 127.0.0.1만)
//
// 줄마다: 시각, 아웃박스 SMS 상태별 수, 기한이 지난 대기 중 가장 오래된 것의 나이(초), 통지 상태별 수, 걸린 보류 수, 가짜 솔라피 접수 누계,
// DB 잠금 대기 세션 수·활성 세션 수. Prometheus(앱 지표·k6)와 같은 벽시계(UTC ISO)로 적어 같은 시간대로 맞춰 본다.
// 번호·본문·키는 읽지 않는다(수만 셈).
import { execFileSync } from 'node:child_process';
import { appendFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const [workDir] = process.argv.slice(2);
if (!workDir) {
  console.error('사용: node infra/load/outbox-watch.mjs <작업 폴더>');
  process.exit(2);
}
const PG = process.env.PG_CONTAINER || 'hs-load-pg';
const INTERVAL = Number(process.env.INTERVAL || 1);
const DUR = Number(process.env.DUR || 1800);
const UNTIL_IDLE = process.env.UNTIL_IDLE === '1';
const FAKE = process.env.FAKE || 'http://127.0.0.1:18998';
if (!/^http:\/\/127\.0\.0\.1:\d+$/.test(FAKE)) throw new Error('FAKE는 http://127.0.0.1:포트만 받아요');

const OUT = ['PENDING', 'SENDING', 'DONE', 'FAILED', 'CANCELLED'];
const NOTICE = ['REQUESTED', 'SENT', 'DELIVERED', 'VIEWED', 'FAILED', 'CANCELLED'];
const sql = `
SELECT 'o', status, count(*) FROM state.outbox WHERE kind = 'SMS' GROUP BY status
UNION ALL SELECT 'age', '', coalesce(extract(epoch FROM now() - min(next_attempt_at))::int, 0) FROM state.outbox WHERE kind = 'SMS' AND status = 'PENDING' AND next_attempt_at <= now()
UNION ALL SELECT 'n', status, count(*) FROM state.notice GROUP BY status
UNION ALL SELECT 'hold', '', count(*) FROM state.sms_send_hold WHERE released_at IS NULL
UNION ALL SELECT 'lockwait', '', count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'
UNION ALL SELECT 'active', '', count(*) FROM pg_stat_activity WHERE state = 'active' AND datname = current_database();`;

function sample() {
  const rows = execFileSync('docker', ['exec', '-i', PG, 'psql', '-U', 'homestamp', '-d', 'homestamp', '-tA', '-F', '\t'], { input: sql, encoding: 'utf8' })
    .split('\n').filter(Boolean).map(l => l.split('\t'));
  const get = (t, s = '') => Number((rows.find(r => r[0] === t && r[1] === s) || [])[2] || 0);
  return {
    o: Object.fromEntries(OUT.map(s => [s, get('o', s)])),
    n: Object.fromEntries(NOTICE.map(s => [s, get('n', s)])),
    age: get('age'), hold: get('hold'), lockwait: get('lockwait'), active: get('active'),
  };
}
async function fakeAccepted() {
  try {
    const r = await fetch(FAKE + '/__fake/stats');
    return (await r.json()).accepted;
  } catch {
    return -1; // 가짜 솔라피가 꺼짐
  }
}

const file = join(workDir, 'outbox-watch.csv');
writeFileSync(file, ['at', ...OUT.map(s => 'outbox_' + s), 'oldest_due_s', ...NOTICE.map(s => 'notice_' + s), 'hold', 'fake_accepted', 'lock_wait', 'db_active'].join(',') + '\n');
const t0 = Date.now();
const first = { ...sample(), fake: await fakeAccepted() };
let last = first, idle = 0, maxBacklog = 0, maxAge = 0, drainedAt = null;
while ((Date.now() - t0) / 1000 < DUR) {
  const s = { ...sample(), fake: await fakeAccepted() };
  appendFileSync(file, [new Date().toISOString(), ...OUT.map(k => s.o[k]), s.age, ...NOTICE.map(k => s.n[k]), s.hold, s.fake, s.lockwait, s.active].join(',') + '\n');
  const backlog = s.o.PENDING + s.o.SENDING;
  maxBacklog = Math.max(maxBacklog, backlog);
  maxAge = Math.max(maxAge, s.age);
  idle = backlog === 0 ? idle + 1 : 0;
  if (backlog === 0 && drainedAt === null && maxBacklog > 0) drainedAt = Date.now();
  if (backlog > 0) drainedAt = null;
  last = s;
  if (UNTIL_IDLE && idle >= 3 && maxBacklog > 0) break;
  await new Promise(r => setTimeout(r, INTERVAL * 1000));
}

const done = last.o.DONE - first.o.DONE;
const sent = last.fake >= 0 && first.fake >= 0 ? last.fake - first.fake : NaN;
console.log(`기록: ${file}`);
console.log(`최대 적체(대기+보내는 중) ${maxBacklog}, 기한 지난 대기 최대 나이 ${maxAge}s, 적체 해소까지 ${drainedAt ? ((drainedAt - t0) / 1000).toFixed(1) + 's' : '안 끝남'}`);
console.log(`이 동안 아웃박스 DONE +${done}, 가짜 솔라피 접수 +${Number.isNaN(sent) ? '?' : sent}`
  + (Number.isNaN(sent) ? '' : sent > done ? ` → 접수가 ${sent - done}건 많음(중복 의심, notice·outbox 확인)` : sent < done ? ` → DONE이 ${done - sent}건 많음(누락 의심)` : ' (같음)'));
console.log(`끝 상태: FAILED ${last.o.FAILED}(+${last.o.FAILED - first.o.FAILED}), 보내는 중(SENDING, 결과 불확정) ${last.o.SENDING}, 통지 SENT(결과 대기) ${last.n.SENT}, 걸린 보류 ${last.hold}`);
console.log('주의: 하루 문자 한도(sms.daily.*)에 닿은 줄은 다음 날로 미뤄져 대기로 남는다. 복구 시간을 잴 때는 한도를 시험 값으로 올려 띄운다(QA_WIDE와 같은 인자)');
