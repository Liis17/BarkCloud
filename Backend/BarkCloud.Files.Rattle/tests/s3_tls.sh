#!/usr/bin/env bash
# Run on Linux with the path to the Rattle SDK.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -r src build.sh "$work/"
sed -i 's/^    fn new() -> Config/    pub fn new() -> Config/' "$work/src/config.rt"
sed -i '/^fn main()/,$d' "$work/src/main.rt"
cat >> "$work/src/main.rt" <<'RT'
fn main() -> u8 {
    let Ok(store) = s3::Storage::new(&config::Config::new()) else { return 2; };
    let mut data = Vec::new();
    data.resize(955392, 97u8);
    if store.put("fixture","dir/a b.jpg",&data,"image/jpeg").is_err() { return 3; }
    let Some(path) = variable("UPLOAD_PATH") else { return 9; };
    if store.put_file("fixture","dir/a b.jpg",&path,955392,"image/jpeg").is_err() { return 10; }
    let Ok(bytes) = store.get_all("fixture","dir/a b.jpg") else { return 4; };
    if bytes != data { return 5; }
    let Ok(mut reply) = store.get("fixture","dir/a b.jpg",Some((3,7))) else { return 6; };
    let Ok(part) = reply.read_all() else { return 7; };
    if part.len() != 5 { return 8; }
    let Ok(mut short) = store.get("fixture","short",Some((3,10))) else { return 22; };
    if short.head.length() != Some(5) || short.read_all().is_err() { return 23; }
    if store.get("fixture","ignored",Some((3,7))).is_ok() { return 11; }
    let Ok(upload) = store.start_upload("fixture","multipart","image/jpeg","фото.jpg") else { return 12; };
    if upload != "a+/=" { return 13; }
    let Ok(etag) = store.put_part("fixture","multipart",&upload,1,5,|space: &mut [u8]| {
        for byte in space.iter_mut() { *byte = 97; }
        space.len()
    }) else { return 20; };
    if etag != "part" { return 21; }
    let Ok(parts) = store.list_parts("fixture","multipart",&upload) else { return 14; };
    if parts.len() != 1 { return 15; }
    if store.complete_upload("fixture","multipart",&upload,&parts).is_ok() { return 16; }
    if store.complete_upload("fixture","multipart",&upload,&parts).is_ok() { return 17; }
    let Ok(tag) = store.complete_upload("fixture","multipart",&upload,&parts) else { return 18; };
    if tag != "done" { return 19; }
    0
}
RT
bash "$work/build.sh" "$1" "$work/test"
python3 tests/s3_tls.py "$work/test"
