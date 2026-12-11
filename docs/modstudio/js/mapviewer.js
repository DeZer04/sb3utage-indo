// The "Peta" view: a whole battle stage in place. The map model of stNNN.arc is authored in world space (centimetres,
// x/z 8000..88000); the props of a mission (mNNN.arc) are placed by its TSS lists (stage.js), drawn as instanced meshes
// that share the materials of the Viewer (the game's TEV). A fly camera (mouse/WASD, touch drag/pinch), frustum and
// distance culling, picking of a surface's material and textures, live texture updates.
import * as THREE from 'three';
import { Viewer } from './viewer.js';
import { Poser, mul } from './lmt.js';

const role = name => { const m = /_([BMEA])M\d*$/i.exec(name); return m ? { B: 'base', M: 'mask', E: 'env', A: 'alpha' }[m[1].toUpperCase()] : 'base'; };

export class MapViewer extends Viewer {
  constructor(canvas) {
    super(canvas);
    this.controls.enabled = false;
    this.floor.visible = false;
    this.camera.near = 20; this.camera.far = 400000; this.camera.fov = 55;
    this.camera.updateProjectionMatrix();
    this.statics = [];          // {mesh, group, kind, radius}
    this.byTexPath = new Map(); // texture ARC path -> THREE.Texture (shared by every map mesh using it)
    this.yaw = 0; this.pitch = -0.25; this.speed = 2000; this.keys = new Set();
    this.drawDist = 60000;
    this.scene.fog = null;
    this.scene.background = new THREE.Color(0x9db3c6);     // behind the sky models (and where a stage has none)
    // two light sets like the game's: the scene's (scr_*: the map and its props) and the objects' (obj_*: people);
    // directions are world space (towards the light) and turned into view space every frame
    const U = this.uniformsShared;
    this.objUniforms = { ...U, keyDir: { value: new THREE.Vector3() }, keyColor: { value: U.keyColor.value.clone() }, fillDir: { value: new THREE.Vector3() },
      fillColor: { value: U.fillColor.value.clone() }, ambOverride: { value: new THREE.Vector4(0, 0, 0, 0) } };
    this.lightsWorld = null;
    this.anims = [];             // gimmicks moving with their LMT (windmill blades, bridges ...)
    this.lods = [];              // instanced near / far model pairs, split by distance in cull()
    this.lodDist = 9000;
    this.reduceMotion = matchMedia('(prefers-reduced-motion: reduce)').matches;   // gimmicks stand still then
    this.setupFly(canvas);
  }

  clearMap() {
    for (const s of this.statics) { this.scene.remove(s.mesh); s.mesh.geometry.dispose(); }
    const mats = new Set(this.statics.map(s => s.mesh.material));
    for (const m of mats) m.dispose();
    this.statics = [];
    this.anims = []; this.lods = [];
    for (const t of this.byTexPath.values()) t.dispose();
    this.byTexPath.clear();
  }

  /** a texture once per ARC path: {rgba, w, h} */
  texFor(path, t) {
    let tx = this.byTexPath.get(path);
    if (!tx) { tx = this.makeTexture(t); this.byTexPath.set(path, tx); }
    return tx;
  }

