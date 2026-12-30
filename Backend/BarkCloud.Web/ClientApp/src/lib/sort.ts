/** Поле сортировки; значения совпадают с параметром sort веб-API. */
export type SortField = 'name' | 'uploaded' | 'taken' | 'type';
export interface Sort { field: SortField; desc: boolean }

/** Сортировка галерей и музыки одной строкой: хранится в localStorage этого браузера. */
export type SortChoice = `${SortField}-${'asc' | 'desc'}`;

export const MEDIA_SORTS: readonly SortChoice[] = ['uploaded-desc', 'uploaded-asc', 'taken-desc', 'taken-asc'];
export const MUSIC_SORTS: readonly SortChoice[] = ['uploaded-desc', 'uploaded-asc', 'name-asc', 'name-desc'];
export const DEFAULT_SORT: SortChoice = 'uploaded-desc';

export const PHOTO_SORT_KEY = 'bark_photo_sort';
export const VIDEO_SORT_KEY = 'bark_video_sort';
export const MUSIC_SORT_KEY = 'bark_music_sort';

export const SORT_LABELS: Record<SortField, string> = {
  name: 'По имени',
  uploaded: 'По дате загрузки',
  taken: 'По дате создания',
  type: 'По типу',
};

export function parseSort(choice: SortChoice): Sort {
  const [field, direction] = choice.split('-') as [SortField, string];
  return { field, desc: direction === 'desc' };
}

export function sortChoice({ field, desc }: Sort): SortChoice {
  return `${field}-${desc ? 'desc' : 'asc'}`;
}

/** Направление при выборе поля: даты — от новых к старым, имя и тип — от А до Я. */
export function defaultDesc(field: SortField): boolean {
  return field === 'uploaded' || field === 'taken';
}

/** Параметры сортировки запроса; порядок по умолчанию сервер применяет сам. */
export function sortQuery(choice: SortChoice): string {
  if (choice === DEFAULT_SORT) return '';
  const { field, desc } = parseSort(choice);
  return `&sort=${field}&desc=${desc}`;
}

interface PageCursor { nextCursor?: string | null; nextCursorAt?: string | null; nextCursorId?: string | null }

/** Параметры запроса следующей страницы; пустая строка — страниц больше нет. */
export function cursorQuery(page: PageCursor): string {
  if (page.nextCursor) return '&cursor=' + encodeURIComponent(page.nextCursor);
  if (page.nextCursorAt && page.nextCursorId) {
    return '&cursorAt=' + encodeURIComponent(page.nextCursorAt) + '&cursorId=' + encodeURIComponent(page.nextCursorId);
  }
  return '';
}
