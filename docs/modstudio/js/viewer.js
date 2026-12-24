// The Mod Studio's 3D view: an RMD (parsed by rmd.js) as three.js skinned meshes on one skeleton, its textures,
// a motion (lmt.js Poser), an orbit camera and a warm three-point light like the game's Persiapan screen.
// Materials run the game's own TEV stages (gx.js -> GLSL), lit through the material's light channel by a key and a fill
// light; a material without a readable TEV setup falls back to an approximation (colour x light + MM x EM sphere map).
import * as THREE from 'three';
import { OrbitControls } from '../vendor/three-0.170.0/OrbitControls.js';
import { Poser } from './lmt.js';
import { tevFragment } from './gx.js';

const VERT = `
#include <common>
#include <skinning_pars_vertex>
attribute vec4 color4;
attribute vec2 uvB;
varying vec2 vUv;
varying vec2 vUvB;
varying vec3 vPos;
varying vec3 vNormal;
varying vec4 vColor;
varying vec3 vView;
void main() {
  #include <beginnormal_vertex>
  #include <skinbase_vertex>
  #include <skinnormal_vertex>
  #include <begin_vertex>
  #include <skinning_vertex>
  #ifdef USE_INSTANCING
  transformed = (instanceMatrix * vec4(transformed, 1.0)).xyz;   // a placed stage prop (InstancedMesh)
  objectNormal = mat3(instanceMatrix) * objectNormal;
  #endif
  vec4 mv = modelViewMatrix * vec4(transformed, 1.0);
  vNormal = normalize(normalMatrix * objectNormal);
  vUv = uv;
  vUvB = uvB;
  vPos = position;
  vColor = color4;
  vView = -mv.xyz;
  gl_Position = projectionMatrix * mv;
}`;
// how much one bone moves each point: grey = not at all, then blue, green, yellow, red = all of it (Kuas bobot)
const HEAT_VERT = `
#include <common>
#include <skinning_pars_vertex>
attribute float heat;
varying float vHeat;
varying vec3 vNormal;
void main() {
  #include <beginnormal_vertex>
  #include <skinbase_vertex>
  #include <skinnormal_vertex>
  #include <begin_vertex>
  #include <skinning_vertex>
  vNormal = normalize(normalMatrix * objectNormal);
  vHeat = heat;
  gl_Position = projectionMatrix * modelViewMatrix * vec4(transformed, 1.0);
}`;
const HEAT_FRAG = `
uniform float highlight;
varying float vHeat;
varying vec3 vNormal;
void main() {
  vec3 n = normalize(vNormal);
  if (!gl_FrontFacing) n = -n;
  float h = clamp(vHeat, 0.0, 1.0), light = 0.55 + 0.45 * max(dot(n, normalize(vec3(-0.3, 0.5, 0.8))), 0.0);
  vec3 c = h < 0.34 ? mix(vec3(0.16, 0.36, 0.95), vec3(0.10, 0.75, 0.45), h / 0.34) : h < 0.67 ? mix(vec3(0.10, 0.75, 0.45), vec3(0.98, 0.83, 0.20), (h - 0.34) / 0.33) : mix(vec3(0.98, 0.83, 0.20), vec3(0.95, 0.16, 0.14), (h - 0.67) / 0.33);
  c = mix(vec3(0.42, 0.42, 0.45), c, smoothstep(0.0, 0.05, h));
  gl_FragColor = vec4(mix(c * light, vec3(1.0), highlight * 0.4), 1.0);
}`;
const FRAG = `
uniform sampler2D tBase;
uniform sampler2D tMask;
uniform sampler2D tEnv;
uniform sampler2D tAlpha;
uniform float hasAlpha;
uniform vec4 has;          // base, mask, env, chrome strength
uniform vec3 keyDir;
uniform vec3 keyColor;
uniform vec3 fillDir;
uniform vec3 fillColor;
uniform vec3 ambient;
uniform vec3 rimColor;
uniform float alphaCut;
uniform float highlight;
uniform vec4 fogColor; uniform vec2 fogRange;
varying vec2 vUv;
varying vec3 vNormal;
varying vec4 vColor;
varying vec3 vView;
void main() {
  vec3 n = normalize(vNormal);
  if (!gl_FrontFacing) n = -n;
  vec4 base = has.x > 0.5 ? texture2D(tBase, vUv) : vec4(0.75, 0.75, 0.75, 1.0);
  if (hasAlpha > 0.5) base.a = texture2D(tAlpha, vUv).r;
  if (base.a < alphaCut) discard;
  vec3 light = ambient + keyColor * max(dot(n, keyDir), 0.0) + fillColor * max(dot(n, fillDir), 0.0);
  vec2 s = n.xy * 0.5 + 0.5;
  vec3 env = has.z > 0.5 ? texture2D(tEnv, vec2(s.x, 1.0 - s.y)).rgb : vec3(0.0);
  vec3 mask = has.y > 0.5 ? texture2D(tMask, vUv).rgb : base.rgb;
  vec3 c = base.rgb * vColor.rgb * light + mask * env * has.w * (0.15 + 0.35 * light);
  float rim = pow(1.0 - clamp(dot(n, normalize(vView)), 0.0, 1.0), 3.0);
  c += rimColor * rim;
  if (fogColor.a > 0.0) c = mix(c, fogColor.rgb, clamp((length(vView) - fogRange.x) / max(1.0, fogRange.y - fogRange.x), 0.0, 1.0) * fogColor.a);
  c = mix(c, vec3(1.0, 0.85, 0.2), highlight * 0.45);
  gl_FragColor = vec4(c, has.x > 0.5 || hasAlpha > 0.5 ? base.a : 1.0);
}`;

