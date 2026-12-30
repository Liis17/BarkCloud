package com.barkfluff.BarkCloud.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudSort
import com.barkfluff.BarkCloud.data.cloud.CloudSortField

/** Меню сортировки: выбор другого поля включает его обычное направление, повторный выбор меняет направление. */
@Composable
fun CloudSortMenu(sort: CloudSort, fields: List<CloudSortField>, enabled: Boolean = true, onChange: (CloudSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, enabled = enabled) {
            Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = stringResource(R.string.files_action_sort))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            fields.forEach { field ->
                val selected = field == sort.field
                DropdownMenuItem(
                    text = { Text(stringResource(field.labelRes)) },
                    trailingIcon = if (!selected) null else ({
                        Icon(
                            if (sort.descending) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward,
                            contentDescription = stringResource(if (sort.descending) R.string.cloud_sort_descending else R.string.cloud_sort_ascending),
                        )
                    }),
                    onClick = {
                        open = false
                        onChange(if (selected) sort.copy(descending = !sort.descending) else CloudSort(field))
                    },
                )
            }
        }
    }
}

private val CloudSortField.labelRes: Int
    get() = when (this) {
        CloudSortField.NAME -> R.string.cloud_sort_name
        CloudSortField.UPLOADED -> R.string.cloud_sort_uploaded
        CloudSortField.TAKEN -> R.string.cloud_sort_taken
        CloudSortField.TYPE -> R.string.cloud_sort_type
    }
