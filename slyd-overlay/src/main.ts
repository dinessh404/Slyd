import { open } from "@tauri-apps/plugin-dialog";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { getCurrentWebviewWindow } from "@tauri-apps/api/webviewWindow";
import { openPath, openUrl, revealItemInDir } from "@tauri-apps/plugin-opener";
import QRCode from "qrcode";
import { CarEngineAudio } from "./audio/carEngine";
import {
  appendHistory,
  clearHistory,
  filterHistory,
  formatBytes,
  formatTime,
  loadHistory,
} from "./history";
import type {
  DiscoveredPeer,
  DroppedFileInfo,
  HistoryEntry,
  IncomingTransferPayload,
  MirroredNotification,
  PairedDevice,
  PairingInfo,
  QueueItem,
  TransferProgressPayload,
} from "./types";

const AUTOHIDE_STORAGE_KEY = "slyd_autohide_v1";
const appWindow = getCurrentWebviewWindow();
const carEngine = new CarEngineAudio();

interface AppState {
  alwaysOnTop: boolean;
  autoHideOnSend: boolean;
  view: "compose" | "transfer" | "history" | "notifications";
  pairOpen: boolean;
  dragging: boolean;
  queue: QueueItem[];
  history: HistoryEntry[];
  notifications: MirroredNotification[];
  muteToasts: boolean;
  historyQuery: string;
  pairingInfo: PairingInfo | null;
  pairQrSvg: string;
  pairQrKey: string;
  pairedDevices: PairedDevice[];
  peers: DiscoveredPeer[];
  selectedPeerId: string;
  transferItems: QueueItem[];
  transferProgress: number;
  transferSpeedBps: number;
  transferTransport: "wlan" | "bluetooth";
  transferDone: boolean;
  deliveryStatus: "idle" | "sending" | "pulling" | "received" | "failed";
  deliveryPercent: number;
  lastSendBatch: { peerId: string; filePaths: string[]; texts: string[] } | null;
  statusText: string;
  statusTone: "neutral" | "ok" | "err";
}

function loadAutoHide(): boolean {
  try {
    return localStorage.getItem(AUTOHIDE_STORAGE_KEY) === "true";
  } catch {
    return false;
  }
}

const state: AppState = {
  alwaysOnTop: true,
  autoHideOnSend: loadAutoHide(),
  view: "compose",
  pairOpen: false,
  dragging: false,
  queue: [],
  history: loadHistory(),
  notifications: [],
  muteToasts: false,
  historyQuery: "",
  pairingInfo: null,
  pairQrSvg: "",
  pairQrKey: "",
  pairedDevices: [],
  peers: [],
  selectedPeerId: "all",
  transferItems: [],
  transferProgress: 0,
  transferSpeedBps: 0,
  transferTransport: "wlan",
  transferDone: false,
  deliveryStatus: "idle",
  deliveryPercent: 0,
  lastSendBatch: null,
  statusText: "Ready · Alt+S toggles · Esc hides",
  statusTone: "neutral",
};

let transferTimer: number | null = null;
let transferFadeTriggered = false;
let statusDismissTimer: number | null = null;

