//! JSON-RPC 2.0 over WebSocket, as spoken by the Hermes gateway (`/api/ws`).
//!
//! One [`Client`] is one connection. A dedicated I/O thread owns the socket;
//! callers use [`Client::call`] (blocking, with timeout), [`Client::notify`],
//! and [`Client::respond`] for server-to-client requests (approval, clarify…).
//! Notifications and server requests go to the [`Handler`].
//!
//! Reconnection and event replay are deliberately left to the caller: after
//! [`ConnState::Closed`], open a new client and ask the server for missed
//! events. This keeps the connection logic small and testable.

use std::collections::HashMap;
use std::io::ErrorKind;
use std::net::TcpStream;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use serde_json::{Value, json};
use tungstenite::client::IntoClientRequest;
use tungstenite::http::HeaderValue;
use tungstenite::protocol::CloseFrame;
use tungstenite::stream::MaybeTlsStream;
use tungstenite::{Message, WebSocket};

#[derive(Debug, Clone, thiserror::Error, PartialEq)]
pub enum GatewayError {
    #[error("connect failed: {0}")]
    Connect(String),
    #[error("connection closed")]
    Closed,
    #[error("timed out waiting for {0}")]
    Timeout(String),
    #[error("rpc error {code}: {message}")]
    Rpc {
        code: i64,
        message: String,
        data: Option<String>,
    },
    #[error("protocol error: {0}")]
    Protocol(String),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ConnState {
    Open,
    /// `code` is the WebSocket close code (e.g. 4001 auth), or 1006 for an abnormal drop.
    Closed {
        code: u16,
        reason: String,
    },
}

pub trait Handler: Send + Sync {
    /// A JSON-RPC notification (no id).
    fn on_notification(&self, method: &str, params: &Value);
    /// A server-to-client request. Answer with [`Client::respond`] / [`Client::respond_error`].
    fn on_request(&self, id: &Value, method: &str, params: &Value);
    fn on_state(&self, state: &ConnState);
}

#[derive(Debug, Clone)]
pub struct ConnectOptions {
    pub url: String,
    pub headers: Vec<(String, String)>,
    pub connect_timeout: Duration,
    /// Time allowed for the HTTP upgrade. The gateway imports its socket handler lazily,
    /// which takes several seconds on a phone under proot.
    pub handshake_timeout: Duration,
    /// WebSocket ping cadence; the connection is considered dead after 3 missed pongs.
    pub ping_interval: Duration,
}

impl ConnectOptions {
    pub fn new(url: impl Into<String>) -> Self {
        ConnectOptions {
            url: url.into(),
            headers: Vec::new(),
            connect_timeout: Duration::from_secs(10),
            handshake_timeout: Duration::from_secs(45),
            ping_interval: Duration::from_secs(20),
        }
    }
}

type Pending = Arc<Mutex<HashMap<u64, Sender<Result<Value, GatewayError>>>>>;

enum Outgoing {
    Frame(String),
    Close,
}

pub struct Client {
    tx: Sender<Outgoing>,
    pending: Pending,
    next_id: AtomicU64,
    closed: Arc<AtomicBool>,
    io: Mutex<Option<JoinHandle<()>>>,
}

fn set_read_timeout(ws: &WebSocket<MaybeTlsStream<TcpStream>>, d: Duration) -> std::io::Result<()> {
    match ws.get_ref() {
        MaybeTlsStream::Plain(s) => s.set_read_timeout(Some(d)),
        MaybeTlsStream::Rustls(s) => s.get_ref().set_read_timeout(Some(d)),
        _ => Ok(()),
    }
}

fn connect_socket(
    opts: &ConnectOptions,
) -> Result<WebSocket<MaybeTlsStream<TcpStream>>, GatewayError> {
    let mut req = opts
        .url
        .as_str()
        .into_client_request()
        .map_err(|e| GatewayError::Connect(e.to_string()))?;
    for (k, v) in &opts.headers {
        let name: tungstenite::http::HeaderName = k
            .parse()
            .map_err(|_| GatewayError::Connect(format!("bad header name {k}")))?;
        let value = HeaderValue::from_str(v)
            .map_err(|_| GatewayError::Connect(format!("bad header value for {k}")))?;
        req.headers_mut().insert(name, value);
    }
    let uri = req.uri().clone();
    let host = uri
        .host()
        .ok_or_else(|| GatewayError::Connect("url has no host".into()))?;
    let port = uri
        .port_u16()
        .unwrap_or(if uri.scheme_str() == Some("wss") {
            443
        } else {
            80
        });
    let addr = std::net::ToSocketAddrs::to_socket_addrs(&(host.trim_matches(['[', ']']), port))
        .map_err(|e| GatewayError::Connect(e.to_string()))?
        .next()
        .ok_or_else(|| GatewayError::Connect(format!("cannot resolve {host}")))?;
    let tcp = TcpStream::connect_timeout(&addr, opts.connect_timeout)
        .map_err(|e| GatewayError::Connect(e.to_string()))?;
    tcp.set_read_timeout(Some(opts.handshake_timeout)).ok();
    tcp.set_nodelay(true).ok();
    let (ws, _resp) = tungstenite::client_tls(req, tcp).map_err(|e| match e {
        tungstenite::HandshakeError::Failure(tungstenite::Error::Http(resp)) => {
            GatewayError::Connect(format!("HTTP {} during WebSocket upgrade", resp.status()))
        }
        e => GatewayError::Connect(e.to_string()),
    })?;
    Ok(ws)
}

impl Client {
    pub fn connect(
        opts: ConnectOptions,
        handler: Arc<dyn Handler>,
    ) -> Result<Arc<Client>, GatewayError> {
        let mut ws = connect_socket(&opts)?;
        set_read_timeout(&ws, Duration::from_millis(25))
            .map_err(|e| GatewayError::Connect(e.to_string()))?;
        let (tx, rx) = mpsc::channel::<Outgoing>();
        let pending: Pending = Arc::new(Mutex::new(HashMap::new()));
        let closed = Arc::new(AtomicBool::new(false));
        handler.on_state(&ConnState::Open);

        let p2 = pending.clone();
        let c2 = closed.clone();
        let ping_interval = opts.ping_interval;
        let io = std::thread::Builder::new()
            .name("hfa-gateway-io".into())
            .spawn(move || {
                let (code, reason) = io_loop(&mut ws, &rx, &p2, &*handler, ping_interval);
                c2.store(true, Ordering::SeqCst);
                // Fail everything still waiting.
                for (_, waiter) in p2.lock().unwrap().drain() {
                    let _ = waiter.send(Err(GatewayError::Closed));
                }
                handler.on_state(&ConnState::Closed { code, reason });
            })
            .map_err(|e| GatewayError::Connect(e.to_string()))?;

        Ok(Arc::new(Client {
            tx,
            pending,
            next_id: AtomicU64::new(1),
            closed,
            io: Mutex::new(Some(io)),
        }))
    }

