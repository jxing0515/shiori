import type { MangaEntry } from '../data/manga'
import type { WireCategory } from './engine'

/** The library now returns up-to-date category names. Only ambiguous or unknown names need
 * an extra id lookup; an ordinary shelf of any size needs none. Never guess between homonyms. */
export function classifyShelf(shelf: readonly MangaEntry[], categories: readonly WireCategory[]) {
  const idsByName = new Map<string, number[]>()
  for (const c of categories) {
    if (!c.isSystem) idsByName.set(c.name, [...(idsByName.get(c.name) ?? []), c.id])
  }
  const byKey: Record<string, number[]> = Object.create(null)
  const unresolved: MangaEntry[] = []
  for (const item of shelf) {
    const ids: number[] = []
    let exact = true
    for (const name of item.categories) {
      const matches = idsByName.get(name)
      if (matches?.length !== 1) { exact = false; break }
      ids.push(matches[0])
    }
    if (exact) byKey[item.id] = ids
    else unresolved.push(item)
  }
  return { byKey, unresolved }
}