const WRAP = [THREE.ClampToEdgeWrapping, THREE.RepeatWrapping, THREE.MirroredRepeatWrapping];
// texture roles by name: _BM colour, _MM mask, _EM sphere map, _AM alpha (hair), with optional digits (_EM02)
const role = name => { const m = /_([BMEA])M\d*$/i.exec(name); return m ? { B: 'base', M: 'mask', E: 'env', A: 'alpha' }[m[1].toUpperCase()] : 'base'; };

export class Viewer {
  constructor(canvas) {
    this.canvas = canvas;
    this.renderer = new THREE.WebGLRenderer({ canvas, antialias: true, alpha: true, powerPreference: 'default' });
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
    this.renderer.outputColorSpace = THREE.LinearSRGBColorSpace;
    this.scene = new THREE.Scene();
    this.camera = new THREE.PerspectiveCamera(30, 1, 1, 5000);
    this.camera.position.set(0, 110, 420);
    this.controls = new OrbitControls(this.camera, canvas);
    this.controls.target.set(0, 90, 0);
    this.controls.enableDamping = true;
    this.controls.screenSpacePanning = true;
    this.group = new THREE.Group();
    this.scene.add(this.group);
    const floor = new THREE.Mesh(new THREE.CircleGeometry(90, 48), new THREE.MeshBasicMaterial({ color: 0x000000, transparent: true, opacity: 0.25, depthWrite: false }));
    floor.rotation.x = -Math.PI / 2;
    this.scene.add(floor);
    this.floor = floor;
    this.uniformsShared = {
      keyDir: { value: new THREE.Vector3(-0.45, 0.6, 0.66).normalize() },
      keyColor: { value: new THREE.Color(0.50, 0.49, 0.47) },
      fillDir: { value: new THREE.Vector3(0.7, 0.1, 0.3).normalize() },
      fillColor: { value: new THREE.Color(0.12, 0.13, 0.16) },
      ambient: { value: new THREE.Color(0.48, 0.48, 0.50) },
      rimColor: { value: new THREE.Color(0.10, 0.10, 0.12) },
      // the stage's own lighting and fog (Peta): ambient register override (w = on), fog colour (a = on) and range
      ambOverride: { value: new THREE.Vector4(0, 0, 0, 0) },
      fogColor: { value: new THREE.Vector4(0, 0, 0, 0) },
      fogRange: { value: new THREE.Vector2(0, 1) },
    };
    this.debugUniform = { value: 0 };
    this.textures = new Map();
    this.meshes = [];
    this.motion = null; this.frame = 0; this.playing = false; this.speed = 1;
    this.showBones = false;
    this.onFrame = null; this.onTick = null;
    this.clock = new THREE.Clock();
    const ro = new ResizeObserver(() => this.resize());
    ro.observe(canvas.parentElement || canvas);
    this.resize();
    this.active = true;
    this.renderer.setAnimationLoop(() => this.tick());
  }

