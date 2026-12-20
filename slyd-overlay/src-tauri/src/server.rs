use std::sync::Arc;

use axum::body::Body;
use axum::extract::{Path as AxumPath, Query, State};
use axum::http::{HeaderMap, StatusCode, header};
use axum::response::{Html, IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use futures_util::StreamExt;
use serde::Deserialize;
use tauri::Emitter;
use tokio::io::{AsyncWriteExt, BufWriter};
use tokio_util::io::ReaderStream;

use crate::control_ws;
use crate::state::{
    DEFAULT_HTTP_PORT, DiscoveredPeer, IncomingTransferPayload, SharedState, StagedLookup,
    now_epoch_secs,
};
use crate::toast;

const STREAM_BUF_BYTES: usize = 1024 * 1024; // 1 MB

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairRequest {
    device_id: String,
    device_name: String,
    pin: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SendTextRequest {
    text: String,
    kind: Option<String>,
}

#[derive(Deserialize)]
struct PendingQuery {
    device_id: Option<String>,
}

#[derive(Deserialize)]
struct UploadQuery {
    filename: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct AckRequest {
    ids: Vec<String>,
}

pub fn start_axum_server(state: Arc<SharedState>) {
    std::thread::spawn(move || {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .build()
            .expect("failed to build Tokio runtime");

        rt.block_on(async move {
            let app = Router::new()
                .route("/health", get(health_handler))
                .route("/ping", get(health_handler))
                .route("/pair", post(pair_handler))
                .route("/upload", post(upload_handler))
                .route("/download/{id}", get(download_handler))
                .route("/pending-file/{id}", get(download_handler))
                .route("/send-text", post(send_text_handler))
                .route("/pending", get(pending_handler))
                .route("/pending/ack", post(pending_ack_handler))
                .route("/beam", get(beam_page_handler))
                .route("/ws", get(control_ws::ws_handler))
                .with_state(Arc::clone(&state));

            let listener = match tokio::net::TcpListener::bind(("0.0.0.0", DEFAULT_HTTP_PORT)).await
            {
                Ok(l) => l,
                Err(_) => tokio::net::TcpListener::bind(("0.0.0.0", 0))
                    .await
                    .expect("failed to bind Axum server"),
            };

            if let Ok(addr) = listener.local_addr() {
                eprintln!("[SLYD_NET] HTTP/WS server listening on {}", addr);
                if let Ok(mut guard) = state.http_port.lock() {
                    *guard = addr.port();
                }
            }

            let _ = axum::serve(listener, app).await;
        });
    });
}

fn extract_token(headers: &HeaderMap) -> Option<String> {
    if let Some(auth) = headers.get("authorization").and_then(|v| v.to_str().ok()) {
        if let Some(rest) = auth
            .strip_prefix("Bearer ")
            .or_else(|| auth.strip_prefix("bearer "))
        {
            return Some(rest.trim().to_string());
        }
    }
    headers
        .get("x-slyd-token")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.trim().to_string())
}

async fn health_handler(State(state): State<Arc<SharedState>>) -> impl IntoResponse {
    let (id, name, paired_count) = state
        .pairing
        .lock()
        .map(|p| {
            (
                p.device_id.clone(),
                p.device_name.clone(),
                p.paired_devices.len(),
            )
        })
        .unwrap_or_default();
    let port = state
        .http_port
        .lock()
        .map(|p| *p)
        .unwrap_or(DEFAULT_HTTP_PORT);

    Json(serde_json::json!({
        "ok": true,
        "app": "slyd",
        "id": id,
        "device_id": id,
        "name": name,
        "device_name": name,
        "port": port,
        "pairedCount": paired_count
    }))
}

async fn pair_handler(
    State(state): State<Arc<SharedState>>,
    Json(req): Json<PairRequest>,
) -> impl IntoResponse {
    match state.pair_device(
        req.device_id.clone(),
        req.device_name.clone(),
        &req.pin,
        None,
    ) {
        Ok(device) => {
            if let Ok(mut peers) = state.peers.lock() {
                peers.insert(
                    req.device_id.clone(),
                    DiscoveredPeer {
                        id: req.device_id,
                        name: req.device_name,
                        transport: "wlan".to_string(),
                        ip: None,
                        port: None,
                        bt_address: None,
                        paired: true,
                        last_seen: now_epoch_secs(),
                    },
                );
            }
            let _ = state.app_handle.emit("peers-updated", ());
            let (id, name) = state
                .pairing
                .lock()
                .map(|p| (p.device_id.clone(), p.device_name.clone()))
                .unwrap_or_default();
            (
                StatusCode::OK,
                Json(serde_json::json!({
                    "ok": true,
                    "token": device.token,
                    "deviceId": id,
                    "deviceName": name
                })),
            )
        }
        Err(err) => (
            StatusCode::FORBIDDEN,
            Json(serde_json::json!({ "ok": false, "error": err })),
        ),
    }
}

async fn send_text_handler(
    State(state): State<Arc<SharedState>>,
    headers: HeaderMap,
    Json(req): Json<SendTextRequest>,
) -> impl IntoResponse {
    let Some(token) = extract_token(&headers) else {
        return (
            StatusCode::UNAUTHORIZED,
            Json(serde_json::json!({"ok": false, "error": "Missing token"})),
        );
    };
    let Some(peer) = state.verify_token(&token) else {
        return (
            StatusCode::FORBIDDEN,
            Json(serde_json::json!({"ok": false, "error": "Invalid token"})),
        );
    };

    let kind = if req.text.starts_with("http://") || req.text.starts_with("https://") {
        "url".to_string()
    } else {
        req.kind.unwrap_or_else(|| "text".to_string())
    };

    let _ = state.app_handle.emit(
        "incoming-transfer",
        IncomingTransferPayload {
            kind,
            label: req.text.clone(),
            value: req.text.clone(),
            size: None,
            from_name: peer.name.clone(),
            transport: "wlan".to_string(),
        },
    );
    if state.should_toast() {
        toast::show_windows_toast(&format!("Slyd · From {}", peer.name), &req.text);
    }

    (StatusCode::OK, Json(serde_json::json!({ "ok": true })))
}

async fn upload_handler(
    State(state): State<Arc<SharedState>>,
    headers: HeaderMap,
    Query(query): Query<UploadQuery>,
    body: Body,
) -> impl IntoResponse {
    // Allow paired device token OR local /beam browser drop without token if X-Slyd-Beam is set
    let beam_mode = headers.get("x-slyd-beam").and_then(|v| v.to_str().ok()) == Some("1");
    let from_name = if beam_mode {
        "Web Beam".to_string()
    } else {
        let Some(token) = extract_token(&headers) else {
            return (
                StatusCode::UNAUTHORIZED,
                Json(serde_json::json!({"ok": false, "error": "Missing token"})),
            );
        };
        let Some(peer) = state.verify_token(&token) else {
            return (
                StatusCode::FORBIDDEN,
                Json(serde_json::json!({"ok": false, "error": "Invalid token"})),
            );
        };
        peer.name
    };

    let raw_name = headers
        .get("x-filename")
        .and_then(|v| v.to_str().ok())
        .map(String::from)
        .or(query.filename)
        .unwrap_or_else(|| "slyd-upload.bin".to_string());

    let dest_path = state.unique_download_path(&raw_name);
    let clean_name = dest_path
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or(raw_name);

    let file = match tokio::fs::File::create(&dest_path).await {
        Ok(f) => f,
        Err(e) => {
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(serde_json::json!({"ok": false, "error": format!("Create failed: {e}")})),
            );
        }
    };

    let mut writer = BufWriter::with_capacity(STREAM_BUF_BYTES, file);
    let mut stream = body.into_data_stream();
    let mut written: u64 = 0;

    while let Some(chunk_res) = stream.next().await {
        match chunk_res {
            Ok(bytes) => {
                if let Err(e) = writer.write_all(&bytes).await {
                    return (
                        StatusCode::INTERNAL_SERVER_ERROR,
                        Json(
                            serde_json::json!({"ok": false, "error": format!("Write failed: {e}")}),
                        ),
                    );
                }
                written += bytes.len() as u64;
            }
            Err(e) => {
                return (
                    StatusCode::BAD_REQUEST,
                    Json(serde_json::json!({"ok": false, "error": format!("Stream failed: {e}")})),
                );
            }
        }
    }

    if let Err(e) = writer.flush().await {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(serde_json::json!({"ok": false, "error": format!("Flush failed: {e}")})),
        );
    }

    let _ = state.app_handle.emit(
        "incoming-transfer",
        IncomingTransferPayload {
            kind: "file".to_string(),
            label: clean_name.clone(),
            value: dest_path.to_string_lossy().into_owned(),
            size: Some(written),
            from_name: from_name.clone(),
            transport: "wlan".to_string(),
        },
    );
    if state.should_toast() {
        toast::show_windows_toast(&format!("Slyd · File from {from_name}"), &clean_name);
    }

    (
        StatusCode::OK,
        Json(serde_json::json!({
            "ok": true,
            "path": dest_path.to_string_lossy(),
            "size": written
        })),
    )
}

