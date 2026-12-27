#!/usr/bin/env bash
# Run on Linux with the path to the Rattle SDK. Only the temporary copy gets a test entry point.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -r src build.sh "$work/"
sed -i 's/^    fn new() -> Config/    pub fn new() -> Config/' "$work/src/config.rt"
sed -i 's/const TIMEOUT: Duration = Duration::from_secs(100);/const TIMEOUT: Duration = Duration::from_secs(1);/' "$work/src/http.rt"
cat >> "$work/src/archive.rt" <<'RT'

#[unconfined]
pub fn test_zip(storage: &s3::Storage, path: &str, second: Id) -> Result<(), Failure> {
    let Ok(output) = std::fs::File::create(path) else { return failure::refuse(ARCHIVE_CREATION) };
    let mut zip = Output { file: output, archive: Archive::new(clock::now()), size: 0 };
    let mut space = [0u8; 2];
    for (id, name) in [(1u128, "first"), (second, "second")] {
        let file = File {
            id, kind: kinds::CLOUD_FILE, profile: "fixture".to_string(), size: 3, media: kinds::OTHER,
            uploaders: Vec::new(), name: None, etag: None, device: None, jpeg_view: None,
            created_at: 0, uploaded_at: None, width: None, height: None,
        };
        zip.add(storage, &file, name, &mut space)?;
    }
    zip.archive.finish();
    zip.flush(0)
}
RT
sed -i '/^fn main()/,$d' "$work/src/main.rt"
cat >> "$work/src/main.rt" <<'RT'
fn main() -> u8 {
    let Ok(store) = Storage::new(&Config::new()) else { return 1 };
    let id = "fixture";
    if variable("TEST_EOF").is_some() {
        let Ok(mut clean) = store.get(id, "clean", None) else { return 22 };
        let Ok(body) = clean.read_all() else { return 23 };
        if body.as_slice() != b"abc" { return 24; }
        let Ok(mut broken) = store.get(id, "broken", None) else { return 25 };
        let mut first = [0u8; 1];
        if !matches!(broken.read(&mut first), Ok(1)) || first != [97u8] { return 26; }
        // Tell the fixture it can break the connection now, after a byte reached the caller.
        if store.head(id, "received").is_err() { return 27; }
        if !matches!(broken.read_all(), Err(failure::Failure::Lost(_))) { return 28; }
        return 0;
    }
    let Some(path) = variable("ZIP_PATH") else { return 2 };
    for second in [2u128, 3, 4, 5, 7] {
        if archive::test_zip(&store, &path, second).is_ok() { return 3; }
    }
    if archive::test_zip(&store, &path, 6).is_err() { return 4; }
    let Ok(body) = store.get_all(id, "buffered") else { return 5 };
    if body.as_slice() != b"abc" { return 6; }
    let Ok(mut trailer) = store.get(id, "trailer", None) else { return 29 };
    if !matches!(trailer.read_all(), Err(failure::Failure::Lost(_))) { return 30; }
    let Ok(mut reply) = store.get(id, "range", Some((2, 4))) else { return 7 };
    let Ok(data) = reply.read_all() else { return 8 };
    if data.as_slice() != b"abc" { return 9; }
    if !matches!(store.head(id, "head"), Ok(Some((_, 3)))) { return 10; }
    if !matches!(store.head(id, "missing"), Ok(None)) { return 11; }
    if !matches!(store.get(id, "denied", None), Err(failure::Failure::Storage(403, _))) { return 12; }
    if store.delete(id, "delete").is_err() { return 13; }
    if store.put(id, "buffered", b"abc", "text/plain").is_err() { return 14; }
    if store.start_upload(id, "start", "text/plain", "test").is_ok() { return 15; }
    if store.complete_upload(id, "complete", "part", &[]).is_ok() { return 16; }
    if store.put_part(id, "part", "part", 1, 3, |space: &mut [u8]| {
        space.fill(97u8);
        space.len()
    }).is_ok() { return 17; }
    if store.put_file(id, "file", &path, 3, "application/zip").is_ok() { return 21; }
    for value in ["text/plain\r", "\ntext/plain", "text/plain\r\nX-Extra: yes"] {
        if store.start_upload(id, "invalid", value, "test").is_ok() { return 18; }
        if store.put(id, "invalid", b"abc", value).is_ok() { return 19; }
        if store.put_file(id, "invalid", &path, 3, value).is_ok() { return 20; }
    }
    0
}
RT
bash "$work/build.sh" "$1" "$work/test"
python3 tests/s3_retry_eof.py "$work/test"
python3 tests/s3_retry.py "$work/test" "$work/out.zip"