  resize() {
    const el = this.canvas.parentElement || this.canvas, w = el.clientWidth || 300, h = el.clientHeight || 300;
    this.renderer.setSize(w, h, false);
    this.camera.aspect = w / h;
    this.camera.updateProjectionMatrix();
  }

  clear() {
    this.removeAttachments();
    for (const m of this.meshes) { m.geometry.dispose(); m.material.dispose(); if (m.userData.look) m.userData.look.dispose(); }
    this.meshes = [];
    for (const t of this.textures.values()) t.dispose();
    this.textures.clear();
    this.group.clear();
    if (this.boneLines) { this.boneLines.geometry.dispose(); this.boneLines = null; }
    this.model = null; this.poser = null; this.motion = null;
  }

  /** model: parseRmd() result; tex: Map(short texture name -> {rgba, w, h}) */
  setModel(model, tex, { fit = true } = {}) {
    this.clear();
    this.model = model;
    this.poser = new Poser(model);
    const rig = this.makeRig(model, this.poser.invBind);
    this.bones = rig.bones;
    this.skeleton = rig.skeleton;
    for (const [name, t] of tex) this.textures.set(name, this.makeTexture(t));
    this.buildMeshes(model, this.skeleton, this.textures, this.meshes);
    this.applyPose(this.poser.bind);
    this.buildBoneLines();
    if (fit) this.fit();
  }

  makeRig(model, invBind) {
    const bones = model.bones.map(b => { const o = new THREE.Bone(); o.name = b.name; o.matrixAutoUpdate = false; return o; });
    const rig = new THREE.Object3D();
    bones.forEach(b => rig.add(b));
    this.group.add(rig);
    return { bones, root: rig, skeleton: new THREE.Skeleton(bones, invBind.map(m => new THREE.Matrix4().fromArray(m))) };
  }

  /** a part's vertices and triangles (rmd.js, objmesh.js geometryOf) for the graphics card */
  makeGeometry(g) {
    const geo = new THREE.BufferGeometry(), n = g.pos.length / 3;
    geo.setAttribute('position', new THREE.BufferAttribute(g.pos, 3));
    geo.setAttribute('normal', new THREE.BufferAttribute(g.nrm || new Float32Array(3 * n), 3));
    geo.setAttribute('uv', new THREE.BufferAttribute(g.uv || new Float32Array(2 * n), 2));
    geo.setAttribute('uvB', new THREE.BufferAttribute(g.uv1 || g.uv || new Float32Array(2 * n), 2));
    geo.setAttribute('color4', new THREE.BufferAttribute(g.col || new Float32Array(4 * n).fill(1), 4));
    geo.setAttribute('skinIndex', new THREE.Uint16BufferAttribute(g.skinI, 4));
    geo.setAttribute('skinWeight', new THREE.BufferAttribute(g.skinW, 4));
    geo.setIndex(new THREE.BufferAttribute(g.index, 1));
    return geo;
  }
  /** other shapes for the parts named in `shapes` (Map: name -> geometry); bones, materials, motion and camera stay */
  setShapes(shapes) {
    const made = new Map();
    for (const m of this.meshes) {
      const g = shapes.get(m.userData.object.name);
      if (!g) continue;
      if (!made.has(g)) made.set(g, this.makeGeometry(g));
      m.geometry.dispose();
      m.geometry = made.get(g);
      m.userData.object = { ...m.userData.object, geometry: g };
      m.userData.islands = null;
    }
  }
  /** numbers of these parts were changed in place: what = the vertex attributes */
  touchShapes(names, what = ['position', 'normal']) {
    const seen = new Set();
    for (const m of this.meshes) if (names.has(m.userData.object.name) && !seen.has(m.geometry)) { seen.add(m.geometry); for (const a of what) m.geometry.attributes[a].needsUpdate = true; m.geometry.boundingSphere = null; }
  }
  /** the parts coloured by a number per vertex (0..1): heat = Map(name -> Float32Array); null = their own look again */
  setHeat(heat) {
    for (const m of this.meshes) {
      const a = heat && heat.get(m.userData.object.name);
      if (!a) { if (m.userData.look) { m.material.dispose(); m.material = m.userData.look; m.userData.look = null; } continue; }
      if (!m.userData.look) {
        m.userData.look = m.material;
        m.material = new THREE.ShaderMaterial({ vertexShader: HEAT_VERT, fragmentShader: HEAT_FRAG, uniforms: { highlight: { value: 0 } }, side: m.userData.look.side });
      }
      const now = m.geometry.attributes.heat;
      if (now && now.array === a) now.needsUpdate = true; else m.geometry.setAttribute('heat', new THREE.BufferAttribute(a, 1));
    }
  }
  /** a model that differs from the shown one only in its parts' shapes goes into the view as it is; false = it differs more */
  updateModel(model) {
    const build = m => JSON.stringify([m.bones.map(b => [b.name, b.parent, [...b.bind]]), m.draws, m.materials, m.objects.map(o => [o.name, o.index])]);
    if (!this.model || build(this.model) !== build(model)) return false;
    this.setShapes(new Map(model.objects.map(o => [o.name, o.geometry])));
    for (const m of this.meshes) m.userData.object = model.objects.find(o => o.name === m.userData.object.name);
    this.model = model;
    return true;
  }