async fn download_handler(
    State(state): State<Arc<SharedState>>,
    headers: HeaderMap,
    AxumPath(id): AxumPath<String>,
) -> Response {
    eprintln!("[SLYD_NET] Incoming GET /download/{}", id);
    let Some(token) = extract_token(&headers) else {
        eprintln!("[SLYD_NET] GET /download/{} -> 401 Missing token", id);
        return (StatusCode::UNAUTHORIZED, "Missing token").into_response();
    };
    if state.verify_token(&token).is_none() {
        eprintln!("[SLYD_NET] GET /download/{} -> 403 Invalid token", id);
        return (StatusCode::FORBIDDEN, "Invalid token").into_response();
    }

    let (file_path, file_name) = match state.transfer_registry.get_active(&id) {
        Ok(staged) => (staged.path, staged.name),
        Err(StagedLookup::Expired) => {
            eprintln!("[SLYD_NET] GET /download/{} -> 410 Expired", id);
            return (StatusCode::GONE, "Transfer expired").into_response();
        }
        Err(StagedLookup::NotFound) => {
            let item = state
                .outbox
                .lock()
                .ok()
                .and_then(|list| list.iter().find(|i| i.id == id).cloned());
            let Some(outbox_item) = item else {
                eprintln!("[SLYD_NET] GET /download/{} -> 404 Not found", id);
                return (StatusCode::NOT_FOUND, "Item not found").into_response();
            };
            let Some(p) = outbox_item.file_path else {
                eprintln!("[SLYD_NET] GET /download/{} -> 404 No file path", id);
                return (StatusCode::NOT_FOUND, "No file path").into_response();
            };
            let name = outbox_item
                .filename
                .unwrap_or_else(|| SharedState::sanitize_filename(&p));
            (std::path::PathBuf::from(p), name)
        }
    };

    let file = match tokio::fs::File::open(&file_path).await {
        Ok(f) => f,
        Err(err) => {
            eprintln!(
                "[SLYD_NET] GET /download/{} -> 404 File unreadable ({}): {}",
                id,
                file_path.display(),
                err
            );
            return (StatusCode::NOT_FOUND, "File unreadable").into_response();
        }
    };
    let size = file.metadata().await.map(|m| m.len()).unwrap_or(0);
    eprintln!(
        "[SLYD_NET] GET /download/{} -> 200 streaming '{}' ({} bytes)",
        id, file_name, size
    );

    let _ = state.app_handle.emit(
        "outbox-pulling",
        serde_json::json!({ "id": id, "percent": 0u8, "speedBps": 0u64, "filename": file_name }),
    );

    let app_for_stream = state.app_handle.clone();
    let id_for_stream = id.clone();
    let stream_start = std::time::Instant::now();
    let mut sent_bytes: u64 = 0;
    let mut last_emit = std::time::Instant::now();
    let mut last_bytes: u64 = 0;
    let raw_stream = ReaderStream::with_capacity(file, STREAM_BUF_BYTES);
    let tracked_stream = raw_stream.map(move |res| {
        if let Ok(ref chunk) = res {
            sent_bytes = sent_bytes.saturating_add(chunk.len() as u64);
            let now = std::time::Instant::now();
            let elapsed_since_emit = now.duration_since(last_emit);
            let is_final = size > 0 && sent_bytes >= size;
            if elapsed_since_emit >= std::time::Duration::from_millis(150) || is_final {
                let dt = elapsed_since_emit.as_secs_f64();
                let delta = sent_bytes.saturating_sub(last_bytes);
                let total_dt = now.duration_since(stream_start).as_secs_f64().max(0.001);
                let speed_bps = if dt >= 0.05 && delta > 0 {
                    (delta as f64 / dt) as u64
                } else {
                    (sent_bytes as f64 / total_dt) as u64
                };
                last_emit = now;
                last_bytes = sent_bytes;
                let pct = if size > 0 {
                    ((sent_bytes * 100) / size).min(100) as u8
                } else {
                    100
                };
                let _ = app_for_stream.emit(
                    "outbox-pulling",
                    serde_json::json!({ "id": id_for_stream, "percent": pct, "speedBps": speed_bps }),
                );
            }
        }
        res
    });
    let body = Body::from_stream(tracked_stream);
    let safe_disp = SharedState::sanitize_filename(&file_name);

    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, "application/octet-stream")
        .header(header::CONTENT_LENGTH, size.to_string())
        .header(
            header::CONTENT_DISPOSITION,
            format!("attachment; filename=\"{safe_disp}\""),
        )
        .body(body)
        .unwrap_or_else(|_| StatusCode::INTERNAL_SERVER_ERROR.into_response())
}

