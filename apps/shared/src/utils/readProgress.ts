import type { Article } from '../types';

/**
 * True when the user has started an article but not finished it: some scroll
 * progress is saved and the article is not yet marked read.
 */
export function isPartiallyRead(article: Article): boolean {
  if (article.isRead) return false;
  // Values above 1 are legacy pixel offsets, not fractions, so they carry no
  // usable progress.
  const { scrollPosition } = article;
  return scrollPosition !== undefined && scrollPosition > 0 && scrollPosition <= 1;
}
