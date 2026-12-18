/* VDM 100% Software DSP Audio Engine (Web Audio API, fully offline)
 * Graph: MediaElementAudioSourceNode -> 5x BiquadFilterNode EQ ->
 *        Mid/Side Stereo Widening + Procedural IR/Delay Dolby Atmos ->
 *        DynamicsCompressorNode Brickwall Limiter -> GainNode (0%-200%) -> destination
 */
(function (global) {
  'use strict';

  const EQ_FREQS = [60, 230, 910, 3600, 14000];
  const EQ_PRESETS = {
    'Balanced':     [0, 0, 0, 0, 0],
    'Bass Boost':   [7, 4, 0, 0, 1],
    'Smooth':       [2, 1, 0, 1, 2],
    'Dynamic':      [5, 2, -1, 3, 5],
    'Clear':        [-2, 0, 4, 5, 2],
    'Treble Boost': [-1, 0, 1, 4, 7],
    'Custom':       [0, 0, 0, 0, 0],
  };

  const ATMOS_PROFILES = {
    'Movies':  { width: 1.48, wet: 0.24, delayMs: 22, hpHz: 180, lpHz: 7200 },
    'Music':   { width: 1.32, wet: 0.16, delayMs: 16, hpHz: 220, lpHz: 9500 },
    'Voice':   { width: 0.85, wet: 0.06, delayMs: 10, hpHz: 300, lpHz: 4200 },
    'Dynamic': { width: 1.62, wet: 0.28, delayMs: 26, hpHz: 160, lpHz: 8500 },
  };

  class VdmAudioDspEngine {
    constructor() {
      this.ctx = null;
      this.source = null;
      this.filters = [];
      this.dryGain = null;
      this.wetGain = null;
      this.convolver = null;
      this.atmosSplitter = null;
      this.atmosMerger = null;
      this.midGain = null;
      this.sideGain = null;
      this.leftDelay = null;
      this.rightDelay = null;
      this.limiter = null;
      this.boostGain = null;
      this.initialized = false;

      this.eqGains = [0, 0, 0, 0, 0];
      this.preset = 'Balanced';
      this.atmosEnabled = true;
      this.atmosProfile = 'Movies';
      this.volumePercent = 100;
      this.muted = false;
    }

    attach(mediaElement) {
      if (this.initialized || !mediaElement) return;
      const AudioCtx = global.AudioContext || global.webkitAudioContext;
      if (!AudioCtx) return;

      try {
        this.ctx = new AudioCtx();
        this.source = this.ctx.createMediaElementSource(mediaElement);

        // 5-Band Biquad EQ
        this.filters = EQ_FREQS.map((freq, idx) => {
          const filter = this.ctx.createBiquadFilter();
          filter.frequency.value = freq;
          if (idx === 0) filter.type = 'lowshelf';
          else if (idx === EQ_FREQS.length - 1) filter.type = 'highshelf';
          else {
            filter.type = 'peaking';
            filter.Q.value = 1.15;
          }
          filter.gain.value = this.eqGains[idx] || 0;
          return filter;
        });

        let cursor = this.source;
        for (const f of this.filters) {
          cursor.connect(f);
          cursor = f;
        }

        // Software Dolby Atmos stage: Mid/Side widening + early-reflection IR + micro delay
        this.dryGain = this.ctx.createGain();
        this.wetGain = this.ctx.createGain();
        this.atmosSplitter = this.ctx.createChannelSplitter(2);
        this.atmosMerger = this.ctx.createChannelMerger(2);

        this.midSumL = this.ctx.createGain(); this.midSumL.gain.value = 0.5;
        this.midSumR = this.ctx.createGain(); this.midSumR.gain.value = 0.5;
        this.sideDiffL = this.ctx.createGain(); this.sideDiffL.gain.value = 0.5;
        this.sideDiffR = this.ctx.createGain(); this.sideDiffR.gain.value = -0.5;

        this.midGain = this.ctx.createGain();
        this.sideGain = this.ctx.createGain();
        this.sideNeg = this.ctx.createGain(); this.sideNeg.gain.value = -1.0;

        this.leftDelay = this.ctx.createDelay(0.1);
        this.rightDelay = this.ctx.createDelay(0.1);

        this.convolver = this.ctx.createConvolver();
        this.convolver.buffer = this._createProceduralIR(0.42, 3.2);

        // Brickwall soft-clipping limiter
        this.limiter = this.ctx.createDynamicsCompressor();
        this.limiter.threshold.value = -2.0;
        this.limiter.knee.value = 6.0;
        this.limiter.ratio.value = 18.0;
        this.limiter.attack.value = 0.002;
        this.limiter.release.value = 0.09;

        // Output Gain (0% - 200%)
        this.boostGain = this.ctx.createGain();

        // Dry path
        cursor.connect(this.dryGain);
        this.dryGain.connect(this.limiter);

        // Mid/Side spatial path
        cursor.connect(this.atmosSplitter);
        this.atmosSplitter.connect(this.midSumL, 0);
        this.atmosSplitter.connect(this.midSumR, 1);
        this.atmosSplitter.connect(this.sideDiffL, 0);
        this.atmosSplitter.connect(this.sideDiffR, 1);

        this.midSumL.connect(this.midGain);
        this.midSumR.connect(this.midGain);
        this.sideDiffL.connect(this.sideGain);
        this.sideDiffR.connect(this.sideGain);

        this.midGain.connect(this.leftDelay);
        this.sideGain.connect(this.leftDelay);
        this.midGain.connect(this.rightDelay);
        this.sideGain.connect(this.sideNeg);
        this.sideNeg.connect(this.rightDelay);

        this.leftDelay.connect(this.atmosMerger, 0, 0);
        this.rightDelay.connect(this.atmosMerger, 0, 1);

        // Early-reflection convolution fed from widened matrix
        this.atmosMerger.connect(this.convolver);
        this.atmosMerger.connect(this.wetGain);
        this.convolver.connect(this.wetGain);
        this.wetGain.connect(this.limiter);

        this.limiter.connect(this.boostGain);
        this.boostGain.connect(this.ctx.destination);

        this.initialized = true;
        this.applyAll();
      } catch (e) {
        console.warn('VDM Audio DSP unavailable:', e);
      }
    }

    resumeIfSuspended() {
      if (this.ctx && this.ctx.state === 'suspended') {
        this.ctx.resume().catch(() => {});
      }
    }

    _createProceduralIR(durationSec, decay) {
      const rate = this.ctx.sampleRate;
      const length = Math.max(1, Math.floor(rate * durationSec));
      const impulse = this.ctx.createBuffer(2, length, rate);
      for (let ch = 0; ch < 2; ch++) {
        const data = impulse.getChannelData(ch);
        for (let i = 0; i < length; i++) {
          const env = Math.pow(1 - i / length, decay);
          const seed = Math.sin((i + 1) * (ch === 0 ? 12.9898 : 78.233)) * 43758.5453;
          const rand = (seed - Math.floor(seed)) * 2 - 1;
          data[i] = rand * env * 0.25;
        }
      }
      return impulse;
    }

    setEqBand(index, gainDb) {
      if (index < 0 || index >= EQ_FREQS.length) return;
      this.eqGains[index] = Math.max(-12, Math.min(12, Number(gainDb) || 0));
      this.preset = 'Custom';
      if (this.filters[index] && this.ctx) {
        this.filters[index].gain.setTargetAtTime(this.eqGains[index], this.ctx.currentTime, 0.02);
      }
    }

    applyPreset(name) {
      const vals = EQ_PRESETS[name];
      if (!vals) return;
      this.preset = name;
      this.eqGains = vals.slice();
      if (this.ctx && this.filters.length === 5) {
        this.eqGains.forEach((db, i) => {
          this.filters[i].gain.setTargetAtTime(db, this.ctx.currentTime, 0.02);
        });
      }
    }

    setAtmos(enabled, profileName) {
      this.atmosEnabled = Boolean(enabled);
      if (profileName && ATMOS_PROFILES[profileName]) {
        this.atmosProfile = profileName;
      }
      this._applyAtmosStage();
    }

    setVolume(percent, muted) {
      this.volumePercent = Math.max(0, Math.min(200, Number(percent) || 0));
      this.muted = Boolean(muted);
      if (this.boostGain && this.ctx) {
        const linear = this.muted ? 0 : this.volumePercent / 100;
        this.boostGain.gain.setTargetAtTime(linear, this.ctx.currentTime, 0.015);
      }
    }

    _applyAtmosStage() {
      if (!this.initialized || !this.ctx) return;
      const now = this.ctx.currentTime;
      const p = ATMOS_PROFILES[this.atmosProfile] || ATMOS_PROFILES['Movies'];
      if (!this.atmosEnabled) {
        this.dryGain.gain.setTargetAtTime(1.0, now, 0.03);
        this.wetGain.gain.setTargetAtTime(0.0, now, 0.03);
      } else {
        this.dryGain.gain.setTargetAtTime(1.0 - p.wet * 0.45, now, 0.03);
        this.wetGain.gain.setTargetAtTime(p.wet, now, 0.03);
        this.midGain.gain.setTargetAtTime(1.0, now, 0.03);
        this.sideGain.gain.setTargetAtTime(p.width, now, 0.03);
        this.leftDelay.delayTime.setTargetAtTime((p.delayMs * 0.4) / 1000, now, 0.03);
        this.rightDelay.delayTime.setTargetAtTime(p.delayMs / 1000, now, 0.03);
      }
    }

    applyAll() {
      if (!this.initialized) return;
      this.eqGains.forEach((db, i) => {
        if (this.filters[i]) this.filters[i].gain.value = db;
      });
      this._applyAtmosStage();
      this.setVolume(this.volumePercent, this.muted);
    }
  }

  global.VDM_EQ_FREQS = EQ_FREQS;
  global.VDM_EQ_PRESETS = EQ_PRESETS;
  global.VDM_ATMOS_PROFILES = ATMOS_PROFILES;
  global.VdmAudioDspEngine = VdmAudioDspEngine;
})(window);
