mod bluetooth;
mod control_ws;
mod discovery;
mod server;
mod state;
mod toast;

use std::collections::HashMap;
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde::Serialize;
use tauri::{Emitter, Manager, State};
use tauri_plugin_global_shortcut::{Code, GlobalShortcutExt, Modifiers, Shortcut, ShortcutState};
use tauri_plugin_opener::OpenerExt;

use crate::state::{
    DEFAULT_HTTP_PORT, DiscoveredPeer, MirroredNotification, PairedDevice, PairingInfoResponse,
    SharedState, TransferProgressPayload, TransferRegistry, get_local_ips, load_or_init_pairing,
    resolve_downloads_slyd_dir, save_pairing,
};

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DroppedFileInfo {
    path: String,
    name: String,
    size: u64,
    is_dir: bool,
}

#[tauri::command]
fn inspect_dropped_files(paths: Vec<String>) -> Vec<DroppedFileInfo> {
    paths
        .into_iter()
        .map(|path| {
            let p = Path::new(&path);
            let name = p
                .file_name()
                .map(|n| n.to_string_lossy().into_owned())
                .unwrap_or_else(|| path.clone());
            let (size, is_dir) = match std::fs::metadata(p) {
                Ok(meta) => (if meta.is_dir() { 0 } else { meta.len() }, meta.is_dir()),
                Err(_) => (0, false),
            };
            DroppedFileInfo {
                path,
                name,
                size,
                is_dir,
            }
        })
        .collect()
}

#[tauri::command]
fn get_pairing_info(state: State<'_, Arc<SharedState>>) -> Result<PairingInfoResponse, String> {
    let pairing = state
        .pairing
        .lock()
        .map_err(|_| "Pairing lock poisoned".to_string())?;
    let port = state
        .http_port
        .lock()
        .map(|p| *p)
        .unwrap_or(DEFAULT_HTTP_PORT);

    Ok(PairingInfoResponse {
        device_id: pairing.device_id.clone(),
        device_name: pairing.device_name.clone(),
        pin: pairing.pin.clone(),
        port,
        ips: get_local_ips(),
    })
}

#[tauri::command]
fn get_paired_devices(state: State<'_, Arc<SharedState>>) -> Result<Vec<PairedDevice>, String> {
    let pairing = state
        .pairing
        .lock()
        .map_err(|_| "Pairing lock poisoned".to_string())?;
    Ok(pairing.paired_devices.clone())
}

#[tauri::command]
fn unpair_device(
    state: State<'_, Arc<SharedState>>,
    device_id: String,
) -> Result<Vec<PairedDevice>, String> {
    let mut pairing = state
        .pairing
        .lock()
        .map_err(|_| "Pairing lock poisoned".to_string())?;
    pairing.paired_devices.retain(|d| d.id != device_id);
    save_pairing(&state.pairing_file, &pairing);

    if let Ok(mut peers) = state.peers.lock() {
        if let Some(peer) = peers.get_mut(&device_id) {
            peer.paired = false;
        }
    }
    let _ = state.app_handle.emit("peers-updated", ());
    Ok(pairing.paired_devices.clone())
}

#[tauri::command]
fn get_discovered_peers(state: State<'_, Arc<SharedState>>) -> Result<Vec<DiscoveredPeer>, String> {
    let peers = state
        .peers
        .lock()
        .map_err(|_| "Peers lock poisoned".to_string())?;
    let mut list: Vec<DiscoveredPeer> = peers.values().cloned().collect();
    list.sort_by(|a, b| {
        b.paired
            .cmp(&a.paired)
            .then_with(|| (b.transport == "wlan").cmp(&(a.transport == "wlan")))
            .then_with(|| a.name.cmp(&b.name))
    });
    Ok(list)
}

#[tauri::command]
fn get_notifications(state: State<'_, Arc<SharedState>>) -> Vec<MirroredNotification> {
    state
        .notifications
        .lock()
        .map(|list| list.clone())
        .unwrap_or_default()
}

#[tauri::command]
fn clear_notifications(state: State<'_, Arc<SharedState>>) {
    if let Ok(mut list) = state.notifications.lock() {
        list.clear();
    }
}

#[tauri::command]
fn get_mute_toasts(state: State<'_, Arc<SharedState>>) -> bool {
    state.mute_toasts.load(Ordering::Relaxed)
}

#[tauri::command]
fn set_mute_toasts(state: State<'_, Arc<SharedState>>, muted: bool) {
    state.mute_toasts.store(muted, Ordering::Relaxed);
}

#[tauri::command]
fn open_received_file(app: tauri::AppHandle, path: String) -> Result<(), String> {
    app.opener()
        .open_path(path, None::<&str>)
        .map_err(|e| format!("Failed to open file: {e}"))
}

