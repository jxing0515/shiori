import type { WireChapter, WireMangaDetails } from '../lib/engine'

/** Choose a real chapter without mutating the directory order or the reader's stored page. */
export function chooseReadingTarget(details: WireMangaDetails): {
  chapter: WireChapter
  label: '开始阅读' | '继续阅读' | '再次阅读'
} | null {
  const chapters = details.chapters.filter((chapter) => chapter.url.trim().length > 0)
  if (!chapters.length) return null
  const lastUrl = details.progress.lastReadChapterUrl ?? details.lastReadChapterUrl
  const last = chapters.find((chapter) => chapter.url === lastUrl)
  if (last && !last.read) return { chapter: last, label: '继续阅读' }

  // Many sources list newest first. Only infer direction for a fully numbered,
  // consistently descending sequence; never parse names or reorder mixed/special chapters.
  const desc = chapters.every((ch, i) => ch.chapterNumber != null && Number.isFinite(ch.chapterNumber) &&
    ch.chapterNumber >= 0 && (i === 0 || chapters[i - 1].chapterNumber! >= ch.chapterNumber))
  const readingOrder = desc ? [...chapters].sort((a, b) => a.chapterNumber! - b.chapterNumber!) : chapters
  const partial = readingOrder.find((chapter) => !chapter.read && chapter.lastPageRead > 0)
  if (partial) return { chapter: partial, label: '继续阅读' }
  const next = (last && readingOrder.slice(readingOrder.indexOf(last) + 1).find((chapter) => !chapter.read)) ||
    readingOrder.find((chapter) => !chapter.read)
  if (next) return { chapter: next, label: last || chapters.some((chapter) => chapter.read) ? '继续阅读' : '开始阅读' }
  return { chapter: last ?? readingOrder[0], label: '再次阅读' }
}
