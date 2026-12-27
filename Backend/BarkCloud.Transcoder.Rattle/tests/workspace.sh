#!/usr/bin/env bash
# Exercise Files' work volume. An optional test PostgreSQL connection also checks queue retries.
set -euo pipefail
cd "$(dirname "$0")/../../BarkCloud.Files.Rattle"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -r src build.sh "$work/"
sed -i 's/^    fn new() -> Config/    pub fn new() -> Config/' "$work/src/config.rt"
sed -i 's/config::load()?/Config::new()/; /^    let app = Arc::new(App {/,/^    });/ { /^    });/q; }' "$work/src/main.rt"
cat >> "$work/src/main.rt" <<'RT'
    variants::check_queue(&app, &config::variable("TEST_VOLUME").unwrap()).map_err(|err| err.message())
}

#[unconfined]
fn main() -> u8 {
    let Some(root) = variable("TEST_VOLUME") else { return 1 };
    if variable("FilesDb").is_some() {
        if let Err(error) = run() { eprintln!("{error}"); return 9; }
        return 0;
    }
    variants::check(&root)
}
RT
# Check startup without spawning a background worker, then run one iteration per generation.
sed -i '/^pub fn start(/,/^}/ { /thread::spawn_detached_with_stack/,+3d; }
    s/let job = self.request("GET", "", "")?;/let job = Json::Null;/;
    s/while active.load(Ordering::Acquire) {/for _ in 0..1 {/;
    s/self.process(&file, duration, &skipped, &mut marker)/self.test_publish(file.id, \&mut marker)/' "$work/src/variants.rt"
cat >> "$work/src/variants.rt" <<'RT'
impl Worker {
    #[unconfined]
    fn test_publish(&self, file: Id, marker: &mut Option<fs::File>) -> Result<(), Failure> {
        let parent = format!("{}/{}", self.root, self.generation);
        *marker = Some(prepare(&parent, &format!("{parent}/{}", id::show_plain(file)))?);
        self.fence()?.pg().commit()?;
        if self.generation == 21 { return failure::other("encode failed"); }
        let _activity = gate::track(&self.app, &["test".to_string()], Some(file), true)?;
        failure::other("expected pool exhaustion")
    }
}

#[unconfined]
pub fn check_queue(app: &Arc<App>, root: &str) -> Result<(), Failure> {
    // A limit of one and a limit of two with one busy connection must behave differently.
    let single = app.config.int("TEST_LIMIT") == Some(1);
    let _busy = if single { None } else { Some(app.open()?) };
    start(app).map_err(Failure::Other)?;
    if fs::symlink_metadata(format!("{root}/startup").as_str()).is_ok() == single {
        return failure::other("unexpected video worker startup");
    }
    if single { return Ok(()); }
    app.open()?.pg().run_script(r#"
        SET search_path TO pg_temp;
        CREATE TEMP TABLE "StorageCutovers" ("State" text, "SourceServiceUrl" text, "SourceBucketName" text,
            "ProfileIdsJson" text, "TargetServiceUrl" text, "TargetBucketName" text);
        CREATE TEMP TABLE "VideoTranscodeLeases" AS SELECT 1 AS "Id", 20::bigint AS "Generation",
            'worker'::text AS "OwnerInstanceId", now()+interval '2 minutes' AS "ExpiresAt";
        CREATE TEMP TABLE "UploadedFiles" AS SELECT '00000000-0000-0000-0000-000000000001'::uuid AS "Id",
            ARRAY[1::bigint] AS "Uploaders", now() AS "CreatedAt", now() AS "UploadedAt", 'etag'::text AS "Etag",
            2 AS "Type", 'video'::text AS "Filename", 100::bigint AS "Size", 1280 AS "ImageWidth", 720 AS "ImageHeight",
            2 AS "MediaKind", NULL::text AS "UploadDeviceName", NULL::uuid AS "JpegViewFileId", 'test'::text AS "StorageProfileId";
        CREATE TEMP TABLE "FileMetadata" ("FileId" uuid, "DurationSeconds" float8);
        CREATE TEMP TABLE "VideoTranscodeStates" ("FileId" uuid PRIMARY KEY, "Status" int, "Attempts" int,
            "SkippedHeights" int[], "LastError" text, "UpdatedAt" timestamptz, "PendingVariantFileId" uuid, "PendingProfileId" text);
        INSERT INTO "VideoTranscodeStates" SELECT "Id", 3, 2, ARRAY[360] FROM "UploadedFiles";
    "#)?;
    for generation in [20i64, 21] {
        app.open()?.pg().execute(r#"UPDATE "VideoTranscodeLeases" SET "Generation"=$1"#, &[Parameter::Long(generation)])?;
        let worker = Worker { app: app.clone(), root: root.to_string(), owner: "worker".to_string(),
            generation, address: String::new(), token: String::new(), http: Pool::new() };
        let start = std::time::Instant::now();
        worker.queue(&AtomicBool::new(true))?;
        if start.elapsed().as_secs() < 5 || fs::symlink_metadata(format!("{root}/{generation}").as_str()).is_ok() {
            return failure::other("missing retry delay or leaked workspace");
        }
        let attempts = app.open()?.pg().query(r#"SELECT "Attempts" FROM "VideoTranscodeStates"
            WHERE "Status"=3 AND "SkippedHeights"=ARRAY[360]"#, &[])?.scalar_int();
        if attempts != (if generation == 20 { 2 } else { 3 }) {
            return failure::other(&format!("generation {generation}: unexpected attempts={attempts}"));
        }
    }
    Ok(())
}

#[unconfined]
pub fn check(root: &str) -> u8 {
    let key = id::show_plain(1);
    let parent = format!("{root}/1");
    let folder = format!("{parent}/{key}");
    {
        let Ok(_lock) = prepare(&parent, &folder) else { return 2 };
        if fs::File::create_new(format!("{folder}/source").as_str()).is_err()
            || fs::File::create_new(format!("{folder}/360p.webm").as_str()).is_err() { return 3; }
        if !reclaim(root, 10) || fs::metadata(format!("{folder}/source").as_str()).is_err() { return 4; }
    }
    // The process holding the old lease has exited, leaving just its files.
    if reclaim(root, 10) || fs::symlink_metadata(parent.as_str()).is_ok() { return 5; }
    if prepare(&format!("{root}/2"), &format!("{root}/2/{key}")).is_ok() { return 6; }
    if prepare(&format!("{root}/8"), &format!("{root}/8/{key}")).is_ok() { return 7; }
    0
}
RT
bash "$work/build.sh" "$1" "$work/check"
root="$work/volume"
key=00000000000000000000000000000001
for generation in 2 3 4 5 00 10 11 other; do
    job="$root/$generation/$key"
    mkdir -p "$job"
    echo keep > "$job/source"
    if [[ $generation != 2 && $generation != 5 ]]; then touch "$job/.barkcloud-variants"; fi
done
echo keep > "$root/3/$key/private"
ln -s "$root/2/$key/source" "$root/4/$key/720p.webm"
ln -s "$root/10/$key/.barkcloud-variants" "$root/5/$key/.barkcloud-variants"
ln -s "$root/10" "$root/6"
mkdir "$root/7" "$root/8"
ln -s "$root/11/$key" "$root/7/$key"
env -i TEST_VOLUME="$root" "$work/check"
for generation in 2 3 4 5 6 7 00 10 11 other; do
    [[ $(cat "$root/$generation/$key/source") == keep ]]
done
[[ -L "$root/4/$key/720p.webm" && -L "$root/5/$key/.barkcloud-variants" ]]
[[ -d "$root/8" && ! -e "$root/8/$key" ]]
echo "Lease loss, restart, active work, unrelated files and symlinks passed"
if [[ -n ${BARKCLOUD_TEST_POSTGRES:-} ]]; then
    openssl genrsa 2048 2>/dev/null | openssl rsa -pubout -out "$work/test.pem" 2>/dev/null
    for limit in 1 2; do
        env -i TEST_VOLUME="$root" FilesDb="$BARKCLOUD_TEST_POSTGRES;Maximum Pool Size=$limit" \
            TEST_LIMIT="$limit" VideoVariants__Enabled=true VideoVariants__WorkDirectory="$root/startup" TRANSCODER_TOKEN=test \
            JWT_PUBLIC_KEY_FILE="$work/test.pem" SERVICE_CREDENTIAL=fixture \
            IdentityService__Host=http://127.0.0.1:1 UsersService__Host=http://127.0.0.1:1 \
            StorageProfiles__test__ServiceUrl=http://127.0.0.1:1 StorageProfiles__test__BucketName=fixture \
            StorageProfiles__test__Role=test StorageProfiles__test__AccessKey=test StorageProfiles__test__SecretKey=test \
            timeout 30 "$work/check"
    done
    echo "Pool capacity, temporary exhaustion, retry after restart and ordinary failure passed"
fi
