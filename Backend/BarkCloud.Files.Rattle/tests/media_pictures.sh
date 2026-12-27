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
                && look.shots.len() == 1 && look.view.is_some() => Ok(()),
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
first.save(folder / "image.tga")
first.save(folder / "image.gif")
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
TOOLS_FOLDER="$work/tools" FFMPEG_FOLDER="$work" sh tools.sh &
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
check image.tga ok picture
check oversize.tga ok damaged
check image.gif ok picture
check bad ok damaged
check image.gif ok 'Could not create' "$work/bad"
check image.gif 124 124
check image.gif 137 137
check image.gif empty 'Could not read'
check image.gif corrupt 'invalid PNG'
check image.gif 124 124 '' image/heic
check image.gif 137 137 '' video/mp4
check image.gif io 'exit code 1' '' video/mp4
check image.gif 124 124 '' audio/mpeg
check bad ok damaged '' video/mp4
exit "$failed"
