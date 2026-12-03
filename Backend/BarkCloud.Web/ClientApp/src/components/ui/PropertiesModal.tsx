import React from 'react';
import { Modal } from './Modal';
import { Icon } from '../Icon';
import { SearchMetadataEditor } from './SearchMetadataEditor';
import { apiGet } from '../../lib/api';
import { fmtFull, kindRu } from '../../lib/format';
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
  const f = (info || fallback || {}) as Partial<FileInfo>;
  const fb = (fallback || {}) as Partial<MediaItem>;
  const rows: Array<[string, React.ReactNode] | null> = [
    ['Тип', kindRu(f.kind)],
    ['Размер', f.sizeLabel || (f.size != null ? f.size + ' Б' : '—')],
    f.width && f.height ? ['Разрешение', f.width + ' × ' + f.height + ' px'] : null,
    ['Создан', fmtFull(f.createdAt)],
    ['Дата загрузки', fmtFull(f.uploadedAt)],
    loading ? ['Устройство загрузки', <Skeleton width="45%" />] : null,
    loading ? ['ETag', <Skeleton width="85%" />] : null,
    info?.uploadDeviceName ? ['Устройство загрузки', info.uploadDeviceName] : null,
    info && info.etag ? ['ETag', info.etag] : null,
    fb.entryNames && fb.entryNames.length ? ['Имя в папке', fb.entryNames[0]] : null,
    ['ID', f.id || fileId],
  ];

  const metaRows = buildMetadataRows(info?.metadata);
  const meta = info?.metadata;
  const hasGeo = meta?.latitude != null && meta?.longitude != null;

  return (
    <Modal title="Свойства" onClose={onClose} actions={<button className="btn primary" onClick={onClose}>Закрыть</button>}>
      {err && <div className="prop-err">Полные данные недоступны: {err}</div>}
      <div className="prop-file-heading"><Icon.file size={24} /><span title={f.name}>{f.name || 'Файл'}</span></div>
      <div className="prop-grid">
        {rows.filter((r): r is [string, React.ReactNode] => r != null).map(([k, v]) => (
          <React.Fragment key={k}>
            <div className="pk">{k}</div>
            <div className="pv">{v == null || v === '' ? '—' : v}</div>
          </React.Fragment>
        ))}
      </div>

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

      {loading && (
        <>
          <div className="prop-section">Метаданные</div>
          <div className="prop-grid" aria-hidden="true">
            <Skeleton width={96} /><Skeleton width="55%" />
            <Skeleton width={80} /><Skeleton width="40%" />
          </div>
        </>
      )}

      {metaRows.length > 0 && (
        <>
          <div className="prop-section">Метаданные</div>
          <div className="prop-grid">
            {metaRows.map(([k, v]) => (
              <React.Fragment key={k}>
                <div className="pk">{k}</div>
                <div className="pv">{v}</div>
              </React.Fragment>
            ))}
          </div>
        </>
      )}

      {hasGeo && (
        <>
          <div className="prop-section">Место съёмки</div>
          <FileLocationMap lat={meta!.latitude!} lon={meta!.longitude!} />
        </>
      )}

      <div className="prop-section">История</div>
      {activityErr && <div className="prop-err">История недоступна: {activityErr}</div>}
      {!activityErr && activity === null && (
        <div className="prop-activity" aria-hidden="true">
          {[0, 1].map((i) => (
            <div className="prop-activity-row" key={i}>
              <div className="pa-dot" />
              <div className="pa-main">
                <Skeleton width="70%" />
                <Skeleton width={130} height={12} style={{ marginTop: 4 }} />
              </div>
            </div>
          ))}
        </div>
      )}
      {!activityErr && activity?.length === 0 && <div className="prop-empty">Событий пока нет</div>}
      {activity && activity.length > 0 && (
        <div className="prop-activity">
          {activity.map((item) => (
            <div className="prop-activity-row" key={item.id}>
              <div className="pa-dot" />
              <div className="pa-main">
                <div className="pa-text">{item.summary || activityLabel(item.kind)}</div>
                <div className="pa-time">{fmtFull(item.createdAt)}</div>
              </div>
            </div>
          ))}
        </div>
      )}
    </Modal>
  );
}

/** Полоса-заглушка с переливом на месте ещё не загруженного текста или поля. */
function Skeleton({ width, height = 16, style }: { width?: number | string; height?: number; style?: React.CSSProperties }) {
  return <span className="skel" aria-hidden="true" style={{ width, height, ...style }} />;
}

/** Заглушка редактора поиска: поле алиаса, подсказка, теги и кнопка — в тех же размерах. */
function SearchMetadataSkeleton() {
  return (
    <div className="prop-search-meta" role="status" aria-label="Загрузка свойств">
      <Skeleton height={56} />
      <Skeleton width="60%" height={12} style={{ margin: '8px 16px 0' }} />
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
