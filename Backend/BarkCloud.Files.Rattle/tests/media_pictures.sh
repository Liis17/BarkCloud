#!/usr/bin/env bash
# Linux, Rattle SDK, python3-pil, ffmpeg and openssl. No database or object store.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
cleanup() {
    if [[ -n ${runner:-} ]]; then
        kill "$runner" 2>/dev/null || true
        wait "$runner" 2>/dev/null || true
    fi
    rm -rf "$work"
}
trap cleanup EXIT
cp -r src build.sh "$work/"
sed -i 's/^    fn new() -> Config/    pub fn new() -> Config/' "$work/src/config.rt"
sed -i 's/^fn optional_media/pub fn optional_media/; s/^fn paused/pub fn paused/' "$work/src/pipeline.rt"
sed -i 's/^const EXHAUSTED/pub const EXHAUSTED/' "$work/src/db.rt"
cat tests/media_redelivery.rt >> "$work/src/bus.rt"
# Construct the real App from isolated environment variables and stop before opening any connections.
sed -i 's/config::load()?/Config::new()/; /let mut lease = app.open()/,$d' "$work/src/main.rt"
cat >> "$work/src/main.rt" <<'RT'
        let path = config::variable("INPUT").unwrap_or(String::new());
        let expected = config::variable("EXPECTED").unwrap_or(String::new());
        if bus::test_redelivery(&app).is_none() {
            return Err("Unexpected upload redelivery".to_string());
        }
        let mime = app.config.text("MIME");
        let Some(interest) = media::interest_of(&mime, false, true) else { return Err(mime) };
        let examine = || media::look(&app, &path, "", &mime, interest, true);
        match pipeline::optional_media(examine(), 4, id::EMPTY) {
            Ok(Some(look)) if expected == "picture" && look.width == Some(160) && look.height == Some(80)
                && look.shots.len() == 1 && look.view.is_some()
                && matches!(pipeline::optional_media(examine(), 5, id::EMPTY), Ok(Some(_))) => Ok(()),
            Err(failure::Failure::Damaged(_)) if expected == "damaged"
                && matches!(pipeline::optional_media(examine(), 5, id::EMPTY), Err(failure::Failure::Damaged(_))) => Ok(()),
            Err(failure::Failure::Other(why)) if why.contains(expected.as_str())
                && matches!(pipeline::optional_media(examine(), 5, id::EMPTY), Ok(None)) => Ok(()),
            Err(failure) => Err(failure.message()),
            _ => Err("Unexpected picture result".to_string()),
        }
    }
}
#[unconfined]
fn main() -> u8 {
    match run() {
        Ok(()) => 0,
        Err(message) => { log::error("Test", &message); 1 }
    }
}
RT
bash "$work/build.sh" "$1" "$work/test"
openssl genrsa 2048 2>/dev/null | openssl rsa -pubout -out "$work/key.pem" 2>/dev/null
python3 - "$work" <<'PY'
import sys
from pathlib import Path
from PIL import Image, features

assert features.check("webp_anim")
folder = Path(sys.argv[1])
first = Image.new("RGB", (160, 80), "red")
second = Image.new("RGB", first.size, "blue")
first.save(folder / "animated.webp", save_all=True, append_images=[second], duration=100)
first.save(folder / "static.webp")
first.save(folder / "lossless.webp", lossless=True)
static = (folder / "static.webp").read_bytes()
(folder / "short.webp").write_bytes(static[:26])
(folder / "bad-chunk.webp").write_bytes(static[:16] + (1).to_bytes(4, "little") + static[20:])
# ImageSharp tolerates these three malformed streams. They lack payload bytes or fail libwebp decoding.
assert static[12:16] == b"VP8 " and len(static) > 30 and static[16] % 2 == 0
(folder / "missing-body-byte.webp").write_bytes(static[:-1])
(folder / "long-chunk.webp").write_bytes(static[:16] + len(static).to_bytes(4, "little") + static[20:])
(folder / "broken-vp8.webp").write_bytes(static[:30] + b"\xff" * (len(static) - 30))
# A missing final alignment byte is harmless. The entire VP8L payload is still present.
# Fixed 160x80 fixture so the encoder version cannot change the 25-byte payload length.
padded = bytes.fromhex("5249464626000000574542505650384c190000002f9fc013000f10f31ff31f66100b26fed28ba227a2ffa97b0000")
(folder / "odd.webp").write_bytes(padded)
(folder / "without-pad.webp").write_bytes(padded[:-1])
(folder / "short-riff.webp").write_bytes(b"RIFF" + (len(padded) - 9).to_bytes(4, "little") + padded[8:-1])
# Preserve RIFF and VP8L lengths, signature and dimensions. Corrupt the compressed data.
lossless = (folder / "lossless.webp").read_bytes()
assert lossless[12:16] == b"VP8L" and len(lossless) > 25
(folder / "broken.webp").write_bytes(lossless[:25] + b"\xff" * (len(lossless) - 25))
first.save(folder / "image.tga")
first.save(folder / "image.gif")
first.save(folder / "animated.gif", save_all=True, append_images=[second], loop=0, duration=100, comment=b",;" * 150)
(folder / "short.gif").write_bytes(b"GIF8")
screen = b"GIF89a\xa0\0\x50\0"
header = screen + b"\0\0\0"
(folder / "header.gif").write_bytes(header)
# The image separator can occur inside a palette or an extension.
palette = screen + b"\x80\0\0" + b",\0\0\xff\xff\xff"
(folder / "palette.gif").write_bytes(palette)
(folder / "comment.gif").write_bytes(palette + b"!\xfe\x03,ab\0;")
(folder / "partial-frame.gif").write_bytes(palette + b",\0\0")
# ImageSharp accepts a complete frame descriptor with an empty data block.
(folder / "no-data.gif").write_bytes(palette + b",\0\0\0\0\xa0\0\x50\0\0\x02\0;")
header = bytearray((folder / "image.tga").read_bytes()[:18])
header[12:16] = (20000).to_bytes(2, "little") * 2
(folder / "oversize.tga").write_bytes(header)
(folder / "bad").write_bytes(b"not an image")
PY
cat > "$work/ffmpeg" <<'SH'
#!/bin/sh
case $(cat "$FFMPEG_FOLDER/status") in
    ok) exec "${0##*/}" "$@" ;;
    empty) exit 0 ;;
    io) echo '{"streams":[],"error":{"code":-5}}'; exit 1 ;;
    corrupt) for last do :; done; echo invalid > "$last" ;;
    *) exit "$(cat "$FFMPEG_FOLDER/status")" ;;
