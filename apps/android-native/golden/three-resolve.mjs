// Node module hook for the golden script: resolves the bare specifier 'three' the way the studio's import map does
// (docs/modstudio/index.html: "three" -> ./vendor/three-0.170.0/three.module.min.js).
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const THREE = pathToFileURL(path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../../docs/modstudio/vendor/three-0.170.0/three.module.min.js')).href;

export async function resolve(specifier, context, next) {
  if (specifier === 'three') return { url: THREE, shortCircuit: true };
  return next(specifier, context);
}
