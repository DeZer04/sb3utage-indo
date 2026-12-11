// Texture editing helpers of the Mod Studio: HSV recolour of a region, region masks from the model (UV islands,
// whole materials, similar colours), PNG in/out through a canvas.

export function rgb2hsv(r, g, b) {
  const mx = Math.max(r, g, b), mn = Math.min(r, g, b), d = mx - mn;
  let h = 0;
  if (d) {
    if (mx === r) h = ((g - b) / d) % 6; else if (mx === g) h = (b - r) / d + 2; else h = (r - g) / d + 4;
    h *= 60; if (h < 0) h += 360;
  }
  return [h, mx ? d / mx : 0, mx / 255];
}
export function hsv2rgb(h, s, v) {
  h = ((h % 360) + 360) % 360;
  const c = v * s, x = c * (1 - Math.abs(((h / 60) % 2) - 1)), m = v - c;
  let r, g, b;
  if (h < 60) [r, g, b] = [c, x, 0]; else if (h < 120) [r, g, b] = [x, c, 0]; else if (h < 180) [r, g, b] = [0, c, x];
  else if (h < 240) [r, g, b] = [0, x, c]; else if (h < 300) [r, g, b] = [x, 0, c]; else [r, g, b] = [c, 0, x];
  return [Math.round((r + m) * 255), Math.round((g + m) * 255), Math.round((b + m) * 255)];
}

/**
 * Recolour `src` (RGBA) into a new array: hue shift (degrees) or colorize (fixed hue, saturation = sat / 2), saturation and value factors,
 * only where mask (Uint8Array w*h, 0..255 = blend) is set (null = everywhere). Alpha is kept.
 */
export function recolour(src, mask, { hue = 0, sat = 1, val = 1, colorize = false, colorHue = 0 } = {}) {
  const out = new Uint8Array(src);
  const n = src.length >> 2;
  for (let i = 0; i < n; i++) {
    const m = mask ? mask[i] : 255;
    if (!m) continue;
    const o = i * 4;
    let [h, s, v] = rgb2hsv(src[o], src[o + 1], src[o + 2]);
    // colorize: one hue, and the saturation slider sets the saturation itself (grey parts get colour too)
    h = colorize ? colorHue : h + hue;
    s = colorize ? Math.min(1, sat / 2) : Math.min(1, s * sat);
    v = Math.min(1, v * val);
    const [r, g, b] = hsv2rgb(h, s, v);
    if (m === 255) { out[o] = r; out[o + 1] = g; out[o + 2] = b; }
    else { const t = m / 255; out[o] = src[o] + (r - src[o]) * t; out[o + 1] = src[o + 1] + (g - src[o + 1]) * t; out[o + 2] = src[o + 2] + (b - src[o + 2]) * t; }
  }
  return out;
}

/** Fill triangles (UV coordinates, any range: wrapped like GX repeat) into a w*h mask. tris: Float32Array of u,v x3 */
export function rasterUV(mask, w, h, tris) {
  for (let t = 0; t < tris.length; t += 6) {
    const x0 = tris[t] * w, y0 = tris[t + 1] * h, x1 = tris[t + 2] * w, y1 = tris[t + 3] * h, x2 = tris[t + 4] * w, y2 = tris[t + 5] * h;
    const minX = Math.floor(Math.min(x0, x1, x2)), maxX = Math.ceil(Math.max(x0, x1, x2));
    const minY = Math.floor(Math.min(y0, y1, y2)), maxY = Math.ceil(Math.max(y0, y1, y2));
    if (maxX - minX > 4 * w || maxY - minY > 4 * h) continue;          // degenerate / huge
    const area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
    if (Math.abs(area) < 1e-9) continue;
    for (let y = minY; y <= maxY; y++) for (let x = minX; x <= maxX; x++) {
      const px = x + 0.5, py = y + 0.5;
      const a = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) / area;
      const b = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) / area;
      const c = 1 - a - b;
      if (a < -0.02 || b < -0.02 || c < -0.02) continue;
      const wx = ((x % w) + w) % w, wy = ((y % h) + h) % h;
      mask[wy * w + wx] = 255;
    }
  }
  return mask;
}