  /**
   * One parsed RMD, drawn at every matrix of `placements` (THREE.Matrix4[], null = once at the origin).
   * texByName: Map(MDL0 texture name -> THREE.Texture). kind: 'map' | 'prop' | 'sky'. info: shown when picked.
   */
  addModel(model, texByName, placements, kind, info) {
    const blank = this.blank || (this.blank = this.makeTexture({ rgba: new Uint8Array([255, 255, 255, 255]), w: 1, h: 1 }));
    const draws = model.draws.length ? model.draws : model.objects.map((o, i) => ({ mat: 0, obj: i, xlu: false }));
    const matCache = new Map();
    for (const dr of draws) {
      const o = model.objects.find(x => x.index === dr.obj), mat = model.materials.find(x => x.index === dr.mat);
      if (!o || !mat) continue;
      const g = o.geometry, geo = new THREE.BufferGeometry();
      geo.setAttribute('position', new THREE.BufferAttribute(g.pos, 3));
      geo.setAttribute('normal', new THREE.BufferAttribute(g.nrm || new Float32Array(g.pos.length).fill(0), 3));
      geo.setAttribute('uv', new THREE.BufferAttribute(g.uv || new Float32Array(g.pos.length / 3 * 2), 2));
      geo.setAttribute('uvB', new THREE.BufferAttribute(g.uv1 || g.uv || new Float32Array(g.pos.length / 3 * 2), 2));
      geo.setAttribute('color4', new THREE.BufferAttribute(g.col || new Float32Array(g.pos.length / 3 * 4).fill(1), 4));
      geo.setIndex(new THREE.BufferAttribute(g.index, 1));
      geo.computeBoundingSphere();
      let material = matCache.get(mat.index);
      if (!material) {
        const layers = mat.layers.map(L => ({ ...L, role: role(L.tex) }));
        const shared = this.uniformsShared;
        if (kind === 'soldier') this.uniformsShared = this.objUniforms;          // people are lit by the obj_* lights
        try { material = (mat.gx && this.tevMaterial(mat, dr, layers, blank, texByName)) || this.simpleMaterial(mat, dr, layers, blank, texByName); }
        finally { this.uniformsShared = shared; }
        if (kind === 'sky') {
          // the sky keeps the studio's neutral light: no stage ambient, no fog (the game draws it unlit with its own colour)
          material.depthWrite = false; material.fog = false;
          Object.assign(material.uniforms, { fogColor: { value: new THREE.Vector4(0, 0, 0, 0) }, ambOverride: { value: new THREE.Vector4(0, 0, 0, 0) },
            keyColor: { value: new THREE.Color(0.5, 0.49, 0.47) }, fillColor: { value: new THREE.Color(0.12, 0.13, 0.16) } });
        }
        matCache.set(mat.index, material);
      }
      let mesh;
      if (placements && placements.length) {
        mesh = new THREE.InstancedMesh(geo, material, placements.length);
        placements.forEach((m, i) => mesh.setMatrixAt(i, m));
        mesh.instanceMatrix.needsUpdate = true;
        mesh.computeBoundingSphere();
      } else mesh = new THREE.Mesh(geo, material);
      mesh.renderOrder = kind === 'sky' ? -10 : (dr.xlu || material.transparent ? 1000 : 0);
      mesh.userData = { object: o, material: mat, layers: mat.layers, info, kind };
      this.scene.add(mesh);
      const sph = mesh.boundingSphere || geo.boundingSphere;
      this.statics.push({ mesh, kind, center: sph.center.clone(), radius: sph.radius });
    }
  }

  /**
   * The mission's lighting (lds.js values): {scene: {dir, color, ambient}, obj: {key: {dir, color}, back: {dir, color},
   * ambient}, fog: {color, start, end}}; null = the studio's neutral light.
   */
  setLighting(L) {
    const U = this.uniformsShared, O = this.objUniforms;
    this.lightsWorld = L;
    if (!L) {
      U.keyColor.value.setRGB(0.5, 0.49, 0.47); U.fillColor.value.setRGB(0.12, 0.13, 0.16); U.ambOverride.value.set(0, 0, 0, 0);
      O.keyColor.value.copy(U.keyColor.value); O.fillColor.value.copy(U.fillColor.value); O.ambOverride.value.set(0, 0, 0, 0);
      U.fogColor.value.set(0, 0, 0, 0);
      return;
    }
    const c3 = (t, c) => t.setRGB(c[0], c[1], c[2]);
    if (L.scene) { c3(U.keyColor.value, L.scene.color); U.fillColor.value.setRGB(0, 0, 0); U.ambOverride.value.set(L.scene.ambient[0], L.scene.ambient[1], L.scene.ambient[2], 1); }
    if (L.obj) { c3(O.keyColor.value, L.obj.key.color); c3(O.fillColor.value, L.obj.back.color); O.ambOverride.value.set(L.obj.ambient[0], L.obj.ambient[1], L.obj.ambient[2], 1); }
    if (L.fog) { U.fogColor.value.set(L.fog.color[0], L.fog.color[1], L.fog.color[2], 1); U.fogRange.value.set(L.fog.start, L.fog.end); this.scene.background.setRGB(L.fog.color[0], L.fog.color[1], L.fog.color[2]); }
    else U.fogColor.value.set(0, 0, 0, 0);
  }
  /** world light directions -> view space (the shaders' normals are view space) */
  updateLightDirs() {
    const L = this.lightsWorld, U = this.uniformsShared, O = this.objUniforms, m = this.camera.matrixWorldInverse;
    const v = (out, d) => out.set(d[0], d[1], d[2]).normalize().transformDirection(m);
    if (L && L.scene) { v(U.keyDir.value, L.scene.dir); U.fillDir.value.set(0, 0, 1); }
    if (L && L.obj) { v(O.keyDir.value, L.obj.key.dir); v(O.fillDir.value, L.obj.back.dir); }
    else { O.keyDir.value.copy(U.keyDir.value); O.fillDir.value.copy(U.fillDir.value); }
  }

