// Brush strokes on the 3D view for the tools of the Model 3D panel: a press on the model draws, a press beside it (or
// with the camera brush) turns the camera as always. With fingers: one draws, a second one takes the stroke back and
// both move the camera. The rings show what the brush reaches, on both sides with the mirror on.
import * as THREE from 'three';

/**
 * h: { on() -> a brush is active, hit(x, y) -> hit or null, start(hit, x, y), frame(x, y, dt) every drawn frame while
 *      pressed, end(), cancel(), hover(x, y) }   (client coordinates)
 */
export class BrushInput {
  constructor(viewer, h) {
    this.viewer = viewer; this.h = h; this.id = null; this.at = null; this.down = new Map(); this.passing = false; this.over = null;
    const c = this.canvas = viewer.canvas, box = c.parentElement;
    // before the camera controls, which listen on the canvas itself
    box.addEventListener('pointerdown', e => this.press(e), true);
    box.addEventListener('pointermove', e => this.move(e), true);
    for (const t of ['pointerup', 'pointercancel']) box.addEventListener(t, e => this.lift(e, t === 'pointercancel'), true);
    c.addEventListener('pointerleave', () => { this.over = null; if (this.id === null) h.hover(null); });
    window.addEventListener('keydown', e => { if (e.key === 'Escape' && this.id !== null) { e.preventDefault(); e.stopPropagation(); this.drop(); } }, true);
  }
  get drawing() { return this.id !== null; }
  press(e) {
    if (this.passing || e.target !== this.canvas) return;
    this.down.set(e.pointerId, e);
    if (!this.h.on()) return;
    if (this.id !== null) {                                     // a second finger: no stroke, both move the camera
      const first = this.down.get(this.id);
      this.drop();
      this.passing = true;
      this.canvas.dispatchEvent(new PointerEvent('pointerdown', { pointerId: first.pointerId, pointerType: first.pointerType, isPrimary: true, bubbles: true, button: 0, buttons: 1, clientX: this.at[0], clientY: this.at[1] }));
      this.passing = false;
      return;
    }
    if (this.down.size > 1 || e.button !== 0) return;
    const hit = this.h.hit(e.clientX, e.clientY);
    if (!hit) return;
    e.stopPropagation(); e.preventDefault();
    this.id = e.pointerId; this.at = [e.clientX, e.clientY];
    try { this.canvas.setPointerCapture(e.pointerId); } catch { /* the pointer is gone already */ }
    this.viewer.onTick = dt => { if (this.id !== null) this.h.frame(this.at[0], this.at[1], Math.min(dt, 0.1)); };
    this.h.start(hit, e.clientX, e.clientY);
  }
  move(e) {
    if (this.passing) return;
    if (this.id === e.pointerId) { e.stopPropagation(); this.at = [e.clientX, e.clientY]; return; }
    if (this.id === null && this.h.on() && e.pointerType !== 'touch' && !e.buttons && e.target === this.canvas) {
      const wait = this.over !== null;
      this.over = [e.clientX, e.clientY];
      if (!wait) requestAnimationFrame(() => { const p = this.over; this.over = null; if (p && this.id === null && this.h.on()) this.h.hover(...p); });
    }
  }
  lift(e, lost) {
    if (this.passing) return;
    this.down.delete(e.pointerId);
    if (this.id !== e.pointerId) return;
    e.stopPropagation();
    if (lost) { this.drop(); return; }
    this.at = [e.clientX, e.clientY];
    this.h.frame(this.at[0], this.at[1], 0);                    // the last bit of a quick stroke
    this.id = null; this.viewer.onTick = null;
    this.h.end();
  }
  /** the stroke is taken back */
  drop() { if (this.id === null) return; this.id = null; this.viewer.onTick = null; this.h.cancel(); }
}

/** the ray under a point of the view: [origin, direction] */
export function rayAt(viewer, x, y) {
  const r = viewer.canvas.getBoundingClientRect(), p = new THREE.Vector2(((x - r.left) / r.width) * 2 - 1, 1 - ((y - r.top) / r.height) * 2), q = new THREE.Raycaster();
  viewer.camera.updateMatrixWorld();
  q.setFromCamera(p, viewer.camera);
  return [q.ray.origin.toArray(), q.ray.direction.toArray()];
}
/** which side of each part is drawn, as Surface.ray asks for it: names = the parts in its order */
export function sides(viewer, names) {
  const at = names.map(n => { const l = viewer.meshes.filter(m => m.userData.object.name === n).map(m => m.material.side); return !l.length || l.includes(THREE.DoubleSide) || new Set(l).size > 1 ? 0 : l[0] === THREE.BackSide ? -1 : 1; });
  return (part, front) => !at[part] || (at[part] > 0) === front;
}

/** the ring(s) of the brush on the surface */
export class BrushRing {
  constructor(viewer) {
    this.viewer = viewer;
    const pts = Array.from({ length: 48 }, (_, i) => new THREE.Vector3(Math.cos(i * Math.PI / 24), Math.sin(i * Math.PI / 24), 0));
    this.rings = [0, 1].map(i => {
      const l = new THREE.LineLoop(new THREE.BufferGeometry().setFromPoints(pts), new THREE.LineBasicMaterial({ color: i ? 0x9fd3ff : 0xffd34d, depthTest: false, transparent: true, opacity: 0.95 }));
      l.renderOrder = 2000; l.frustumCulled = false; l.visible = false;
      viewer.scene.add(l); return l;
    });
  }
  /** spots: [{p, n}] (at most two); null = none */
  show(spots, r) {
    this.rings.forEach((l, i) => {
      const s = spots && spots[i];
      l.visible = !!s;
      if (!s) return;
      l.position.fromArray(s.p); l.scale.setScalar(r);
      l.quaternion.setFromUnitVectors(new THREE.Vector3(0, 0, 1), new THREE.Vector3().fromArray(s.n));
    });
  }
}
/** marked triangles, drawn over the model */
export class Marks {
  constructor(viewer, color = 0xff3b4e) {
    this.mesh = new THREE.Mesh(new THREE.BufferGeometry(), new THREE.MeshBasicMaterial({ color, transparent: true, opacity: 0.6, side: THREE.DoubleSide, polygonOffset: true, polygonOffsetFactor: -2, polygonOffsetUnits: -2, depthWrite: false }));
    this.mesh.renderOrder = 1500; this.mesh.frustumCulled = false; this.mesh.visible = false;
    viewer.scene.add(this.mesh);
  }
  /** pos: 9 numbers per triangle */
  show(pos) { this.mesh.visible = !!pos && pos.length > 0; if (this.mesh.visible) { this.mesh.geometry.dispose(); this.mesh.geometry = new THREE.BufferGeometry(); this.mesh.geometry.setAttribute('position', new THREE.BufferAttribute(pos, 3)); } }
}
