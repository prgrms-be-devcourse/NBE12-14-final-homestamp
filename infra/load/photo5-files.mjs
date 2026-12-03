// 사진 5장 하자 등록(photo5.js)에 쓸 JPEG 5쌍(원본·썸네일)을 만든다. 로컬 전용. 실행법·결과는 같은 폴더 README.md "사진 5장 하자 등록"
// 사용: node infra/load/photo5-files.mjs <작업 폴더>  → <작업 폴더>/photo5/{1..5}-original.jpg·-thumb.jpg, photo5/files.json
//   ORIGINAL_KB 원본 크기(기본 1200, 브라우저가 다시 그린 휴대폰 사진 크기 근사) · THUMB_KB 썸네일 크기(기본 40)
//
// 실제 사진이 아니다: 위치 정보 없는 48×24 JPEG(이 파일에 박아 둔 바이트, EXIF·APP13 없음) 뒤 EOI(FF D9) 다음에 임의 바이트를 붙여 크기만 맞춘다.
// 서버 검사(PhotoContentRules: 앞 64KB가 FF D8로 시작하는 JPEG이고 GPS 태그 없음)는 SOS에서 멈추므로 뒤 바이트를 읽지 않는다.
// 그래서 업로드·검사·복사 시간은 크기만큼 재지만, 브라우저의 사진 다시 그리기·썸네일 만들기·해시 계산 시간은 들어가지 않는다(따로 잰다).
import { createHash, randomBytes } from 'node:crypto';
import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const [workDir] = process.argv.slice(2);
if (!workDir) {
  console.error('사용: node infra/load/photo5-files.mjs <작업 폴더>');
  process.exit(2);
}
const ORIGINAL_KB = Number(process.env.ORIGINAL_KB || 1200);
const THUMB_KB = Number(process.env.THUMB_KB || 40);
const BASE = Buffer.from('/9j/4AAQSkZJRgABAQAASABIAAD/wAARCAAYADADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9sAQwAEBAQEBAQGBAQGCQYGBgkMCQkJCQwPDAwMDAwPEg8PDw8PDxISEhISEhISFRUVFRUVGRkZGRkcHBwcHBwcHBwc/9sAQwEEBQUHBwcMBwcMHRQQFB0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0dHR0d/90ABAAD/9oADAMBAAIRAxEAPwD5HkmkAO2Q5XnG0YxnHXr+lUd7/wB4/nVl+ZSPVD3z0yf6VUrVbkC73/vH86Xe/wDeP502imIdvf8AvH86cjOXUbj1Heo6cn31+ooA/9D5FZCJFlGCB1GP8PX2qBo1bbsXZzg/eP49Ku0Vqu5Bn+UcH64+6fz6UpiPzY5x0+U8/pV+imFigYjzz0H908/pTkiw68+h6H8ulXaKAsf/2Q==', 'base64');

function jpeg(kb) {
  const pad = Math.max(0, kb * 1024 - BASE.length);
  return Buffer.concat([BASE, randomBytes(pad)]); // 쌍마다 지문이 달라지게 임의 바이트
}
const sha = b => createHash('sha256').update(b).digest('base64');

const dir = join(workDir, 'photo5');
mkdirSync(dir, { recursive: true });
const files = [];
for (let i = 1; i <= 5; i++) {
  const original = jpeg(ORIGINAL_KB);
  const thumb = jpeg(THUMB_KB);
  writeFileSync(join(dir, i + '-original.jpg'), original);
  writeFileSync(join(dir, i + '-thumb.jpg'), thumb);
  files.push({ original: i + '-original.jpg', thumb: i + '-thumb.jpg', originalBytes: original.length, thumbBytes: thumb.length, originalSha256: sha(original), thumbSha256: sha(thumb) });
}
writeFileSync(join(dir, 'files.json'), JSON.stringify({ files }, null, 2));
console.log('사진 5쌍: 원본 ' + ORIGINAL_KB + 'KB · 썸네일 ' + THUMB_KB + 'KB → ' + dir);
