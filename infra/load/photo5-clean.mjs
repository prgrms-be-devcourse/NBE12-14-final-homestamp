// photo5.js가 개발용 버킷에 남긴 사진 파일(photos/ 원본·썸네일)을 지운다. 로컬 전용. 실행법은 README.md "사진 5장 하자 등록"
// 사용: node infra/load/photo5-clean.mjs <작업 폴더>          → 지울 키 수만 보여 준다(기본, 아무것도 지우지 않음)
//       APPLY=1 node infra/load/photo5-clean.mjs <작업 폴더>  → 개발 사진 역할 세션(AWS_PROFILE 등)으로 한 개씩 delete-object
//
// 대상은 room-seed.json의 시험 호실에 붙은 사진 카드의 키뿐이다(시험 DB record.photo에서 읽음). 버킷 목록을 보지 않는다(개발 역할은 photos/ 목록 권한이 없음).
// 버킷 이름은 개발용 하나로 고정한다. pending/ 사본은 버킷 수명 규칙(1일)이 지운다. 시험 DB 행은 컨테이너와 함께 지운다.
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

const BUCKET = 'homestamp-photos-dev';
const [workDir] = process.argv.slice(2);
if (!workDir) {
  console.error('사용: node infra/load/photo5-clean.mjs <작업 폴더>');
  process.exit(2);
}
const PG = process.env.PG_CONTAINER || 'hs-load-pg';
const seed = JSON.parse(readFileSync(join(workDir, 'room-seed.json'), 'utf8'));
const rooms = [...(seed.solos || []), ...seed.pairs].map(p => p.room);
if (!rooms.length) throw new Error('room-seed.json에 시험 호실이 없어요');
const uuidRe = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
if (!rooms.every(r => uuidRe.test(r))) throw new Error('room-seed.json의 호실 ID 모양이 아니에요');

const sql = `SELECT original_key, thumb_key, room_record_id FROM record.photo WHERE room_record_id IN (${rooms.map(r => `'${r}'`).join(',')})`;
const out = execFileSync('docker', ['exec', '-i', PG, 'psql', '-U', 'homestamp', '-d', 'homestamp', '-tA', '-F', '\t'], { input: sql, encoding: 'utf8' });
const keys = [];
for (const line of out.split('\n').filter(Boolean)) {
  const [orig, thumb, room] = line.split('\t');
  for (const k of [orig, thumb]) {
    // 그 시험 호실의 photos/ 아래 키만(운영 키 모양이어도 다른 호실이면 건드리지 않음)
    if (k && k.startsWith(`photos/${room}/`)) keys.push(k);
  }
}
console.log(`시험 호실 ${rooms.length}개, 지울 키 ${keys.length}개 (버킷 ${BUCKET})`);
if (process.env.APPLY !== '1') {
  console.log('지우지 않았어요. 지우려면 개발 사진 역할 세션에서 APPLY=1');
  process.exit(0);
}
let failed = 0;
for (const k of keys) {
  try {
    execFileSync('aws', ['s3api', 'delete-object', '--bucket', BUCKET, '--key', k], { stdio: ['ignore', 'ignore', 'pipe'] });
  } catch (e) {
    failed++;
    console.error('실패: ' + k + ' ' + String(e.stderr || '').trim().split('\n').pop());
  }
}
// S3 delete-object는 없는 키도 성공(204)으로 답하므로 이 수는 '보낸 삭제 요청'이지 '있던 파일'이 아니다.
// 개발 사진 역할은 photos/ 목록 권한이 없어 없는 키 HEAD도 403이다(404가 아님). 실제로 지워졌는지는 팀 키(목록 권한)로 센다
console.log(`삭제 요청 ${keys.length - failed}개 성공(없는 키 포함), 실패 ${failed}개.`);
console.log(`확인(팀 키 프로필): aws s3api list-objects-v2 --bucket ${BUCKET} --prefix photos/<호실 기록 ID>/ --output json | jq '[.Contents[]?]|length' → 0. 개발 역할의 HEAD 403은 삭제 확인이 아니다`);
process.exit(failed ? 1 : 0);