/** Grow the set pixels by r (CMPR works on 4x4 blocks and filtering reads neighbours). */
export function dilate(mask, w, h, r = 2) {
  let cur = mask;
  for (let k = 0; k < r; k++) {
    const nx = new Uint8Array(cur);
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      if (cur[y * w + x]) continue;
      if ((x > 0 && cur[y * w + x - 1]) || (x + 1 < w && cur[y * w + x + 1]) || (y > 0 && cur[(y - 1) * w + x]) || (y + 1 < h && cur[(y + 1) * w + x])) nx[y * w + x] = 255;
    }
    cur = nx;
  }
  return cur;
}

/** UV islands of an indexed mesh: per triangle an island id (triangles sharing a UV index are connected). */
export function uvIslands(index, uvi) {
  const nt = index.length / 3, parent = new Int32Array(nt).map((_, i) => i);
  const find = i => { while (parent[i] !== i) { parent[i] = parent[parent[i]]; i = parent[i]; } return i; };
  const owner = new Map();
  for (let t = 0; t < nt; t++) for (let k = 0; k < 3; k++) {
    const u = uvi[index[t * 3 + k]];
    const key = u >= 0 ? u : -1 - index[t * 3 + k];
    const o = owner.get(key);
    if (o === undefined) owner.set(key, t); else { const a = find(o), b = find(t); if (a !== b) parent[a] = b; }
  }
  const ids = new Int32Array(nt);
  for (let t = 0; t < nt; t++) ids[t] = find(t);
  return ids;
}

/** UV triangles (u,v x3) of a geometry, optionally only the triangles whose island id is in `islands`. */
export function uvTris(geo, ids = null, islands = null) {
  const out = [];
  for (let t = 0; t < geo.index.length / 3; t++) {
    if (islands && !islands.has(ids[t])) continue;
    for (let k = 0; k < 3; k++) { const v = geo.index[t * 3 + k]; out.push(geo.uv[v * 2], geo.uv[v * 2 + 1]); }
  }
  return Float32Array.from(out);
}

/** pixels whose colour is close to (r,g,b): hue within tol degrees and similar saturation/brightness */
export function colourMask(rgba, w, h, [r, g, b], tol = 18, within = null) {
  const [h0, s0, v0] = rgb2hsv(r, g, b), mask = new Uint8Array(w * h);
  for (let i = 0; i < w * h; i++) {
    if (within && !within[i]) continue;
    const o = i * 4, [hh, ss, vv] = rgb2hsv(rgba[o], rgba[o + 1], rgba[o + 2]);
    const dh = Math.min(Math.abs(hh - h0), 360 - Math.abs(hh - h0));
    const grey = s0 < 0.12;
    if (grey ? ss < 0.18 && Math.abs(vv - v0) < tol / 100 : dh <= tol && Math.abs(ss - s0) < 0.45 && Math.abs(vv - v0) < 0.5) mask[i] = 255;
  }
  return mask;
}

// ------------------------------------------------------------------------------------------------ browser only
export async function rgbaToPngBlob(rgba, w, h) {
  const c = document.createElement('canvas');
  c.width = w; c.height = h;
  c.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(rgba.buffer, rgba.byteOffset, rgba.length), w, h), 0, 0);
  return new Promise(res => c.toBlob(res, 'image/png'));
}

/** decode an image file -> {rgba, w, h}; with (tw, th) it is resized to that size */
export async function fileToRgba(file, tw = 0, th = 0) {
  const bmp = await createImageBitmap(file, { premultiplyAlpha: 'none', colorSpaceConversion: 'none' });
  const w = tw || bmp.width, h = th || bmp.height;
  const c = document.createElement('canvas');
  c.width = w; c.height = h;
  const g = c.getContext('2d', { willReadFrequently: true });
  g.imageSmoothingQuality = 'high';
  g.drawImage(bmp, 0, 0, w, h);
  const d = g.getImageData(0, 0, w, h).data;
  return { rgba: new Uint8Array(d.buffer, d.byteOffset, d.length), w, h, srcW: bmp.width, srcH: bmp.height };
}

export function thumbCanvas(rgba, w, h, max = 96) {
  const c = document.createElement('canvas');
  const k = Math.min(1, max / Math.max(w, h));
  c.width = Math.max(1, Math.round(w * k)); c.height = Math.max(1, Math.round(h * k));
  const full = document.createElement('canvas');
  full.width = w; full.height = h;
  full.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(rgba), w, h), 0, 0);
  c.getContext('2d').drawImage(full, 0, 0, c.width, c.height);
  return c;
}
