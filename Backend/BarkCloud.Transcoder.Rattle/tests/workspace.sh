#!/usr/bin/env bash
# Exercise Files' shared work volume without connecting to a database or object store.
set -euo pipefail
cd "$(dirname "$0")/../../BarkCloud.Files.Rattle"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -r src build.sh "$work/"
sed -i '/^fn main()/,$d' "$work/src/main.rt"
cat >> "$work/src/main.rt" <<'RT'
fn main() -> u8 {
    let Some(root) = variable("TEST_VOLUME") else { return 1 };
    variants::check(&root)
}
RT
cat >> "$work/src/variants.rt" <<'RT'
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
TEST_VOLUME="$root" "$work/check"
for generation in 2 3 4 5 6 7 00 10 11 other; do
    [[ $(cat "$root/$generation/$key/source") == keep ]]
done
[[ -L "$root/4/$key/720p.webm" && -L "$root/5/$key/.barkcloud-variants" ]]
[[ -d "$root/8" && ! -e "$root/8/$key" ]]
echo "Lease loss, restart, active work, unrelated files and symlinks passed"
