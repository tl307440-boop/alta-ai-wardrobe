import type { Router } from 'vue-router';
import { useVisionStore } from '@/stores/vision';

function loadImage(src: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const img = new Image();
    img.crossOrigin = 'anonymous';
    img.onload = () => resolve(img);
    img.onerror = () => reject(new Error('图片解码失败'));
    img.src = src;
  });
}

/**
 * Fetches a same-origin image URL (e.g. /uploads/community/*.webp, /uploads/ootd/*, /community/*.jpg)
 * and normalizes WebP/other formats into a standard JPEG/PNG File (max edge 1600px) so both
 * browser SegFormer ONNX and backend JDK ImageIO endpoints decode it reliably.
 */
export async function fetchSameOriginImageAsJpegFile(
  url: string,
  namePrefix = 'outfit'
): Promise<File> {
  const resp = await fetch(url, { credentials: 'same-origin' });
  if (!resp.ok) {
    throw new Error('读取实拍原图失败');
  }
  const blob = await resp.blob();
  const safePrefix = String(namePrefix).replace(/[^\w-]+/g, '-');
  if (blob.type === 'image/jpeg' || blob.type === 'image/png') {
    const ext = blob.type === 'image/png' ? 'png' : 'jpg';
    return new File([blob], `${safePrefix}.${ext}`, { type: blob.type });
  }

  const objectUrl = URL.createObjectURL(blob);
  try {
    const img = await loadImage(objectUrl);
    const natW = Math.max(1, img.naturalWidth);
    const natH = Math.max(1, img.naturalHeight);
    const scale = Math.min(1, 1600 / Math.max(natW, natH));
    const canvas = document.createElement('canvas');
    canvas.width = Math.max(1, Math.round(natW * scale));
    canvas.height = Math.max(1, Math.round(natH * scale));
    const ctx = canvas.getContext('2d');
    if (!ctx) throw new Error('Canvas 不可用');
    ctx.fillStyle = '#FFFFFF';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
    const jpegBlob = await new Promise<Blob>((resolve, reject) =>
      canvas.toBlob(
        (b) => (b ? resolve(b) : reject(new Error('图片转换 JPEG 失败'))),
        'image/jpeg',
        0.92
      )
    );
    return new File([jpegBlob], `${safePrefix}.jpg`, { type: 'image/jpeg' });
  } finally {
    URL.revokeObjectURL(objectUrl);
  }
}

/**
 * Fetches an outfit image URL into a JPEG File, hands it off to `useVisionStore`,
 * and navigates cleanly into `/scan?mode=item` for instant SegFormer batch cutout & wardrobe ingestion.
 */
export async function handoffImageUrlToVisionStudio(
  url: string,
  namePrefix: string,
  router: Router,
  onBeforeNavigate?: () => void
): Promise<File> {
  const visionStore = useVisionStore();
  const file = await fetchSameOriginImageAsJpegFile(url, namePrefix);
  visionStore.handoffFileForItemScan(file);
  onBeforeNavigate?.();
  await router.push({ path: '/scan', query: { mode: 'item' } });
  return file;
}