#[tauri::command]
async fn send_to_peer(
    state: State<'_, Arc<SharedState>>,
    peer_id: String,
    payload_type: String,
    text_or_paths: Vec<String>,
) -> Result<String, String> {
    let shared = Arc::clone(state.inner());

    tauri::async_runtime::spawn_blocking(move || {
        let targets: Vec<PairedDevice> = {
            let pairing = shared
                .pairing
                .lock()
                .map_err(|_| "Pairing lock poisoned".to_string())?;
            if peer_id == "all" {
                pairing.paired_devices.clone()
            } else {
                pairing
                    .paired_devices
                    .iter()
                    .filter(|d| d.id == peer_id)
                    .cloned()
                    .collect()
            }
        };

        if targets.is_empty() {
            return Err("No paired target device found".to_string());
        }

        let mut any_queued = false;
        let mut last_transport = "wlan".to_string();
        let mut all_queued_ids = Vec::new();
        let mut total_queued_bytes: u64 = 0;

        for paired_dev in targets {
            let queued = shared.enqueue_outbox(&paired_dev.id, &payload_type, &text_or_paths);
            let queued_ids: Vec<String> = queued.iter().map(|q| q.id.clone()).collect();

            let mut pushed_over_ws = false;
            for item in &queued {
                if item.kind == "file" {
                    if let Some(ref raw_path) = item.file_path {
                        let name = item
                            .filename
                            .clone()
                            .unwrap_or_else(|| "slyd-file.bin".to_string());
                        shared.transfer_registry.stage_file(
                            item.id.clone(),
                            paired_dev.id.clone(),
                            Path::new(raw_path).to_path_buf(),
                            name,
                            item.size.unwrap_or(0),
                            None,
                        );
                    }
                }
                let ws_msg = if item.kind == "file" {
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
                if shared.push_ws_json(&paired_dev.id, &ws_msg) {
                    pushed_over_ws = true;
                }
            }
            if pushed_over_ws {
                any_queued = true;
                total_queued_bytes += queued.iter().filter_map(|q| q.size).sum::<u64>().max(1);
                all_queued_ids.extend(queued_ids);
                last_transport = "wlan (ws)".to_string();
                continue;
            }

            let discovered = shared
                .peers
                .lock()
                .ok()
                .and_then(|peers| peers.get(&paired_dev.id).cloned());

            if let Some(bt_addr) = discovered
                .and_then(|p| p.bt_address)
                .or(paired_dev.bt_address)
            {
                if bluetooth::send_via_bluetooth(
                    &bt_addr,
                    &paired_dev.token,
                    &payload_type,
                    &text_or_paths,
                    &shared.app_handle,
                    &paired_dev.id,
                )
                .is_ok()
                {
                    shared.remove_outbox_ids_for_device(&paired_dev.id, &queued_ids);
                    last_transport = "bluetooth".to_string();
                    continue;
                }
            }

            any_queued = true;
            total_queued_bytes += queued.iter().filter_map(|q| q.size).sum::<u64>().max(1);
            all_queued_ids.extend(queued_ids);
        }

        if any_queued {
            let _ = shared.app_handle.emit(
                "transfer-progress",
                TransferProgressPayload {
                    peer_id: peer_id.clone(),
                    sent_bytes: 0,
                    total_bytes: total_queued_bytes,
                    percent: 0,
                    speed_bps: 0,
                    transport: "wlan".to_string(),
                    item_index: 0,
                    total_items: all_queued_ids.len(),
                },
            );

            let watch_state = Arc::clone(&shared);
            let watch_ids = all_queued_ids;
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_secs(300));
                let still_pending = watch_state
                    .outbox
                    .lock()
                    .map(|list| list.iter().any(|item| watch_ids.contains(&item.id)))
                    .unwrap_or(false);
                if still_pending {
                    eprintln!("[SLYD_NET] Outbox ack timeout (300s) for {:?}", watch_ids);
                    let _ = watch_state.app_handle.emit(
                        "outbox-timeout",
                        "No ack within 5m — check Windows Firewall port 47821",
                    );
                }
            });

            return Ok("wlan (queued)".to_string());
        }

        Ok(last_transport)
    })
    .await
    .map_err(|e| format!("Transfer task failed: {e}"))?
}