async fn pending_handler(
    State(state): State<Arc<SharedState>>,
    headers: HeaderMap,
    Query(query): Query<PendingQuery>,
) -> impl IntoResponse {
    let Some(token) = extract_token(&headers) else {
        return (
            StatusCode::UNAUTHORIZED,
            Json(serde_json::json!({"ok": false, "error": "Missing token"})),
        );
    };
    let Some(peer) = state.verify_token(&token) else {
        return (
            StatusCode::FORBIDDEN,
            Json(serde_json::json!({"ok": false, "error": "Invalid token"})),
        );
    };

    let target_id = query.device_id.unwrap_or_else(|| peer.id.clone());
    let items: Vec<_> = state
        .outbox
        .lock()
        .map(|list| {
            list.iter()
                .filter(|item| {
                    item.target_device_id == target_id || item.target_device_id == peer.id
                })
                .cloned()
                .collect()
        })
        .unwrap_or_default();

    (
        StatusCode::OK,
        Json(serde_json::json!({ "ok": true, "items": items })),
    )
}

async fn pending_ack_handler(
    State(state): State<Arc<SharedState>>,
    headers: HeaderMap,
    Json(req): Json<AckRequest>,
) -> impl IntoResponse {
    let Some(token) = extract_token(&headers) else {
        return (
            StatusCode::UNAUTHORIZED,
            Json(serde_json::json!({"ok": false, "error": "Missing token"})),
        );
    };
    let Some(peer) = state.verify_token(&token) else {
        return (
            StatusCode::FORBIDDEN,
            Json(serde_json::json!({"ok": false, "error": "Invalid token"})),
        );
    };

    state.remove_outbox_ids_for_device(&peer.id, &req.ids);
    for id in &req.ids {
        state.transfer_registry.remove(id);
    }
    if !req.ids.is_empty() {
        let _ = state.app_handle.emit("outbox-ack", req.ids);
    }

    (StatusCode::OK, Json(serde_json::json!({ "ok": true })))
}

