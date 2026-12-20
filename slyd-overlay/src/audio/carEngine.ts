const MUTE_STORAGE_KEY = "slyd_muted_v1";
const ACTIVE_MASTER_GAIN = 0.85;

interface EngineNodes {
  master: GainNode;
  compressor: DynamicsCompressorNode;
  engineFilter: BiquadFilterNode;
  engineGain: GainNode;
  primaryOsc: OscillatorNode;
  harmonicOsc: OscillatorNode;
  lfoOsc: OscillatorNode;
  lfoGain: GainNode;
  noiseSource: AudioBufferSourceNode;
  noiseFilter: BiquadFilterNode;
  crankOsc: OscillatorNode;
  crankGain: GainNode;
}

export class CarEngineAudio {
  private ctx: AudioContext | null = null;
  private nodes: EngineNodes | null = null;
  private muted: boolean;
  private cleanupTimer: number | null = null;
  private turningOff = false;

  constructor() {
    this.muted = this.loadMuted();
  }

  private loadMuted(): boolean {
    try {
      return localStorage.getItem(MUTE_STORAGE_KEY) === "true";
    } catch {
      return false;
    }
  }

  isMuted(): boolean {
    return this.muted;
  }

  setMuted(muted: boolean): void {
    this.muted = muted;
    try {
      localStorage.setItem(MUTE_STORAGE_KEY, String(muted));
    } catch {
      // Ignore storage errors
    }
    if (this.nodes && this.ctx) {
      const now = this.ctx.currentTime;
      this.nodes.master.gain.cancelScheduledValues(now);
      this.nodes.master.gain.setTargetAtTime(muted ? 0 : ACTIVE_MASTER_GAIN, now, 0.03);
    }
  }

