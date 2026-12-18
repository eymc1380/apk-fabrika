(function (global) {
  'use strict';

  // Self-contained QR Code SVG generator (Versions 1-6, Error Correction L, Byte mode)
  // Zero external dependencies; works offline in Android WebView & browser.
  const EXP = new Uint8Array(512);
  const LOG = new Uint8Array(256);
  (function initGF() {
    let x = 1;
    for (let i = 0; i < 255; i++) {
      EXP[i] = x;
      LOG[x] = i;
      x <<= 1;
      if (x & 0x100) x ^= 0x11d;
    }
    for (let i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
  })();

  function gfMul(a, b) {
    if (a === 0 || b === 0) return 0;
    return EXP[LOG[a] + LOG[b]];
  }

  function rsGeneratorPoly(deg) {
    let g = [1];
    for (let i = 0; i < deg; i++) {
      const next = new Array(g.length + 1).fill(0);
      const factor = EXP[i];
      for (let j = 0; j < g.length; j++) {
        next[j] ^= g[j];
        next[j + 1] ^= gfMul(g[j], factor);
      }
      g = next;
    }
    return g;
  }

  function rsRemainder(data, ecLen) {
    const gen = rsGeneratorPoly(ecLen);
    const res = data.slice();
    for (let i = 0; i < ecLen; i++) res.push(0);
    for (let i = 0; i < data.length; i++) {
      const coef = res[i];
      if (coef !== 0) {
        for (let j = 1; j < gen.length; j++) {
          res[i + j] ^= gfMul(gen[j], coef);
        }
      }
    }
    return res.slice(data.length);
  }

  // Version configs (EC Level L, single block for V1-5, 2 blocks for V6)
  // [version, size, totalDataCodewords, ecPerBlock, blocks, alignmentCoords]
  const VERSIONS = [
    { ver: 1, size: 21, dataBytes: 19, ecLen: 7, blocks: [19], align: [] },
    { ver: 2, size: 25, dataBytes: 34, ecLen: 10, blocks: [34], align: [6, 18] },
    { ver: 3, size: 29, dataBytes: 55, ecLen: 15, blocks: [55], align: [6, 22] },
    { ver: 4, size: 33, dataBytes: 80, ecLen: 20, blocks: [80], align: [6, 26] },
    { ver: 5, size: 37, dataBytes: 108, ecLen: 26, blocks: [108], align: [6, 30] },
    { ver: 6, size: 41, dataBytes: 136, ecLen: 18, blocks: [68, 68], align: [6, 34] }
  ];

  function encodeBits(bytes, totalDataBytes) {
    const bits = [];
    const pushBits = (val, len) => {
      for (let i = len - 1; i >= 0; i--) bits.push((val >> i) & 1);
    };
    pushBits(0b0100, 4); // Byte mode
    pushBits(bytes.length, 8);
    for (const b of bytes) pushBits(b, 8);
    const maxBits = totalDataBytes * 8;
    const termLen = Math.min(4, maxBits - bits.length);
    for (let i = 0; i < termLen; i++) bits.push(0);
    while (bits.length % 8 !== 0) bits.push(0);
    const padBytes = [0xec, 0x11];
    let p = 0;
    while (bits.length < maxBits) {
      pushBits(padBytes[p % 2], 8);
      p++;
    }
    const out = [];
    for (let i = 0; i < bits.length; i += 8) {
      let byteVal = 0;
      for (let j = 0; j < 8; j++) byteVal = (byteVal << 1) | bits[i + j];
      out.push(byteVal);
    }
    return out;
  }

  function buildMatrix(text) {
    const utf8 = Array.from(new TextEncoder().encode(String(text || '')));
    let cfg = null;
    for (const v of VERSIONS) {
      if (utf8.length + 2 <= v.dataBytes) {
        cfg = v;
        break;
      }
    }
    if (!cfg) return null;

    const n = cfg.size;
    const grid = Array.from({ length: n }, () => new Int8Array(n).fill(-1)); // -1 unset, 0 white, 1 black
    const isFunc = Array.from({ length: n }, () => new Uint8Array(n));

    function setMod(r, c, val, fn) {
      if (r < 0 || r >= n || c < 0 || c >= n) return;
      grid[r][c] = val ? 1 : 0;
      if (fn) isFunc[r][c] = 1;
    }

    function drawFinder(top, left) {
      for (let r = -1; r <= 7; r++) {
        for (let c = -1; c <= 7; c++) {
          const rr = top + r, cc = left + c;
          if (rr < 0 || rr >= n || cc < 0 || cc >= n) continue;
          const inBox = r >= 0 && r <= 6 && c >= 0 && c <= 6;
          const black = inBox && (
            r === 0 || r === 6 || c === 0 || c === 6 ||
            (r >= 2 && r <= 4 && c >= 2 && c <= 4)
          );
          setMod(rr, cc, black, true);
        }
      }
    }

    drawFinder(0, 0);
    drawFinder(0, n - 7);
    drawFinder(n - 7, 0);

    // Alignment patterns
    if (cfg.align.length >= 2) {
      for (const ar of cfg.align) {
        for (const ac of cfg.align) {
          if ((ar < 9 && ac < 9) || (ar < 9 && ac > n - 10) || (ar > n - 10 && ac < 9)) continue;
          for (let r = -2; r <= 2; r++) {
            for (let c = -2; c <= 2; c++) {
              const black = Math.abs(r) === 2 || Math.abs(c) === 2 || (r === 0 && c === 0);
              setMod(ar + r, ac + c, black, true);
            }
          }
        }
      }
    }

    // Timing patterns
    for (let i = 8; i < n - 8; i++) {
      const b = (i % 2 === 0);
      if (!isFunc[6][i]) setMod(6, i, b, true);
      if (!isFunc[i][6]) setMod(i, 6, b, true);
    }

    // Dark module & reserve format info areas
    setMod(n - 8, 8, true, true);
    for (let i = 0; i < 9; i++) {
      if (i !== 6) {
        isFunc[8][i] = 1;
        isFunc[i][8] = 1;
      }
    }
    for (let i = 0; i < 8; i++) {
      isFunc[8][n - 1 - i] = 1;
      isFunc[n - 1 - i][8] = 1;
    }

    // Codewords + EC interleaving
    const dataBytes = encodeBits(utf8, cfg.dataBytes);
    const dataBlocks = [];
    const ecBlocks = [];
    let offset = 0;
    for (const bLen of cfg.blocks) {
      const blk = dataBytes.slice(offset, offset + bLen);
      offset += bLen;
      dataBlocks.push(blk);
      ecBlocks.push(rsRemainder(blk, cfg.ecLen));
    }

    const interleaved = [];
    const maxDataLen = Math.max(...dataBlocks.map((b) => b.length));
    for (let i = 0; i < maxDataLen; i++) {
      for (const blk of dataBlocks) if (i < blk.length) interleaved.push(blk[i]);
    }
    for (let i = 0; i < cfg.ecLen; i++) {
      for (const ec of ecBlocks) if (i < ec.length) interleaved.push(ec[i]);
    }

    const bitStream = [];
    for (const byteVal of interleaved) {
      for (let b = 7; b >= 0; b--) bitStream.push((byteVal >> b) & 1);
    }

    // Place bits + Mask 0: (r + c) % 2 === 0
    let bitIdx = 0;
    let upward = true;
    for (let right = n - 1; right >= 1; right -= 2) {
      if (right === 6) right = 5;
      for (let step = 0; step < n; step++) {
        const r = upward ? (n - 1 - step) : step;
        for (let dx = 0; dx < 2; dx++) {
          const c = right - dx;
          if (!isFunc[r][c]) {
            const bit = bitIdx < bitStream.length ? bitStream[bitIdx++] : 0;
            const masked = ((r + c) % 2 === 0) ? (bit ^ 1) : bit;
            grid[r][c] = masked;
          }
        }
      }
      upward = !upward;
    }

    // Format string for EC-L (01) + Mask 0 (000) -> 0x77c4 = 111011111000100 (MSB first)
    const FMT = 0b111011111000100;
    const fmtBits = [];
    for (let i = 14; i >= 0; i--) fmtBits.push((FMT >> i) & 1);

    // Horizontal & vertical format placement (ISO 18004)
    const topLeftRowCols = [0, 1, 2, 3, 4, 5, 7, 8];
    for (let i = 0; i < 8; i++) setMod(8, topLeftRowCols[i], fmtBits[i] === 1, true);
    for (let i = 0; i < 8; i++) setMod(8, n - 8 + i, fmtBits[7 + i] === 1, true);

    for (let i = 0; i < 7; i++) setMod(n - 1 - i, 8, fmtBits[i] === 1, true);
    const leftTopRows = [8, 7, 5, 4, 3, 2, 1, 0];
    for (let i = 0; i < 8; i++) setMod(leftTopRows[i], 8, fmtBits[7 + i] === 1, true);

    return grid;
  }

  function renderSvg(text, pxSize) {
    const grid = buildMatrix(text);
    if (!grid) return '';
    const n = grid.length;
    const quiet = 2;
    const dim = n + quiet * 2;
    const size = pxSize || 160;
    let d = '';
    for (let r = 0; r < n; r++) {
      for (let c = 0; c < n; c++) {
        if (grid[r][c] === 1) {
          d += 'M' + (c + quiet) + ',' + (r + quiet) + 'h1v1h-1z';
        }
      }
    }
    return '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ' + dim + ' ' + dim + '" width="' + size + '" height="' + size + '" shape-rendering="crispEdges">'
      + '<rect width="' + dim + '" height="' + dim + '" fill="#ffffff" rx="2"/>'
      + '<path d="' + d + '" fill="#0f172a"/>'
      + '</svg>';
  }

  global.KelimeQR = { buildMatrix, renderSvg };
  if (typeof module !== 'undefined' && module.exports) {
    module.exports = { buildMatrix, renderSvg };
  }
})(typeof window !== 'undefined' ? window : globalThis);
