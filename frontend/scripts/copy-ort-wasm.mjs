import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(__dirname, '..');
const srcDir = path.join(root, 'node_modules', 'onnxruntime-web', 'dist');
const dstDir = path.join(root, 'public', 'ort');

function gzipFileIfNewer(filePath) {
  if (!fs.existsSync(filePath)) return;
  const gzPath = `${filePath}.gz`;
  const srcStat = fs.statSync(filePath);
  if (fs.existsSync(gzPath)) {
    const gzStat = fs.statSync(gzPath);
    if (gzStat.mtimeMs >= srcStat.mtimeMs) return;
  }
  const data = fs.readFileSync(filePath);
  const compressed = zlib.gzipSync(data, { level: 9 });
  fs.writeFileSync(gzPath, compressed);
}

if (fs.existsSync(srcDir)) {
  fs.mkdirSync(dstDir, { recursive: true });
  const wanted = [
    'ort-wasm-simd-threaded.mjs',
    'ort-wasm-simd-threaded.wasm',
    'ort-wasm-simd-threaded.jsep.mjs',
    'ort-wasm-simd-threaded.jsep.wasm',
  ];
  for (const name of wanted) {
    const src = path.join(srcDir, name);
    const dst = path.join(dstDir, name);
    if (fs.existsSync(src)) {
      const needCopy = !fs.existsSync(dst) || fs.statSync(src).size !== fs.statSync(dst).size;
      if (needCopy) {
        fs.copyFileSync(src, dst);
      }
      if (dst.endsWith('.wasm')) {
        gzipFileIfNewer(dst);
      }
    }
  }
}

// Pre-compress SegFormer ONNX model for Nginx gzip_static (27.5MB -> 20.0MB)
const onnxModelPath = path.join(root, 'public', 'models', 'segformer_b2_clothes', 'model_quantized.onnx');
if (fs.existsSync(onnxModelPath)) {
  gzipFileIfNewer(onnxModelPath);
}