  private ensureContext(): AudioContext {
    if (!this.ctx) {
      const AudioCtx =
        window.AudioContext ||
        (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
      this.ctx = new AudioCtx();
    }
    if (this.ctx.state === "suspended") {
      void this.ctx.resume();
    }
    return this.ctx;
  }

  private createNoiseBuffer(ctx: AudioContext, seconds = 2): AudioBuffer {
    const length = Math.floor(ctx.sampleRate * seconds);
    const buffer = ctx.createBuffer(1, length, ctx.sampleRate);
    const data = buffer.getChannelData(0);
    for (let i = 0; i < length; i++) {
      data[i] = Math.random() * 2 - 1;
    }
    return buffer;
  }

  startCar(): void {
    this.stopImmediate();

    const ctx = this.ensureContext();
    const now = ctx.currentTime;
    this.turningOff = false;

    const compressor = ctx.createDynamicsCompressor();
    compressor.threshold.setValueAtTime(-10, now);
    compressor.knee.setValueAtTime(12, now);
    compressor.ratio.setValueAtTime(4, now);
    compressor.attack.setValueAtTime(0.005, now);
    compressor.release.setValueAtTime(0.15, now);
    compressor.connect(ctx.destination);

    const master = ctx.createGain();
    master.gain.setValueAtTime(this.muted ? 0 : ACTIVE_MASTER_GAIN, now);
    master.connect(compressor);

    // Starter crank bursts (3 quick compression pulses)
    const crankOsc = ctx.createOscillator();
    crankOsc.type = "sawtooth";
    crankOsc.frequency.setValueAtTime(52, now);

    const crankFilter = ctx.createBiquadFilter();
    crankFilter.type = "lowpass";
    crankFilter.frequency.setValueAtTime(220, now);

    const crankGain = ctx.createGain();
    crankGain.gain.setValueAtTime(0.0001, now);

    const pulseTimes = [0.02, 0.16, 0.3];
    for (const offset of pulseTimes) {
      crankGain.gain.setValueAtTime(0.0001, now + offset);
      crankGain.gain.linearRampToValueAtTime(0.36, now + offset + 0.04);
      crankGain.gain.exponentialRampToValueAtTime(0.02, now + offset + 0.12);
    }

    crankOsc.connect(crankFilter);
    crankFilter.connect(crankGain);
    crankGain.connect(master);
    crankOsc.start(now);
    crankOsc.stop(now + 0.46);

    // Main engine idle/cruise oscillators
    const engineFilter = ctx.createBiquadFilter();
    engineFilter.type = "lowpass";
    engineFilter.frequency.setValueAtTime(260, now);
    engineFilter.Q.setValueAtTime(2.2, now);

    const engineGain = ctx.createGain();
    engineGain.gain.setValueAtTime(0.0001, now);
    // Ignition catch & flare at 0.42s, settling into cruise/idle at 0.9s
    engineGain.gain.setValueAtTime(0.0001, now + 0.4);
    engineGain.gain.linearRampToValueAtTime(0.55, now + 0.56);
    engineGain.gain.exponentialRampToValueAtTime(0.28, now + 0.95);

    const primaryOsc = ctx.createOscillator();
    primaryOsc.type = "sawtooth";
    primaryOsc.frequency.setValueAtTime(48, now + 0.4);
    primaryOsc.frequency.exponentialRampToValueAtTime(142, now + 0.58);
    primaryOsc.frequency.exponentialRampToValueAtTime(74, now + 1.0);

    const harmonicOsc = ctx.createOscillator();
    harmonicOsc.type = "triangle";
    harmonicOsc.frequency.setValueAtTime(96, now + 0.4);
    harmonicOsc.frequency.exponentialRampToValueAtTime(284, now + 0.58);
    harmonicOsc.frequency.exponentialRampToValueAtTime(148, now + 1.0);

    // Subtle idle rumble LFO
    const lfoOsc = ctx.createOscillator();
    lfoOsc.type = "sine";
    lfoOsc.frequency.setValueAtTime(11, now);

    const lfoGain = ctx.createGain();
    lfoGain.gain.setValueAtTime(3.2, now);
    lfoOsc.connect(lfoGain);
    lfoGain.connect(primaryOsc.frequency);

    // Soft filtered air/mechanical texture
    const noiseSource = ctx.createBufferSource();
    noiseSource.buffer = this.createNoiseBuffer(ctx, 2);
    noiseSource.loop = true;

    const noiseFilter = ctx.createBiquadFilter();
    noiseFilter.type = "bandpass";
    noiseFilter.frequency.setValueAtTime(180, now);
    noiseFilter.Q.setValueAtTime(0.9, now);

    const noiseGain = ctx.createGain();
    noiseGain.gain.setValueAtTime(0.14, now);

    primaryOsc.connect(engineFilter);
    harmonicOsc.connect(engineFilter);
    noiseSource.connect(noiseFilter);
    noiseFilter.connect(noiseGain);
    noiseGain.connect(engineFilter);

    engineFilter.connect(engineGain);
    engineGain.connect(master);

    primaryOsc.start(now + 0.4);
    harmonicOsc.start(now + 0.4);
    lfoOsc.start(now + 0.4);
    noiseSource.start(now + 0.4);

    this.nodes = {
      master,
      compressor,
      engineFilter,
      engineGain,
      primaryOsc,
      harmonicOsc,
      lfoOsc,
      lfoGain,
      noiseSource,
      noiseFilter,
      crankOsc,
      crankGain,
    };
  }

  setSpeed(speedBps: number, transport: "wlan" | "bluetooth" = "wlan"): void {
    if (!this.nodes || !this.ctx || this.turningOff) return;
    const now = this.ctx.currentTime;
    const maxBps = transport === "bluetooth" ? 250 * 1024 : 40 * 1024 * 1024;
    const rpm = Math.min(1, Math.max(0, speedBps / maxBps));

    const baseFreq = 68 + rpm * 128;
    const harmonicFreq = baseFreq * 2;
    const cutoff = 240 + rpm * 680;

    this.nodes.primaryOsc.frequency.setTargetAtTime(baseFreq, now, 0.12);
    this.nodes.harmonicOsc.frequency.setTargetAtTime(harmonicFreq, now, 0.12);
    this.nodes.engineFilter.frequency.setTargetAtTime(cutoff, now, 0.12);
  }

  slowlyTurnOff(fadeSeconds = 2.2): void {
    if (!this.nodes || !this.ctx || this.turningOff) return;
    this.turningOff = true;
    if (this.cleanupTimer !== null) {
      window.clearTimeout(this.cleanupTimer);
      this.cleanupTimer = null;
    }

    const ctx = this.ctx;
    const now = ctx.currentTime;
    const duration = Math.max(0.2, fadeSeconds);
    const { engineGain, primaryOsc, harmonicOsc, lfoGain, master } = this.nodes;

    engineGain.gain.cancelScheduledValues(now);
    engineGain.gain.setValueAtTime(Math.max(engineGain.gain.value, 0.001), now);
    engineGain.gain.exponentialRampToValueAtTime(0.0001, now + duration);

    master.gain.cancelScheduledValues(now);
    master.gain.setValueAtTime(this.muted ? 0.0001 : Math.max(master.gain.value, 0.001), now);
    master.gain.exponentialRampToValueAtTime(0.0001, now + duration);

    lfoGain.gain.cancelScheduledValues(now);
    lfoGain.gain.setValueAtTime(Math.max(lfoGain.gain.value, 0.001), now);
    lfoGain.gain.exponentialRampToValueAtTime(0.0001, now + duration);

    primaryOsc.frequency.cancelScheduledValues(now);
    primaryOsc.frequency.setValueAtTime(Math.max(primaryOsc.frequency.value, 24), now);
    primaryOsc.frequency.exponentialRampToValueAtTime(20, now + duration);

    harmonicOsc.frequency.cancelScheduledValues(now);
    harmonicOsc.frequency.setValueAtTime(Math.max(harmonicOsc.frequency.value, 44), now);
    harmonicOsc.frequency.exponentialRampToValueAtTime(36, now + duration);

    this.cleanupTimer = window.setTimeout(() => {
      this.stopImmediate();
    }, Math.ceil(duration * 1000) + 80);
  }

  stopImmediate(): void {
    if (this.cleanupTimer !== null) {
      window.clearTimeout(this.cleanupTimer);
      this.cleanupTimer = null;
    }

    if (!this.nodes) return;
    this.turningOff = false;
    const {
      master,
      compressor,
      engineFilter,
      engineGain,
      primaryOsc,
      harmonicOsc,
      lfoOsc,
      lfoGain,
      noiseSource,
      noiseFilter,
      crankOsc,
      crankGain,
    } = this.nodes;

    const stopSafely = (node: { stop: () => void }) => {
      try {
        node.stop();
      } catch {
        // Node may already be stopped
      }
    };

    stopSafely(primaryOsc);
    stopSafely(harmonicOsc);
    stopSafely(lfoOsc);
    stopSafely(noiseSource);
    stopSafely(crankOsc);

    primaryOsc.disconnect();
    harmonicOsc.disconnect();
    lfoOsc.disconnect();
    lfoGain.disconnect();
    noiseSource.disconnect();
    noiseFilter.disconnect();
    crankOsc.disconnect();
    crankGain.disconnect();
    engineGain.disconnect();
    engineFilter.disconnect();
    master.disconnect();
    compressor.disconnect();

    this.nodes = null;
  }
}
