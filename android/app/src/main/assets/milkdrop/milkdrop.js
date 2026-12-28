// Draws MilkDrop presets (butterchurn) from the audio the app is playing.
//
// The app calls setPreset(name) and setPlaying(playing), and offers
// Milkdrop.samples(): the audio being heard as base64, 1024 unsigned 8-bit
// samples of the left channel and then 1024 of the right, or "" for none.
(function () {
  'use strict';

  var SAMPLES = 1024;
  // Presets are drawn soft and behind the player: more pixels or frames than
  // this cost battery and show nothing more.
  var MAX_SIDE = 900;
  var FRAME_MS = 1000 / 30;
  var SHUFFLE_MS = 30000;
  var BLEND_S = 2.7;

  var canvas = document.getElementById('canvas');
  var engine = window.butterchurn.default || window.butterchurn;
  var pack = window.butterchurnPresets.default || window.butterchurnPresets;
  var presets = pack.getPresets();
  var names = Object.keys(presets);

  var left = new Uint8Array(SAMPLES);
  var right = new Uint8Array(SAMPLES);
  var mono = new Uint8Array(SAMPLES);

  var visualizer = null;
  var failed = false;
  var wanted = '';
  var playing = false;
  var shuffle = true;
  var current = null;
  var shuffledAt = 0;
  var lastFrame = 0;
  var scheduled = false;

  function resize() {
    var width = Math.max(1, window.innerWidth);
    var height = Math.max(1, window.innerHeight);
    var scale = Math.min(window.devicePixelRatio || 1, MAX_SIDE / Math.max(width, height));
    canvas.width = Math.max(1, Math.round(width * scale));
    canvas.height = Math.max(1, Math.round(height * scale));
    if (visualizer) visualizer.setRendererSize(canvas.width, canvas.height);
    else start();
  }

  // Waits for the page to have a size: it loads before its view is laid out.
  function start() {
    if (failed || window.innerWidth < 2 || window.innerHeight < 2) return;
    try {
      // No WebGL 2 means no picture: the page stays transparent.
      visualizer = engine.createVisualizer(null, canvas, {
        width: canvas.width,
        height: canvas.height,
        meshWidth: 32,
        meshHeight: 24,
        pixelRatio: 1
      });
      if (shuffle) showRandom(performance.now(), 0);
      else show(wanted, 0);
      console.log('Drawing at ' + canvas.width + 'x' + canvas.height);
      if (playing) schedule();
    } catch (e) {
      failed = true;
      visualizer = null;
      console.error('Cannot draw here: ' + e);
    }
  }

  function readSamples() {
    var data = window.Milkdrop ? window.Milkdrop.samples() : '';
    var bytes = data ? atob(data) : '';
    var heard = bytes.length === SAMPLES * 2;
    for (var i = 0; i < SAMPLES; i++) {
      left[i] = heard ? bytes.charCodeAt(i) : 128;
      right[i] = heard ? bytes.charCodeAt(SAMPLES + i) : 128;
      mono[i] = (left[i] + right[i]) >> 1;
    }
  }

  function show(name, blend) {
    if (!presets[name]) return false;
    current = name;
    visualizer.loadPreset(presets[name], blend);
    return true;
  }

  function showRandom(now, blend) {
    shuffledAt = now;
    var next;
    do {
      next = names[Math.floor(Math.random() * names.length)];
    } while (next === current && names.length > 1);
    show(next, blend);
  }

  function frame(now) {
    scheduled = false;
    if (!playing) return;
    schedule();
    // A little early is on time: a display's own frames are not exactly even
    if (now - lastFrame < FRAME_MS - 4) return;
    var elapsed = lastFrame ? Math.min((now - lastFrame) / 1000, 0.1) : FRAME_MS / 1000;
    lastFrame = now;
    if (shuffle && now - shuffledAt > SHUFFLE_MS) showRandom(now, BLEND_S);
    readSamples();
    visualizer.render({
      elapsedTime: elapsed,
      audioLevels: { timeByteArray: mono, timeByteArrayL: left, timeByteArrayR: right }
    });
  }

  function schedule() {
    if (scheduled || !visualizer) return;
    scheduled = true;
    window.requestAnimationFrame(frame);
  }

  window.setPreset = function (name) {
    var wasShuffle = shuffle;
    wanted = name;
    shuffle = !presets[name];
    if (!visualizer) return;
    if (!shuffle) {
      if (name !== current) show(name, BLEND_S);
    } else if (!wasShuffle) {
      showRandom(performance.now(), BLEND_S);
    }
  };

  window.setPlaying = function (value) {
    playing = value;
    lastFrame = 0;
    if (playing) schedule();
  };

  window.addEventListener('resize', resize);
  resize();
})();
