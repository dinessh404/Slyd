use std::fs::{self, File};
use std::io::{Read, Write};
use std::mem::{size_of, zeroed};
use std::path::Path;
use std::sync::Arc;
use std::thread;
use std::time::Duration;

use serde::Deserialize;
use tauri::{AppHandle, Emitter};
use windows::Win32::Devices::Bluetooth::{
    BLUETOOTH_DEVICE_INFO, BLUETOOTH_DEVICE_SEARCH_PARAMS, BTHPROTO_RFCOMM,
    BluetoothFindDeviceClose, BluetoothFindFirstDevice, BluetoothFindNextDevice, SOCKADDR_BTH,
};
use windows::Win32::Networking::WinSock::{
    CSADDR_INFO, INVALID_SOCKET, RNRSERVICE_REGISTER, SEND_RECV_FLAGS, SOCK_STREAM, SOCKADDR,
    SOCKET, SOCKET_ADDRESS, SOCKET_ERROR, WSACleanup, WSADATA, WSAQUERYSETW, WSASetServiceW,
    WSAStartup, accept, bind, closesocket, connect, getsockname, listen, recv, send, socket,
};
use windows::core::{GUID, PWSTR};

const AF_BTH: u16 = 32;
const NS_BTH: u32 = 16;
const BT_PORT_ANY: u32 = u32::MAX;

use crate::state::{
    DiscoveredPeer, IncomingTransferPayload, SharedState, SpeedTracker, now_epoch_secs,
};

// Custom Slyd SPP RFCOMM UUID: {7A5B9C10-4D2E-4F8A-9B3C-1E2D3F4A5B6C}
const SLYD_SPP_UUID: GUID = GUID::from_u128(0x7a5b9c10_4d2e_4f8a_9b3c_1e2d3f4a5b6c);

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RfcommHeader {
    op: String, // "pair" | "text" | "file"
    token: Option<String>,
    device_id: Option<String>,
    device_name: Option<String>,
    pin: Option<String>,
    text: Option<String>,
    kind: Option<String>,
    filename: Option<String>,
    size: Option<u64>,
}

fn format_bt_addr(addr: u64) -> String {
    format!("{:012X}", addr)
}

fn parse_bt_addr(s: &str) -> Option<u64> {
    let clean: String = s.chars().filter(|c| c.is_ascii_hexdigit()).collect();
    u64::from_str_radix(&clean, 16).ok()
}

fn ensure_winsock() -> bool {
    unsafe {
        let mut data: WSADATA = zeroed();
        WSAStartup(0x0202, &mut data) == 0
    }
}

pub fn start_rfcomm_server(state: Arc<SharedState>) {
    thread::spawn(move || {
        if !ensure_winsock() {
            return;
        }

        unsafe {
            let sock = match socket(AF_BTH as i32, SOCK_STREAM, BTHPROTO_RFCOMM as i32) {
                Ok(s) if s != INVALID_SOCKET => s,
                _ => return,
            };

            let mut addr: SOCKADDR_BTH = zeroed();
            addr.addressFamily = AF_BTH;
            addr.port = BT_PORT_ANY;

            if bind(
                sock,
                (&raw const addr) as *const SOCKADDR,
                size_of::<SOCKADDR_BTH>() as i32,
            ) == SOCKET_ERROR
            {
                let _ = closesocket(sock);
                return;
            }

            let mut bound_addr: SOCKADDR_BTH = zeroed();
            let mut bound_len = size_of::<SOCKADDR_BTH>() as i32;
            let _ = getsockname(sock, (&raw mut bound_addr) as *mut SOCKADDR, &mut bound_len);

            // Register SDP service record so Android phones can discover Slyd by UUID
            let mut uuid = SLYD_SPP_UUID;
            let mut service_name: Vec<u16> = "Slyd Transfer\0".encode_utf16().collect();
            let mut cs_addr = CSADDR_INFO {
                LocalAddr: SOCKET_ADDRESS {
                    lpSockaddr: (&raw mut bound_addr) as *mut SOCKADDR,
                    iSockaddrLength: size_of::<SOCKADDR_BTH>() as i32,
                },
                RemoteAddr: SOCKET_ADDRESS::default(),
                iSocketType: SOCK_STREAM.0,
                iProtocol: BTHPROTO_RFCOMM as i32,
            };
            let mut query_set: WSAQUERYSETW = zeroed();
            query_set.dwSize = size_of::<WSAQUERYSETW>() as u32;
            query_set.lpServiceClassId = &raw mut uuid;
            query_set.lpszServiceInstanceName = PWSTR(service_name.as_mut_ptr());
            query_set.dwNameSpace = NS_BTH;
            query_set.dwNumberOfCsAddrs = 1;
            query_set.lpcsaBuffer = &raw mut cs_addr;

            let _ = WSASetServiceW(&raw const query_set, RNRSERVICE_REGISTER, 0);

            if listen(sock, 4) == SOCKET_ERROR {
                let _ = closesocket(sock);
                return;
            }

            loop {
                let mut client_addr: SOCKADDR_BTH = zeroed();
                let mut client_len = size_of::<SOCKADDR_BTH>() as i32;
                let client = match accept(
                    sock,
                    Some((&raw mut client_addr) as *mut SOCKADDR),
                    Some(&mut client_len),
                ) {
                    Ok(c) if c != INVALID_SOCKET => c,
                    _ => {
                        thread::sleep(Duration::from_millis(200));
                        continue;
                    }
                };

                let st = Arc::clone(&state);
                let bt_hex = format_bt_addr(client_addr.btAddr);
                thread::spawn(move || {
                    handle_rfcomm_client(client, st, bt_hex);
                    let _ = closesocket(client);
                });
            }
        }
    });
}

