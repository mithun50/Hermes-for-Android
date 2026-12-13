//! Talk to a live gateway: `cargo run -p hfa-gateway --example probe -- ws://127.0.0.1:9119/api/ws?token=… [prompt]`
use std::sync::Arc;
use std::time::Duration;

use hfa_gateway::{Client, ConnState, ConnectOptions, Handler};
use serde_json::{Value, json};

struct Print;
impl Handler for Print {
    fn on_notification(&self, m: &str, p: &Value) {
        let t = p.get("type").and_then(Value::as_str).unwrap_or("");
        let payload = p.get("payload").map(|v| v.to_string()).unwrap_or_default();
        println!(
            "<- {m} {t} seq={} {}",
            p.get("seq").unwrap_or(&Value::Null),
            &payload[..payload.len().min(160)]
        );
    }
    fn on_request(&self, id: &Value, m: &str, _: &Value) {
        println!("<- server request {m} id={id}");
    }
    fn on_state(&self, s: &ConnState) {
        println!("** {s:?}");
    }
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let c = Client::connect(ConnectOptions::new(&args[0]), Arc::new(Print)).expect("connect");
    let t = Duration::from_secs(30);
    let show = |name: &str, r: Result<Value, hfa_gateway::GatewayError>| {
        let s = match &r {
            Ok(v) => v.to_string(),
            Err(e) => format!("ERR {e}"),
        };
        println!("-> {name}: {}", &s[..s.len().min(400)]);
        r
    };
    let _ = show(
        "client.hello",
        c.call(
            "client.hello",
            json!({"capabilities":{"client":{"name":"hermes-android","version":"probe"}}}),
            t,
        ),
    );
    let _ = show(
        "session.list",
        c.call("session.list", json!({"scope":"stored","limit":5}), t),
    );
    let snap = show(
        "session.create",
        c.call(
            "session.create",
            json!({"request_id": format!("probe-{}", std::process::id()), "source":"gui"}),
            t,
        ),
    );
    if let (Ok(snap), Some(prompt)) = (snap, args.get(1)) {
        let sid = snap["session_id"].as_str().unwrap().to_owned();
        let _ = show("prompt.submit", c.call("prompt.submit", json!({"session_id": sid, "text": prompt, "input_id": format!("in-{}", std::process::id())}), t));
        std::thread::sleep(Duration::from_secs(25));
    }
    c.close();
}