    pub fn is_closed(&self) -> bool {
        self.closed.load(Ordering::SeqCst)
    }

    fn send(&self, frame: Value) -> Result<(), GatewayError> {
        if self.is_closed() {
            return Err(GatewayError::Closed);
        }
        self.tx
            .send(Outgoing::Frame(frame.to_string()))
            .map_err(|_| GatewayError::Closed)
    }

    /// Send a request and wait for its response.
    pub fn call(
        &self,
        method: &str,
        params: Value,
        timeout: Duration,
    ) -> Result<Value, GatewayError> {
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        let (wtx, wrx) = mpsc::channel();
        self.pending.lock().unwrap().insert(id, wtx);
        if let Err(e) =
            self.send(json!({"jsonrpc": "2.0", "id": id, "method": method, "params": params}))
        {
            self.pending.lock().unwrap().remove(&id);
            return Err(e);
        }
        match wrx.recv_timeout(timeout) {
            Ok(r) => r,
            Err(RecvTimeoutError::Timeout) => {
                self.pending.lock().unwrap().remove(&id);
                Err(GatewayError::Timeout(method.to_owned()))
            }
            Err(RecvTimeoutError::Disconnected) => Err(GatewayError::Closed),
        }
    }

    pub fn notify(&self, method: &str, params: Value) -> Result<(), GatewayError> {
        self.send(json!({"jsonrpc": "2.0", "method": method, "params": params}))
    }

