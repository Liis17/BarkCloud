import React from 'react';
import { Modal } from './Modal';
import { SearchMetadataEditor } from './SearchMetadataEditor';
import { apiGet } from '../../lib/api';
import { fmtFull, folderPathLabel, kindRu } from '../../lib/format';
import type { CardFile, FileActivity, FileInfo, FileMetadata, MediaItem, Page } from '../../lib/types';

interface PropertiesModalProps {
  fileId: string;
  fallback?: Partial<MediaItem> & Partial<CardFile>;
  onClose?: () => void;
  onSearchMetadataSaved?: (saved: { alias: string; tags: string[]; rating: number }) => void;
}

/** Свойства файла — отдельный запрос GetFileData (/api/files/info), пока грузит — данные из карточки. */
export function PropertiesModal({ fileId, fallback, onClose, onSearchMetadataSaved }: PropertiesModalProps) {
  const [info, setInfo] = React.useState<FileInfo | null>(null);
  const [activity, setActivity] = React.useState<FileActivity[] | null>(null);
  const [activityErr, setActivityErr] = React.useState<string | null>(null);
  const [err, setErr] = React.useState<string | null>(null);
  const [technical, setTechnical] = React.useState(false);
  React.useEffect(() => {
    let alive = true;
    setInfo(null);
    setActivity(null);
    setErr(null);
    setActivityErr(null);
    apiGet<FileInfo>('/api/files/info?id=' + encodeURIComponent(fileId))
      .then((d) => {
        if (alive) setInfo(d);
      })
      .catch((e) => {
        if (alive) setErr(e.message);
      });
    apiGet<Page<FileActivity>>('/api/files/activity?id=' + encodeURIComponent(fileId) + '&limit=30')
      .then((d) => {
        if (alive) setActivity(d.items || []);
      })
      .catch((e) => {
        if (alive) setActivityErr(e.message);
      });
    return () => {
      alive = false;
    };
  }, [fileId]);

  // Пока полные данные грузятся, на месте поздних блоков стоят скелетоны того же размера — модалка не прыгает.
  const loading = !info && !err;
  const activityLoading = activity === null && !activityErr;
  const f = (info || fallback || {}) as Partial<FileInfo>;
  const entryName = fallback?.entryNames?.[0];
  // /api/files/info превью не отдаёт — картинка есть только у карточки, из которой открыли свойства.
  const previews = fallback?.previews || [];
  const preview = previews.find((p) => p.w >= 480) || previews[previews.length - 1];
  const location = currentFolderPath(activity || []);
  const facts: Row[] = [
    ['Папка', activityLoading ? <Skeleton width="70%" /> : location && folderPathLabel(location)],
    ['Имя в папке', entryName !== f.name && entryName],
    ['Тип', kindRu(f.kind)],
    ['Размер', f.sizeLabel || (f.size != null && f.size + ' Б')],
    ['Разрешение', f.width && f.height ? f.width + ' × ' + f.height : null],
    ['Создан', f.createdAt && fmtFull(f.createdAt)],
    ['Загружен', f.uploadedAt && fmtFull(f.uploadedAt)],
    ['Загружен с', loading ? <Skeleton width="60%" /> : info?.uploadDeviceName],
  ];

  const metaRows = buildMetadataRows(info?.metadata);
  const meta = info?.metadata;
  const hasGeo = meta?.latitude != null && meta?.longitude != null;

  return (
    <Modal title="Свойства" onClose={onClose} className="file-props">
      {err && <div className="prop-err">Полные данные недоступны: {err}</div>}
      <div className="fp-layout">
        <div className="fp-side">
          {preview && <img className="fp-preview" src={preview.url} alt="" />}
          <div className="fp-name">{f.name || 'Файл'}</div>
          <Facts rows={facts} />
          <button type="button" className="fp-toggle" aria-expanded={technical} onClick={() => setTechnical(!technical)}>
            {technical ? 'Скрыть технические данные' : 'Технические данные'}
          </button>
          {technical && <Facts rows={[['ID', f.id || fileId], ['ETag', info?.etag]]} />}
        </div>

        <div className="fp-main">
          {loading && <SearchMetadataSkeleton />}
          {info && (
            <SearchMetadataEditor
              key={fileId}
              fileId={fileId}
              initialAlias={info.searchAlias || ''}
              initialTags={info.tags || []}
              initialRating={info.rating || 0}
              metadataLoaded={info.searchMetadataAvailable !== false}
              onSaved={(saved) => {
                setInfo((current) => current ? { ...current, searchAlias: saved.alias, tags: saved.tags, rating: saved.rating } : current);
                onSearchMetadataSaved?.(saved);
              }}
            />
          )}

          <section>
            <h4>История</h4>
            {activityErr && <div className="prop-err">История недоступна: {activityErr}</div>}
            {activityLoading && (
              <div className="fp-history" aria-hidden="true">
                {[0, 1].map((i) => (
                  <div key={i}>
                    <Skeleton width="45%" height={20} />
                    <Skeleton width="70%" height={20} style={{ marginTop: 4 }} />
                  </div>
                ))}
              </div>
            )}
            {activity?.length === 0 && <div className="prop-empty">Событий пока нет</div>}
            {activity && activity.length > 0 && (
              <ul className="fp-history">
                {activity.map((item) => <ActivityItem key={item.id} item={item} />)}
              </ul>
            )}
          </section>

          {metaRows.length > 0 && (
            <section>
              <h4>Метаданные</h4>
              <Facts rows={metaRows} />
            </section>
          )}

          {hasGeo && (
            <section>
              <h4>Место съёмки</h4>
              <FileLocationMap lat={meta!.latitude!} lon={meta!.longitude!} />
            </section>
          )}
        </div>
      </div>
    </Modal>
  );
}

