#!/bin/bash
# 압축 해제 테스트에 쓰는 파일들을 다시 만든다. 앱이 쓰는 라이브러리와 무관한 도구로 만들어야 시험의 의미가 있다.
#
#   RAR=rar5.5 SEVENZIP=7z ./make.sh
#
# RAR4는 6.x까지의 rar만 만들 수 있다(-ma4).
set -euo pipefail
export LC_ALL=C.UTF-8
RAR=${RAR:-rar} SEVENZIP=${SEVENZIP:-7z}
out=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
find "$out" -type f ! -name make.sh -delete

mkdir -p "$work/자막" "$work/빈 폴더"
cd "$work"
printf '압축 해제 시험\n' > 읽어보기.txt
for i in $(seq 1 120); do printf '%d\n00:00:%02d,000\n%d번째 자막\n\n' "$i" $((i % 60)) "$i"; done > '자막/한글 자막.srt'
: > empty.txt
# 압축되지 않는 내용. 분할 압축이 여러 조각이 되게 한다.
for i in $(seq 1 200); do printf '%s' "$i" | sha256sum | cut -c1-64 | xxd -r -p; done > noise.bin
files=(읽어보기.txt 자막 '빈 폴더' empty.txt noise.bin)

for version in 4 5; do
  rar=("$RAR" a -idq -r -tsc- -tsa- "-ma$version")
  "${rar[@]}" "$out/rar$version.rar" "${files[@]}"
  "${rar[@]}" -s "$out/rar$version-solid.rar" "${files[@]}"
  "${rar[@]}" -psecret1 "$out/rar$version-password.rar" "${files[@]}"
  "${rar[@]}" -hpsecret1 "$out/rar$version-hidden.rar" "${files[@]}"
  "${rar[@]}" -v3k "$out/rar$version-split.rar" "${files[@]}"
done
"$RAR" a -idq -r -ma4 -vn -v3k "$out/rar4-old.rar" "${files[@]}"
# 첫 파일이 첫 볼륨 끝에서 딱 끝나는 경우. 이때 RAR4는 파일을 나누지 않고 다음 볼륨에서 새로 시작한다.
head -c 2970 /dev/zero | tr '\0' a > a.bin
head -c 100 /dev/zero | tr '\0' b > b.bin
"$RAR" a -idq -m0 -tsm- -tsc- -tsa- -ma4 -v3k "$out/rar4-boundary.rar" a.bin b.bin

sevenzip=("$SEVENZIP" a -bso0 -bsp0)
"${sevenzip[@]}" "$out/plain.7z" "${files[@]}"
"${sevenzip[@]}" -psecret1 "$out/password.7z" "${files[@]}"
"${sevenzip[@]}" -psecret1 -mhe=on "$out/hidden.7z" "${files[@]}"
"${sevenzip[@]}" -v3k "$out/split.7z" "${files[@]}"
"${sevenzip[@]}" -tzip -v3k "$out/split.zip" "${files[@]}"
"${sevenzip[@]}" -tzip -psecret1 -mem=ZipCrypto "$out/old-password.zip" "${files[@]}"
"${sevenzip[@]}" -tzip -psecret1 -mem=AES256 "$out/password.zip" "${files[@]}"

tar -cf "$out/plain.tar" --owner=0 --group=0 "${files[@]}"
for type in gz bz2 xz; do tar -caf "$out/plain.tar.$type" --owner=0 --group=0 "${files[@]}"; done

# 한글 윈도우 탐색기가 만드는, 이름이 CP949인데 아무 표시도 없는 zip
python3 -I - "$out/cp949.zip" "${files[@]}" <<'P'
import os, sys, zipfile
class Legacy(zipfile.ZipInfo):
    def _encodeFilenameFlags(self):
        return self.filename.encode('cp949'), self.flag_bits & ~0x800
with zipfile.ZipFile(sys.argv[1], 'w', zipfile.ZIP_DEFLATED) as z:
    for top in sys.argv[2:]:
        for path in [top] + [os.path.join(d, f) for d, _, fs in os.walk(top) for f in fs]:
            info = Legacy(path + ('/' if os.path.isdir(path) else ''))
            info.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(info, b'' if os.path.isdir(path) else open(path, 'rb').read())
P