  setKindVisible(kind, on) { for (const s of this.statics) if (s.kind === kind) s.mesh.userData.hidden = !on; this.cull(); }
  setWire(on) { for (const s of this.statics) s.mesh.material.wireframe = on; }

  /** start above the middle of what is loaded, looking across it */
  home() {
    // inside the map, a few storeys above its typical ground, looking across its middle
    const box = new THREE.Box3(), ys = [];
    for (const s of this.statics) if (s.kind === 'map') { box.expandByPoint(s.center); ys.push(s.center.y); }
    if (box.isEmpty()) return;
    ys.sort((a, b) => a - b);
    const c = box.getCenter(new THREE.Vector3()), size = box.getSize(new THREE.Vector3()), ground = ys[Math.floor(ys.length * 0.3)];
    this.camera.position.set(c.x, ground + 7000, c.z + Math.max(size.x, size.z) * 0.3);
    this.yaw = 0; this.pitch = -0.35;
    this.cull();
  }
  /** a camera like the game's at the start: behind player 1, looking where they face (angY degrees, forward sin/cos) */
  toStart(start) {
    const [x, y, z] = start.pos[0], a = start.angY[0] * Math.PI / 180;
    const head = new THREE.Vector3(x, y + 170, z);
    this.camera.position.copy(this.nudge(head, new THREE.Vector3(x - Math.sin(a) * 1000, y + 420, z - Math.cos(a) * 1000)));
    this.yaw = a + Math.PI; this.pitch = -0.12;
    this.cull();
  }
  addStartMarkers(start) {
    const geo = new THREE.ConeGeometry(28, 110, 12); geo.rotateX(Math.PI); geo.translate(0, 55, 0);
    start.pos.forEach((p, i) => {
      const mesh = new THREE.Mesh(geo, new THREE.MeshBasicMaterial({ color: i ? 0x3a7bd5 : 0xd5413a }));
      mesh.position.set(p[0], p[1] + 210, p[2]);
      mesh.userData = { info: { rmd: `Start pemain ${i + 1}`, arc: `mPlInitPos / mPlAngY ${start.angY[i]}°` }, kind: 'marker', layers: [], material: { name: '-' }, object: { name: '-' } };
      this.scene.add(mesh);
      this.statics.push({ mesh, kind: 'marker', center: mesh.position.clone(), radius: 200 });
    });
  }
  /**
   * A model whose far version (_LOD1 / Lod1) takes over beyond lodDist: both are added with every placement and
   * cull() hands each placement to one of them (InstancedMesh count + matrices).
   */
  addModelLod(near, far, texNear, texFar, placements, kind, info) {
    const a = this.statics.length;
    this.addModel(near, texNear, placements, kind, info);
    const b = this.statics.length;
    this.addModel(far, texFar, placements, kind, { ...info, far: true });
    const nearM = this.statics.slice(a, b).map(s => s.mesh), farM = this.statics.slice(b).map(s => s.mesh);
    const centres = placements.map(m => new THREE.Vector3().setFromMatrixPosition(m));
    this.lods.push({ near: nearM, far: farM, mats: placements, centres, sig: '' });
  }
  /** a gimmick that moves: its meshes are re-skinned from the motion every frame (all placements share the phase) */
  addAnimated(model, texByName, placements, kind, info, anim) {
    const a = this.statics.length;
    this.addModel(model, texByName, placements, kind, info);
    const meshes = this.statics.slice(a).map(s => s.mesh);
    MapViewer.ownBuffers(meshes);
    this.anims.push({ model, poser: new Poser(model), motion: anim.motion, frames: anim.motion.frames, loop: anim.motion.loop, f: 0, meshes });
  }
  /** meshes re-skinned every frame get position / normal arrays of their own (the model's stay the bind pose) */
  static ownBuffers(meshes) {
    for (const m of meshes) {
      const g = m.userData.object.geometry;
      m.geometry.setAttribute('position', new THREE.BufferAttribute(g.pos.slice(), 3));
      if (g.nrm) m.geometry.setAttribute('normal', new THREE.BufferAttribute(g.nrm.slice(), 3));
    }
  }
  animate(dt) {
    for (const A of this.anims) {
      if (!A.meshes.some(m => m.visible)) continue;
      A.f += dt * 60;
      if (A.f >= A.frames) A.f = A.loop !== undefined && A.loop < A.frames && A.loop !== 0xFFFFFFFF ? A.loop + (A.f - A.frames) % Math.max(1, A.frames - A.loop) : A.f % A.frames;
      const world = A.poser.pose(A.motion, A.f), skin = world.map((w, i) => (w ? mul(w, A.poser.invBind[i]) : null));
      for (const mesh of A.meshes) {
        const g = mesh.userData.object.geometry, P = mesh.geometry.attributes.position, out = P.array, nv = g.pos.length / 3;
        for (let v = 0; v < nv; v++) {
          const x = g.pos[v * 3], y = g.pos[v * 3 + 1], z = g.pos[v * 3 + 2];
          let ax = 0, ay = 0, az = 0, ws = 0;
          for (let k = 0; k < 4; k++) {
            const w = g.skinW[v * 4 + k], M = w > 0 && skin[g.skinI[v * 4 + k]];
            if (!M) continue;
            ws += w; ax += w * (M[0] * x + M[4] * y + M[8] * z + M[12]); ay += w * (M[1] * x + M[5] * y + M[9] * z + M[13]); az += w * (M[2] * x + M[6] * y + M[10] * z + M[14]);
          }
          if (ws) { out[v * 3] = ax / ws; out[v * 3 + 1] = ay / ws; out[v * 3 + 2] = az / ws; }
        }
        P.needsUpdate = true;
      }
    }
  }
  /** a camera like a game's: from the player's head towards `want`, stopped in front of walls and rocks */
  nudge(from, want) {
    const dir = new THREE.Vector3().subVectors(want, from), len = dir.length();
    if (len < 1) return want;
    dir.normalize();
    const ray = new THREE.Raycaster(from, dir, 0, len);
    const hit = ray.intersectObjects(this.statics.filter(s => (s.kind === 'map' || s.kind === 'prop') && !s.mesh.userData.hidden).map(s => s.mesh), false)[0];
    return hit ? from.clone().addScaledVector(dir, Math.max(80, hit.distance - 60)) : want;
  }

