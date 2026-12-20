use std::net::UdpSocket;
use std::sync::Arc;
use std::thread;
use std::time::Duration;

use serde::{Deserialize, Serialize};
use tauri::Emitter;

use crate::state::{
    DEFAULT_HTTP_PORT, DISCOVERY_UDP_PORT, DiscoveredPeer, SharedState, get_local_ips,
    now_epoch_secs,
};

const PEER_TTL_SECS: u64 = 15;

#[derive(Serialize, Deserialize)]
struct DiscoveryBeacon {
    #[serde(default)]
    app: Option<String>,
    #[serde(default)]
    service: Option<String>,
    #[serde(alias = "id")]
    device_id: String,
    #[serde(default)]
    device_name: Option<String>,
    #[serde(default)]
    name: Option<String>,
    port: u16,
}

fn subnet_broadcast(ip: &str) -> Option<String> {
    let octets: Vec<&str> = ip.split('.').collect();
    if octets.len() == 4 {
        Some(format!("{}.{}.{}.255", octets[0], octets[1], octets[2]))
    } else {
        None
    }
}

pub fn start_discovery(state: Arc<SharedState>) {
    // 1) UDP listener on 0.0.0.0:47822 for SLYD_DISCOVER probes & peer beacons
    let listen_state = Arc::clone(&state);
    thread::spawn(move || {
        let sock = match UdpSocket::bind(("0.0.0.0", DISCOVERY_UDP_PORT)) {
            Ok(s) => s,
            Err(_) => return,
        };
        let _ = sock.set_broadcast(true);
        let _ = sock.set_read_timeout(Some(Duration::from_secs(2)));

        let mut buf = [0u8; 2048];
        loop {
            if let Ok((len, src)) = sock.recv_from(&mut buf) {
                let raw = &buf[..len];
                if raw == b"SLYD_DISCOVER" || raw.windows(10).any(|w| w == b"\"discover\"") {
                    let (id, name) = listen_state
                        .pairing
                        .lock()
                        .map(|p| (p.device_id.clone(), p.device_name.clone()))
                        .unwrap_or_default();
                    let port = listen_state
                        .http_port
                        .lock()
                        .map(|p| *p)
                        .unwrap_or(DEFAULT_HTTP_PORT);
                    let reply = serde_json::json!({
                        "app": "SLYD",
                        "name": name,
                        "device_id": id,
                        "device_name": name,
                        "port": port
                    });
                    if let Ok(payload) = serde_json::to_vec(&reply) {
                        let _ = sock.send_to(&payload, src);
                    }
                } else if let Ok(beacon) = serde_json::from_slice::<DiscoveryBeacon>(raw) {
                    let is_slyd = beacon
                        .app
                        .as_deref()
                        .map(|a| a.eq_ignore_ascii_case("slyd"))
                        .unwrap_or(false)
                        || beacon.service.as_deref() == Some("_slyd._tcp.local");
                    if is_slyd {
                        register_wlan_peer(&listen_state, beacon, src.ip().to_string());
                    }
                }
            }
            prune_stale_peers(&listen_state);
        }
    });

    // 2) UDP beacon broadcaster every 2s
    let announce_state = Arc::clone(&state);
    thread::spawn(move || {
        let udp = UdpSocket::bind("0.0.0.0:0").ok();
        if let Some(ref s) = udp {
            let _ = s.set_broadcast(true);
        }

        loop {
            let (id, name) = announce_state
                .pairing
                .lock()
                .map(|p| (p.device_id.clone(), p.device_name.clone()))
                .unwrap_or_default();
            let port = announce_state
                .http_port
                .lock()
                .map(|p| *p)
                .unwrap_or(DEFAULT_HTTP_PORT);

            let beacon = serde_json::json!({
                "app": "SLYD",
                "name": name,
                "device_id": id,
                "device_name": name,
                "port": port
            });

            let local_ips = get_local_ips();
            if let (Some(s), Ok(payload)) = (&udp, serde_json::to_vec(&beacon)) {
                let _ = s.send_to(&payload, ("255.255.255.255", DISCOVERY_UDP_PORT));
                for ip in &local_ips {
                    if let Ok(iface_sock) = UdpSocket::bind((ip.as_str(), 0)) {
                        let _ = iface_sock.set_broadcast(true);
                        let _ =
                            iface_sock.send_to(&payload, ("255.255.255.255", DISCOVERY_UDP_PORT));
                        if let Some(bcast) = subnet_broadcast(ip) {
                            let _ =
                                iface_sock.send_to(&payload, (bcast.as_str(), DISCOVERY_UDP_PORT));
                            eprintln!(
                                "[SLYD_NET] UDP beacon broadcast -> {}:{} (via {})",
                                bcast, DISCOVERY_UDP_PORT, ip
                            );
                        }
                    } else if let Some(bcast) = subnet_broadcast(ip) {
                        let _ = s.send_to(&payload, (bcast.as_str(), DISCOVERY_UDP_PORT));
                        eprintln!(
                            "[SLYD_NET] UDP beacon broadcast -> {}:{} (fallback)",
                            bcast, DISCOVERY_UDP_PORT
                        );
                    }
                }
            }

            thread::sleep(Duration::from_secs(2));
        }
    });
}

fn register_wlan_peer(state: &SharedState, beacon: DiscoveryBeacon, ip: String) {
    let self_id = state
        .pairing
        .lock()
        .map(|p| p.device_id.clone())
        .unwrap_or_default();
    if beacon.device_id == self_id {
        return;
    }

    let paired = state
        .pairing
        .lock()
        .map(|p| p.paired_devices.iter().any(|d| d.id == beacon.device_id))
        .unwrap_or(false);

    let peer_name = beacon
        .device_name
        .or(beacon.name)
        .unwrap_or_else(|| ip.clone());

    let peer = DiscoveredPeer {
        id: beacon.device_id.clone(),
        name: peer_name,
        transport: "wlan".to_string(),
        ip: Some(ip),
        port: Some(beacon.port),
        bt_address: None,
        paired,
        last_seen: now_epoch_secs(),
    };

    if let Ok(mut peers) = state.peers.lock() {
        peers.insert(beacon.device_id, peer);
    }
    let _ = state.app_handle.emit("peers-updated", ());
}

fn prune_stale_peers(state: &SharedState) {
    let now = now_epoch_secs();
    let mut changed = false;
    if let Ok(mut peers) = state.peers.lock() {
        let before = peers.len();
        peers.retain(|_, p| {
            if p.transport == "wlan" {
                now.saturating_sub(p.last_seen) <= PEER_TTL_SECS
            } else {
                true
            }
        });
        changed = peers.len() != before;
    }
    if changed {
        let _ = state.app_handle.emit("peers-updated", ());
    }
}
