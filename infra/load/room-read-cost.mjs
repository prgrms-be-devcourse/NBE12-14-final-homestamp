// 등록 뒤 읽기: 행동이 쌓인 호실의 타임라인·내려받기 한 번의 비용(#814). 부하 없이 순서대로 부른다(부하 p95가 아니다). 로컬 전용
// 사용: node infra/load/room-read-cost.mjs <앱 포트> <작업 폴더> [반복, 기본 20]   (PG_CONTAINER, 기본 hs-load-pg)
// 결과: 행동 수 × {timeline, download}의 중앙값·p95(ms), 응답 크기(KB), 요청당 SQL 수(pg_stat_statements 호출 수 차이, 작업자 잡음 포함)
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const [port, workDir, rounds = '20'] = process.argv.slice(2);
if (!/^\d+$/.test(port ?? '') || !workDir) {
  console.error('사용: node infra/load/room-read-cost.mjs <앱 포트> <작업 폴더> [반복]');
  process.exit(2);
}
const BASE = `http://127.0.0.1:${port}`;
const N = Number(rounds);
const PG = process.env.PG_CONTAINER || 'hs-load-pg';
const psql = sql => execFileSync('docker', ['exec', PG, 'psql', '-U', 'homestamp', '-d', 'homestamp', '-Atc', sql], { encoding: 'utf8' }).trim();
const { read } = JSON.parse(fs.readFileSync(path.join(workDir, 'room-seed.json'), 'utf8'));

psql('CREATE EXTENSION IF NOT EXISTS pg_stat_statements');
const statements = () =>
  Number(psql("SELECT coalesce(sum(calls), 0) FROM pg_stat_statements WHERE dbid = (SELECT oid FROM pg_database WHERE datname = 'homestamp') AND query NOT ILIKE '%pg_stat_statements%'"));
const pct = (xs, q) => { const s = [...xs].sort((a, b) => a - b); return s[Math.min(s.length - 1, Math.ceil(q * s.length) - 1)]; };

const rows = [];
for (const room of read.rooms) {
  for (const kind of ['timeline', 'download']) {
    const url = `${BASE}/api/rooms/${room.room}/${kind}`;
    const headers = { Authorization: `Bearer ${read.token}` };
    await fetch(url, { headers }).then(r => r.arrayBuffer()); // 데우기
    const times = [];
    let bytes = 0;
    const before = statements();
    for (let i = 0; i < N; i++) {
      const t0 = performance.now();
      const res = await fetch(url, { headers });
      const body = await res.arrayBuffer();
      times.push(performance.now() - t0);
      if (res.status !== 200) throw new Error(`${kind} ${res.status}`);
      bytes = body.byteLength;
    }
    const sql = (statements() - before) / N;
    rows.push({ actions: room.actions, kind, p50: pct(times, 0.5), p95: pct(times, 0.95), kb: bytes / 1024, sql });
  }
}
console.log('| 행동 | API | 중앙값(ms) | p95(ms) | 응답(KB) | SQL/요청 |');
console.log('|---|---|---|---|---|---|');
for (const r of rows) {
  console.log(`| ${r.actions} | ${r.kind} | ${r.p50.toFixed(0)} | ${r.p95.toFixed(0)} | ${r.kb.toFixed(0)} | ${r.sql.toFixed(1)} |`);
}
fs.writeFileSync(path.join(workDir, 'room-read-cost.json'), JSON.stringify(rows, null, 2));
