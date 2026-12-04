// 읽기 전용. 준비·회차는 README "사진 및 지불 조회 부하" 참고.
import http from 'k6/http';
import { check } from 'k6';
import execution from 'k6/execution';
import { Trend } from 'k6/metrics';

const seed = JSON.parse(open('/w/room-seed.json'));
const base = __ENV.BASE || 'http://host.docker.internal:18300';
if (!/^http:\/\/(127\.0\.0\.1|localhost|host\.docker\.internal):\d+$/.test(base)) {
  throw new Error('BASE는 로컬 앱 주소만 받아요');
}
const mode = __ENV.MODE || 'photos';
if (!['photos', 'room', 'money'].includes(mode)) throw new Error('MODE는 photos, room, money예요');

function integer(name, fallback, max) {
  const value = Number(__ENV[name] ?? fallback);
  if (!Number.isInteger(value) || value < 1 || value > max) {
    throw new Error(name + '에는 1~' + max + ' 사이의 정수를 넣으세요');
  }
  return value;
}

const accounts = [...(seed.solos || []), ...seed.pairs];
const vus = integer('VUS', 2, accounts.length);
const iterations = integer('ITER', 1, 1000);
const cases = integer('CASES', 2, 50);
const photoCount = integer('PHOTOS', 10, 50);
const payments = integer('MIN_PAYMENTS', 5, 100);
const variant = __ENV.VARIANT || 'THUMB';
if (!['THUMB', 'ORIGINAL'].includes(variant)) throw new Error('VARIANT는 THUMB, ORIGINAL이에요');

const tagsByMode = { photos: ['photo-sign'], room: ['room-detail', 'repair-list', 'photo-sign'], money: ['money-detail'] };
export const options = {
  scenarios: {
    read: { executor: 'per-vu-iterations', vus, iterations, maxDuration: '10m' },
  },
  thresholds: {
    'http_req_failed{phase:read}': ['rate<0.01'],
    checks: ['rate>0.99'],
    ...Object.fromEntries(tagsByMode[mode].map(name => ['http_req_duration{name:' + name + '}', ['p(95)<300']])),
  },
  systemTags: ['status', 'method', 'name', 'check', 'scenario', 'expected_response', 'error_code'],
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

const flow = new Trend('read_flow', true);
const download = new Trend('photo_download_batch', true);
const s3Dev = /^https:\/\/homestamp-photos-dev\.s3[.-](?:[a-z0-9-]+\.)?amazonaws\.com\/photos\//;
const apiHeaders = account => ({ Authorization: 'Bearer ' + account.landlord });
const listPath = room => '/api/rooms/' + room + '/repair-cases?size=' + cases;
const repairPath = id => '/api/repair-cases/' + id;

function get(path, account, name, phase = 'read') {
  return http.get(base + path, { headers: apiHeaders(account), tags: { name, phase }, redirects: 0 });
}

function fixture(path, account) {
  const result = get(path, account, 'fixture', 'setup');
  if (result.status !== 200) throw new Error('시드 확인 실패: ' + path + ' → ' + result.status);
  return result.json();
}

export function setup() {
  const selected = accounts.slice(0, vus);
  if (new Set(selected.map(account => account.landlord)).size !== vus) {
    throw new Error('사용자마다 서로 다른 계정의 시드가 필요해요');
  }
  return selected.map(account => {
    const items = fixture(listPath(account.room), account).items;
    if (items.length < cases || !items.every(item => item.coverPhotoId)) {
      throw new Error('호실 ' + account.room + '에 대표 사진이 있는 수리 건 ' + cases + '개를 준비하세요');
    }
    if (mode === 'room') return account;
    if (mode === 'money') {
      const repairId = items[0].id;
      const details = fixture(repairPath(repairId), account);
      if ((details.money?.payments?.length || 0) < payments) {
        throw new Error('payment-read-seed.mjs로 최신 수리 건에 지불 ' + payments + '개를 준비하세요');
      }
      return { ...account, repairId };
    }
    const photoIds = items.flatMap(item => fixture(repairPath(item.id), account).photos)
      .filter(photo => !photo.erased)
      .map(photo => photo.id);
    if (photoIds.length < photoCount) throw new Error('호실 ' + account.room + '에 조회할 사진이 부족해요');
    return { ...account, photoIds: photoIds.slice(0, photoCount) };
  });
}

function viewPhotos(account, photoIds, kind) {
  const sign = http.post(base + '/api/photos/view-urls', JSON.stringify({ photoIds, variant: kind }), {
    headers: { ...apiHeaders(account), 'Content-Type': 'application/json' },
    tags: { name: 'photo-sign', phase: 'read' },
    redirects: 0,
  });
  if (!check(sign, { 'photo-sign 200': result => result.status === 200 })) return;
  const items = sign.json('items') || [];
  const signedIds = new Set(items.map(item => item.photoId));
  if (!check(items, {
    'all requested photos signed by dev S3': list =>
      list.length === photoIds.length && photoIds.every(id => signedIds.has(id)) &&
      list.every(item => s3Dev.test(item.url) && item.url.includes('X-Amz-Signature=')),
  })) return;
  const start = Date.now();
  const responses = http.batch(items.map(item => ({
    method: 'GET',
    url: item.url,
    params: { responseType: 'none', tags: { name: 's3-photo', phase: 'read' }, redirects: 0 },
  })));
  download.add(Date.now() - start);
  check(responses, {
    'all S3 images downloaded': list =>
      list.every(response => response.status === 200 && /^image\//i.test(response.headers['Content-Type'] || '')),
  });
}

export default function (fixtures) {
  const account = fixtures[execution.vu.idInTest - 1];
  const start = Date.now();
  if (mode === 'photos') {
    viewPhotos(account, account.photoIds, variant);
  } else if (mode === 'room') {
    const room = get('/api/rooms/' + account.room, account, 'room-detail');
    const list = get(listPath(account.room), account, 'repair-list');
    check(room, { 'room detail 200': result => result.status === 200 && result.json('id') === account.room });
    if (check(list, { 'repair list contains all covers': result =>
      result.status === 200 && result.json('items').length === cases &&
      result.json('items').every(item => item.coverPhotoId),
    })) {
      const covers = list.json('items').map(item => item.coverPhotoId);
      viewPhotos(account, covers, 'THUMB');
    }
  } else {
    const result = get(repairPath(account.repairId), account, 'money-detail');
    check(result, { 'money detail includes seeded payments': response =>
      response.status === 200 && (response.json('money.payments') || []).length >= payments,
    });
  }
  flow.add(Date.now() - start);
}
