use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};

use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use axum::extract::{Query, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::IntoResponse;
use futures_util::{SinkExt, StreamExt};
use serde::Deserialize;
use tauri::Emitter;
use tokio::sync::mpsc;

use crate::state::{MirroredNotification, SharedState, now_epoch_secs, random_hex};
use crate::toast;

const HEARTBEAT_TIMEOUT_SECS: u64 = 30;

#[derive(Deserialize)]
pub struct WsQuery {
    pub device_id: Option<String>,
    pub token: Option<String>,
}

fn extract_token(headers: &HeaderMap, query: &WsQuery) -> Option<String> {
    if let Some(auth) = headers.get("authorization").and_then(|v| v.to_str().ok()) {
        if let Some(rest) = auth
            .strip_prefix("Bearer ")
            .or_else(|| auth.strip_prefix("bearer "))
        {
            return Some(rest.trim().to_string());
        }
    }
    if let Some(tok) = headers.get("x-slyd-token").and_then(|v| v.to_str().ok()) {
        return Some(tok.trim().to_string());
    }
    query.token.clone()
}

pub async fn ws_handler(
    ws: WebSocketUpgrade,
    State(state): State<Arc<SharedState>>,
    Query(query): Query<WsQuery>,
    headers: HeaderMap,
) -> impl IntoResponse {
    let Some(token) = extract_token(&headers, &query) else {
        return (StatusCode::UNAUTHORIZED, "Missing token").into_response();
    };
    let Some(peer) = state.verify_token(&token) else {
        return (StatusCode::FORBIDDEN, "Invalid token").into_response();
    };
    let device_id = query.device_id.unwrap_or_else(|| peer.id.clone());

    ws.on_upgrade(move |socket| handle_socket(socket, state, peer.id, peer.name, device_id))
        .into_response()
}

async fn handle_socket(
    socket: WebSocket,
    state: Arc<SharedState>,
    peer_id: String,
    peer_name: String,
    device_id: String,
) {
    let (mut sender, mut receiver) = socket.split();
    let (tx, mut rx) = mpsc::unbounded_channel::<String>();
    let tx_guard = tx.clone();
    eprintln!(
        "[SLYD_NET] WS connected: peer={} ({}) device_id={}",
        peer_name, peer_id, device_id
    );
    if let Ok(mut map) = state.ws_senders.lock() {
        map.insert(peer_id.clone(), tx);
    }
    if let Ok(mut peers) = state.peers.lock() {
        if let Some(p) = peers.get_mut(&peer_id) {
            p.last_seen = now_epoch_secs();
        }
    }
    let _ = state.app_handle.emit("peers-updated", ());

    let origin = Instant::now();
    let last_pong_ms = Arc::new(AtomicU64::new(0));
    let last_pong_writer = Arc::clone(&last_pong_ms);

    let pending: Vec<_> = state
        .outbox
        .lock()
        .map(|list| {
            list.iter()
                .filter(|item| {
                    item.target_device_id == device_id || item.target_device_id == peer_id
                })
                .cloned()
                .collect()
        })
        .unwrap_or_default();

    for item in pending {
        let msg = if item.kind == "file" {
            serde_json::json!({
                "type": "file_offer",
                "id": item.id,
                "name": item.filename.clone().unwrap_or_else(|| "slyd-file.bin".to_string()),
                "size": item.size.unwrap_or(0),
                "sha256": serde_json::Value::Null
            })
        } else {
            serde_json::json!({
                "type": "text",
                "id": item.id,
                "payload": item.text.clone().unwrap_or_default(),
                "kind": item.kind
            })
        }
        .to_string();
        let _ = state.push_ws_json(&peer_id, &msg);
    }

    let write_task = tokio::spawn(async move {
        let mut ping_interval = tokio::time::interval(Duration::from_secs(3));
        loop {
            tokio::select! {
                Some(txt) = rx.recv() => {
                    if sender.send(Message::Text(txt.into())).await.is_err() {
                        break;
                    }
                }
                _ = ping_interval.tick() => {
                    let now_ms = origin.elapsed().as_millis() as u64;
                    let seen_ms = last_pong_writer.load(Ordering::Relaxed);
                    if now_ms.saturating_sub(seen_ms) > HEARTBEAT_TIMEOUT_SECS * 1000 {
                        eprintln!("[SLYD_NET] WS heartbeat timeout (>{}s), dropping client", HEARTBEAT_TIMEOUT_SECS);
                        break;
                    }
                    if sender.send(Message::Ping(vec![].into())).await.is_err() {
                        break;
                    }
                }
            }
        }
    });

    while let Some(msg_res) = receiver.next().await {
        let Ok(msg) = msg_res else {
            eprintln!("[SLYD_NET] WS receive error for peer={}", peer_id);
            break;
        };
        last_pong_ms.store(origin.elapsed().as_millis() as u64, Ordering::Relaxed);
        match msg {
            Message::Pong(_) => {}
            Message::Ping(data) => {
                let _ = state.push_ws_json(&peer_id, r#"{"type":"pong"}"#);
                let _ = data;
            }
            Message::Text(txt) => {
                if let Ok(val) = serde_json::from_str::<serde_json::Value>(txt.as_str()) {
                    match val.get("type").and_then(|t| t.as_str()) {
                        Some("ack") => {
                            let mut ids: Vec<String> = Vec::new();
                            if let Some(arr) = val.get("ids").and_then(|v| v.as_array()) {
                                ids.extend(arr.iter().filter_map(|x| x.as_str().map(String::from)));
                            }
                            if let Some(single) = val.get("id").and_then(|v| v.as_str()) {
                                if !single.is_empty() && !ids.iter().any(|i| i == single) {
                                    ids.push(single.to_string());
                                }
                            }
                            eprintln!("[SLYD_NET] WS ack from {}: {:?}", peer_id, ids);
                            state.remove_outbox_ids_for_device(&peer_id, &ids);
                            for id in &ids {
                                state.transfer_registry.remove(id);
                            }
                            if !ids.is_empty() {
                                let _ = state.app_handle.emit("outbox-ack", ids);
                            }
                        }
                        Some("nack") => {
                            let id = val
                                .get("id")
                                .and_then(|v| v.as_str())
                                .unwrap_or("")
                                .to_string();
                            let err = val
                                .get("error")
                                .and_then(|v| v.as_str())
                                .unwrap_or("Mobile failed to save file")
                                .to_string();
                            eprintln!("[SLYD_NET] WS nack from {} id={} err={}", peer_id, id, err);
                            let _ = state
                                .app_handle
                                .emit("outbox-nack", serde_json::json!({ "id": id, "error": err }));
                        }
                        Some("pong") => {}
                        Some("phone_notification") => {
                            let app_name = val
                                .get("appName")
                                .and_then(|v| v.as_str())
                                .unwrap_or("Phone")
                                .to_string();
                            let pkg = val
                                .get("packageName")
                                .and_then(|v| v.as_str())
                                .unwrap_or("")
                                .to_string();
                            let title = val
                                .get("title")
                                .and_then(|v| v.as_str())
                                .unwrap_or("")
                                .to_string();
                            let text = val
                                .get("text")
                                .and_then(|v| v.as_str())
                                .unwrap_or("")
                                .to_string();
                            let otp = val
                                .get("otp")
                                .and_then(|v| v.as_str())
                                .filter(|s| !s.is_empty())
                                .map(String::from);
                            let post_time = val
                                .get("postTime")
                                .and_then(|v| v.as_u64())
                                .unwrap_or_else(|| now_epoch_secs() * 1000);

                            let notif = MirroredNotification {
                                id: format!("notif-{}-{}", now_epoch_secs(), random_hex(3)),
                                device_id: peer_id.clone(),
                                device_name: peer_name.clone(),
                                package_name: pkg,
                                app_name: app_name.clone(),
                                title: title.clone(),
                                text: text.clone(),
                                otp,
                                post_time,
                            };
                            state.add_mirrored_notification(notif);
                            if state.should_toast() {
                                let toast_title = if title.is_empty() {
                                    format!("[{app_name}]")
                                } else {
                                    format!("[{app_name}] {title}")
                                };
                                toast::show_windows_toast(&toast_title, &text);
                            }
                        }
                        Some("ping") => {
                            let _ = state.push_ws_json(&peer_id, r#"{"type":"pong"}"#);
                        }
                        _ => {}
                    }
                }
            }
            Message::Close(_) => break,
            _ => {}
        }
    }

    write_task.abort();

    let mut removed = false;
    if let Ok(mut map) = state.ws_senders.lock() {
        let is_current = map
            .get(&peer_id)
            .map(|existing| existing.same_channel(&tx_guard))
            .unwrap_or(false);
        if is_current {
            map.remove(&peer_id);
            removed = true;
        }
    }
    if removed {
        if let Ok(mut peers) = state.peers.lock() {
            peers.remove(&peer_id);
        }
        let _ = state.app_handle.emit("peers-updated", ());
        eprintln!(
            "[SLYD_NET] WS disconnected: peer={} ({})",
            peer_name, peer_id
        );
    } else {
        eprintln!(
            "[SLYD_NET] Stale WS closed cleanly (kept newer socket): peer={} ({})",
            peer_name, peer_id
        );
    }
}