type Row = [label: string, value: React.ReactNode];

/** Пары «название: значение»; строки без значения не выводятся. */
function Facts({ rows }: { rows: Row[] }) {
  return (
    <dl className="fp-facts">
      {rows.filter(([, value]) => value).map(([label, value]) => (
        <React.Fragment key={label}>
          <dt>{label}</dt>
          <dd>{value}</dd>
        </React.Fragment>
      ))}
    </dl>
  );
}

/** Пути папок события: null — папка удалена, undefined — сервер путь не прислал. */
interface ActivityPaths {
  directoryPath?: string | null;
  oldDirectoryPath?: string | null;
  newDirectoryPath?: string | null;
}

function activityPaths(item: FileActivity): ActivityPaths {
  return JSON.parse(item.detailsJson || '{}') as ActivityPaths;
}

/** Папка, где файл лежит сейчас, — по последнему событию, менявшему расположение. */
function currentFolderPath(activity: FileActivity[]): string | null | undefined {
  const last = activity.find((item) => ['attached', 'moved', 'restored', 'deleted', 'purged'].includes(item.kind));
  if (!last || last.kind === 'deleted' || last.kind === 'purged') return null;
  const paths = activityPaths(last);
  return last.kind === 'moved' ? paths.newDirectoryPath : paths.directoryPath;
}

/** Событие истории: что произошло, когда, откуда и куда. */
function ActivityItem({ item }: { item: FileActivity }) {
  const paths = activityPaths(item);
  const from = item.kind === 'deleted' ? paths.directoryPath : paths.oldDirectoryPath;
  const to = item.kind === 'deleted' ? undefined : item.kind === 'moved' ? paths.newDirectoryPath : paths.directoryPath;
  const hasPath = from !== undefined || to !== undefined;
  const folder = (path: string | null | undefined) =>
    path === undefined ? null : path === null ? 'Удалённая папка' : folderPathLabel(path);
  return (
    <li>
      <div className="fp-event">
        <b>{(hasPath && PLACED_LABELS[item.kind]) || item.summary || activityLabel(item.kind)}</b>
        <time dateTime={item.createdAt || undefined}>{fmtFull(item.createdAt)}</time>
      </div>
      {hasPath && <Facts rows={[['Откуда', folder(from)], ['Куда', folder(to)]]} />}
    </li>
  );
}

/** Заголовки событий, под которыми папки показаны отдельными строками. */
const PLACED_LABELS: Record<string, string> = { moved: 'Перемещён', attached: 'Добавлен в папку' };

/** Полоса-заглушка с переливом на месте ещё не загруженного текста или поля. */
function Skeleton({ width, height = 16, style }: { width?: number | string; height?: number; style?: React.CSSProperties }) {
  return <span className="skel" aria-hidden="true" style={{ width, height, ...style }} />;
}

/** Заглушка редактора поиска: поле алиаса, подсказка, теги и кнопка — в тех же размерах. */
function SearchMetadataSkeleton() {
  return (
    <div className="prop-search-meta" role="status" aria-label="Загрузка свойств">
      <Skeleton height={56} />
      <div className="prop-section">Теги</div>
      <Skeleton width={40} height={32} style={{ marginTop: 12 }} />
      <Skeleton width={124} height={40} style={{ marginTop: 20, borderRadius: 'var(--r-full)' }} />
    </div>
  );
}

function activityLabel(kind: string): string {
  switch (kind) {
    case 'uploaded': return 'Файл загружен';
    case 'attached': return 'Добавлен в папку';
    case 'renamed': return 'Переименован';
    case 'moved': return 'Перемещён';
    case 'deleted': return 'Перемещён в корзину';
    case 'restored': return 'Восстановлен';
    case 'purged': return 'Удалён навсегда';
    case 'favorite_added': return 'Добавлен в избранное';
    case 'favorite_removed': return 'Убран из избранного';
    case 'share_created': return 'Создана публичная ссылка';
    case 'share_revoked': return 'Публичная ссылка отозвана';
    case 'shared_with_user': return 'Выдан доступ пользователю';
    case 'user_share_revoked': return 'Доступ пользователя отозван';
    case 'album_added': return 'Добавлен в альбом';
    case 'album_removed': return 'Убран из альбома';
    default: return 'Событие файла';
  }
}

