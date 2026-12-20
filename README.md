<div align="center">
  <br />
  <img src="./slyd_logo.png" alt="Slyd" width="96" style="border-radius: 20px;" />
  <h1>SLYD</h1>
  <p><b>AirDrop speed for Windows → Android. Zero cloud. Zero cables.</b></p>
  <p>Press <code>Alt + S</code>, drop a file, and listen to the engine rev while it flies over your LAN.</p>

  <p>
    <a href="https://github.com/dinessh404/Slyd/releases"><b>Download</b></a> &nbsp;·&nbsp;
    <a href="#how-it-works"><b>How It Works</b></a> &nbsp;·&nbsp;
    <a href="#architecture"><b>Architecture</b></a> &nbsp;·&nbsp;
    <a href="#build-from-source"><b>Build from Source</b></a>
  </p>

  <p>
    <img src="https://img.shields.io/badge/Desktop-Tauri%20v2%20%2B%20Rust-F97316?style=for-the-badge&logo=rust&logoColor=white" alt="Tauri v2 + Rust" />
    <img src="https://img.shields.io/badge/Mobile-Kotlin%20Android-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin Android" />
    <img src="https://img.shields.io/badge/Transport-Local%20LAN-22C55E?style=for-the-badge&logo=wifi&logoColor=white" alt="Local LAN" />
    <img src="https://img.shields.io/badge/Audio-Web%20Audio%20Synth-EF4444?style=for-the-badge" alt="Web Audio Synth" />
  </p>
</div>

---

> **Because emailing yourself a file in 2026 feels illegal.**  
> Slyd stays completely out of your way until you hit `Alt + S`, stages files natively in Rust, streams them straight over Wi-Fi to your phone, and keeps a procedural Web Audio engine running until Android confirms the file actually landed.

<br />

## How It Works

```text
  [ Windows: Alt + S ]
          │
          ▼  (Native OS file dialog — zero WebView2 memory bloat)
  [ Rust / Axum Server ] ─────( Local Wi-Fi / HTTP Stream )─────► [ Android Companion ]
          ▲                                                               │
          └──────────( WebSocket Control Channel & Real ACK )─────────────┘
                               │
                               ▼
                [ carEngine.ts winds down ]