fn start_clipboard_file_watcher(state: Arc<SharedState>) {
    std::thread::spawn(move || {
        use windows::Win32::Foundation::HWND;
        use windows::Win32::System::DataExchange::{
            CloseClipboard, GetClipboardData, GetClipboardSequenceNumber, OpenClipboard,
        };
        use windows::Win32::System::Memory::{GlobalLock, GlobalUnlock};
        use windows::Win32::UI::Shell::{DragQueryFileW, HDROP};

        const CF_HDROP: u32 = 15;
        let mut last_seq = unsafe { GetClipboardSequenceNumber() };

        loop {
            std::thread::sleep(Duration::from_millis(650));
            let seq = unsafe { GetClipboardSequenceNumber() };
            if seq == 0 || seq == last_seq {
                continue;
            }
            last_seq = seq;

            let mut copied_paths = Vec::new();
            unsafe {
                if OpenClipboard(Some(HWND::default())).is_ok() {
                    if let Ok(handle) = GetClipboardData(CF_HDROP) {
                        let hdrop = HDROP(handle.0 as *mut _);
                        let locked = GlobalLock(std::mem::transmute(handle.0));
                        if !locked.is_null() {
                            let count = DragQueryFileW(hdrop, u32::MAX, None);
                            for idx in 0..count {
                                let len = DragQueryFileW(hdrop, idx, None);
                                if len > 0 {
                                    let mut buf = vec![0u16; (len + 1) as usize];
                                    DragQueryFileW(hdrop, idx, Some(&mut buf));
                                    let path = String::from_utf16_lossy(&buf[..len as usize]);
                                    if Path::new(&path).is_file() {
                                        copied_paths.push(path);
                                    }
                                }
                            }
                            let _ = GlobalUnlock(std::mem::transmute(handle.0));
                        }
                    }
                    let _ = CloseClipboard();
                }
            }

            if !copied_paths.is_empty() {
                let targets: Vec<PairedDevice> = state
                    .pairing
                    .lock()
                    .map(|p| p.paired_devices.clone())
                    .unwrap_or_default();

                for dev in targets {
                    let queued = state.enqueue_outbox(&dev.id, "file", &copied_paths);
                    for item in queued {
                        if let Some(ref raw_path) = item.file_path {
                            let name = item
                                .filename
                                .clone()
                                .unwrap_or_else(|| "slyd-file.bin".to_string());
                            state.transfer_registry.stage_file(
                                item.id.clone(),
                                dev.id.clone(),
                                Path::new(raw_path).to_path_buf(),
                                name,
                                item.size.unwrap_or(0),
                                None,
                            );
                        }
                        let msg = serde_json::json!({
                            "type": "file_offer",
                            "id": item.id,
                            "name": item.filename.clone().unwrap_or_else(|| "slyd-file.bin".to_string()),
                            "size": item.size.unwrap_or(0),
                            "sha256": serde_json::Value::Null
                        })
                        .to_string();
                        let _ = state.push_ws_json(&dev.id, &msg);
                    }
                }
            }
        }
    });
}

fn show_overlay(app: &tauri::AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

fn toggle_overlay(app: &tauri::AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        if window.is_visible().unwrap_or(false) {
            let _ = window.hide();
        } else {
            show_overlay(app);
        }
    }
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .setup(|app| {
            let app_data_dir = app
                .path()
                .app_data_dir()
                .unwrap_or_else(|_| std::env::temp_dir().join("slyd"));
            let pairing_file = app_data_dir.join("slyd_pairing.json");
            let pairing = load_or_init_pairing(&pairing_file);
            let downloads_dir = resolve_downloads_slyd_dir();

            let shared = Arc::new(SharedState {
                app_handle: app.handle().clone(),
                pairing: Mutex::new(pairing),
                peers: Mutex::new(HashMap::new()),
                outbox: Mutex::new(Vec::new()),
                transfer_registry: TransferRegistry::new(Duration::from_secs(10 * 60)),
                ws_senders: Mutex::new(HashMap::new()),
                notifications: Mutex::new(Vec::new()),
                mute_toasts: AtomicBool::new(false),
                http_port: Mutex::new(DEFAULT_HTTP_PORT),
                pairing_file,
                downloads_dir,
            });

            let cleanup_state = Arc::clone(&shared);
            std::thread::spawn(move || {
                loop {
                    std::thread::sleep(Duration::from_secs(60));
                    cleanup_state.transfer_registry.cleanup_expired();
                }
            });

            server::start_axum_server(Arc::clone(&shared));
            discovery::start_discovery(Arc::clone(&shared));
            bluetooth::start_rfcomm_server(Arc::clone(&shared));
            bluetooth::start_bluetooth_scanner(Arc::clone(&shared));
            start_clipboard_file_watcher(Arc::clone(&shared));

            app.manage(shared);

            #[cfg(desktop)]
            {
                let alt_s = Shortcut::new(Some(Modifiers::ALT), Code::KeyS);
                app.handle().plugin(
                    tauri_plugin_global_shortcut::Builder::new()
                        .with_handler(move |app, shortcut, event| {
                            if shortcut == &alt_s && event.state() == ShortcutState::Pressed {
                                toggle_overlay(app);
                            }
                        })
                        .build(),
                )?;
                let _ = app.global_shortcut().register(alt_s);
            }
            show_overlay(app.handle());
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            inspect_dropped_files,
            get_pairing_info,
            get_paired_devices,
            unpair_device,
            get_discovered_peers,
            send_to_peer,
            open_received_file,
            get_notifications,
            clear_notifications,
            get_mute_toasts,
            set_mute_toasts
        ])
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}