  buildMeshes(model, skeleton, texs, list) {
    const blank = this.blank || (this.blank = this.makeTexture({ rgba: new Uint8Array([255, 255, 255, 255]), w: 1, h: 1 }));
    const draws = model.draws.length ? model.draws : model.objects.map((o, i) => ({ mat: 0, obj: i, xlu: false }));
    for (const dr of draws) {
      const o = model.objects.find(x => x.index === dr.obj), mat = model.materials.find(x => x.index === dr.mat);
      if (!o || !mat) continue;
      const geo = this.makeGeometry(o.geometry);
      const layers = mat.layers.map(L => ({ ...L, role: role(L.tex) }));
      const material = (mat.gx && this.tevMaterial(mat, dr, layers, blank, texs)) || this.simpleMaterial(mat, dr, layers, blank, texs);
      const base = layers.find(L => L.role === 'base') || layers[0], mask = layers.find(L => L.role === 'mask');
      const mesh = new THREE.SkinnedMesh(geo, material);
      mesh.bind(skeleton, new THREE.Matrix4());
      mesh.frustumCulled = false;
      mesh.renderOrder = (dr.xlu || material.transparent ? 1000 : 0) + (dr.prio || 0);
      mesh.userData = { object: o, material: mat, layers, baseTex: base && base.tex, maskTex: mask && mask.tex };
      this.group.add(mesh);
      list.push(mesh);
    }
  }

  /**
   * A weapon (or any model) carried by the shown character: its bones whose names are bones of the character
   * (scabbard joints ...) follow those bones; the rest hang from `attach` (a character bone index, -1 = none) with
   * their bind offset. tex: Map(name -> {rgba, w, h}). Returns a handle for removeAttachment.
   */
  addAttachment(model, tex, attach, label = '') {
    const texs = new Map([...tex].map(([n, t]) => [n, this.makeTexture(t)]));
    const bind = model.bones.map(b => Float64Array.from([b.bind[0], b.bind[4], b.bind[8], 0, b.bind[1], b.bind[5], b.bind[9], 0,
      b.bind[2], b.bind[6], b.bind[10], 0, b.bind[3], b.bind[7], b.bind[11], 1]));
    const inv = bind.map(m => new THREE.Matrix4().fromArray(m).invert().toArray());
    const rig = this.makeRig(model, inv);
    const byName = new Map(this.model.bones.map((b, i) => [b.name, i]));
    const A = { model, rig, texs, bind, attach, label, meshes: [],
      follow: model.bones.map((b, i) => (attach < 0 && model.wrapper.records.some(r => r.node === i) && byName.has(b.name) ? byName.get(b.name) : -1)) };
    this.buildMeshes(model, rig.skeleton, texs, A.meshes);
    (this.attachments || (this.attachments = [])).push(A);
    this.poseAttachment(A);
    return A;
  }

