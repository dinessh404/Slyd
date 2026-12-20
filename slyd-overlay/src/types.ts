export type ItemKind = "file" | "url" | "text";

export interface QueueItem {
  id: string;
  kind: ItemKind;
  label: string;
  value: string;
  size?: number;
  selected: boolean;
}

export interface HistoryEntry {
  id: string;
  kind: ItemKind;
  label: string;
  value: string;
  size?: number;
  sentAt: number;
}

export interface DroppedFileInfo {
  path: string;
  name: string;
  size: number;
  isDir: boolean;
}

export interface PairingInfo {
  deviceId: string;
  deviceName: string;
  pin: string;
  port: number;
  ips: string[];
}

export interface PairedDevice {
  id: string;
  name: string;
  token: string;
  pairedAt: number;
  lastIp?: string;
  lastPort?: number;
  btAddress?: string;
}

export interface DiscoveredPeer {
  id: string;
  name: string;
  transport: "wlan" | "bluetooth";
  ip?: string;
  port?: number;
  btAddress?: string;
  paired: boolean;
  lastSeen: number;
}

export interface TransferProgressPayload {
  peerId: string;
  sentBytes: number;
  totalBytes: number;
  percent: number;
  speedBps: number;
  transport: "wlan" | "bluetooth";
  itemIndex: number;
  totalItems: number;
}

export interface IncomingTransferPayload {
  kind: ItemKind;
  label: string;
  value: string;
  size?: number;
  fromName: string;
  transport: string;
}

export interface MirroredNotification {
  id: string;
  deviceId: string;
  deviceName: string;
  packageName: string;
  appName: string;
  title: string;
  text: string;
  otp?: string;
  postTime: number;
}
