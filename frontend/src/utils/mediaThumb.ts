/**
 * Builds an on-demand compressed thumbnail URL backed by GET /api/media/thumb
 * to keep gallery strips, history rails, and masonry walls light on browser memory & bandwidth.
 * Full-resolution original URLs should still be passed to ImageLightboxModal on user click.
 */
export type ThumbWidth = 240 | 360 | 480 | 720;

const THUMBABLE_EXT_RE = /\.(png|jpe?g)$/i;

export function getThumbUrl(url?: string | null, width: ThumbWidth = 360, quality = 78): string {
  if (!url) return '';
  const trimmed = url.trim();
  if (!trimmed) return '';
  if (
    trimmed.startsWith('data:') ||
    trimmed.startsWith('blob:') ||
    trimmed.startsWith('svg://') ||
    trimmed.startsWith('http://') ||
    trimmed.startsWith('https://') ||
    trimmed.startsWith('/api/media/thumb')
  ) {
    return trimmed;
  }

  // Strip query string before inspecting extension; only route PNG/JPEG under allowlisted static roots.
  // WebP assets (e.g. XHS covers, Alta cutouts) are already compact and pass through directly.
  const cleanPath = trimmed.split('?')[0].split('#')[0];
  const inAllowedRoot =
    cleanPath.startsWith('/uploads/') ||
    cleanPath.startsWith('/community/') ||
    cleanPath.startsWith('/alta/');

  if (!inAllowedRoot || !THUMBABLE_EXT_RE.test(cleanPath)) {
    return trimmed;
  }

  return `/api/media/thumb?path=${encodeURIComponent(cleanPath)}&w=${width}&q=${quality}`;
}