  /** officers without a known model: gold stand-ins at their places (instanced), picked like the soldiers */
  addOfficers(mats, info) {
    const geo = new THREE.CapsuleGeometry(45, 110, 4, 10); geo.translate(0, 100, 0);
    const mesh = new THREE.InstancedMesh(geo, new THREE.MeshBasicMaterial({ color: 0xd9a74b }), mats.length);
    mats.forEach((m, i) => mesh.setMatrixAt(i, m));
    mesh.instanceMatrix.needsUpdate = true; mesh.computeBoundingSphere();
    mesh.userData = { info, kind: 'soldier', layers: [], material: { name: '-' }, object: { name: '-' } };
    this.scene.add(mesh);
    this.statics.push({ mesh, kind: 'soldier', center: mesh.boundingSphere.center.clone(), radius: mesh.boundingSphere.radius });
  }
  /** fly to a point: the camera `dist` away (behind, above), looking at it */
  lookAt(target, dist = 1500) {
    const off = new THREE.Vector3(Math.sin(this.yaw), 0, Math.cos(this.yaw)).multiplyScalar(dist);
    off.y = dist * 0.45;
    this.camera.position.copy(target).add(off);
    const f = new THREE.Vector3().subVectors(target, this.camera.position);
    this.yaw = Math.atan2(-f.x, -f.z); this.pitch = Math.atan2(f.y, Math.hypot(f.x, f.z));
    this.cull();
  }
  goTo(pos, yaw = this.yaw) { this.camera.position.set(pos[0], pos[1] + 600, pos[2]); this.yaw = yaw; this.pitch = -0.2; }

  cull() {
    const cam = this.camera.position, far = this.drawDist;
    // near / far models: every placement goes to one of the pair
    for (const L of this.lods) {
      const near = [], farI = [];
      L.centres.forEach((c, i) => (cam.distanceTo(c) < this.lodDist ? near : farI).push(i));
      const sig = near.join(',');
      if (sig === L.sig) continue;
      L.sig = sig;
      for (const [meshes, idx] of [[L.near, near], [L.far, farI]]) for (const m of meshes) {
        idx.forEach((i, k) => m.setMatrixAt(k, L.mats[i]));
        m.count = idx.length; m.instanceMatrix.needsUpdate = true;
        m.userData.lodEmpty = !idx.length;
        m.userData.instIndex = idx;
      }
    }
    for (const s of this.statics) {
      const hidden = s.mesh.userData.hidden;
      s.mesh.visible = !hidden && !s.mesh.userData.lodEmpty && (s.kind === 'sky' || s.kind === 'map' || s.kind === 'marker' || cam.distanceTo(s.center) - s.radius < far);
    }
  }