  removeAttachments() {
    for (const A of this.attachments || []) {
      for (const m of A.meshes) { this.group.remove(m); m.geometry.dispose(); m.material.dispose(); }
      for (const t of A.texs.values()) t.dispose();
      this.group.remove(A.rig.root);
    }
    this.attachments = [];
  }

  poseAttachment(A) {
    const W = this.world;
    if (!W) return;
    const base = A.attach >= 0 ? new THREE.Matrix4().fromArray(W[A.attach]) : new THREE.Matrix4();
    const tmp = new THREE.Matrix4();
    A.rig.bones.forEach((b, i) => {
      if (A.follow[i] >= 0) b.matrix.fromArray(W[A.follow[i]]);
      else b.matrix.copy(base).multiply(tmp.fromArray(A.bind[i]));
      b.matrixWorldNeedsUpdate = true;
    });
  }

  /** the game's own TEV setup as a shader (gx.js), lit through the material's light channel */
  tevMaterial(mat, dr, layers, blank, texs = this.textures) {
    const gx = mat.gx, u = { highlight: { value: 0 }, ...this.uniformsShared };
    for (let i = 0; i < 8; i++) {
      const L = layers.find(x => x.map === i);
      const t = (L && texs.get(L.tex)) || blank;
      if (L && t !== blank) { t.wrapS = WRAP[L.wrapS] ?? THREE.RepeatWrapping; t.wrapT = WRAP[L.wrapT] ?? THREE.RepeatWrapping; }
      u['tMap' + i] = { value: t };
    }
    const used = new Set(gx.stages.filter(st => st.tex).map(st => st.coord));
    const coords = [];
    for (let i = 0; i < 8; i++) {
      if (!used.has(i)) { coords.push(`vec2 texcoord${i} = vUv;`); continue; }
      const tg = gx.texgens[i] || { src: 5 }, srt = gx.srt[i] || [1, 1, 0, 0, 0];
      const [ss, st, , ts, tt] = srt.map(v => (Number.isFinite(v) ? v : 0));
      const xf = v => `${v} * vec2(${(ss || 1).toFixed(5)}, ${(st || 1).toFixed(5)}) + vec2(${ts.toFixed(5)}, ${tt.toFixed(5)})`;
      if (tg.src === 1 || tg.src === 3 || tg.src === 4)      // from the normal: the sphere map (EM)
        coords.push(`vec2 texcoord${i} = vec2(n.x * 0.5 + 0.5, 0.5 - n.y * 0.5);`);
      else if (tg.src === 6) coords.push(`vec2 texcoord${i} = ${xf('vUvB')};`);          // TEX1: the second UV set
      else if (tg.src === 0) coords.push(`vec2 texcoord${i} = ${xf('vPos.xy * 0.01')};`); // position (approximate: no game matrix)
      else coords.push(`vec2 texcoord${i} = ${xf('vUv')};`);
    }
    const ch = gx.chans[0], col = c => `vec4(${c.map(v => v.toFixed(5)).join(', ')})`;
    const frag = `
uniform sampler2D tMap0; uniform sampler2D tMap1; uniform sampler2D tMap2; uniform sampler2D tMap3;
uniform sampler2D tMap4; uniform sampler2D tMap5; uniform sampler2D tMap6; uniform sampler2D tMap7;
uniform vec3 keyDir; uniform vec3 keyColor; uniform vec3 fillDir; uniform vec3 fillColor;
uniform float highlight; uniform int debugMode;
uniform vec4 ambOverride; uniform vec4 fogColor; uniform vec2 fogRange;
varying vec2 vUv; varying vec2 vUvB; varying vec3 vPos; varying vec3 vNormal; varying vec4 vColor; varying vec3 vView;
void main() {
  vec3 n = normalize(vNormal);
  if (!gl_FrontFacing) n = -n;
  ${coords.join('\n  ')}
  // light channel 0: material and ambient colour from the register or the vertex, lit when enabled
  vec4 matC = ${col(ch.mat)}, ambC = ${col(ch.amb)};
  ${ch.ctrlC & 1 ? 'matC.rgb = vColor.rgb;' : ''} ${ch.ctrlA & 1 ? 'matC.a = vColor.a;' : ''}
  ${ch.ctrlC & 64 ? 'ambC.rgb = vColor.rgb;' : ''} ${ch.ctrlA & 64 ? 'ambC.a = vColor.a;' : ''}
  if (ambOverride.w > 0.5) ambC.rgb = ambOverride.rgb;
  vec3 diff = keyColor * max(dot(n, keyDir), 0.0) + fillColor * max(dot(n, fillDir), 0.0);
  float spec = pow(max(dot(n, normalize(keyDir + normalize(vView))), 0.0), 12.0) * 0.35;
  vec4 ras0 = vec4(${ch.ctrlC & 2 ? 'clamp(ambC.rgb + diff, 0.0, 1.0) * matC.rgb' : 'matC.rgb'}, ${ch.ctrlA & 2 ? 'clamp(ambC.a + spec, 0.0, 1.0) * matC.a' : 'matC.a'});
  if (debugMode == 1) ras0 = vec4(ambC.rgb * matC.rgb, 0.0);
  vec4 ras1 = vec4(0.0);
  ${tevFragment(gx)}
  vec3 c = tevOut.rgb;
  if (debugMode == 2) c = texture2D(tMap0, texcoord0).rgb;
  if (debugMode == 3) c = n * 0.5 + 0.5;
  if (fogColor.a > 0.0) c = mix(c, fogColor.rgb, clamp((length(vView) - fogRange.x) / max(1.0, fogRange.y - fogRange.x), 0.0, 1.0) * fogColor.a);
  c = mix(c, vec3(1.0, 0.85, 0.2), highlight * 0.45);
  gl_FragColor = vec4(c, tevOut.a);
}`;
    u.debugMode = this.debugUniform;
    const b = gx.blend, z = gx.zmode;
    // GX blend factors: the source factor's 2/3 are the destination colour, the destination factor's the source colour
    // (eyelashes multiply the face: src DSTCLR, dst ZERO)
    const F = [THREE.ZeroFactor, THREE.OneFactor, THREE.DstColorFactor, THREE.OneMinusDstColorFactor, THREE.SrcAlphaFactor,
      THREE.OneMinusSrcAlphaFactor, THREE.DstAlphaFactor, THREE.OneMinusDstAlphaFactor];
    const DF = [THREE.ZeroFactor, THREE.OneFactor, THREE.SrcColorFactor, THREE.OneMinusSrcColorFactor, THREE.SrcAlphaFactor,
      THREE.OneMinusSrcAlphaFactor, THREE.DstAlphaFactor, THREE.OneMinusDstAlphaFactor];
    const m = new THREE.ShaderMaterial({ vertexShader: VERT, fragmentShader: frag, uniforms: u,
      side: mat.cull === 0 ? THREE.DoubleSide : mat.cull === 1 ? THREE.BackSide : THREE.FrontSide });
    if (b.enable) {
      m.transparent = true;
      m.blending = THREE.CustomBlending;
      m.blendSrc = F[b.src]; m.blendDst = DF[b.dst];
      m.blendEquation = b.sub ? THREE.ReverseSubtractEquation : THREE.AddEquation;
    }
    if (z.set) {
      m.depthTest = !!z.enable;
      m.depthWrite = !!z.update;
      m.depthFunc = [THREE.NeverDepth, THREE.LessDepth, THREE.EqualDepth, THREE.LessEqualDepth, THREE.GreaterDepth,
        THREE.NotEqualDepth, THREE.GreaterEqualDepth, THREE.AlwaysDepth][z.func];
    }
    return m;
  }

