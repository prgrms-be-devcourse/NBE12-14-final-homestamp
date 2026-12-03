"""사람별 읽기 DB 계정의 비밀번호 검증값(SCRAM-SHA-256)을 팀원 PC에서 만든다 (DB-보관-삭제 "사람별 Human 계정").

팀원만 비밀번호 원문을 알고, 운영 담당(D)은 이 검증값만 받아 `ALTER ROLE ... PASSWORD`에 넣는다.
검증값으로는 로그인할 수 없지만(클라이언트 키가 없음) 비밀번호를 오프라인으로 맞혀 보는 데 쓸 수 있어 민감 정보로 다룬다.

  python3 -I infra/db/scram_verifier.py <저장할 파일>      # 예: hs_h_jinni1.scram

- 비밀번호는 화면에 나오지 않게 두 번 입력받는다(인자·환경 변수로 받지 않음 → 셸 기록에 남지 않음)
- 검증값은 화면에 찍지 않고 그 파일(권한 0600)에만 쓴다. 이미 있는 파일은 덮어쓰지 않는다
- 형식은 PostgreSQL이 저장하는 것과 같다: SCRAM-SHA-256$<반복>:<salt>$<StoredKey>:<ServerKey>
  (RFC 5802·7677, PostgreSQL src/common/scram-common.c. 반복 4096 = PostgreSQL 기본값)
- 표준 라이브러리만 쓴다. PostgreSQL의 SASLprep 정규화는 하지 않으므로 비밀번호는 ASCII만 받는다
"""

from __future__ import annotations  # macOS 기본 python3(3.9)에서도 돌게

import base64
import getpass
import hashlib
import hmac
import os
import sys

ITERATIONS = 4096
SALT_BYTES = 16
MIN_LENGTH = 16


def verifier(password: str, salt: bytes, iterations: int = ITERATIONS) -> str:
    salted = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, iterations)
    client_key = hmac.new(salted, b"Client Key", hashlib.sha256).digest()
    stored_key = hashlib.sha256(client_key).digest()
    server_key = hmac.new(salted, b"Server Key", hashlib.sha256).digest()
    b64 = lambda b: base64.b64encode(b).decode("ascii")
    return f"SCRAM-SHA-256${iterations}:{b64(salt)}${b64(stored_key)}:{b64(server_key)}"


def check(password: str) -> str | None:
    if len(password) < MIN_LENGTH:
        return f"비밀번호는 {MIN_LENGTH}자 이상이어야 해요"
    if not password.isascii() or not password.isprintable():
        return "비밀번호는 출력 가능한 ASCII 문자만 받아요(SASLprep 정규화를 하지 않으므로)"
    return None


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print("사용법: python3 -I infra/db/scram_verifier.py <저장할 파일>", file=sys.stderr)
        return 2
    path = argv[1]
    first = getpass.getpass("비밀번호(화면에 안 나와요): ")
    problem = check(first)
    if problem:
        print(problem, file=sys.stderr)
        return 2
    if getpass.getpass("한 번 더: ") != first:
        print("두 입력이 달라요", file=sys.stderr)
        return 2
    value = verifier(first, os.urandom(SALT_BYTES))
    del first
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        print("이미 있는 파일이에요. 다른 이름을 주세요(덮어쓰지 않음)", file=sys.stderr)
        return 2
    with os.fdopen(fd, "w") as f:
        f.write(value + "\n")
    print(f"검증값을 {path}에 썼어요(권한 0600). 화면·채팅·Issue에 붙이지 말고 정한 1:1 경로로만 D에게 주세요")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