esac
SH
chmod +x "$work/ffmpeg"
ln -s ffmpeg "$work/ffprobe"
# Inject failures only into the test tool process, including an ambiguous decoder rejection.
cat > "$work/sitecustomize.py" <<'PY'
import errno
from pathlib import Path
from PIL import Image

mode = Path(__file__).with_name("status").read_text().strip()
def fail(*args, **kwargs):
    if mode == "oom":
        raise MemoryError()
    if mode == "full":
        raise OSError(errno.ENOSPC, "No space left")
    raise OSError("could not create decoder object")

if mode in ("decoder", "oom"):
    Image.open = fail
elif mode == "missing":
    import ctypes
    ctypes.CDLL = fail
elif mode == "full":
    Image.Image.save = fail
PY
PYTHONPATH="$work${PYTHONPATH:+:$PYTHONPATH}" TOOLS_FOLDER="$work/tools" FFMPEG_FOLDER="$work" sh tools.sh &
runner=$!
for ((i=0; i<100; ++i)); do [[ -p "$work/tools/requests" ]] && break; sleep .01; done
[[ -p "$work/tools/requests" ]]
failed=0
check() {
    echo "$1 ${5:-image/test} ($2): $3"
    echo "$2" > "$work/status"
    env -i JWT_PUBLIC_KEY_FILE="$work/key.pem" SERVICE_CREDENTIAL=test \
        IdentityService__Host=http://localhost:1 UsersService__Host=http://localhost:1 \
        Tools__Folder="$work/tools" Uploads__TempDirectory="${4:-$work/tmp}" \
        INPUT="$work/$1" EXPECTED="$3" MIME="${5:-image/test}" timeout 30 "$work/test" || failed=1
}
check animated.webp ok picture
check static.webp ok picture
check lossless.webp ok picture
check odd.webp ok picture
check without-pad.webp ok picture
check short-riff.webp ok picture
check missing-body-byte.webp ok damaged
check long-chunk.webp ok damaged
check broken-vp8.webp ok damaged
check short.webp ok damaged
check bad-chunk.webp ok damaged
check broken.webp ok damaged
check short.gif ok damaged
check header.gif 1 damaged
check palette.gif ok damaged
check comment.gif ok damaged
check partial-frame.gif ok damaged
check no-data.gif 1 'exit code 1'
check animated.gif ok picture
check animated.gif 1 'exit code 1'
check animated.webp decoder 'exit code 1'
check static.webp decoder 'exit code 1'
check lossless.webp decoder 'exit code 1'
check broken.webp missing 'exit code 1'
check animated.webp oom 'exit code 1'
check animated.webp full 'exit code 1'
check image.tga ok picture
check oversize.tga ok damaged
check image.gif ok picture
check bad ok damaged
check image.gif ok 'Could not create' "$work/bad"
check image.gif 124 124
check image.gif 137 137
check image.gif 1 'exit code 1'
check image.gif empty 'Could not read'
check image.gif corrupt 'invalid PNG'
check image.gif 124 124 '' image/heic
check image.gif 137 137 '' video/mp4
check image.gif io 'exit code 1' '' video/mp4
check image.gif 124 124 '' audio/mpeg
check bad ok damaged '' video/mp4
exit "$failed"
