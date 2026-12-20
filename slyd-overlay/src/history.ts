import type { HistoryEntry, QueueItem } from "./types";

const STORAGE_KEY = "slyd_history_v1";
const MAX_HISTORY_ITEMS = 50;

export function loadHistory(): HistoryEntry[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.slice(0, MAX_HISTORY_ITEMS) : [];
  } catch {
    return [];
  }
}

export function appendHistory(items: QueueItem[]): HistoryEntry[] {
  const now = Date.now();
  const additions: HistoryEntry[] = items.map((item) => ({
    id: item.id,
    kind: item.kind,
    label: item.label,
    value: item.value,
    size: item.size,
    sentAt: now,
  }));

  const next = [...additions, ...loadHistory()].slice(0, MAX_HISTORY_ITEMS);
  localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
  return next;
}

export function clearHistory(): HistoryEntry[] {
  localStorage.removeItem(STORAGE_KEY);
  return [];
}

export function filterHistory(entries: HistoryEntry[], query: string): HistoryEntry[] {
  const q = query.trim().toLowerCase();
  if (!q) return entries;
  return entries.filter(
    (entry) =>
      entry.label.toLowerCase().includes(q) ||
      entry.value.toLowerCase().includes(q) ||
      entry.kind.toLowerCase().includes(q)
  );
}

export function formatBytes(bytes?: number): string {
  if (bytes === undefined) return "";
  if (bytes === 0) return "0 B";
  const units = ["B", "KB", "MB", "GB"];
  const idx = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1);
  const value = bytes / Math.pow(1024, idx);
  return `${value >= 10 || idx === 0 ? value.toFixed(0) : value.toFixed(1)} ${units[idx]}`;
}

export function formatTime(timestamp: number): string {
  return new Date(timestamp).toLocaleTimeString([], {
    hour: "2-digit",
    minute: "2-digit",
  });
}