fn recv_line(sock: SOCKET) -> Option<String> {
    let mut buf = Vec::with_capacity(512);
    let mut byte = [0u8; 1];
    loop {
        let n = unsafe { recv(sock, &mut byte, SEND_RECV_FLAGS(0)) };
        if n <= 0 {
            return None;
        }
        if byte[0] == b'\n' {
            break;
        }
        buf.push(byte[0]);
        if buf.len() > 64 * 1024 {
            return None;
        }
    }
    String::from_utf8(buf).ok()
}

fn send_json_line(sock: SOCKET, json: &str) {
    let line = format!("{json}\n");
    let bytes = line.as_bytes();
    unsafe {
        let _ = send(sock, bytes, SEND_RECV_FLAGS(0));
    }
}

fn handle_rfcomm_client(sock: SOCKET, state: Arc<SharedState>, bt_hex: String) {
    let line = match recv_line(sock) {
        Some(l) => l,
        None => return,
    };
    let hdr: RfcommHeader = match serde_json::from_str(&line) {
        Ok(h) => h,
        Err(_) => {
            send_json_line(sock, r#"{"ok":false,"error":"Invalid header"}"#);
            return;
        }
    };

    match hdr.op.as_str() {
        "pair" => {
            let device_id = hdr.device_id.unwrap_or_else(|| format!("bt-{bt_hex}"));
            let device_name = hdr
                .device_name
                .unwrap_or_else(|| "Android Phone".to_string());
            let pin = hdr.pin.unwrap_or_default();

            match state.pair_device(device_id, device_name, &pin, Some(bt_hex)) {
                Ok(dev) => {
                    let (id, name) = state
                        .pairing
                        .lock()
                        .map(|p| (p.device_id.clone(), p.device_name.clone()))
                        .unwrap_or_default();
                    let resp = serde_json::json!({
                        "ok": true,
                        "token": dev.token,
                        "deviceId": id,
                        "deviceName": name
                    })
                    .to_string();
                    send_json_line(sock, &resp);
                }
                Err(err) => {
                    let resp = serde_json::json!({ "ok": false, "error": err }).to_string();
                    send_json_line(sock, &resp);
                }
            }
        }

        "text" => {
            let token = hdr.token.unwrap_or_default();
            let peer = match state.verify_token(&token) {
                Some(p) => p,
                None => {
                    send_json_line(sock, r#"{"ok":false,"error":"Unauthorized"}"#);
                    return;
                }
            };
            let text = hdr.text.unwrap_or_default();
            let kind = if text.starts_with("http://") || text.starts_with("https://") {
                "url".to_string()
            } else {
                hdr.kind.unwrap_or_else(|| "text".to_string())
            };

            let _ = state.app_handle.emit(
                "incoming-transfer",
                IncomingTransferPayload {
                    kind,
                    label: text.clone(),
                    value: text,
                    size: None,
                    from_name: peer.name,
                    transport: "bluetooth".to_string(),
                },
            );
            send_json_line(sock, r#"{"ok":true}"#);
        }

        "file" => {
            let token = hdr.token.unwrap_or_default();
            let peer = match state.verify_token(&token) {
                Some(p) => p,
                None => {
                    send_json_line(sock, r#"{"ok":false,"error":"Unauthorized"}"#);
                    return;
                }
            };
            let filename = hdr
                .filename
                .unwrap_or_else(|| "slyd-bt-file.bin".to_string());
            let expected_size = hdr.size.unwrap_or(0);
            let dest_path = state.unique_download_path(&filename);
            let mut file = match File::create(&dest_path) {
                Ok(f) => f,
                Err(e) => {
                    send_json_line(
                        sock,
                        &serde_json::json!({ "ok": false, "error": format!("{e}") }).to_string(),
                    );
                    return;
                }
            };

            let mut remaining = expected_size;
            let mut buf = [0u8; 32 * 1024];
            let mut written: u64 = 0;

            while remaining > 0 {
                let to_read = (remaining as usize).min(buf.len());
                let n = unsafe { recv(sock, &mut buf[..to_read], SEND_RECV_FLAGS(0)) };
                if n <= 0 {
                    break;
                }
                if file.write_all(&buf[..n as usize]).is_err() {
                    send_json_line(sock, r#"{"ok":false,"error":"Disk write failed"}"#);
                    return;
                }
                written += n as u64;
                remaining -= n as u64;
            }
            let _ = file.flush();

            let _ = state.app_handle.emit(
                "incoming-transfer",
                IncomingTransferPayload {
                    kind: "file".to_string(),
                    label: crate::state::SharedState::sanitize_filename(&filename),
                    value: dest_path.to_string_lossy().into_owned(),
                    size: Some(written),
                    from_name: peer.name,
                    transport: "bluetooth".to_string(),
                },
            );
            send_json_line(sock, r#"{"ok":true}"#);
        }

        _ => send_json_line(sock, r#"{"ok":false,"error":"Unknown op"}"#),
    }
}

pub fn start_bluetooth_scanner(state: Arc<SharedState>) {
    thread::spawn(move || {
        loop {
            scan_paired_bt_devices(&state);
            thread::sleep(Duration::from_secs(6));
        }
    });
}

fn scan_paired_bt_devices(state: &SharedState) {
    unsafe {
        let params = BLUETOOTH_DEVICE_SEARCH_PARAMS {
            dwSize: size_of::<BLUETOOTH_DEVICE_SEARCH_PARAMS>() as u32,
            fReturnAuthenticated: true.into(),
            fReturnRemembered: true.into(),
            fReturnUnknown: false.into(),
            fReturnConnected: true.into(),
            fIssueInquiry: false.into(),
            cTimeoutMultiplier: 0,
            hRadio: Default::default(),
        };

        let mut info: BLUETOOTH_DEVICE_INFO = zeroed();
        info.dwSize = size_of::<BLUETOOTH_DEVICE_INFO>() as u32;

        let handle = match BluetoothFindFirstDevice(&raw const params, &raw mut info) {
            Ok(h) => h,
            Err(_) => return,
        };

        let mut found_bt: Vec<(String, String)> = Vec::new();
        loop {
            let addr_u64 = info.Address.Anonymous.ullLong;
            let addr_hex = format_bt_addr(addr_u64);
            let name_len = info
                .szName
                .iter()
                .position(|&c| c == 0)
                .unwrap_or(info.szName.len());
            let name = String::from_utf16_lossy(&info.szName[..name_len]);
            found_bt.push((addr_hex, name));

            if BluetoothFindNextDevice(handle, &raw mut info).is_err() {
                break;
            }
        }
        let _ = BluetoothFindDeviceClose(handle);

        let paired_snapshot = state
            .pairing
            .lock()
            .map(|p| p.paired_devices.clone())
            .unwrap_or_default();

        let mut changed = false;
        if let Ok(mut peers) = state.peers.lock() {
            for (addr_hex, bt_name) in found_bt {
                // Match paired Slyd device by bt_address or name
                if let Some(paired_dev) = paired_snapshot.iter().find(|d| {
                    d.bt_address.as_deref() == Some(addr_hex.as_str())
                        || d.name.eq_ignore_ascii_case(&bt_name)
                }) {
                    // Prefer WLAN if a WLAN peer entry is already active for this ID
                    let has_active_wlan = peers
                        .get(&paired_dev.id)
                        .map(|p| p.transport == "wlan")
                        .unwrap_or(false);
                    if !has_active_wlan {
                        peers.insert(
                            paired_dev.id.clone(),
                            DiscoveredPeer {
                                id: paired_dev.id.clone(),
                                name: paired_dev.name.clone(),
                                transport: "bluetooth".to_string(),
                                ip: None,
                                port: None,
                                bt_address: Some(addr_hex),
                                paired: true,
                                last_seen: now_epoch_secs(),
                            },
                        );
                        changed = true;
                    }
                }
            }
        }
        if changed {
            let _ = state.app_handle.emit("peers-updated", ());
        }
    }
}

pub fn send_via_bluetooth(
    bt_addr_hex: &str,
    token: &str,
    payload_type: &str,
    items: &[String],
    app: &AppHandle,
    peer_id: &str,
) -> Result<(), String> {
    if items.is_empty() {
        return Err("Nothing to send".to_string());
    }
    if !ensure_winsock() {
        return Err("Winsock init failed".to_string());
    }
    let addr_u64 =
        parse_bt_addr(bt_addr_hex).ok_or_else(|| "Invalid Bluetooth address".to_string())?;

    let total_items = items.len();
    let mut tracker = SpeedTracker::new();

    if payload_type == "text" || payload_type == "url" {
        let total_bytes: u64 = items.iter().map(|s| s.len() as u64).sum::<u64>().max(1);
        let mut sent_bytes: u64 = 0;

        for (idx, text) in items.iter().enumerate() {
            let sock = connect_rfcomm(addr_u64)?;
            let header = serde_json::json!({
                "op": "text",
                "token": token,
                "kind": payload_type,
                "text": text
            })
            .to_string();
            send_json_line(sock, &header);
            let resp = recv_line(sock);
            unsafe {
                let _ = closesocket(sock);
            }
            if resp
                .as_deref()
                .map(|r| !r.contains("\"ok\":true"))
                .unwrap_or(true)
            {
                return Err("Bluetooth peer rejected text transfer".to_string());
            }

            sent_bytes += text.len() as u64;
            tracker.maybe_emit(
                app,
                peer_id,
                "bluetooth",
                sent_bytes,
                total_bytes,
                idx + 1,
                total_items,
                true,
            );
        }
        return Ok(());
    }

    let total_bytes: u64 = items
        .iter()
        .map(|p| fs::metadata(p).map(|m| m.len()).unwrap_or(0))
        .sum::<u64>()
        .max(1);
    let mut sent_bytes: u64 = 0;

    for (idx, path_str) in items.iter().enumerate() {
        let path = Path::new(path_str);
        let file_len = fs::metadata(path)
            .map_err(|e| format!("Cannot read file {path_str}: {e}"))?
            .len();
        let filename = path
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_else(|| "file.bin".to_string());

        let sock = connect_rfcomm(addr_u64)?;
        let header = serde_json::json!({
            "op": "file",
            "token": token,
            "filename": filename,
            "size": file_len
        })
        .to_string();
        send_json_line(sock, &header);

        let mut file = File::open(path).map_err(|e| format!("Open file failed: {e}"))?;
        let mut buf = [0u8; 32 * 1024];
        loop {
            let n = file
                .read(&mut buf)
                .map_err(|e| format!("Read file failed: {e}"))?;
            if n == 0 {
                break;
            }
            let mut offset = 0;
            while offset < n {
                let sent = unsafe { send(sock, &buf[offset..n], SEND_RECV_FLAGS(0)) };
                if sent <= 0 {
                    unsafe {
                        let _ = closesocket(sock);
                    }
                    return Err("Bluetooth RFCOMM send failed".to_string());
                }
                offset += sent as usize;
            }
            sent_bytes += n as u64;
            tracker.maybe_emit(
                app,
                peer_id,
                "bluetooth",
                sent_bytes,
                total_bytes,
                idx + 1,
                total_items,
                false,
            );
        }
        tracker.maybe_emit(
            app,
            peer_id,
            "bluetooth",
            sent_bytes,
            total_bytes,
            idx + 1,
            total_items,
            true,
        );

        let resp = recv_line(sock);
        unsafe {
            let _ = closesocket(sock);
        }
        if resp
            .as_deref()
            .map(|r| !r.contains("\"ok\":true"))
            .unwrap_or(true)
        {
            return Err("Bluetooth peer rejected file transfer".to_string());
        }
    }

    let _ = unsafe { WSACleanup() };
    Ok(())
}

fn connect_rfcomm(bt_addr: u64) -> Result<SOCKET, String> {
    unsafe {
        let sock = socket(AF_BTH as i32, SOCK_STREAM, BTHPROTO_RFCOMM as i32)
            .map_err(|e| format!("Bluetooth socket failed: {e}"))?;
        if sock == INVALID_SOCKET {
            return Err("Invalid Bluetooth socket".to_string());
        }

        let mut addr: SOCKADDR_BTH = zeroed();
        addr.addressFamily = AF_BTH;
        addr.btAddr = bt_addr;
        addr.serviceClassId = SLYD_SPP_UUID;
        addr.port = 0;

        if connect(
            sock,
            (&raw const addr) as *const SOCKADDR,
            size_of::<SOCKADDR_BTH>() as i32,
        ) == SOCKET_ERROR
        {
            let _ = closesocket(sock);
            return Err(
                "Bluetooth RFCOMM connect failed (ensure phone Slyd service is active)".to_string(),
            );
        }

        Ok(sock)
    }
}
