// Scrapes visible Xiaohongshu / Rednote fashion cards or opened note detail without touching auth gates.
function extractVisibleXhsNotes() {
  const results = [];
  const seen = new Set();

  // 1. Check if user has a single note modal/page open
  const detailWrap = document.querySelector('#noteContainer, .note-detail-mask, .note-container');
  if (detailWrap) {
    const title = detailWrap.querySelector('#detail-title, .title')?.textContent?.trim() || '';
    const desc = detailWrap.querySelector('#detail-desc, .desc, .note-text')?.textContent?.trim() || '';
    const author = detailWrap.querySelector('.username, .author-wrapper .name')?.textContent?.trim() || '小红书博主';
    const avatar = detailWrap.querySelector('.avatar-item, .author-wrapper img')?.getAttribute('src') || '';
    const imgs = Array.from(detailWrap.querySelectorAll('.swiper-slide img, .note-slider-img img, .media-container img'))
      .map((im) => im.getAttribute('src') || im.currentSrc || '')
      .filter((s) => s.startsWith('https://'));

    if (imgs.length > 0) {
      const m = location.href.match(/\/(?:explore|discovery\/item)\/([a-zA-Z0-9]{12,40})/);
      results.push({
        externalNoteId: m ? m[1] : undefined,
        sourcePlatform: 'xhs',
        sourceUrl: location.href,
        title: title || desc.slice(0, 48) || '小红书精选对镜拍穿搭',
        caption: desc.slice(0, 400),
        authorName: author,
        authorAvatarUrl: avatar,
        coverImageUrl: imgs[0],
        likesCount: 0,
      });
      seen.add(imgs[0]);
    }
  }

  // 2. Scrape visible waterfall feed cards
  const cards = document.querySelectorAll('section.note-item, .note-item, [class*="note-item"]');
  for (const el of cards) {
    const img = el.querySelector('a.cover img, img');
    if (!img) continue;
    const src = img.getAttribute('src') || img.currentSrc || '';
    if (!src.startsWith('https://') || seen.has(src)) continue;

    const w = img.naturalWidth || img.clientWidth || 0;
    const h = img.naturalHeight || img.clientHeight || 0;
    if (w > 0 && h > 0 && (w < 180 || h < w * 0.8)) continue;

    const titleEl = el.querySelector('.title span, .title, a.title, .footer .title');
    const authorEl = el.querySelector('.author .name, .author-wrapper .name, .name');
    const avatarEl = el.querySelector('.author img, img.author-avatar');
    const likeEl = el.querySelector('.like-wrapper .count, .count');
    const linkEl = el.querySelector('a.cover, a[href*="/explore/"], a[href*="/discovery/item/"]');

    const rawHref = linkEl?.getAttribute('href') || '';
    const idMatch = rawHref.match(/\/(?:explore|discovery\/item)\/([a-zA-Z0-9]{12,40})/);
    const likeRaw = (likeEl?.textContent || '').trim();
    let likesCount = 0;
    if (/^\d+(\.\d+)?万$/.test(likeRaw)) likesCount = Math.round(parseFloat(likeRaw) * 10000);
    else if (/^\d+$/.test(likeRaw)) likesCount = parseInt(likeRaw, 10);

    seen.add(src);
    results.push({
      externalNoteId: idMatch ? idMatch[1] : undefined,
      sourcePlatform: 'xhs',
      sourceUrl: rawHref ? new URL(rawHref, location.origin).href : location.href,
      title: (titleEl?.textContent || '').trim() || '小红书日常穿搭分享',
      authorName: (authorEl?.textContent || '').trim() || '小红书博主',
      authorAvatarUrl: avatarEl?.getAttribute('src') || '',
      coverImageUrl: src,
      imageWidth: w || 640,
      imageHeight: h || 853,
      likesCount,
    });
  }

  return results;
}

chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  if (msg?.type === 'EXTRACT_XHS_NOTES') {
    try {
      const items = extractVisibleXhsNotes();
      sendResponse({ ok: true, items });
    } catch (err) {
      sendResponse({ ok: false, error: err?.message || '提取失败' });
    }
  }
  return true;
});