  /** fallback for a material without a readable TEV setup */
  simpleMaterial(mat, dr, layers, blank, texs = this.textures) {
    const pick = r => layers.find(L => L.role === r);
    let base = pick('base'), mask = pick('mask');
    const env = pick('env'), alpha = pick('alpha');
    if (!base && mask) { base = mask; mask = null; }
    const tx = L => (L && texs.get(L.tex)) || null;
    const u = {
      tBase: { value: tx(base) || blank }, tMask: { value: tx(mask) || blank }, tEnv: { value: tx(env) || blank },
      tAlpha: { value: tx(alpha) || blank }, hasAlpha: { value: tx(alpha) ? 1 : 0 },
      has: { value: new THREE.Vector4(tx(base) ? 1 : 0, tx(mask) ? 1 : 0, tx(env) ? 1 : 0, mask ? 1.0 : 0.55) },
      alphaCut: { value: mat.xlu || dr.xlu ? 0.25 : 0.5 }, highlight: { value: 0 }, ...this.uniformsShared,
    };
    return new THREE.ShaderMaterial({ vertexShader: VERT, fragmentShader: FRAG, uniforms: u,
      side: mat.cull === 0 ? THREE.DoubleSide : mat.cull === 1 ? THREE.BackSide : THREE.FrontSide,
      transparent: mat.xlu || dr.xlu, depthWrite: true });
  }

