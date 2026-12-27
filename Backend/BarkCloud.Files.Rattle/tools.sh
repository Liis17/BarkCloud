#!/bin/sh
# Runs the programs that the service can't start itself.
#
# The service writes a line into the pipe `requests` for each of them:
#     reply  tool  input  output  position
# with tabs in between. The exit code is written into the pipe `reply`, which the service made for it.
set -u
folder=${TOOLS_FOLDER:-/tmp/barkcloud-tools}
bin=${FFMPEG_FOLDER:+$FFMPEG_FOLDER/}
mkdir -p "$folder"
rm -f "$folder/requests"
mkfifo -m 600 "$folder/requests"

run() {
    case $1 in
    probe)
        timeout -k 5 120 "${bin}ffprobe" -loglevel error -print_format json -show_error -show_format -show_streams "$2" > "$3"
        ;;
    # A picture that only ffmpeg can read.
    picture)
        timeout -k 5 120 "${bin}ffmpeg" -loglevel error -y -i "$2" -frames:v 1 -f image2 -c:v png -pix_fmt rgba "$3"
        ;;
    webp-or-tga)
        # TGA has no reliable signature for ffmpeg. libwebp also composites the first frame on the full canvas.
        timeout -k 5 120 prlimit --as=3221225472 --fsize=1073741824 -- python3 -P - "$2" "$3" <<'PY'
import sys
import warnings
from PIL import Image

def invalid_webp(path):
    # Pillow reports both invalid WebP and decoder failures as OSError. Ask libwebp
    # for its precise status only on failure, with the entire input available.
    from ctypes import CDLL, POINTER, c_char, c_size_t, c_void_p
    with open(path, "rb") as source:
        header = source.read(21)
        if header[:4] != b"RIFF" or header[8:12] != b"WEBP":
            return False
        if header[12:16] == b"VP8X" and header[20] & 2:
            return False  # The incremental decoder cannot validate animation.
        source.seek(0)
        data = source.read()
    webp = CDLL("libwebp.so.7")
    webp.WebPINewDecoder.argtypes = [c_void_p]
    webp.WebPINewDecoder.restype = c_void_p
    webp.WebPIUpdate.argtypes = [c_void_p, POINTER(c_char), c_size_t]
    webp.WebPIDelete.argtypes = [c_void_p]
    webp.WebPIDelete.restype = None
    decoder = webp.WebPINewDecoder(None)
    if not decoder:
        return False
    try:
        # VP8_STATUS_BITSTREAM_ERROR, SUSPENDED at EOF, NOT_ENOUGH_DATA.
        return webp.WebPIUpdate(decoder, data, len(data)) in (3, 5, 7)
    finally:
        webp.WebPIDelete(decoder)

Image.MAX_IMAGE_PIXELS = 200_000_000
warnings.simplefilter("error", Image.DecompressionBombWarning)
try:
    with Image.open(sys.argv[1], formats=("WEBP", "TGA")) as image:
        rgba = image.convert("RGBA")
except (Image.DecompressionBombWarning, Image.DecompressionBombError):
    sys.exit(65)
except OSError as error:
    if error.errno is None and invalid_webp(sys.argv[1]):
        sys.exit(66)
    raise
rgba.save(sys.argv[2], format="PNG")
PY
        ;;
    heic)
        timeout -k 5 900 "${bin}ffmpeg" -loglevel error -y -i "$2" -frames:v 1 -q:v 2 -f image2 "$3"
        ;;
    frame)
        timeout -k 5 900 "${bin}ffmpeg" -loglevel error -y -ss "$4" -i "$2" -frames:v 1 -f image2 "$3"
        ;;
    cover)
        timeout -k 5 900 "${bin}ffmpeg" -loglevel error -y -i "$2" -an -frames:v 1 -q:v 2 -f image2 "$3"
        ;;
    svg)
        work=$(mktemp -d)
        mkdir "$work/home" "$work/cache"
        env -i PATH=/usr/bin:/bin RAYON_NUM_THREADS=1 HOME="$work/home" XDG_CACHE_HOME="$work/cache" TMPDIR="$work" \
            LANG=C.UTF-8 LC_ALL=C.UTF-8 \
            timeout -k 1 5 /usr/bin/prlimit --as=1073741824 --fsize=33554432 -- /usr/bin/rsvg-convert --format=png \
            --keep-aspect-ratio --width=2500 --height=2500 - < "$2" > "$3"
        code=$?
        rm -rf "$work"
        return $code
        ;;
    *) return 64 ;;
    esac
}

tab=$(printf '\t')
# Open for both, so that the pipe never ends.
exec 3<> "$folder/requests"
while IFS=$tab read -r reply tool input output position <&3; do
    (
        run "$tool" "$input" "$output" "$position" < /dev/null >&2 3<&-
        echo $? > "$reply"
    ) &
done