async fn beam_page_handler() -> Html<&'static str> {
    Html(
        r#"<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>Slyd · Web Beam</title>
<style>
  body { margin:0; font-family:-apple-system,system-ui,sans-serif; background:#f7f7f7; color:#111; display:flex; align-items:center; justify-content:center; min-height:100vh; }
  .card { width:min(420px,92vw); background:#fff; border:1px solid #e6e6e6; border-radius:16px; padding:24px; text-align:center; }
  h1 { margin:0 0 6px; font-size:22px; }
  p { margin:0 0 18px; color:#6e6e6e; font-size:13px; }
  .drop { border:1.5px dashed #ccc; border-radius:12px; padding:28px 16px; cursor:pointer; }
  .drop.over { border-color:#111; background:#f0f0f0; }
  #status { margin-top:14px; font-size:12.5px; color:#6e6e6e; }
</style>
</head>
<body>
<div class="card">
  <h1>Slyd Beam</h1>
  <p>Drop files here to stream straight to Windows Downloads\Slyd</p>
  <div id="drop" class="drop">Tap or drop files</div>
  <input id="fi" type="file" multiple hidden />
  <div id="status">Ready</div>
</div>
<script>
  const drop = document.getElementById('drop');
  const fi = document.getElementById('fi');
  const st = document.getElementById('status');
  drop.onclick = () => fi.click();
  drop.ondragover = e => { e.preventDefault(); drop.classList.add('over'); };
  drop.ondragleave = () => drop.classList.remove('over');
  drop.ondrop = e => { e.preventDefault(); drop.classList.remove('over'); send(e.dataTransfer.files); };
  fi.onchange = () => send(fi.files);
  async function send(files) {
    for (const f of files) {
      st.textContent = 'Uploading ' + f.name + '...';
      const r = await fetch('/upload?filename=' + encodeURIComponent(f.name), {
        method: 'POST',
        headers: { 'Content-Type': 'application/octet-stream', 'X-Filename': f.name, 'X-Slyd-Beam': '1' },
        body: f
      });
      st.textContent = r.ok ? 'Sent ' + f.name : 'Failed ' + f.name;
    }
  }
</script>
</body>
</html>"#,
    )
}
