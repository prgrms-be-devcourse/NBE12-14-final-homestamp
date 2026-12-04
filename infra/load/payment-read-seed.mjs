// photo5.js로 등록한 각 호실의 최신 수리 건에 지불을 채운다. 로컬 시험 DB 전용.
import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

const [port, workDir] = process.argv.slice(2);
const target = Number(process.env.MIN_PAYMENTS ?? 5);
if (!/^\d{1,5}$/.test(port ?? '') || !workDir || !Number.isInteger(target) || target < 1 || target > 100) {
  throw new Error('사용: MIN_PAYMENTS=5 node infra/load/payment-read-seed.mjs <앱 포트> <작업 폴더> (지불 1~100개)');
}
const base = 'http://127.0.0.1:' + port;
const seed = JSON.parse(readFileSync(join(workDir, 'room-seed.json'), 'utf8'));
const accounts = [...(seed.solos || []), ...seed.pairs];
if (!accounts.length) throw new Error('room-seed.json에 시험 호실이 없어요');

async function call(path, account, body) {
  const headers = { Authorization: 'Bearer ' + account.landlord };
  const options = { headers, redirect: 'error' };
  if (body) {
    options.method = 'POST';
    options.body = JSON.stringify(body);
    headers['Content-Type'] = 'application/json';
    headers['Idempotency-Key'] = randomUUID();
  }
  const response = await fetch(base + path, options);
  const result = await response.json();
  if (response.status !== (body ? 201 : 200)) {
    throw new Error(path + ' → ' + response.status + ' ' + (result.code || ''));
  }
  return result;
}

for (const account of accounts) {
  const { items } = await call('/api/rooms/' + account.room + '/repair-cases?size=1', account);
  if (!items[0]?.coverPhotoId) throw new Error('먼저 photo5.js로 사진 있는 수리 건을 만드세요');
  const path = '/api/repair-cases/' + items[0].id;
  const existing = (await call(path, account)).money.payments;
  const amounts = new Set(existing.map(payment => payment.amount));
  let amount = 10001;
  for (let i = existing.length; i < target; i++) {
    while (amounts.has(amount)) amount++;
    await call(path + '/payments', account, {
      payer: { kind: 'LANDLORD' },
      payee: { kind: 'VENDOR' },
      amount: amount++,
      paidOn: new Date().toISOString().slice(0, 10),
      similarConfirmed: true,
    });
  }
  const count = (await call(path, account)).money.payments.length;
  if (count < target) throw new Error('지불 수가 모자라요: ' + count);
  console.log('수리 건 ' + items[0].id + ' 지불 ' + count + '개');
}
