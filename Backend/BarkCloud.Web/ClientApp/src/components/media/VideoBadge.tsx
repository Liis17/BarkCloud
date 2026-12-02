import { Icon } from '../Icon';
import { formatDuration } from '../../lib/format';
import type { CardFile } from '../../lib/types';

/** Плашка ролика на плитке сетки: длительность, если метаданные извлечены, иначе «видео». */
export function VideoBadge({ media }: { media: Pick<CardFile, 'video'> }) {
  const duration = media.video?.duration;
  return (
    <div className="vbadge">
      <Icon.play size={10} /> {duration ? formatDuration(duration) : 'видео'}
    </div>
  );
}
