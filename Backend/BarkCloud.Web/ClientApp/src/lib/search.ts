import type { NavigateFunction } from 'react-router-dom';
import type { UserTag } from './tags';
import type { CardFile, FilePlaceholder, MediaItem, MediaKind, MusicTrack } from './types';

export type SearchSectionKey = 'photos' | 'videos' | 'files' | 'tracks' | 'albums' | 'playlists' | 'folders' | 'shared' | 'trash' | 'torrents';
export type SearchHitKind = 'photo' | 'video' | 'file' | 'track' | 'album' | 'playlist' | 'folder' | 'dynamicFolder' | 'sharedFile' | 'sharedFolder' | 'sharedPlaylist' | 'trash' | 'torrent';

export interface SearchHit {
  kind: SearchHitKind;
  id: string;
  fileId: string;
  entryId: string;
  title: string;
  subtitle: string;
  previewUrl: string;
  /** Полноразмерный JPEG-вид для просмотра (HEIC и пр.); пусто — оригинал/превью. */
  jpegViewUrl?: string;
  placeholder?: FilePlaceholder | null;
  mediaKind: string;
  favorite: boolean;
  matchField: string;
  matchValue: string;
  createdAt: string | null;
  size: number;
  status?: string;
  progress?: number;
}

export interface SearchSection {
  key: SearchSectionKey;
  items: SearchHit[];
  nextCursor: string;
  hasMore: boolean;
  unavailable: boolean;
}

export interface SearchResponse {
  query: string;
  sections: SearchSection[];
}

export interface SearchFilterTag extends UserTag {
  fileCount: number;
}

export interface SearchFilterOptions {
  tags: SearchFilterTag[];
}

export const SECTION_LABEL: Record<SearchSectionKey, string> = {
  photos: 'Фото', videos: 'Видео', files: 'Файлы', tracks: 'Музыка', albums: 'Альбомы', playlists: 'Плейлисты',
  folders: 'Папки', shared: 'Доступно мне', trash: 'Корзина', torrents: 'Торренты',
};

export function isGridSection(key: SearchSectionKey): boolean {
  return key === 'photos' || key === 'videos' || key === 'albums' || key === 'playlists';
}

export function matchLabel(hit: SearchHit): string {
  const labels: Record<string, string> = {
    alias: 'алиас', tag: 'тег', artist: 'исполнитель', album: 'альбом', title: 'название',
    documentTitle: 'заголовок документа', documentAuthor: 'автор документа', documentSubject: 'тема документа', description: 'описание',
  };
  return labels[hit.matchField] || '';
}

export function searchHitIconName(hit: SearchHit): string {
  switch (hit.kind) {
    case 'photo': return 'photo';
    case 'video': return 'video';
    case 'track': case 'playlist': case 'sharedPlaylist': return 'music';
    case 'folder': case 'dynamicFolder': case 'sharedFolder': return 'folder';
    case 'torrent': return 'torrent';
    default: return 'file';
  }
}

export function openSearchHit(hit: SearchHit, navigate: NavigateFunction, openText?: (hit: SearchHit) => boolean, openMedia?: (hit: SearchHit) => boolean): void {
  if ((hit.kind === 'file' || hit.kind === 'sharedFile' || hit.kind === 'photo') && openText?.(hit)) return;
  if ((hit.kind === 'photo' || hit.kind === 'video' || hit.kind === 'track') && openMedia?.(hit)) return;
  switch (hit.kind) {
    case 'photo': navigate(`/photos?open=${encodeURIComponent(hit.fileId)}`); break;
    case 'video': navigate(`/videos?open=${encodeURIComponent(hit.fileId)}`); break;
    case 'file': navigate('/files', { state: { selectEntryId: hit.entryId } }); break;
    case 'track': navigate(`/music?track=${encodeURIComponent(hit.fileId)}`); break;
    case 'album': navigate(`/albums?album=${encodeURIComponent(hit.id)}`); break;
    case 'playlist': navigate(`/music?playlist=${encodeURIComponent(hit.id)}`); break;
    case 'folder': navigate(`/files?dir=${encodeURIComponent(hit.id)}`); break;
    case 'dynamicFolder': navigate(`/files?smart=${encodeURIComponent(hit.id)}`); break;
    case 'sharedFile': case 'sharedFolder': case 'sharedPlaylist': navigate(`/shared?open=${encodeURIComponent(hit.id)}`); break;
    case 'trash': navigate(`/trash?open=${encodeURIComponent(hit.id)}`); break;
    case 'torrent': navigate(`/torrents?open=${encodeURIComponent(hit.id)}`); break;
  }
}

/** Минимальная карточка для прямого открытия результата, которого ещё нет в пагинации галереи. */
export function searchHitToCardFile(hit: SearchHit): CardFile {
  const kind: MediaKind = hit.kind === 'photo' ? 'photo' : hit.kind === 'video' ? 'video' : 'other';
  return {
    id: hit.fileId || hit.id,
    name: hit.title,
    ext: '',
    kind,
    iconKind: kind === 'photo' ? 'img' : 'vid',
    size: hit.size,
    sizeLabel: '',
    width: 0,
    height: 0,
    previews: hit.previewUrl ? [{ w: 512, target: 512, url: hit.previewUrl }] : [],
    jpegViewUrl: hit.jpegViewUrl || undefined,
    placeholder: hit.placeholder,
    createdAt: hit.createdAt,
    uploadedAt: hit.createdAt,
  };
}

/** Трек для мини-плеера из хита поиска: плеер стримит по file.id, запрос метаданных не нужен.
 *  Подпись хита — «Исполнитель · Альбом»; надёжно разобрать её можно только при обеих частях. */
export function searchHitToTrack(hit: SearchHit): MusicTrack {
  const parts = hit.subtitle.split(' · ');
  const [artist, album] = parts.length === 2 ? parts : ['', ''];
  return {
    file: searchHitToCardFile(hit),
    title: hit.title,
    artist,
    album,
    duration: 0,
    coverUrl: hit.previewUrl,
    largeCoverUrl: hit.previewUrl,
    url: '',
  };
}

/** Хит файла как элемент галереи для `useMediaActions`: хит — одна запись каталога, `entryId` может быть пуст. */
export function searchHitToMediaItem(hit: SearchHit): MediaItem {
  return {
    ...searchHitToCardFile(hit),
    entryIds: hit.entryId ? [hit.entryId] : [],
    entryNames: [hit.title],
    entriesCount: 1,
  };
}
