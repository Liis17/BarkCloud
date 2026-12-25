package com.barkfluff.BarkCloud.ui.components

import android.text.format.DateUtils
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.barkfluff.BarkCloud.R

/** Возраст списка из нескольких страниц — по самой старой; `null` означает ответ сервера. */
internal fun oldestSavedAt(first: Long?, second: Long?): Long? = listOfNotNull(first, second).minOrNull()

/** Подпись «Сохранено …» у списка, показанного из кеша. */
@Composable
internal fun SavedAtLabel(savedAtMillis: Long?, modifier: Modifier = Modifier) {
    if (savedAtMillis == null) return
    val date = DateUtils.formatDateTime(
        LocalContext.current,
        savedAtMillis,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )
    Text(
        stringResource(R.string.listing_saved_at, date),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}