  /** 0 lit (the game's TEV), 1 unlit (ambient only), 2 texture map 0 alone, 3 normals */
  setDebug(mode) { this.debugUniform.value = mode; }

  makeTexture({ rgba, w, h }) {
    const t = new THREE.DataTexture(rgba, w, h, THREE.RGBAFormat, THREE.UnsignedByteType);
    t.colorSpace = THREE.NoColorSpace;
    t.wrapS = t.wrapT = THREE.RepeatWrapping;
    t.magFilter = THREE.LinearFilter;
    t.minFilter = THREE.LinearMipmapLinearFilter;
    t.generateMipmaps = (w & (w - 1)) === 0 && (h & (h - 1)) === 0;
    t.needsUpdate = true;
    return t;
  }

  /** replace a texture's pixels (live preview of a recolour / import); size may change */
  updateTexture(name, rgba, w, h) {
    const old = this.textures.get(name);
    if (!old) return;
    if (old.image.width === w && old.image.height === h) { old.image.data = rgba; old.needsUpdate = true; return; }
    const t = this.makeTexture({ rgba, w, h });
    t.wrapS = old.wrapS; t.wrapT = old.wrapT;
    this.textures.set(name, t);
    for (const m of this.meshes) for (const k of Object.keys(m.material.uniforms)) if (m.material.uniforms[k].value === old) m.material.uniforms[k].value = t;
    old.dispose();
  }

  fit() {
    const box = new THREE.Box3();
    for (const m of this.meshes) { m.geometry.computeBoundingBox(); box.union(m.geometry.boundingBox); }
    if (box.isEmpty()) return;
    // in a motion: where the posed skeleton is (a jump, a mount), padded by the bind pose's size around it
    if (this.motion && this.world && this.model.bones.length > 8) {
      const posed = new THREE.Box3(), size = box.getSize(new THREE.Vector3());
      for (const m of this.world) posed.expandByPoint(new THREE.Vector3(m[12], m[13], m[14]));
      if (!posed.isEmpty() && !posed.intersectsBox(box)) { box.copy(posed); box.expandByVector(size.multiplyScalar(0.25)); }
      else if (!posed.isEmpty()) box.union(posed);
    }
    const c = box.getCenter(new THREE.Vector3()), s = box.getSize(new THREE.Vector3());
    const r = Math.max(s.x, s.y, s.z) * 0.5 || 10;
    const dist = r / Math.sin(THREE.MathUtils.degToRad(this.camera.fov / 2)) * 1.1;
    this.controls.target.copy(c);
    // a character or a close-up rig from the front; a rigid prop (sword, spear) along its thinnest axis
    if (this.model.wrapper.joints >= 4 || s.z <= s.x || s.y >= Math.max(s.x, s.z)) this.camera.position.set(c.x, c.y + r * 0.15, c.z + dist);
    else this.camera.position.set(c.x + dist, c.y + r * 0.25, c.z + r * 0.15);
    this.camera.near = Math.max(0.1, dist / 100); this.camera.far = dist * 20;
    this.camera.updateProjectionMatrix();
    this.floor.visible = s.y > 60;
    this.floor.position.y = box.min.y;
    this.controls.update();
  }

  applyPose(world) {
    this.bones.forEach((b, i) => { b.matrix.fromArray(world[i]); b.matrixWorldNeedsUpdate = true; });
    this.world = world;
    for (const A of this.attachments || []) this.poseAttachment(A);
    if (this.boneLines) this.updateBoneLines();
    this.updateMarker();
  }

