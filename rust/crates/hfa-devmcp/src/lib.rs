//! Phone tools for Hermes: a tiny MCP server (streamable-HTTP transport, JSON responses).
//!
//! Hermes runs inside proot on the same device and shares the loopback interface, so it
//! reaches this server at `http://127.0.0.1:<port>/mcp` with a bearer token. Tool
//! definitions and their implementations live on the Android side ([`ToolHandler`]); this
//! crate only speaks the protocol, checks auth, and keeps handlers off the network threads.
//!
//! Supported: `initialize`, `notifications/*`, `ping`, `tools/list`, `tools/call`.
//! GET (server-initiated SSE) and DELETE answer 405, which the spec allows.

use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::thread::JoinHandle;
use std::time::Duration;

use serde_json::{Value, json};
use tiny_http::{Header, Method, Request, Response, Server};

pub const DEFAULT_PROTOCOL: &str = "2025-06-18";

#[derive(Debug, Clone)]
pub struct ToolDef {
    pub name: String,
    pub description: String,
    /// JSON Schema for the arguments, as JSON text.
    pub input_schema: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct ToolOutput {
    pub text: String,
    pub is_error: bool,
    /// Optional base64 PNG/JPEG to return as an image content block.
    pub image_base64: Option<String>,
    pub image_mime: Option<String>,
}

pub trait ToolHandler: Send + Sync {
    /// Called on a worker thread; may block (e.g. waiting for a location fix).
    fn call(&self, name: &str, arguments_json: &str) -> ToolOutput;
}

#[derive(Debug, thiserror::Error)]
pub enum DevMcpError {
    #[error("bind failed: {0}")]
    Bind(String),
}

pub struct DevMcpServer {
    server: Arc<Server>,
    stop: Arc<AtomicBool>,
    threads: Vec<JoinHandle<()>>,
    port: u16,
}

impl DevMcpServer {
    /// Bind `127.0.0.1:port` (0 = any free port) and serve with `workers` threads.
    pub fn start(
        port: u16,
        token: String,
        tools: Vec<ToolDef>,
        handler: Arc<dyn ToolHandler>,
        workers: usize,
    ) -> Result<DevMcpServer, DevMcpError> {
        let server = Arc::new(
            Server::http(("127.0.0.1", port)).map_err(|e| DevMcpError::Bind(e.to_string()))?,
        );
        let port = server
            .server_addr()
            .to_ip()
            .map(|a| a.port())
            .unwrap_or(port);
        let stop = Arc::new(AtomicBool::new(false));
        let ctx = Arc::new(Ctx {
            token,
            tools,
            handler,
        });
        let threads = (0..workers.max(1))
            .map(|i| {
                let (s, st, c) = (server.clone(), stop.clone(), ctx.clone());
                std::thread::Builder::new()
                    .name(format!("devmcp-{i}"))
                    .spawn(move || {
                        while !st.load(Ordering::Relaxed) {
                            match s.recv_timeout(Duration::from_millis(250)) {
                                Ok(Some(req)) => handle(&c, req),
                                Ok(None) => {}
                                Err(_) => break,
                            }
                        }
                    })
                    .expect("spawn devmcp worker")
            })
            .collect();
        Ok(DevMcpServer {
            server,
            stop,
            threads,
            port,
        })
    }

    pub fn port(&self) -> u16 {
        self.port
    }

    pub fn stop(mut self) {
        self.shutdown();
    }

