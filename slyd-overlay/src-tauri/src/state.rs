use std::collections::HashMap;
use std::fs;
use std::net::UdpSocket;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter};
use tokio::sync::mpsc::UnboundedSender;

pub const DEFAULT_HTTP_PORT: u16 = 47821;
pub const DISCOVERY_UDP_PORT: u16 = 47822;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairedDevice {
    pub id: String,
    pub name: String,
    pub token: String,
    pub paired_at: u64,
    pub bt_address: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairingState {
    pub device_id: String,
    pub device_name: String,
    pub pin: String,
    pub secret: String,
    pub paired_devices: Vec<PairedDevice>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PairingInfoResponse {
    pub device_id: String,
    pub device_name: String,
    pub pin: String,
    pub port: u16,
    pub ips: Vec<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscoveredPeer {
    pub id: String,
    pub name: String,
    pub transport: String, // "wlan" | "bluetooth"
    pub ip: Option<String>,
    pub port: Option<u16>,
    pub bt_address: Option<String>,
    pub paired: bool,
    pub last_seen: u64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferProgressPayload {
    pub peer_id: String,
    pub sent_bytes: u64,
    pub total_bytes: u64,
    pub percent: u8,
    pub speed_bps: u64,
    pub transport: String,
    pub item_index: usize,
    pub total_items: usize,
}

pub struct SpeedTracker {
    last_sample: Instant,
    last_bytes: u64,
    last_speed_bps: u64,
}

impl SpeedTracker {
    pub fn new() -> Self {
        Self {
            last_sample: Instant::now(),
            last_bytes: 0,
            last_speed_bps: 0,
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn maybe_emit(
        &mut self,
        app: &AppHandle,
        peer_id: &str,
        transport: &str,
        sent_bytes: u64,
        total_bytes: u64,
        item_index: usize,
        total_items: usize,
        force: bool,
    ) {
        let now = Instant::now();
        let elapsed = now.duration_since(self.last_sample);
        if !force && elapsed < Duration::from_millis(100) {
            return;
        }
        let dt = elapsed.as_secs_f64();
        if dt > 0.001 {
            let delta = sent_bytes.saturating_sub(self.last_bytes);
            let instant_bps = (delta as f64 / dt) as u64;
            self.last_speed_bps = if self.last_speed_bps == 0 {
                instant_bps
            } else {
                ((self.last_speed_bps as f64 * 0.4) + (instant_bps as f64 * 0.6)) as u64
            };
        }
        self.last_sample = now;
        self.last_bytes = sent_bytes;
        let percent = ((sent_bytes * 100) / total_bytes.max(1)).min(100) as u8;
        let _ = app.emit(
            "transfer-progress",
            TransferProgressPayload {
                peer_id: peer_id.to_string(),
                sent_bytes,
                total_bytes,
                percent,
                speed_bps: self.last_speed_bps,
                transport: transport.to_string(),
                item_index,
                total_items,
            },
        );
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct IncomingTransferPayload {
    pub kind: String,
    pub label: String,
    pub value: String,
    pub size: Option<u64>,
    pub from_name: String,
    pub transport: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct OutboxItem {
    pub id: String,
    pub target_device_id: String,
    pub kind: String, // "text" | "url" | "file"
    pub text: Option<String>,
    #[serde(skip_serializing)]
    pub file_path: Option<String>,
    pub filename: Option<String>,
    pub size: Option<u64>,
    pub created_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MirroredNotification {
    pub id: String,
    pub device_id: String,
    pub device_name: String,
    pub package_name: String,
    pub app_name: String,
    pub title: String,
    pub text: String,
    pub otp: Option<String>,
    pub post_time: u64,
}

#[derive(Debug, Clone)]
pub struct StagedFile {
    pub id: String,
    pub target_device_id: String,
    pub path: PathBuf,
    pub name: String,
    pub size: u64,
    pub sha256: Option<String>,
    pub expires_at_ms: u128,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StagedLookup {
    NotFound,
    Expired,
}

pub struct TransferRegistry {
    files: Mutex<HashMap<String, StagedFile>>,
    ttl_ms: u128,
}

impl TransferRegistry {
    pub fn new(ttl: Duration) -> Self {
        Self {
            files: Mutex::new(HashMap::new()),
            ttl_ms: ttl.as_millis(),
        }
    }

    fn now_ms() -> u128 {
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis())
            .unwrap_or(0)
    }

    pub fn stage_file(
        &self,
        id: String,
        target_device_id: String,
        path: PathBuf,
        name: String,
        size: u64,
        sha256: Option<String>,
    ) -> StagedFile {
        let entry = StagedFile {
            id: id.clone(),
            target_device_id,
            path,
            name,
            size,
            sha256,
            expires_at_ms: Self::now_ms().saturating_add(self.ttl_ms),
        };
        if let Ok(mut guard) = self.files.lock() {
            guard.insert(id, entry.clone());
        }
        entry
    }

    pub fn get_active(&self, id: &str) -> Result<StagedFile, StagedLookup> {
        let Ok(mut guard) = self.files.lock() else {
            return Err(StagedLookup::NotFound);
        };
        let Some(entry) = guard.get(id).cloned() else {
            return Err(StagedLookup::NotFound);
        };
        if Self::now_ms() > entry.expires_at_ms {
            guard.remove(id);
            return Err(StagedLookup::Expired);
        }
        Ok(entry)
    }

    pub fn remove(&self, id: &str) {
        if let Ok(mut guard) = self.files.lock() {
            guard.remove(id);
        }
    }

    pub fn cleanup_expired(&self) {
        let now = Self::now_ms();
        if let Ok(mut guard) = self.files.lock() {
            guard.retain(|_, v| now <= v.expires_at_ms);
        }
    }
}

pub struct SharedState {
    pub app_handle: AppHandle,
    pub pairing: Mutex<PairingState>,
    pub peers: Mutex<HashMap<String, DiscoveredPeer>>,
    pub outbox: Mutex<Vec<OutboxItem>>,
    pub transfer_registry: TransferRegistry,
    pub ws_senders: Mutex<HashMap<String, UnboundedSender<String>>>,
    pub notifications: Mutex<Vec<MirroredNotification>>,
    pub mute_toasts: AtomicBool,
    pub http_port: Mutex<u16>,
    pub pairing_file: PathBuf,
    pub downloads_dir: PathBuf,
}

pub fn now_epoch_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub fn random_hex(byte_len: usize) -> String {
    let mut buf = vec![0u8; byte_len];
    if getrandom::fill(&mut buf).is_err() {
        let seed = now_epoch_secs();
        for (i, b) in buf.iter_mut().enumerate() {
            *b = ((seed >> ((i % 8) * 8)) ^ (i as u64 * 31)) as u8;
        }
    }
    buf.iter().map(|b| format!("{:02x}", b)).collect()
}

pub fn generate_pin() -> String {
    let mut buf = [0u8; 4];
    let raw = if getrandom::fill(&mut buf).is_ok() {
        u32::from_le_bytes(buf)
    } else {
        (now_epoch_secs() as u32).wrapping_mul(1103515245)
    };
    format!("{:06}", raw % 1_000_000)
}

pub fn resolve_downloads_slyd_dir() -> PathBuf {
    let base = std::env::var_os("USERPROFILE")
        .map(|home| PathBuf::from(home).join("Downloads"))
        .unwrap_or_else(std::env::temp_dir);
    let dir = base.join("Slyd");
    let _ = fs::create_dir_all(&dir);
    dir
}

pub fn load_or_init_pairing(pairing_file: &Path) -> PairingState {
    if let Ok(raw) = fs::read_to_string(pairing_file) {
        if let Ok(parsed) = serde_json::from_str::<PairingState>(&raw) {
            return parsed;
        }
    }

    let device_name = std::env::var("COMPUTERNAME").unwrap_or_else(|_| "Slyd Windows".to_string());
    let state = PairingState {
        device_id: format!("slyd-win-{}", random_hex(6)),
        device_name,
        pin: generate_pin(),
        secret: random_hex(32),
        paired_devices: Vec::new(),
    };
    save_pairing(pairing_file, &state);
    state
}

pub fn save_pairing(pairing_file: &Path, state: &PairingState) {
    if let Some(parent) = pairing_file.parent() {
        let _ = fs::create_dir_all(parent);
    }
    if let Ok(json) = serde_json::to_string_pretty(state) {
        let _ = fs::write(pairing_file, json);
    }
}

pub fn get_local_ips() -> Vec<String> {
    let mut ips = Vec::new();
    unsafe {
        use std::mem::zeroed;
        use windows::Win32::Networking::WinSock::{
            ADDRINFOA, AF_INET, SOCKADDR_IN, WSADATA, WSAStartup, freeaddrinfo, getaddrinfo,
            gethostname,
        };
        use windows::core::PCSTR;

        let mut wsa: WSADATA = zeroed();
        if WSAStartup(0x0202, &mut wsa) == 0 {
            let mut host_buf = [0u8; 256];
            if gethostname(&mut host_buf) == 0 {
                let mut hints: ADDRINFOA = zeroed();
                hints.ai_family = AF_INET.0 as i32;
                let mut res: *mut ADDRINFOA = std::ptr::null_mut();
                if getaddrinfo(
                    PCSTR(host_buf.as_ptr()),
                    PCSTR::null(),
                    Some(&hints),
                    &mut res,
                ) == 0
                {
                    let mut cur = res;
                    while !cur.is_null() {
                        let ai = &*cur;
                        if !ai.ai_addr.is_null()
                            && ai.ai_addrlen >= std::mem::size_of::<SOCKADDR_IN>()
                        {
                            let sa = &*(ai.ai_addr as *const SOCKADDR_IN);
                            let bytes = sa.sin_addr.S_un.S_addr.to_ne_bytes();
                            let ip = format!("{}.{}.{}.{}", bytes[0], bytes[1], bytes[2], bytes[3]);
                            if !ip.starts_with("127.") && ip != "0.0.0.0" && !ips.contains(&ip) {
                                ips.push(ip);
                            }
                        }
                        cur = ai.ai_next;
                    }
                    freeaddrinfo(Some(res));
                }
            }
        }
    }

    if ips.is_empty() {
        for target in ["192.168.137.1:80", "192.168.1.1:80", "8.8.8.8:80"] {
            if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
                if sock.connect(target).is_ok() {
                    if let Ok(addr) = sock.local_addr() {
                        let ip = addr.ip().to_string();
                        if ip != "0.0.0.0" && !ip.starts_with("127.") && !ips.contains(&ip) {
                            ips.push(ip);
                        }
                    }
                }
            }
        }
    }
    ips.retain(|ip| {
        if ip.starts_with("127.") || ip == "0.0.0.0" || ip.starts_with("169.254.") {
            return false;
        }
        // Skip VirtualBox Host-Only default subnet
        if ip.starts_with("192.168.56.") {
            return false;
        }
        true
    });

    ips.sort_by_key(|ip| {
        // Deprioritize WSL/Docker/Hyper-V (172.16-31.x.x) and Windows Hotspot (192.168.137.1)
        let octets: Vec<u8> = ip.split('.').filter_map(|o| o.parse().ok()).collect();
        let is_wsl_or_docker =
            octets.len() == 4 && octets[0] == 172 && (16..=31).contains(&octets[1]);
        if ip == "192.168.137.1" {
            2
        } else if is_wsl_or_docker {
            1
        } else {
            0
        }
    });
    ips
}

impl SharedState {
    pub fn verify_token(&self, token: &str) -> Option<PairedDevice> {
        let guard = self.pairing.lock().ok()?;
        guard
            .paired_devices
            .iter()
            .find(|d| d.token == token)
            .cloned()
    }

    pub fn pair_device(
        &self,
        device_id: String,
        device_name: String,
        pin: &str,
        bt_address: Option<String>,
    ) -> Result<PairedDevice, String> {
        let mut guard = self
            .pairing
            .lock()
            .map_err(|_| "Pairing lock poisoned".to_string())?;
        if guard.pin != pin.trim() {
            return Err("Invalid 6-digit pairing PIN".to_string());
        }

        let token = random_hex(24);
        let now = now_epoch_secs();

        if let Some(existing) = guard.paired_devices.iter_mut().find(|d| d.id == device_id) {
            existing.name = device_name;
            existing.token = token.clone();
            existing.paired_at = now;
            if bt_address.is_some() {
                existing.bt_address = bt_address;
            }
            let cloned = existing.clone();
            save_pairing(&self.pairing_file, &guard);
            return Ok(cloned);
        }

        let device = PairedDevice {
            id: device_id,
            name: device_name,
            token,
            paired_at: now,
            bt_address,
        };
        guard.paired_devices.push(device.clone());
        save_pairing(&self.pairing_file, &guard);
        Ok(device)
    }

    pub fn sanitize_filename(raw: &str) -> String {
        let name = Path::new(raw)
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_else(|| "slyd-file.bin".to_string());
        let cleaned: String = name
            .chars()
            .map(|c| match c {
                '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' => '_',
                _ => c,
            })
            .collect();
        if cleaned.is_empty() {
            "slyd-file.bin".to_string()
        } else {
            cleaned
        }
    }

    pub fn unique_download_path(&self, filename: &str) -> PathBuf {
        let _ = fs::create_dir_all(&self.downloads_dir);
        let clean = Self::sanitize_filename(filename);
        let candidate = self.downloads_dir.join(&clean);
        if !candidate.exists() {
            return candidate;
        }
        let stem = Path::new(&clean)
            .file_stem()
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_else(|| "file".to_string());
        let ext = Path::new(&clean)
            .extension()
            .map(|e| format!(".{}", e.to_string_lossy()))
            .unwrap_or_default();
        for i in 1..1000 {
            let next = self.downloads_dir.join(format!("{stem} ({i}){ext}"));
            if !next.exists() {
                return next;
            }
        }
        self.downloads_dir
            .join(format!("{stem}-{}{ext}", now_epoch_secs()))
    }

    pub fn enqueue_outbox(
        &self,
        target_device_id: &str,
        payload_type: &str,
        items: &[String],
    ) -> Vec<OutboxItem> {
        let mut created = Vec::new();
        let now = now_epoch_secs();
        for raw in items {
            let id = format!("out-{}-{}", now, random_hex(4));
            if payload_type == "file" {
                let p = Path::new(raw);
                let filename = p
                    .file_name()
                    .map(|n| n.to_string_lossy().into_owned())
                    .unwrap_or_else(|| "file.bin".to_string());
                let size = fs::metadata(p).map(|m| m.len()).ok();
                created.push(OutboxItem {
                    id,
                    target_device_id: target_device_id.to_string(),
                    kind: "file".to_string(),
                    text: None,
                    file_path: Some(raw.clone()),
                    filename: Some(filename),
                    size,
                    created_at: now,
                });
            } else {
                let kind = if raw.starts_with("http://") || raw.starts_with("https://") {
                    "url".to_string()
                } else {
                    "text".to_string()
                };
                created.push(OutboxItem {
                    id,
                    target_device_id: target_device_id.to_string(),
                    kind,
                    text: Some(raw.clone()),
                    file_path: None,
                    filename: None,
                    size: Some(raw.len() as u64),
                    created_at: now,
                });
            }
        }
        if let Ok(mut guard) = self.outbox.lock() {
            guard.extend(created.clone());
            if guard.len() > 200 {
                let drop_count = guard.len() - 200;
                guard.drain(..drop_count);
            }
        }
        created
    }

    pub fn remove_outbox_ids_for_device(&self, device_id: &str, ids: &[String]) {
        if let Ok(mut guard) = self.outbox.lock() {
            guard.retain(|item| {
                !(item.target_device_id == device_id && ids.iter().any(|id| id == &item.id))
            });
        }
    }

    pub fn push_ws_json(&self, device_id: &str, payload: &str) -> bool {
        let sender = self
            .ws_senders
            .lock()
            .ok()
            .and_then(|map| map.get(device_id).cloned());
        let Some(tx) = sender else {
            return false;
        };
        if tx.send(payload.to_string()).is_ok() {
            true
        } else {
            if let Ok(mut map) = self.ws_senders.lock() {
                map.remove(device_id);
            }
            false
        }
    }

    pub fn add_mirrored_notification(&self, notif: MirroredNotification) {
        if let Ok(mut list) = self.notifications.lock() {
            list.insert(0, notif.clone());
            let mut per_device_counts: HashMap<String, usize> = HashMap::new();
            list.retain(|item| {
                let c = per_device_counts.entry(item.device_id.clone()).or_insert(0);
                *c += 1;
                *c <= 30
            });
        }
        let _ = self.app_handle.emit("phone-notification", notif);
    }

    pub fn should_toast(&self) -> bool {
        !self.mute_toasts.load(Ordering::Relaxed)
    }
}