  /** a dot on one bone (the Gerakan panel's chosen joint), drawn over the model; -1 = none */
  setMarker(bone, size = 1) {
    if (!this.marker) {
      this.marker = new THREE.Mesh(new THREE.SphereGeometry(1, 16, 12), new THREE.MeshBasicMaterial({ color: 0xffd34d, depthTest: false, transparent: true, opacity: 0.9 }));
      this.marker.renderOrder = 100;
      this.marker.frustumCulled = false;
      this.scene.add(this.marker);
    }
    this.markerBone = bone; this.markerSize = size;
    this.updateMarker();
  }
  updateMarker() {
    if (!this.marker) return;
    const w = this.world && this.markerBone >= 0 ? this.world[this.markerBone] : null;
    this.marker.visible = !!w;
    if (!w) return;
    this.marker.position.set(w[12], w[13], w[14]);
    this.marker.scale.setScalar(this.markerSize * Math.max(1.2, this.camera.position.distanceTo(this.controls.target) / 160));
  }

  buildBoneLines() {
    const pairs = this.model.bones.filter(b => b.parent >= 0).length;
    const geo = new THREE.BufferGeometry();
    geo.setAttribute('position', new THREE.BufferAttribute(new Float32Array(pairs * 6), 3));
    this.boneLines = new THREE.LineSegments(geo, new THREE.LineBasicMaterial({ color: 0xffd34d, depthTest: false, transparent: true }));
    this.boneLines.renderOrder = 99;
    this.boneLines.visible = this.showBones;
    this.boneLines.frustumCulled = false;
    this.group.add(this.boneLines);
    this.updateBoneLines();
  }

  updateBoneLines() {
    const a = this.boneLines.geometry.attributes.position, w = this.world;
    let k = 0;
    this.model.bones.forEach((b, i) => {
      if (b.parent < 0) return;
      const p = w[b.parent], c = w[i];
      a.array.set([p[12], p[13], p[14], c[12], c[13], c[14]], k); k += 6;
    });
    a.needsUpdate = true;
  }

  setBones(on) { this.showBones = on; if (this.boneLines) this.boneLines.visible = on; }

  setMotion(motion) {
    this.motion = motion; this.frame = 0;
    if (!motion && this.poser) this.applyPose(this.poser.bind);
    else this.poseAt(0);
  }

  poseAt(f) {
    if (!this.motion || !this.poser) return;
    this.frame = f;
    this.applyPose(this.poser.pose(this.motion, f));
  }

  tick() {
    const dt = this.clock.getDelta();
    if (this.motion && this.playing) {
      let f = this.frame + dt * 60 * this.speed;
      if (f >= this.motion.frames) f = this.motion.loop && this.motion.loop < this.motion.frames ? this.motion.loop : 0;
      this.poseAt(f);
      if (this.onFrame) this.onFrame(f);
    }
    if (this.onTick) this.onTick(dt);                      // a brush that is held down (brush.js)
    this.controls.update();
    this.renderer.render(this.scene, this.camera);
  }

  /** what is under the canvas point (client coords): {mesh, face, uv} or null */
  pick(clientX, clientY) {
    const r = this.canvas.getBoundingClientRect();
    const p = new THREE.Vector2(((clientX - r.left) / r.width) * 2 - 1, -((clientY - r.top) / r.height) * 2 + 1);
    const ray = new THREE.Raycaster();
    ray.setFromCamera(p, this.camera);
    const hit = ray.intersectObjects(this.meshes, false)[0];
    return hit ? { mesh: hit.object, face: hit.face, faceIndex: hit.faceIndex, uv: hit.uv } : null;
  }

  highlight(meshes) {
    for (const m of this.meshes) m.material.uniforms.highlight.value = meshes && meshes.includes(m) ? 1 : 0;
  }

  snapshot() { this.renderer.render(this.scene, this.camera); return this.canvas.toDataURL('image/png'); }
  /** stop drawing while the view is hidden (another studio section is open); start again when it shows */
  setActive(on) {
    if (on === this.active) return;
    this.active = on;
    this.renderer.setAnimationLoop(on ? () => this.tick() : null);
    if (on) { this.clock.getDelta(); this.resize(); }
  }
}