    fn shutdown(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        self.server.unblock();
        for t in self.threads.drain(..) {
            let _ = t.join();
        }
    }
}

impl Drop for DevMcpServer {
    fn drop(&mut self) {
        self.shutdown();
    }
}

struct Ctx {
    token: String,
    tools: Vec<ToolDef>,
    handler: Arc<dyn ToolHandler>,
}

fn header(k: &str, v: &str) -> Header {
    Header::from_bytes(k.as_bytes(), v.as_bytes()).expect("static header")
}

fn json_response(status: u16, body: &Value) -> Response<std::io::Cursor<Vec<u8>>> {
    Response::from_data(body.to_string().into_bytes())
        .with_status_code(status)
        .with_header(header("Content-Type", "application/json"))
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

fn authorized(ctx: &Ctx, req: &Request) -> bool {
    let want = format!("Bearer {}", ctx.token);
    req.headers()
        .iter()
        .find(|h| h.field.equiv("Authorization"))
        .is_some_and(|h| constant_time_eq(h.value.as_str().as_bytes(), want.as_bytes()))
}

fn handle(ctx: &Ctx, mut req: Request) {
    if !req.url().starts_with("/mcp") {
        let _ = req.respond(Response::empty(404));
        return;
    }
    if !authorized(ctx, &req) {
        let _ = req.respond(json_response(401, &json!({"error": "unauthorized"})));
        return;
    }
    if *req.method() != Method::Post {
        let _ = req.respond(Response::empty(405).with_header(header("Allow", "POST")));
        return;
    }
    let mut body = String::new();
    if req.as_reader().take_limited(4 << 20, &mut body).is_err() {
        let _ = req.respond(json_response(
            400,
            &rpc_error(Value::Null, -32700, "unreadable body"),
        ));
        return;
    }
    let msg: Value = match serde_json::from_str(&body) {
        Ok(v) => v,
        Err(_) => {
            let _ = req.respond(json_response(
                400,
                &rpc_error(Value::Null, -32700, "parse error"),
            ));
            return;
        }
    };
    let reply = match &msg {
        Value::Array(batch) => {
            let out: Vec<Value> = batch.iter().filter_map(|m| dispatch(ctx, m)).collect();
            if out.is_empty() {
                None
            } else {
                Some(Value::Array(out))
            }
        }
        m => dispatch(ctx, m),
    };
    let _ = match reply {
        Some(v) => req.respond(json_response(200, &v)),
        // Notifications and responses: accepted, nothing to say.
        None => req.respond(Response::empty(202)),
    };
}

trait TakeLimited {
    fn take_limited(&mut self, limit: u64, out: &mut String) -> std::io::Result<()>;
}

impl<R: std::io::Read + ?Sized> TakeLimited for R {
    fn take_limited(&mut self, limit: u64, out: &mut String) -> std::io::Result<()> {
        use std::io::Read;
        self.take(limit).read_to_string(out).map(|_| ())
    }
}

fn rpc_error(id: Value, code: i64, message: &str) -> Value {
    json!({"jsonrpc": "2.0", "id": id, "error": {"code": code, "message": message}})
}

fn dispatch(ctx: &Ctx, m: &Value) -> Option<Value> {
    let id = m.get("id").cloned();
    let method = m.get("method").and_then(Value::as_str)?;
    let id = id?; // notifications get no reply
    let params = m.get("params").cloned().unwrap_or(Value::Null);
    let result = match method {
        "initialize" => {
            let proto = params
                .get("protocolVersion")
                .and_then(Value::as_str)
                .unwrap_or(DEFAULT_PROTOCOL);
            json!({
                "protocolVersion": proto,
                "capabilities": {"tools": {"listChanged": false}},
                "serverInfo": {"name": "hermes-android-phone", "version": env!("CARGO_PKG_VERSION")},
                "instructions": "Tools that act on the user's Android phone. Prefer asking before actions with side effects (notifications, opening apps)."
            })
        }
        "ping" => json!({}),
        "tools/list" => json!({
            "tools": ctx.tools.iter().map(|t| json!({
                "name": t.name,
                "description": t.description,
                "inputSchema": serde_json::from_str::<Value>(&t.input_schema).unwrap_or(json!({"type": "object"})),
            })).collect::<Vec<_>>()
        }),
        "tools/call" => {
            let Some(name) = params.get("name").and_then(Value::as_str) else {
                return Some(rpc_error(id, -32602, "missing tool name"));
            };
            if !ctx.tools.iter().any(|t| t.name == name) {
                return Some(rpc_error(id, -32602, &format!("unknown tool: {name}")));
            }
            let args = params.get("arguments").cloned().unwrap_or(json!({}));
            let out = ctx.handler.call(name, &args.to_string());
            let mut content = vec![json!({"type": "text", "text": out.text})];
            if let Some(img) = out.image_base64 {
                content.push(json!({"type": "image", "data": img, "mimeType": out.image_mime.unwrap_or_else(|| "image/jpeg".into())}));
            }
            json!({"content": content, "isError": out.is_error})
        }
        other => return Some(rpc_error(id, -32601, &format!("method not found: {other}"))),
    };
    Some(json!({"jsonrpc": "2.0", "id": id, "result": result}))
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Echo;
    impl ToolHandler for Echo {
        fn call(&self, name: &str, args: &str) -> ToolOutput {
            ToolOutput {
                text: format!("{name}:{args}"),
                is_error: name == "fail",
                image_base64: None,
                image_mime: None,
            }
        }
    }

    fn start() -> DevMcpServer {
        let tools = vec![
            ToolDef {
                name: "battery".into(),
                description: "Battery level".into(),
                input_schema: r#"{"type":"object","properties":{}}"#.into(),
            },
            ToolDef {
                name: "fail".into(),
                description: "Always fails".into(),
                input_schema: "{}".into(),
            },
        ];
        DevMcpServer::start(0, "s3cret".into(), tools, Arc::new(Echo), 2).unwrap()
    }

    fn post(port: u16, token: &str, body: &str) -> (u16, String) {
        let agent: ureq::Agent = ureq::Agent::config_builder()
            .http_status_as_error(false)
            .build()
            .into();
        let mut r = agent
            .post(&format!("http://127.0.0.1:{port}/mcp"))
            .header("Authorization", &format!("Bearer {token}"))
            .header("Content-Type", "application/json")
            .send(body)
            .unwrap();
        let status = r.status().as_u16();
        (status, r.body_mut().read_to_string().unwrap_or_default())
    }

    #[test]
    fn handshake_list_and_call() {
        let s = start();
        let (st, body) = post(
            s.port(),
            "s3cret",
            r#"{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}"#,
        );
        assert_eq!(st, 200);
        let v: Value = serde_json::from_str(&body).unwrap();
        assert_eq!(v["result"]["protocolVersion"], "2025-03-26");
        assert_eq!(
            post(
                s.port(),
                "s3cret",
                r#"{"jsonrpc":"2.0","method":"notifications/initialized"}"#
            )
            .0,
            202
        );

        let (_, body) = post(
            s.port(),
            "s3cret",
            r#"{"jsonrpc":"2.0","id":2,"method":"tools/list"}"#,
        );
        let v: Value = serde_json::from_str(&body).unwrap();
        assert_eq!(v["result"]["tools"][0]["name"], "battery");
        assert_eq!(v["result"]["tools"][1]["inputSchema"], json!({}));

        let (_, body) = post(
            s.port(),
            "s3cret",
            r#"{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"battery","arguments":{"x":1}}}"#,
        );
        let v: Value = serde_json::from_str(&body).unwrap();
        assert_eq!(v["result"]["content"][0]["text"], r#"battery:{"x":1}"#);
        assert_eq!(v["result"]["isError"], false);

        let (_, body) = post(
            s.port(),
            "s3cret",
            r#"{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"fail"}}"#,
        );
        assert_eq!(
            serde_json::from_str::<Value>(&body).unwrap()["result"]["isError"],
            true
        );

        let (_, body) = post(
            s.port(),
            "s3cret",
            r#"{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"nope"}}"#,
        );
        assert_eq!(
            serde_json::from_str::<Value>(&body).unwrap()["error"]["code"],
            -32602
        );
        s.stop();
    }

    #[test]
    fn rejects_bad_token_and_get() {
        let s = start();
        assert_eq!(
            post(
                s.port(),
                "wrong",
                r#"{"jsonrpc":"2.0","id":1,"method":"ping"}"#
            )
            .0,
            401
        );
        let agent: ureq::Agent = ureq::Agent::config_builder()
            .http_status_as_error(false)
            .build()
            .into();
        let r = agent
            .get(&format!("http://127.0.0.1:{}/mcp", s.port()))
            .header("Authorization", "Bearer s3cret")
            .call()
            .unwrap();
        assert_eq!(r.status().as_u16(), 405);
        s.stop();
    }
}