    /// Answer a server-to-client request.
    pub fn respond(&self, id: Value, result: Value) -> Result<(), GatewayError> {
        self.send(json!({"jsonrpc": "2.0", "id": id, "result": result}))
    }

    pub fn respond_error(&self, id: Value, code: i64, message: &str) -> Result<(), GatewayError> {
        self.send(json!({"jsonrpc": "2.0", "id": id, "error": {"code": code, "message": message}}))
    }

    /// Close the socket and wait for the I/O thread.
    pub fn close(&self) {
        let _ = self.tx.send(Outgoing::Close);
        if let Some(h) = self.io.lock().unwrap().take() {
            let _ = h.join();
        }
    }
}

impl Drop for Client {
    fn drop(&mut self) {
        let _ = self.tx.send(Outgoing::Close);
    }
}

fn dispatch(text: &str, pending: &Pending, handler: &dyn Handler) {
    let v: Value = match serde_json::from_str(text) {
        Ok(v) => v,
        Err(_) => return,
    };
    // A batch is legal JSON-RPC; handle each element.
    if let Value::Array(items) = v {
        for item in items {
            dispatch_one(item, pending, handler);
        }
    } else {
        dispatch_one(v, pending, handler);
    }
}

fn dispatch_one(v: Value, pending: &Pending, handler: &dyn Handler) {
    let method = v.get("method").and_then(Value::as_str);
    let id = v.get("id").filter(|i| !i.is_null());
    match (method, id) {
        (Some(m), Some(id)) => handler.on_request(id, m, v.get("params").unwrap_or(&Value::Null)),
        (Some(m), None) => handler.on_notification(m, v.get("params").unwrap_or(&Value::Null)),
        (None, Some(id)) => {
            let Some(id) = id.as_u64() else { return };
            let Some(waiter) = pending.lock().unwrap().remove(&id) else {
                return;
            };
            let result = if let Some(err) = v.get("error") {
                Err(GatewayError::Rpc {
                    code: err.get("code").and_then(Value::as_i64).unwrap_or(0),
                    message: err
                        .get("message")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_owned(),
                    data: err.get("data").map(Value::to_string),
                })
            } else {
                Ok(v.get("result").cloned().unwrap_or(Value::Null))
            };
            let _ = waiter.send(result);
        }
        (None, None) => {}
    }
}

fn io_loop(
    ws: &mut WebSocket<MaybeTlsStream<TcpStream>>,
    rx: &Receiver<Outgoing>,
    pending: &Pending,
    handler: &dyn Handler,
    ping_interval: Duration,
) -> (u16, String) {
    let mut last_ping = Instant::now();
    let mut last_seen = Instant::now();
    loop {
        // Outgoing first so calls aren't starved by a chatty server.
        loop {
            match rx.try_recv() {
                Ok(Outgoing::Frame(f)) => {
                    if let Err(e) = ws.send(Message::text(f)) {
                        return (1006, e.to_string());
                    }
                }
                Ok(Outgoing::Close) | Err(mpsc::TryRecvError::Disconnected) => {
                    let _ = ws.close(Some(CloseFrame {
                        code: 1000.into(),
                        reason: "client closing".into(),
                    }));
                    let _ = ws.flush();
                    return (1000, "client closed".into());
                }
                Err(mpsc::TryRecvError::Empty) => break,
            }
        }
        if last_ping.elapsed() >= ping_interval {
            last_ping = Instant::now();
            if last_seen.elapsed() > ping_interval * 3 {
                return (1006, "no traffic from server (ping timeout)".into());
            }
            if ws.send(Message::Ping(Vec::new().into())).is_err() {
                return (1006, "ping failed".into());
            }
        }
        match ws.read() {
            Ok(msg) => {
                last_seen = Instant::now();
                match msg {
                    Message::Text(t) => dispatch(t.as_str(), pending, handler),
                    Message::Binary(b) => {
                        if let Ok(t) = std::str::from_utf8(&b) {
                            dispatch(t, pending, handler);
                        }
                    }
                    Message::Close(frame) => {
                        let (code, reason) = frame
                            .map(|f| (u16::from(f.code), f.reason.to_string()))
                            .unwrap_or((1005, String::new()));
                        let _ = ws.flush();
                        return (code, reason);
                    }
                    _ => {}
                }
            }
            Err(tungstenite::Error::Io(e))
                if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) =>
            {
                let _ = ws.flush();
            }
            Err(tungstenite::Error::ConnectionClosed) | Err(tungstenite::Error::AlreadyClosed) => {
                return (1000, "closed".into());
            }
            Err(e) => return (1006, e.to_string()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    #[derive(Default)]
    struct Rec {
        notes: Mutex<Vec<(String, Value)>>,
        reqs: Mutex<Vec<(Value, String)>>,
        states: Mutex<Vec<ConnState>>,
    }
    impl Handler for Rec {
        fn on_notification(&self, m: &str, p: &Value) {
            self.notes.lock().unwrap().push((m.into(), p.clone()));
        }
        fn on_request(&self, id: &Value, m: &str, _: &Value) {
            self.reqs.lock().unwrap().push((id.clone(), m.into()));
        }
        fn on_state(&self, s: &ConnState) {
            self.states.lock().unwrap().push(s.clone());
        }
    }

    fn wait(cond: impl Fn() -> bool) {
        let end = Instant::now() + Duration::from_secs(5);
        while !cond() {
            assert!(Instant::now() < end, "timed out");
            std::thread::sleep(Duration::from_millis(10));
        }
    }

    /// A tiny scripted server: echoes `echo` calls, errors on `boom`, ignores `slow`,
    /// pushes a notification + a server request on `poke`, closes with 4001 on `kick`,
    /// and records client responses.
    type Shared<T> = Arc<Mutex<T>>;

    fn server() -> (String, Shared<Vec<Value>>, Shared<Option<String>>) {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = l.local_addr().unwrap();
        let seen = Arc::new(Mutex::new(Vec::new()));
        let auth = Arc::new(Mutex::new(None));
        let (s2, a2) = (seen.clone(), auth.clone());
        std::thread::spawn(move || {
            for stream in l.incoming() {
                let stream = stream.unwrap();
                let a3 = a2.clone();
                let cb = move |req: &tungstenite::handshake::server::Request, resp| {
                    *a3.lock().unwrap() = req
                        .headers()
                        .get("authorization")
                        .map(|v| v.to_str().unwrap().to_owned());
                    Ok(resp)
                };
                let mut ws = tungstenite::accept_hdr(stream, cb).unwrap();
                let s3 = s2.clone();
                std::thread::spawn(move || {
                    while let Ok(Message::Text(t)) = ws.read() {
                        let v: Value = serde_json::from_str(t.as_str()).unwrap();
                        let id = v.get("id").cloned();
                        match v.get("method").and_then(Value::as_str) {
                            Some("echo") => ws
                                .send(Message::text(json!({"jsonrpc":"2.0","id":id,"result":v["params"]}).to_string()))
                                .unwrap(),
                            Some("boom") => ws
                                .send(Message::text(
                                    json!({"jsonrpc":"2.0","id":id,"error":{"code":-32001,"message":"nope"}})
                                        .to_string(),
                                ))
                                .unwrap(),
                            Some("poke") => {
                                ws.send(Message::text(
                                    json!({"jsonrpc":"2.0","method":"event","params":{"type":"message.delta","text":"hi"}})
                                        .to_string(),
                                ))
                                .unwrap();
                                ws.send(Message::text(
                                    json!({"jsonrpc":"2.0","id":"srv-1","method":"approval","params":{"command":"rm -rf /"}})
                                        .to_string(),
                                ))
                                .unwrap();
                                ws.send(Message::text(json!({"jsonrpc":"2.0","id":id,"result":true}).to_string()))
                                    .unwrap();
                            }
                            Some("kick") => {
                                ws.close(Some(CloseFrame { code: 4001.into(), reason: "unauthorized".into() }))
                                    .unwrap();
                                let _ = ws.flush();
                            }
                            Some(_) => {} // "slow": never answer
                            None => s3.lock().unwrap().push(v),
                        }
                    }
                });
            }
        });
        (format!("ws://{addr}/api/ws"), seen, auth)
    }

    fn connect(url: &str, rec: Arc<Rec>) -> Arc<Client> {
        let mut o = ConnectOptions::new(url);
        o.headers
            .push(("Authorization".into(), "Bearer t0k".into()));
        Client::connect(o, rec).unwrap()
    }

    #[test]
    fn call_result_error_and_timeout() {
        let (url, _, auth) = server();
        let rec = Arc::new(Rec::default());
        let c = connect(&url, rec.clone());
        assert_eq!(auth.lock().unwrap().as_deref(), Some("Bearer t0k"));
        assert_eq!(
            c.call("echo", json!({"a": 1}), Duration::from_secs(2))
                .unwrap(),
            json!({"a": 1})
        );
        assert!(matches!(
            c.call("boom", json!({}), Duration::from_secs(2)),
            Err(GatewayError::Rpc { code: -32001, .. })
        ));
        assert_eq!(
            c.call("slow", json!({}), Duration::from_millis(200)),
            Err(GatewayError::Timeout("slow".into()))
        );
        c.close();
        assert!(matches!(
            rec.states.lock().unwrap().last(),
            Some(ConnState::Closed { code: 1000, .. })
        ));
    }

    #[test]
    fn notifications_server_requests_and_responses() {
        let (url, seen, _) = server();
        let rec = Arc::new(Rec::default());
        let c = connect(&url, rec.clone());
        c.call("poke", json!({}), Duration::from_secs(2)).unwrap();
        wait(|| rec.reqs.lock().unwrap().len() == 1);
        assert_eq!(rec.notes.lock().unwrap()[0].0, "event");
        assert_eq!(rec.notes.lock().unwrap()[0].1["type"], "message.delta");
        let (id, m) = rec.reqs.lock().unwrap()[0].clone();
        assert_eq!(m, "approval");
        c.respond(id, json!({"choice": "deny"})).unwrap();
        wait(|| !seen.lock().unwrap().is_empty());
        assert_eq!(seen.lock().unwrap()[0]["id"], "srv-1");
        assert_eq!(seen.lock().unwrap()[0]["result"]["choice"], "deny");
        c.close();
    }

    #[test]
    fn server_close_code_is_reported_and_pending_calls_fail() {
        let (url, _, _) = server();
        let rec = Arc::new(Rec::default());
        let c = connect(&url, rec.clone());
        let c2 = c.clone();
        let waiter = std::thread::spawn(move || c2.call("slow", json!({}), Duration::from_secs(5)));
        std::thread::sleep(Duration::from_millis(100));
        let _ = c.notify("kick", json!({}));
        let _ = c.call("kick", json!({}), Duration::from_millis(500));
        assert_eq!(waiter.join().unwrap(), Err(GatewayError::Closed));
        wait(|| {
            matches!(
                rec.states.lock().unwrap().last(),
                Some(ConnState::Closed { .. })
            )
        });
        assert_eq!(
            rec.states.lock().unwrap().last().unwrap(),
            &ConnState::Closed {
                code: 4001,
                reason: "unauthorized".into()
            }
        );
        assert!(c.is_closed());
        assert_eq!(
            c.call("echo", json!({}), Duration::from_secs(1)),
            Err(GatewayError::Closed)
        );
    }

    #[test]
    fn connect_refused_is_an_error() {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = l.local_addr().unwrap();
        drop(l);
        let r = Client::connect(
            ConnectOptions::new(format!("ws://{addr}/api/ws")),
            Arc::new(Rec::default()),
        );
        assert!(matches!(r, Err(GatewayError::Connect(_))));
    }
}
