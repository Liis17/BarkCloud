#!/usr/bin/env bash
# Run on Linux with the path to the Rattle SDK.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -r src build.sh "$work/"
sed -i '/^fn main()/,$d' "$work/src/main.rt"
cat tests/rpc_transport.rt >> "$work/src/main.rt"
# Exercise the queue before starting workers, with no database or service configuration.
cat >> "$work/src/service.rt" <<'RT'
impl Queue {
    #[unconfined]
    pub fn enqueue(&self, client: &Arc<Client>, stream: u32) {
        self.jobs.lock().push_back(Job {
            client: client.clone(), stream, request: Request::new(), body: Vec::new(), is_too_long: false,
        });
    }
}
RT
sed -i 's/^    fn next(&self) -> Job/    pub fn next(\&self) -> Job/' "$work/src/service.rt"
cat >> "$work/src/http2.rt" <<'RT'
#[unconfined]
pub fn check_queue(address: &str) -> bool {
    let queue = service::Queue::new();
    for closed in [true, false] {
        let Ok(socket) = TcpStream::connect(address) else { return false };
        let client = Arc::new(Client { socket, sending: Mutex::new(Sending {
            window: DEFAULT_WINDOW, initial_window: DEFAULT_WINDOW, frame_size: FRAME_SIZE,
            streams: BTreeMap::new(), is_closed: false,
        }) });
        if !client.open(1) || !client.is_open(1) { return false }
        queue.enqueue(&client, 1);
        if closed {
            client.close();
        } else {
            client.reset(1, REFUSED_STREAM);
            if !client.open(3) { return false }
            queue.enqueue(&client, 3);
        }
        if client.is_open(1) { return false }
    }
    queue.next().stream == 3
}
RT
bash "$work/build.sh" "$1" "$work/test"
timeout 15 "$work/test"
echo 'gRPC transport passed'