function makeId(): string {
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 7)}`;
}

function isLikelyUrl(value: string): boolean {
  return /^https?:\/\/\S+$/i.test(value);
}

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

function readSpeedBps(payload: { speedBps?: number; speed_bps?: number }): number {
  const speed = payload.speedBps ?? payload.speed_bps ?? 0;
  return Number.isFinite(speed) && speed > 0 ? speed : 0;
}

function setStatus(text: string, tone: AppState["statusTone"] = "neutral"): void {
  if (statusDismissTimer !== null) {
    window.clearTimeout(statusDismissTimer);
    statusDismissTimer = null;
  }
  state.statusText = text;
  state.statusTone = tone;
  const el = document.getElementById("status-bar");
  if (el) {
    el.textContent = text;
    el.className = `status ${tone === "neutral" ? "" : tone}`.trim();
  }
  if (tone === "err" || tone === "ok") {
    statusDismissTimer = window.setTimeout(() => {
      statusDismissTimer = null;
      state.statusText = "Ready · Alt+S toggles · Esc hides";
      state.statusTone = "neutral";
      const bar = document.getElementById("status-bar");
      if (bar) {
        bar.textContent = state.statusText;
        bar.className = "status";
      }
    }, 3000);
  }
}

function stopTransferTimer(): void {
  if (transferTimer !== null) {
    window.clearInterval(transferTimer);
    transferTimer = null;
  }
}

function formatSpeed(bps: number): string {
  if (bps <= 0) return "0 KB/s";
  if (bps >= 1024 * 1024) {
    return `${(bps / (1024 * 1024)).toFixed(1)} MB/s`;
  }
  if (bps >= 1024) {
    return `${Math.round(bps / 1024)} KB/s`;
  }
  return `${bps} B/s`;
}

function renderSpeedometer(speedBps: number, transport: "wlan" | "bluetooth"): string {
  const maxBps = transport === "bluetooth" ? 250 * 1024 : 40 * 1024 * 1024;
  const ratio = Math.min(1, Math.max(0, speedBps / maxBps));
  // Semicircle path length for r=18 is pi * 18 ≈ 56.55
  const arcLen = 56.55;
  const offset = (arcLen * (1 - ratio)).toFixed(2);
  const transportLabel = transport === "bluetooth" ? "BT RFCOMM" : "WLAN";

  return `
    <div class="speedometer-card">
      <div class="speed-gauge-wrap">
        <svg class="speed-arc-svg" viewBox="0 0 48 28" aria-hidden="true">
          <defs>
            <linearGradient id="slydSpeedGrad" x1="0%" y1="0%" x2="100%" y2="0%">
              <stop offset="0%" stop-color="#0ea572" />
              <stop offset="100%" stop-color="#6d4aff" />
            </linearGradient>
          </defs>
          <path class="speed-arc-track" d="M 6 24 A 18 18 0 0 1 42 24" />
          <path
            class="speed-arc-fill"
            d="M 6 24 A 18 18 0 0 1 42 24"
            stroke="url(#slydSpeedGrad)"
            stroke-dasharray="${arcLen}"
            stroke-dashoffset="${offset}"
          />
        </svg>
        <div class="speed-readout">
          <span class="speed-value">${formatSpeed(speedBps)}</span>
          <span class="speed-caption">Throughput · ${transportLabel}</span>
        </div>
      </div>
      <span class="badge">${Math.round(ratio * 100)}% RPM</span>
    </div>
  `;
}

function hideOverlayCleanly(): void {
  stopTransferTimer();
  carEngine.stopImmediate();
  state.pairOpen = false;
  if (state.view === "transfer") {
    state.view = "compose";
    state.transferItems = [];
    state.transferProgress = 0;
    state.transferSpeedBps = 0;
    state.transferDone = false;
    state.deliveryStatus = "idle";
    state.deliveryPercent = 0;
  }
  void appWindow.hide();
}

function getActivePeer(): DiscoveredPeer | null {
  const discovered = state.peers.find((p) => p.paired);
  if (discovered) return discovered;
  const paired = state.pairedDevices[0];
  if (!paired) return null;
  return {
    id: paired.id,
    name: paired.name,
    transport: "wlan",
    btAddress: paired.btAddress,
    paired: true,
    lastSeen: 0,
  };
}

function renderConnectionBar(): string {
  const active = getActivePeer();
  let pillClass = "searching";
  let pillText = "Searching…";
  if (active) {
    pillClass = active.transport;
    const label = active.transport === "wlan" ? "WLAN" : "Bluetooth";
    pillText = `Connected · ${label} (${escapeHtml(active.name)})`;
  }

  const targetOptions =
    state.pairedDevices.length > 0
      ? `<select id="peer-select" class="peer-select" title="Target paired device">
          <option value="all" ${state.selectedPeerId === "all" ? "selected" : ""}>All Paired (${state.pairedDevices.length})</option>
          ${state.pairedDevices
        .map(
          (d) =>
            `<option value="${escapeHtml(d.id)}" ${state.selectedPeerId === d.id ? "selected" : ""
            }>${escapeHtml(d.name)}</option>`
        )
        .join("")}
        </select>`
      : "";

  return `
    <div class="conn-bar">
      <div class="conn-pill ${pillClass}">
        <span class="conn-dot"></span>
        <span>${pillText}</span>
      </div>
      <div style="display:flex;align-items:center;gap:5px;">
        ${targetOptions}
        <button
          id="pair-btn"
          class="btn btn-sm ${state.pairOpen ? "btn-primary" : ""}"
          type="button"
          title="Pair Android device"
        >Pair</button>
      </div>
    </div>
  `;
}

function renderPairPopover(): string {
  if (!state.pairOpen) return "";
  const info = state.pairingInfo;
  const primaryIp = info?.ips[0] ?? "";
  const endpoints =
    info && info.ips.length > 0
      ? info.ips.map((ip) => `${ip}:${info.port}`).join(" · ")
      : `Port ${info?.port ?? 47821} (waiting for network)`;

  const qrBlock = state.pairQrSvg
    ? `<div class="pair-qr-box" title="Scan in SLYD Android">${state.pairQrSvg}</div>`
    : `<div class="pair-qr-box" style="font-size:11px;color:var(--muted);">Waiting for LAN IP…</div>`;

  return `
    <div class="pair-popover" role="dialog" aria-label="Device Pairing">
      <div class="pair-header">
        <span>Pair with Android</span>
        <button id="close-pair-btn" class="remove-btn" type="button" aria-label="Close">×</button>
      </div>
      <div style="display:flex;align-items:center;gap:10px;justify-content:center;margin:6px 0;">
        ${qrBlock}
        <div class="pair-pin-box" style="flex:1;">
          <span style="font-size:10px;color:var(--muted);">Scan QR or enter PIN</span>
          <span class="pair-pin-code">${escapeHtml(info?.pin ?? "------")}</span>
          <span style="font-size:10px;color:var(--muted);font-family:monospace;">${escapeHtml(primaryIp || "No LAN")}</span>
        </div>
      </div>
      <div class="pair-endpoints">${escapeHtml(endpoints)}</div>
      <div class="section-header">
        <span>Paired devices (${state.pairedDevices.length})</span>
      </div>
      <div class="paired-list">
        ${state.pairedDevices.length === 0
      ? `<div style="font-size:11px;color:var(--muted);">No paired devices yet.</div>`
      : state.pairedDevices
        .map(
          (dev) => `
              <div class="paired-row">
                <span>${escapeHtml(dev.name)}</span>
                <button
                  class="btn btn-sm"
                  type="button"
                  data-unpair-id="${escapeHtml(dev.id)}"
                >Unpair</button>
              </div>
            `
        )
        .join("")
    }
      </div>
    </div>
  `;
}

function renderRadialTickRing(progress: number): string {
  const totalTicks = 36;
  const litCount = Math.round((progress / 100) * totalTicks);
  const lines: string[] = [];

  for (let i = 0; i < totalTicks; i++) {
    const angle = (i / totalTicks) * Math.PI * 2 - Math.PI / 2;
    const r1 = 92;
    const r2 = i % 3 === 0 ? 102 : 98;
    const x1 = (105 + Math.cos(angle) * r1).toFixed(1);
    const y1 = (105 + Math.sin(angle) * r1).toFixed(1);
    const x2 = (105 + Math.cos(angle) * r2).toFixed(1);
    const y2 = (105 + Math.sin(angle) * r2).toFixed(1);
    const litClass =
      i < litCount ? (i % 2 === 0 ? "lit-mint" : "lit-violet") : "";
    lines.push(
      `<line class="tick-line ${litClass}" x1="${x1}" y1="${y1}" x2="${x2}" y2="${y2}" />`
    );
  }

  return `<svg class="tick-ring" viewBox="0 0 210 210" aria-hidden="true">${lines.join("")}</svg>`;
}

function renderFannedStack(items: QueueItem[]): string {
  const visible = items.slice(0, 4);
  const mid = (visible.length - 1) / 2;

  return visible
    .map((item, idx) => {
      const offset = idx - mid;
      const rotate = offset * 8;
      const tx = offset * 9;
      const ty = Math.abs(offset) * 3;
      return `
        <div
          class="fanned-card"
          style="transform: translate(${tx}px, ${ty}px) rotate(${rotate}deg); z-index: ${idx + 1};"
        >
          <div class="fanned-card-label">${escapeHtml(item.label)}</div>
          <div class="fanned-card-sub">LOCKED · ${item.kind.toUpperCase()}</div>
        </div>
      `;
    })
    .join("");
}

function renderComposeView(): string {
  const selectedCount = state.queue.filter((item) => item.selected).length;

  return `
    ${renderConnectionBar()}

    <div id="dropzone" class="dropzone ${state.dragging ? "dragging" : ""}" role="button" tabindex="0" title="Drop files or click to browse">
      <div class="dropzone-title">Drop files into Slyd</div>
      <div class="dropzone-sub">Drag from Explorer or click to browse</div>
    </div>

    <form id="compose-form" class="compose-row">
      <input
        id="text-input"
        class="text-input"
        type="text"
        placeholder="Paste link or type text..."
        autocomplete="off"
      />
      <button
        id="paste-btn"
        class="btn btn-icon"
        type="button"
        title="Paste"
        aria-label="Paste"
      >
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <rect x="8" y="2" width="8" height="4" rx="1" ry="1" />
          <path d="M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2" />
        </svg>
      </button>
      <button class="btn" type="submit">Add</button>
    </form>

    <div class="section-header">
      <span>Cards (${selectedCount}/${state.queue.length} selected)</span>
      <label class="toggle-label" title="Hide overlay after clicking Done">
        <input id="autohide-toggle" type="checkbox" ${state.autoHideOnSend ? "checked" : ""} />
        Auto-hide
      </label>
    </div>

    <div class="list">
      ${state.queue.length === 0
      ? `<div class="empty-state">Queue is empty. Drop files, paste clipboard, or add text/URLs above.</div>`
      : state.queue
        .map(
          (item) => `
            <div
              class="card-sheet-item ${item.selected ? "selected" : ""}"
              data-toggle-id="${item.id}"
            >
              <div class="item-meta">
                <div class="item-title" title="${escapeHtml(item.value)}">${escapeHtml(item.label)}</div>
                <div class="item-sub">
                  <span class="lock-badge">LOCKED</span>
                  <span class="badge">${item.kind}</span>
                  ${item.size !== undefined ? `<span>${formatBytes(item.size)}</span>` : ""}
                </div>
              </div>
              <button
                class="remove-btn"
                type="button"
                data-remove-id="${item.id}"
                title="Remove card"
                aria-label="Remove card"
              >×</button>
            </div>
          `
        )
        .join("")
    }
    </div>

    <div class="footer">
      <div id="status-bar" class="status">${escapeHtml(state.statusText)}</div>
      <button
        id="send-btn"
        class="btn btn-primary"
        type="button"
        ${selectedCount === 0 ? "disabled" : ""}
      >Send${selectedCount > 0 ? ` (${selectedCount})` : ""}</button>
    </div>
  `;
}

function renderTransferView(): string {
  const total = state.transferItems.length;
  const completedItems = Math.min(
    total,
    Math.floor((state.transferProgress / 100) * total)
  );

  const deliveryBadge =
    state.deliveryStatus === "sending"
      ? "Sending…"
      : state.deliveryStatus === "pulling"
        ? `Pulling (${state.deliveryPercent}%)…`
        : state.deliveryStatus === "received"
          ? "✓ Received on mobile"
          : state.deliveryStatus === "failed"
            ? "✗ Failed"
            : state.transferDone
              ? "Transfer sealed"
              : "Streaming cipher...";

  const retryBtnHtml =
    state.deliveryStatus === "failed" && state.lastSendBatch
      ? `<button id="retry-send-btn" class="btn btn-sm" type="button" style="margin-right:6px;">Send Again</button>`
      : "";

  return `
    <div class="transfer-stage">
      <div class="rays-layer" aria-hidden="true">
        <div class="ray ray-mint"></div>
        <div class="ray ray-violet"></div>
      </div>

      <div class="ring-stage">
        ${renderRadialTickRing(state.transferProgress)}
        <div class="fanned-stack">
          ${renderFannedStack(state.transferItems)}
        </div>
      </div>

      <div class="transfer-metrics">
        ${renderSpeedometer(state.transferSpeedBps, state.transferTransport)}
        <div class="live-counter-row">
          <span id="live-counter" class="live-counter">${completedItems} / ${total}</span>
          <span id="live-percent" class="live-sub">${state.transferProgress}% · ${escapeHtml(deliveryBadge)}</span>
        </div>
        <div class="progress-track">
          <div id="progress-fill" class="progress-fill" style="width: ${state.transferProgress}%"></div>
        </div>
      </div>
    </div>

    <div class="footer">
      <div id="status-bar" class="status">${escapeHtml(state.statusText)}</div>
      <div style="display:flex;align-items:center;">
        ${retryBtnHtml}
        <button
          id="done-btn"
          class="btn btn-primary"
          type="button"
        >${state.transferDone ? "Done" : "Finish & Done"}</button>
      </div>
    </div>
  `;
}

function renderHistoryView(): string {
  const filtered = filterHistory(state.history, state.historyQuery);

  return `
    <div class="compose-row">
      <input
        id="history-search"
        class="text-input"
        type="text"
        placeholder="Search history..."
        value="${escapeHtml(state.historyQuery)}"
        autocomplete="off"
      />
      <button
        id="clear-history-btn"
        class="btn"
        type="button"
        ${state.history.length === 0 ? "disabled" : ""}
      >Clear</button>
    </div>

    <div class="section-header">
      <span>History (${filtered.length}/${state.history.length} · max 50)</span>
    </div>

    <div class="list">
      ${filtered.length === 0
      ? `<div class="empty-state">${state.history.length === 0
        ? "No transfers logged yet."
        : "No history items match your search."
      }</div>`
      : filtered
        .map(
          (entry) => `
            <div class="card-sheet-item" ${entry.kind === "file" ? `data-open-file="${escapeHtml(entry.value)}"` : ""
            }>
              <div class="item-meta">
                <div class="item-title" title="${escapeHtml(entry.value)}">${escapeHtml(entry.label)}</div>
                <div class="item-sub">
                  <span class="badge">${entry.kind}</span>
                  ${entry.size !== undefined ? `<span>${formatBytes(entry.size)}</span>` : ""}
                  <span>${formatTime(entry.sentAt)}</span>
                </div>
              </div>
              <div style="display:flex;gap:4px;">
                ${entry.kind === "file"
              ? `<button
                        class="btn btn-sm"
                        type="button"
                        data-open-file="${escapeHtml(entry.value)}"
                        title="Open file"
                      >Open</button>
                      <button
                        class="btn btn-sm"
                        type="button"
                        data-reveal-file="${escapeHtml(entry.value)}"
                        title="Show in folder"
                      >Folder</button>`
              : entry.kind === "url"
                ? `<button
                        class="btn btn-sm"
                        type="button"
                        data-open-url="${escapeHtml(entry.value)}"
                        title="Open link"
                      >Open</button>`
                : ""
            }
                <button
                  class="btn btn-sm"
                  type="button"
                  data-copy-value="${escapeHtml(entry.value)}"
                  title="Copy value"
                >Copy</button>
              </div>
            </div>
          `
        )
        .join("")
    }
    </div>

    <div class="footer">
      <div id="status-bar" class="status">${escapeHtml(state.statusText)}</div>
      <button id="back-compose-btn" class="btn" type="button">Back</button>
    </div>
  `;
}

function formatRelativeTime(epochMs: number): string {
  const diffSec = Math.max(0, Math.floor((Date.now() - epochMs) / 1000));
  if (diffSec < 60) return `${diffSec}s ago`;
  const diffMin = Math.floor(diffSec / 60);
  if (diffMin < 60) return `${diffMin}m ago`;
  const diffHr = Math.floor(diffMin / 60);
  if (diffHr < 24) return `${diffHr}h ago`;
  return formatTime(epochMs);
}

function renderNotificationsView(): string {
  return `
    <div class="section-header">
      <span>Notifications (${state.notifications.length})</span>
      <div style="display:flex;align-items:center;gap:6px;">
        <label class="toggle-label" title="Mute Windows toast popups">
          <input id="mute-toasts-toggle" type="checkbox" ${state.muteToasts ? "checked" : ""} />
          Mute Toasts
        </label>
        <button
          id="clear-notifs-btn"
          class="btn btn-sm"
          type="button"
          ${state.notifications.length === 0 ? "disabled" : ""}
        >Clear</button>
      </div>
    </div>

    <div class="list">
      ${state.notifications.length === 0
      ? `<div class="empty-state">No mirrored phone notifications yet.</div>`
      : state.notifications
        .map(
          (n) => `
            <div class="card-sheet-item">
              <div class="item-meta">
                <div class="item-sub">
                  <span class="badge">${escapeHtml(n.appName)}</span>
                  <span>${escapeHtml(n.deviceName)} · ${formatRelativeTime(n.postTime)}</span>
                </div>
                ${n.title
              ? `<div class="item-title" title="${escapeHtml(n.title)}">${escapeHtml(n.title)}</div>`
              : ""
            }
                <div style="font-size:11.5px;color:var(--muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;" title="${escapeHtml(n.text)}">${escapeHtml(n.text)}</div>
              </div>
              <div style="display:flex;gap:4px;">
                ${n.otp
              ? `<button
                        class="btn btn-sm btn-primary"
                        type="button"
                        data-copy-otp="${escapeHtml(n.otp)}"
                        title="Copy OTP ${escapeHtml(n.otp)}"
                      >Copy OTP</button>`
              : ""
            }
                <button
                  class="btn btn-sm"
                  type="button"
                  data-copy-notif="${escapeHtml(n.title ? `${n.title}: ${n.text}` : n.text)}"
                  title="Copy notification"
                >Copy</button>
              </div>
            </div>
          `
        )
        .join("")
    }
    </div>

    <div class="footer">
      <div id="status-bar" class="status">${escapeHtml(state.statusText)}</div>
      <button id="back-compose-btn" class="btn" type="button">Back</button>
    </div>
  `;
}

function render(): void {
  const root = document.getElementById("app");
  if (!root) return;

  const muted = carEngine.isMuted();
  const bodyHtml =
    state.view === "compose"
      ? renderComposeView()
      : state.view === "transfer"
        ? renderTransferView()
        : state.view === "notifications"
          ? renderNotificationsView()
          : renderHistoryView();

  root.innerHTML = `
    <div class="shell">
      <header class="topbar">
        <div class="drag-handle" data-tauri-drag-region>
          <span class="brand-dot" data-tauri-drag-region></span>
          <span class="brand-title" data-tauri-drag-region>Slyd</span>
          <span class="shortcut-hint" data-tauri-drag-region>Alt+S</span>
        </div>
        <div class="topbar-actions">
          <button
            id="mute-btn"
            class="icon-btn ${!muted ? "active" : ""}"
            type="button"
            title="${muted ? "Unmute engine audio" : "Mute engine audio"}"
            aria-label="${muted ? "Unmute engine audio" : "Mute engine audio"}"
            aria-pressed="${muted}"
          >
            ${muted
      ? `<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                    <polygon points="11 5 6 9 2 9 2 15 6 15 11 19 11 5" />
                    <line x1="22" y1="9" x2="16" y2="15" />
                    <line x1="16" y1="9" x2="22" y2="15" />
                  </svg>`
      : `<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                    <polygon points="11 5 6 9 2 9 2 15 6 15 11 19 11 5" />
                    <path d="M15.54 8.46a5 5 0 0 1 0 7.07" />
                    <path d="M19.07 4.93a10 10 0 0 1 0 14.14" />
                  </svg>`
    }
          </button>
          <button
            id="pin-btn"
            class="icon-btn ${state.alwaysOnTop ? "active" : ""}"
            type="button"
            title="Pin on top"
            aria-label="Pin on top"
            aria-pressed="${state.alwaysOnTop}"
          >
            <svg width="13" height="13" viewBox="0 0 24 24" fill="${state.alwaysOnTop ? "currentColor" : "none"}" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M12 17v5" />
              <path d="M9 10.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H8a2 2 0 0 0 0 4 1 1 0 0 1 1 1z" />
            </svg>
          </button>
          <button
            id="notifs-btn"
            class="icon-btn ${state.view === "notifications" ? "active" : ""}"
            type="button"
            title="Phone Notifications"
          >Notifs (${state.notifications.length})</button>
          <button
            id="history-btn"
            class="icon-btn ${state.view === "history" ? "active" : ""}"
            type="button"
            title="Toggle history"
          >History (${state.history.length})</button>
          <button
            id="hide-btn"
            class="icon-btn"
            type="button"
            title="Hide overlay (Esc)"
          >✕</button>
        </div>
      </header>
      ${renderPairPopover()}
      <main class="content">${bodyHtml}</main>
    </div>
  `;

  bindEvents();
  setStatus(state.statusText, state.statusTone);
}

async function startTransfer(): Promise<void> {
  const selected = state.queue.filter((item) => item.selected);
  if (selected.length === 0) return;

  stopTransferTimer();
  transferFadeTriggered = false;
  state.pairOpen = false;
  state.transferItems = selected;
  state.transferProgress = 0;
  state.transferSpeedBps = 0;
  state.transferTransport = getActivePeer()?.transport ?? "wlan";
  state.transferDone = false;
  state.deliveryStatus = "sending";
  state.deliveryPercent = 0;
  state.view = "transfer";
  state.statusText = `Engine running · sending ${selected.length} ${selected.length === 1 ? "card" : "cards"
    }`;
  state.statusTone = "neutral";

  carEngine.startCar();
  render();

  const activePeer = getActivePeer();
  const targetPeerId =
    state.selectedPeerId !== "all" &&
      state.pairedDevices.some((d) => d.id === state.selectedPeerId)
      ? state.selectedPeerId
      : state.pairedDevices.length > 0
        ? "all"
        : activePeer?.id ?? null;

  if (targetPeerId) {
    try {
      const filePaths = selected
        .filter((item) => item.kind === "file" && (item.value.includes("\\") || item.value.includes("/")))
        .map((item) => item.value);
      const texts = selected
        .filter((item) => item.kind !== "file")
        .map((item) => item.value);

      state.lastSendBatch = { peerId: targetPeerId, filePaths, texts };
      state.deliveryStatus = "sending";
      state.deliveryPercent = 0;
      state.transferProgress = 0;
      state.transferDone = false;

      if (filePaths.length > 0) {
        await invoke<string>("send_to_peer", {
          peerId: targetPeerId,
          payloadType: "file",
          textOrPaths: filePaths,
        });
      }
      if (texts.length > 0) {
        await invoke<string>("send_to_peer", {
          peerId: targetPeerId,
          payloadType: "text",
          textOrPaths: texts,
        });
      }

      // NEVER fake "received" here — wait strictly for outbox-ack from Android
      state.statusText = "Sending… waiting for phone ack";
      state.statusTone = "neutral";
      render();
      return;
    } catch (err) {
      carEngine.slowlyTurnOff(1.2);
      state.transferDone = true;
      state.deliveryStatus = "failed";
      state.statusText = `✗ Failed: ${String(err)}`;
      state.statusTone = "err";
      render();
      return;
    }
  }

  // Fallback local queue logging animation when no remote peer is paired/online
  transferTimer = window.setInterval(() => {
    state.transferProgress = Math.min(100, state.transferProgress + 5);
    const simSpeed =
      state.transferProgress >= 100
        ? 0
        : Math.round((14 + Math.sin(state.transferProgress * 0.12) * 8) * 1024 * 1024);
    state.transferSpeedBps = simSpeed;
    carEngine.setSpeed(simSpeed, state.transferTransport);
    if (state.transferProgress >= 100) {
      stopTransferTimer();
      state.transferDone = true;
      state.statusText = "Local transfer logged · engine winding down";
      state.statusTone = "ok";
    }
    render();
  }, 90);
}

function completeTransfer(): void {
  stopTransferTimer();
  if (!transferFadeTriggered) {
    transferFadeTriggered = true;
    carEngine.slowlyTurnOff(2.2);
  }

  const sentIds = new Set(state.transferItems.map((item) => item.id));
  const count = state.transferItems.length;
  state.history = appendHistory(state.transferItems);
  state.queue = state.queue.filter((item) => !sentIds.has(item.id));
  state.transferItems = [];
  state.transferProgress = 0;
  state.transferSpeedBps = 0;
  state.transferDone = false;
  state.deliveryStatus = "idle";
  state.deliveryPercent = 0;
  state.view = "compose";
  state.statusText = `Logged ${count} ${count === 1 ? "item" : "items"} to history`;
  state.statusTone = "ok";
  render();

  if (state.autoHideOnSend) {
    window.setTimeout(() => {
      void appWindow.hide();
    }, 350);
  }
}

async function refreshNetworkState(): Promise<void> {
  try {
    const [pairingInfo, pairedDevices, peers, notifications, muteToasts] = await Promise.all([
      invoke<PairingInfo>("get_pairing_info"),
      invoke<PairedDevice[]>("get_paired_devices"),
      invoke<DiscoveredPeer[]>("get_discovered_peers"),
      invoke<MirroredNotification[]>("get_notifications"),
      invoke<boolean>("get_mute_toasts"),
    ]);
    state.pairingInfo = pairingInfo;
    state.pairedDevices = pairedDevices;
    state.peers = peers;
    state.notifications = notifications;
    state.muteToasts = muteToasts;

    const primaryIp = pairingInfo.ips[0] ?? "";
    const qrPayload = JSON.stringify({
      app: "SLYD",
      name: pairingInfo.deviceName,
      ip: primaryIp,
      port: pairingInfo.port,
      pin: pairingInfo.pin,
    });
    if (primaryIp && qrPayload !== state.pairQrKey) {
      state.pairQrKey = qrPayload;
      try {
        state.pairQrSvg = await QRCode.toString(qrPayload, {
          type: "svg",
          margin: 1,
          width: 112,
          color: { dark: "#111111", light: "#ffffff" },
        });
      } catch {
        state.pairQrSvg = "";
      }
    }

    if (state.view === "compose" || state.view === "notifications" || state.pairOpen) {
      render();
    }
  } catch {
    // Ignore transient startup errors
  }
}

function bindEvents(): void {
  document.getElementById("mute-btn")?.addEventListener("click", () => {
    const nextMuted = !carEngine.isMuted();
    carEngine.setMuted(nextMuted);
    if (nextMuted) {
      carEngine.stopImmediate();
    }
    render();
  });

  document.getElementById("pin-btn")?.addEventListener("click", async () => {
    const next = !state.alwaysOnTop;
    try {
      await appWindow.setAlwaysOnTop(next);
      state.alwaysOnTop = next;
      state.statusText = next ? "Pinned on top" : "Unpinned";
      state.statusTone = "neutral";
      render();
    } catch (err) {
      setStatus(`Pin failed: ${String(err)}`, "err");
    }
  });

  document.getElementById("notifs-btn")?.addEventListener("click", () => {
    state.pairOpen = false;
    if (state.view === "transfer") {
      stopTransferTimer();
      carEngine.stopImmediate();
      state.transferItems = [];
      state.transferProgress = 0;
      state.transferDone = false;
    }
    state.view = state.view === "notifications" ? "compose" : "notifications";
    render();
  });

  document.getElementById("mute-toasts-toggle")?.addEventListener("change", async (e) => {
    const muted = (e.target as HTMLInputElement).checked;
    state.muteToasts = muted;
    await invoke("set_mute_toasts", { muted });
  });

  document.getElementById("clear-notifs-btn")?.addEventListener("click", async () => {
    await invoke("clear_notifications");
    state.notifications = [];
    render();
  });

  document.querySelectorAll<HTMLButtonElement>("[data-copy-otp]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const otp = btn.dataset.copyOtp ?? "";
      try {
        await navigator.clipboard.writeText(otp);
        setStatus(`Copied OTP ${otp}`, "ok");
      } catch {
        setStatus("Copy failed", "err");
      }
    });
  });

  document.querySelectorAll<HTMLButtonElement>("[data-copy-notif]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const text = btn.dataset.copyNotif ?? "";
      try {
        await navigator.clipboard.writeText(text);
        setStatus("Copied notification", "ok");
      } catch {
        setStatus("Copy failed", "err");
      }
    });
  });

  document.getElementById("history-btn")?.addEventListener("click", () => {
    state.pairOpen = false;
    if (state.view === "transfer") {
      stopTransferTimer();
      carEngine.stopImmediate();
      state.transferItems = [];
      state.transferProgress = 0;
      state.transferDone = false;
    }
    state.view = state.view === "history" ? "compose" : "history";
    render();
  });

  document.getElementById("back-compose-btn")?.addEventListener("click", () => {
    state.view = "compose";
    render();
  });

  document.getElementById("hide-btn")?.addEventListener("click", () => {
    hideOverlayCleanly();
  });

  document.getElementById("peer-select")?.addEventListener("change", (e) => {
    state.selectedPeerId = (e.target as HTMLSelectElement).value;
  });

  document.getElementById("pair-btn")?.addEventListener("click", () => {
    state.pairOpen = !state.pairOpen;
    if (state.pairOpen) {
      void refreshNetworkState();
    }
    render();
  });

  document.getElementById("retry-send-btn")?.addEventListener("click", async () => {
    const batch = state.lastSendBatch;
    if (!batch) return;
    state.deliveryStatus = "sending";
    state.deliveryPercent = 0;
    state.transferProgress = 0;
    state.transferSpeedBps = 0;
    state.transferDone = false;
    state.statusText = "Sending again…";
    state.statusTone = "neutral";
    render();
    try {
      if (batch.filePaths.length > 0) {
        await invoke<string>("send_to_peer", {
          peerId: batch.peerId,
          payloadType: "file",
          textOrPaths: batch.filePaths,
        });
      }
      if (batch.texts.length > 0) {
        await invoke<string>("send_to_peer", {
          peerId: batch.peerId,
          payloadType: "text",
          textOrPaths: batch.texts,
        });
      }
    } catch (err) {
      state.deliveryStatus = "failed";
      state.transferDone = true;
      state.statusText = `✗ Retry failed: ${String(err)}`;
      state.statusTone = "err";
      render();
    }
  });

  document.getElementById("close-pair-btn")?.addEventListener("click", () => {
    state.pairOpen = false;
    render();
  });

  document.querySelectorAll<HTMLButtonElement>("[data-unpair-id]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const deviceId = btn.dataset.unpairId;
      if (!deviceId) return;
      try {
        state.pairedDevices = await invoke<PairedDevice[]>("unpair_device", { deviceId });
        await refreshNetworkState();
      } catch (err) {
        setStatus(`Unpair failed: ${String(err)}`, "err");
      }
    });
  });

    const pickFilesWithDialog = async () => {
    const selected = await open({
      multiple: true,
      directory: false,
    });
    if (!selected) return;
    const paths = Array.isArray(selected) ? selected : [selected];
    await handleDroppedPaths(paths);
  };

  document.getElementById("dropzone")?.addEventListener("click", () => {
    void pickFilesWithDialog();
  });

  document.getElementById("dropzone")?.addEventListener("keydown", (e) => {
    if (e.key === "Enter" || e.key === " ") {
      e.preventDefault();
      void pickFilesWithDialog();
    }
  });

  document.getElementById("dropzone")?.addEventListener("dragover", (e) => {
    e.preventDefault();
  });

  document.getElementById("dropzone")?.addEventListener("drop", (e) => {
    e.preventDefault();
  });
document.getElementById("compose-form")?.addEventListener("submit", (e) => {
    e.preventDefault();
    const input = document.getElementById("text-input") as HTMLInputElement | null;
    const raw = input?.value.trim() ?? "";
    if (!raw) return;

    const kind = isLikelyUrl(raw) ? "url" : "text";
    state.queue.push({
      id: makeId(),
      kind,
      label: raw,
      value: raw,
      selected: true,
    });
    state.statusText = `Added ${kind} card`;
    state.statusTone = "neutral";
    render();
    (document.getElementById("text-input") as HTMLInputElement | null)?.focus();
  });

  document.getElementById("paste-btn")?.addEventListener("click", async () => {
    try {
      const clip = (await navigator.clipboard.readText()).trim();
      if (!clip) {
        setStatus("Clipboard is empty", "neutral");
        return;
      }
      const kind = isLikelyUrl(clip) ? "url" : "text";
      state.queue.push({
        id: makeId(),
        kind,
        label: clip,
        value: clip,
        selected: true,
      });
      state.statusText = `Pasted ${kind} from clipboard`;
      state.statusTone = "ok";
      render();
    } catch {
      setStatus("Clipboard read unavailable", "err");
    }
  });

  document.getElementById("autohide-toggle")?.addEventListener("change", (e) => {
    const checked = (e.target as HTMLInputElement).checked;
    state.autoHideOnSend = checked;
    try {
      localStorage.setItem(AUTOHIDE_STORAGE_KEY, String(checked));
    } catch {
      // Ignore storage errors
    }
  });

  document.querySelectorAll<HTMLElement>("[data-toggle-id]").forEach((card) => {
    card.addEventListener("click", (e) => {
      if ((e.target as HTMLElement).closest("[data-remove-id]")) return;
      const id = card.dataset.toggleId;
      state.queue = state.queue.map((item) =>
        item.id === id ? { ...item, selected: !item.selected } : item
      );
      render();
    });
  });

  document.querySelectorAll<HTMLButtonElement>("[data-remove-id]").forEach((btn) => {
    btn.addEventListener("click", (e) => {
      e.stopPropagation();
      const id = btn.dataset.removeId;
      state.queue = state.queue.filter((item) => item.id !== id);
      render();
    });
  });

  document.getElementById("send-btn")?.addEventListener("click", () => {
    void startTransfer();
  });

  document.getElementById("done-btn")?.addEventListener("click", () => {
    completeTransfer();
  });

  document.getElementById("history-search")?.addEventListener("input", (e) => {
    const input = e.target as HTMLInputElement;
    const cursor = input.selectionStart ?? input.value.length;
    state.historyQuery = input.value;
    render();
    const nextInput = document.getElementById("history-search") as HTMLInputElement | null;
    if (nextInput) {
      nextInput.focus();
      nextInput.setSelectionRange(cursor, cursor);
    }
  });

  document.querySelectorAll<HTMLElement>("[data-open-file]").forEach((el) => {
    el.addEventListener("click", async (e) => {
      if ((e.target as HTMLElement).closest("[data-reveal-file], [data-copy-value]")) return;
      e.stopPropagation();
      const path = el.dataset.openFile ?? "";
      try {
        await openPath(path);
      } catch {
        try {
          await invoke("open_received_file", { path });
        } catch (err) {
          setStatus(`Open failed: ${String(err)}`, "err");
        }
      }
    });
  });

  document.querySelectorAll<HTMLButtonElement>("[data-reveal-file]").forEach((btn) => {
    btn.addEventListener("click", async (e) => {
      e.stopPropagation();
      const path = btn.dataset.revealFile ?? "";
      try {
        await revealItemInDir(path);
      } catch (err) {
        setStatus(`Reveal failed: ${String(err)}`, "err");
      }
    });
  });

  document.querySelectorAll<HTMLButtonElement>("[data-open-url]").forEach((btn) => {
    btn.addEventListener("click", async (e) => {
      e.stopPropagation();
      const url = btn.dataset.openUrl ?? "";
      try {
        await openUrl(url);
      } catch (err) {
        setStatus(`Open URL failed: ${String(err)}`, "err");
      }
    });
  });

  document.querySelectorAll<HTMLButtonElement>("[data-copy-value]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const value = btn.dataset.copyValue ?? "";
      try {
        await navigator.clipboard.writeText(value);
        setStatus("Copied to clipboard", "ok");
      } catch {
        setStatus("Copy failed", "err");
      }
    });
  });

  document.getElementById("clear-history-btn")?.addEventListener("click", () => {
    state.history = clearHistory();
    state.historyQuery = "";
    state.statusText = "History cleared";
    state.statusTone = "neutral";
    render();
  });
}


async function handleDroppedPaths(paths: string[]): Promise<void> {
  if (paths.length === 0) return;
  try {
    const files = await invoke<DroppedFileInfo[]>("inspect_dropped_files", { paths });
    const existingPaths = new Set(
      state.queue.filter((item) => item.kind === "file").map((item) => item.value)
    );

    let added = 0;
    for (const file of files) {
      if (existingPaths.has(file.path)) continue;
      state.queue.push({
        id: makeId(),
        kind: "file",
        label: file.name,
        value: file.path,
        size: file.size,
        selected: true,
      });
      added += 1;
    }

    state.view = "compose";
    state.statusText =
      added > 0
        ? `Added ${added} ${added === 1 ? "file" : "files"}`
        : "Dropped files already in queue";
    state.statusTone = added > 0 ? "ok" : "neutral";
    render();
  } catch (err) {
    setStatus(`Drop failed: ${String(err)}`, "err");
  }
}

async function init(): Promise<void> {
  render();
  void refreshNetworkState();

  window.addEventListener("keydown", (e) => {
    if (e.key === "Escape") {
      if (state.pairOpen) {
        state.pairOpen = false;
        render();
      } else {
        hideOverlayCleanly();
      }
    }
  });

  window.addEventListener("dragover", (e) => e.preventDefault());
  window.addEventListener("drop", (e) => e.preventDefault());

  await listen("peers-updated", () => {
    void refreshNetworkState();
  });

  await listen<TransferProgressPayload & { speed_bps?: number }>("transfer-progress", (event) => {
    if (state.view !== "transfer") return;
    if (state.deliveryStatus === "received") return;

    const speed = readSpeedBps(event.payload);
    if (speed > 0) {
      state.transferSpeedBps = speed;
      carEngine.setSpeed(speed, state.transferTransport);
    }

    // Let outbox-pulling own the progress bar while waiting for the phone to pull
    if (state.deliveryStatus === "sending" || state.deliveryStatus === "pulling") {
      render();
      return;
    }

    const nextPct = Math.min(100, event.payload.percent);
    if (nextPct < state.transferProgress) return;
    state.transferProgress = nextPct;
    state.transferTransport = event.payload.transport ?? "wlan";
    render();
  });

  await listen<{ id: string; percent: number; speedBps?: number; speed_bps?: number }>("outbox-pulling", (event) => {
    if (state.deliveryStatus === "received") return;
    const nextPct = Math.min(100, event.payload.percent ?? 0);
    if (state.deliveryStatus === "pulling" && nextPct < state.deliveryPercent) return;
    state.deliveryStatus = "pulling";
    state.deliveryPercent = Math.max(state.deliveryPercent, nextPct);
    state.transferProgress = state.deliveryPercent;
    const speed = readSpeedBps(event.payload);
    if (speed > 0) {
      state.transferSpeedBps = speed;
      carEngine.setSpeed(speed, state.transferTransport);
    }
    state.statusText = `Pulling (${state.deliveryPercent}%)…`;
    state.statusTone = "neutral";
    if (state.view === "transfer") {
      render();
    }
  });

  await listen("outbox-ack", () => {
    state.deliveryStatus = "received";
    state.deliveryPercent = 100;
    state.transferProgress = 100;
    state.transferDone = true;
    if (!transferFadeTriggered) {
      transferFadeTriggered = true;
      carEngine.slowlyTurnOff(2.2);
    }
    setStatus("✓ Received on mobile", "ok");
    if (state.view === "transfer") {
      render();
    }
  });

  await listen<{ id: string; error: string }>("outbox-nack", (event) => {
    state.deliveryStatus = "failed";
    state.transferDone = true;
    carEngine.slowlyTurnOff(1.2);
    setStatus(`✗ ${event.payload.error || "Failed on mobile"}`, "err");
    if (state.view === "transfer") {
      render();
    }
  });

  await listen<string>("outbox-timeout", (event) => {
    state.deliveryStatus = "failed";
    state.transferDone = true;
    carEngine.slowlyTurnOff(1.2);
    setStatus(`✗ ${event.payload} (check Windows Firewall port 47821)`, "err");
    if (state.view === "transfer") {
      render();
    }
  });

  await listen<MirroredNotification>("phone-notification", (event) => {
    state.notifications = [event.payload, ...state.notifications].slice(0, 60);
    setStatus(
      event.payload.otp
        ? `[${event.payload.appName}] OTP ${event.payload.otp}`
        : `[${event.payload.appName}] ${event.payload.title || event.payload.text}`,
      "ok"
    );
    if (state.view === "notifications" || state.view === "compose") {
      render();
    }
  });

  await listen<IncomingTransferPayload>("incoming-transfer", (event) => {
    const payload = event.payload;
    const item: QueueItem = {
      id: makeId(),
      kind: payload.kind,
      label: payload.label,
      value: payload.value,
      size: payload.size,
      selected: false,
    };
    state.history = appendHistory([item]);
    state.statusText = `Received ${payload.label} via ${payload.transport.toUpperCase()}`;
    state.statusTone = "ok";
    render();
  });

  await appWindow.onDragDropEvent((event) => {
    if (event.payload.type === "enter" || event.payload.type === "over") {
      if (!state.dragging) {
        state.dragging = true;
        document.getElementById("dropzone")?.classList.add("dragging");
      }
    } else if (event.payload.type === "leave") {
      state.dragging = false;
      document.getElementById("dropzone")?.classList.remove("dragging");
    } else if (event.payload.type === "drop") {
      state.dragging = false;
      document.getElementById("dropzone")?.classList.remove("dragging");
      void handleDroppedPaths(event.payload.paths);
    }
  });
}

void init();