/** Мини-карта с маркером в точке съёмки (встроенный OpenStreetMap, без JS-зависимостей). */
function FileLocationMap({ lat, lon }: { lat: number; lon: number }) {
  const d = 0.008; // полуразмер видимой области в градусах (~900 м) — задаёт стартовый зум
  const bbox = `${lon - d},${lat - d},${lon + d},${lat + d}`;
  const src =
    `https://www.openstreetmap.org/export/embed.html?bbox=${bbox}&layer=mapnik&marker=${lat},${lon}`;
  return (
    <div className="prop-map">
      <iframe
        src={src}
        title="Карта места съёмки"
        loading="lazy"
        referrerPolicy="no-referrer"
      />
    </div>
  );
}

/**
 * Превращает FileMetadata в плоский список «ключ → отображаемое значение».
 * Только заполненные поля; форматирование человекочитаемое.
 */
function buildMetadataRows(m: FileMetadata | null | undefined): Array<[string, React.ReactNode]> {
  if (!m) return [];
  const rows: Array<[string, React.ReactNode] | null> = [
    m.takenAt ? ['Дата съёмки', fmtFull(m.takenAt)] : null,
    m.cameraMake || m.cameraModel
      ? ['Устройство', [m.cameraMake, m.cameraModel].filter(Boolean).join(' ')]
      : null,
    m.lensModel ? ['Объектив', m.lensModel] : null,
    m.creatorTool ? ['Программа', m.creatorTool] : null,

    m.focalLengthMm != null ? ['Фокусное расстояние', m.focalLengthMm.toFixed(1) + ' мм'] : null,
    m.fNumber != null ? ['Диафрагма', 'f/' + m.fNumber.toFixed(1)] : null,
    m.exposureTimeSeconds != null ? ['Выдержка', fmtExposure(m.exposureTimeSeconds)] : null,
    m.iso != null ? ['ISO', String(m.iso)] : null,
    m.flash != null ? ['Вспышка', m.flash ? 'Сработала' : 'Не сработала'] : null,
    m.orientation != null ? ['Ориентация', String(m.orientation)] : null,

    // GPS — показываем как координаты + ссылку на карту.
    m.latitude != null && m.longitude != null
      ? ['Координаты', gpsCell(m.latitude, m.longitude)]
      : null,
    m.altitude != null ? ['Высота', m.altitude.toFixed(1) + ' м'] : null,

    m.durationSeconds != null ? ['Длительность', fmtDuration(m.durationSeconds)] : null,
    m.videoCodec ? ['Видеокодек', m.videoCodec] : null,
    m.audioCodec ? ['Аудиокодек', m.audioCodec] : null,
    m.frameRate != null ? ['Частота кадров', m.frameRate.toFixed(2) + ' fps'] : null,
    m.bitrate != null ? ['Битрейт', fmtBitrate(m.bitrate)] : null,

    m.documentAuthor ? ['Автор', m.documentAuthor] : null,
    m.documentTitle ? ['Заголовок', m.documentTitle] : null,
    m.documentSubject ? ['Тема', m.documentSubject] : null,
    m.documentPageCount != null ? ['Страниц', String(m.documentPageCount)] : null,
  ];
  return rows.filter((r): r is [string, React.ReactNode] => r != null);
}

function fmtExposure(seconds: number): string {
  if (seconds <= 0) return '—';
  if (seconds >= 1) return seconds.toFixed(1) + ' с';
  // Короткие выдержки приятнее показывать как 1/N — округление по обратной величине.
  const denom = Math.round(1 / seconds);
  return '1/' + denom + ' с';
}

function fmtDuration(seconds: number): string {
  const s = Math.round(seconds);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const sec = s % 60;
  const pad = (n: number) => (n < 10 ? '0' + n : String(n));
  return h > 0 ? `${h}:${pad(m)}:${pad(sec)}` : `${m}:${pad(sec)}`;
}

function fmtBitrate(bps: number): string {
  if (bps >= 1_000_000) return (bps / 1_000_000).toFixed(2) + ' Мбит/с';
  if (bps >= 1_000) return (bps / 1_000).toFixed(0) + ' Кбит/с';
  return bps + ' бит/с';
}

function gpsCell(lat: number, lon: number): React.ReactNode {
  const label = lat.toFixed(6) + ', ' + lon.toFixed(6);
  const url = `https://www.openstreetmap.org/?mlat=${lat}&mlon=${lon}#map=15/${lat}/${lon}`;
  return (
    <a href={url} target="_blank" rel="noopener noreferrer">
      {label}
    </a>
  );
}
