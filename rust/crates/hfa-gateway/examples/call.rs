//! `cargo run -p hfa-gateway --example call -- <ws-url> <method> [params-json]`: one RPC, pretty result.
use std::sync::Arc;
use std::time::Duration;

use hfa_gateway::{Client, ConnState, ConnectOptions, Handler};
use serde_json::Value;

struct Quiet;
impl Handler for Quiet {
    fn on_notification(&self, _: &str, _: &Value) {}
    fn on_request(&self, _: &Value, _: &str, _: &Value) {}
    fn on_state(&self, _: &ConnState) {}
}

fn main() {
    let a: Vec<String> = std::env::args().skip(1).collect();
    let c = Client::connect(ConnectOptions::new(&a[0]), Arc::new(Quiet)).expect("connect");
    let params: Value =
        serde_json::from_str(a.get(2).map(String::as_str).unwrap_or("{}")).expect("params json");
    match c.call(&a[1], params, Duration::from_secs(60)) {
        Ok(v) => println!("{}", serde_json::to_string_pretty(&v).unwrap()),
        Err(e) => println!("ERROR {e}"),
    }
    c.close();
}