  setupFly(el) {
    const look = (dx, dy) => { this.yaw -= dx * 0.004; this.pitch = Math.max(-1.5, Math.min(1.5, this.pitch - dy * 0.004)); };
    let drag = null;
    el.addEventListener('pointerdown', e => { if (e.pointerType === 'mouse') { drag = [e.clientX, e.clientY]; el.setPointerCapture(e.pointerId); } });
    el.addEventListener('pointermove', e => { if (drag && e.pointerType === 'mouse') { look(e.clientX - drag[0], e.clientY - drag[1]); drag = [e.clientX, e.clientY]; } });
    el.addEventListener('pointerup', () => { drag = null; });
    el.addEventListener('wheel', e => { e.preventDefault(); this.move(0, 0, -Math.sign(e.deltaY) * this.speed * 0.6); }, { passive: false });
    // touch: one finger looks, two fingers pinch to fly forward/back and drag to slide
    let touches = null;
    el.addEventListener('touchstart', e => { touches = [...e.touches].map(t => [t.clientX, t.clientY]); }, { passive: true });
    el.addEventListener('touchmove', e => {
      const now = [...e.touches].map(t => [t.clientX, t.clientY]);
      if (touches && now.length === 1 && touches.length === 1) look(now[0][0] - touches[0][0], now[0][1] - touches[0][1]);
      else if (touches && now.length === 2 && touches.length === 2) {
        const d0 = Math.hypot(touches[0][0] - touches[1][0], touches[0][1] - touches[1][1]), d1 = Math.hypot(now[0][0] - now[1][0], now[0][1] - now[1][1]);
        const mx = (now[0][0] + now[1][0] - touches[0][0] - touches[1][0]) / 2, my = (now[0][1] + now[1][1] - touches[0][1] - touches[1][1]) / 2;
        this.move(-mx * this.speed * 0.004, my * this.speed * 0.004, (d1 - d0) * this.speed * 0.01);
      }
      touches = now;
      e.preventDefault();
    }, { passive: false });
    el.tabIndex = 0;
    el.addEventListener('keydown', e => { this.keys.add(e.key.toLowerCase()); if (['w', 'a', 's', 'd', 'q', 'e', 'arrowup', 'arrowdown', 'arrowleft', 'arrowright'].includes(e.key.toLowerCase())) e.preventDefault(); });
    el.addEventListener('keyup', e => this.keys.delete(e.key.toLowerCase()));
    el.addEventListener('blur', () => this.keys.clear());
    el.addEventListener('pointerdown', () => el.focus());
  }

  /** right, up, forward in camera space */
  move(r, u, f) {
    const fw = new THREE.Vector3(-Math.sin(this.yaw) * Math.cos(this.pitch), Math.sin(this.pitch), -Math.cos(this.yaw) * Math.cos(this.pitch));
    const rt = new THREE.Vector3(Math.cos(this.yaw), 0, -Math.sin(this.yaw));
    this.camera.position.addScaledVector(rt, r).addScaledVector(fw, f).y += u;
  }

  tick() {
    const dt = Math.min(0.1, this.clock.getDelta()), k = this.keys, sp = this.speed * dt * (k.has('shift') ? 4 : 1);
    if (this.anims.length && !this.reduceMotion) this.animate(dt);
    if (k.size) {
      this.move((k.has('d') || k.has('arrowright') ? sp : 0) - (k.has('a') || k.has('arrowleft') ? sp : 0),
        (k.has('e') ? sp : 0) - (k.has('q') ? sp : 0),
        (k.has('w') || k.has('arrowup') ? sp : 0) - (k.has('s') || k.has('arrowdown') ? sp : 0));
    }
    const c = this.camera;
    c.rotation.order = 'YXZ'; c.rotation.y = this.yaw; c.rotation.x = this.pitch; c.rotation.z = 0;
    if (this.lightsWorld) { c.updateMatrixWorld(); this.updateLightDirs(); }
    if ((this.frameN = (this.frameN || 0) + 1) % 10 === 0) this.cull();
    if (this.onMove && this.frameN % 15 === 0) this.onMove(c.position);
    this.renderer.render(this.scene, c);
  }

  pickAt(clientX, clientY) {
    const r = this.canvas.getBoundingClientRect();
    const p = new THREE.Vector2(((clientX - r.left) / r.width) * 2 - 1, -((clientY - r.top) / r.height) * 2 + 1);
    const ray = new THREE.Raycaster();
    ray.setFromCamera(p, this.camera);
    const hit = ray.intersectObjects(this.statics.filter(s => s.mesh.visible && s.kind !== 'sky').map(s => s.mesh), false)[0];
    return hit ? { mesh: hit.object, point: hit.point, instance: hit.instanceId } : null;
  }
}
