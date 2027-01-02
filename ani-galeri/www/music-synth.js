/**
 * Anı Galeri — Müzikli Gösteri Ses Motoru
 * - 4 dahili çevrimdışı Web Audio API fon müziği (harici dosya gerektirmez)
 * - Kullanıcının kendi MP3/M4A müzik dosyalarını oynatma
 * - Video dışa aktarımında MediaStreamDestination üzerinden sesi videoya doğrudan karıştırma
 */
(function (root) {
  'use strict';

  const BUILTIN_TRACKS = [
    {
      id: 'builtin:piano',
      name: 'Sakin Piyano (Dahili)',
      tempoMs: 1650,
      wave: 'triangle',
      chords: [
        [261.63, 329.63, 392.0, 523.25],
        [220.0, 261.63, 329.63, 440.0],
        [174.61, 220.0, 261.63, 349.23],
        [196.0, 246.94, 293.66, 392.0],
      ],
      melody: [523.25, 587.33, 659.25, 523.25, 440.0, 493.88, 523.25, 392.0],
    },
    {
      id: 'builtin:nostalgia',
      name: 'Nostalji Akustik (Dahili)',
      tempoMs: 1900,
      wave: 'sine',
      chords: [
        [293.66, 349.23, 440.0, 587.33],
        [233.08, 293.66, 349.23, 466.16],
        [261.63, 329.63, 392.0, 523.25],
        [220.0, 261.63, 329.63, 440.0],
      ],
      melody: [587.33, 523.25, 440.0, 466.16, 523.25, 440.0, 392.0, 440.0],
    },
    {
      id: 'builtin:sunset',
      name: 'Gün Batımı Ambient (Dahili)',
      tempoMs: 2400,
      wave: 'sine',
      chords: [
        [196.0, 246.94, 293.66, 392.0],
        [164.81, 196.0, 246.94, 329.63],
        [130.81, 196.0, 261.63, 329.63],
        [146.83, 220.0, 293.66, 369.99],
      ],
      melody: [392.0, 440.0, 493.88, 392.0, 329.63, 369.99, 392.0, 293.66],
    },
    {
      id: 'builtin:joy',
      name: 'Neşeli Anılar (Dahili)',
      tempoMs: 1200,
      wave: 'triangle',
      chords: [
        [261.63, 329.63, 392.0],
        [196.0, 246.94, 293.66],
        [220.0, 261.63, 329.63],
        [174.61, 220.0, 261.63],
      ],
      melody: [523.25, 659.25, 783.99, 659.25, 587.33, 659.25, 523.25, 587.33],
    },
  ];

  class MusicEngine {
    constructor() {
      this.ctx = null;
      this.masterGain = null;
      this.streamDest = null;
      this.timer = null;
      this.step = 0;
      this.audioEl = null;
      this.audioSource = null;
      this.muted = false;
      this.activeTrackId = null;
    }

    ensureContext(forRecording) {
      const AC = window.AudioContext || window.webkitAudioContext;
      if (!AC) return null;
      if (!this.ctx || this.ctx.state === 'closed') {
        this.ctx = new AC();
        this.masterGain = this.ctx.createGain();
        this.masterGain.gain.value = this.muted ? 0 : 0.42;
        this.masterGain.connect(this.ctx.destination);
      }
      if (this.ctx.state === 'suspended') {
        this.ctx.resume().catch(() => {});
      }
      if (forRecording && !this.streamDest && typeof this.ctx.createMediaStreamDestination === 'function') {
        this.streamDest = this.ctx.createMediaStreamDestination();
        this.masterGain.connect(this.streamDest);
      }
      return this.ctx;
    }

    getRecordingAudioTrack() {
      this.ensureContext(true);
      if (this.streamDest && this.streamDest.stream) {
        const tracks = this.streamDest.stream.getAudioTracks();
        if (tracks.length > 0) return tracks[0];
      }
      return null;
    }

    start(trackId, customMusicList, opts) {
      this.stop();
      if (!trackId || trackId === 'none') return;
      this.activeTrackId = trackId;
      const forRec = Boolean(opts && opts.forRecording);
      const ctx = this.ensureContext(forRec);
      if (!ctx) return;

      const builtin = BUILTIN_TRACKS.find((t) => t.id === trackId);
      if (builtin) {
        this.step = 0;
        const playStep = () => {
          if (!this.ctx || this.activeTrackId !== trackId) return;
          const chord = builtin.chords[this.step % builtin.chords.length];
          const mel = builtin.melody[this.step % builtin.melody.length];
          const now = this.ctx.currentTime;
          const dur = builtin.tempoMs / 1000;

          chord.forEach((freq, i) => {
            this.playNote(freq, now + i * 0.04, dur * 1.15, builtin.wave, 0.11);
          });
          this.playNote(mel, now + dur * 0.35, dur * 0.72, 'sine', 0.14);
          this.step += 1;
        };
        playStep();
        this.timer = setInterval(playStep, builtin.tempoMs);
        return;
      }

      const custom = (customMusicList || []).find((m) => m.id === trackId);
      if (custom && custom.dataUrl) {
        try {
          const el = new Audio();
          el.src = custom.dataUrl;
          el.loop = true;
          el.crossOrigin = 'anonymous';
          this.audioEl = el;
          this.audioSource = ctx.createMediaElementSource(el);
          this.audioSource.connect(this.masterGain);
          el.play().catch(() => {});
        } catch (err) {
          // Fallback basit Audio
          try {
            const el = new Audio(custom.dataUrl);
            el.loop = true;
            el.volume = this.muted ? 0 : 0.7;
            this.audioEl = el;
            el.play().catch(() => {});
          } catch (_) {}
        }
      }
    }

    playNote(freq, startTime, duration, type, peakGain) {
      if (!this.ctx || !this.masterGain) return;
      try {
        const osc = this.ctx.createOscillator();
        const gain = this.ctx.createGain();
        osc.type = type || 'sine';
        osc.frequency.setValueAtTime(freq, startTime);

        gain.gain.setValueAtTime(0.0001, startTime);
        gain.gain.exponentialRampToValueAtTime(peakGain || 0.12, startTime + 0.08);
        gain.gain.exponentialRampToValueAtTime(0.0001, startTime + Math.max(0.2, duration));

        osc.connect(gain);
        gain.connect(this.masterGain);
        osc.start(startTime);
        osc.stop(startTime + Math.max(0.25, duration) + 0.05);
      } catch (_) {}
    }

    setMuted(muted) {
      this.muted = Boolean(muted);
      if (this.masterGain && this.ctx) {
        this.masterGain.gain.setValueAtTime(this.muted ? 0 : 0.42, this.ctx.currentTime);
      }
      if (this.audioEl && !this.audioSource) {
        this.audioEl.volume = this.muted ? 0 : 0.7;
      }
    }

    stop() {
      this.activeTrackId = null;
      if (this.timer) {
        clearInterval(this.timer);
        this.timer = null;
      }
      if (this.audioEl) {
        try {
          this.audioEl.pause();
          this.audioEl.currentTime = 0;
        } catch (_) {}
        this.audioEl = null;
      }
      if (this.audioSource) {
        try { this.audioSource.disconnect(); } catch (_) {}
        this.audioSource = null;
      }
    }
  }

  root.AniMusic = {
    BUILTIN_TRACKS,
    engine: new MusicEngine(),
  };
})(typeof self !== 'undefined' ? self : this);
