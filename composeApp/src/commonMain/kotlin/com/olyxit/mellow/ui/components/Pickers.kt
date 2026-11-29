package com.olyxit.mellow.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.LocalDate

private const val DAY_MS = 86_400_000L

/** A calendar to pick one day, limited to [min]..[max] when given. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MellowDatePickerDialog(
    initial: LocalDate,
    onPick: (LocalDate) -> Unit,
    onDismiss: () -> Unit,
    min: LocalDate? = null,
    max: LocalDate? = null
) {
    val minDay = min?.toEpochDays()?.toLong()
    val maxDay = max?.toEpochDays()?.toLong()
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initial.toEpochDays().toLong() * DAY_MS,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                val day = utcTimeMillis.floorDiv(DAY_MS)
                return (minDay == null || day >= minDay) && (maxDay == null || day <= maxDay)
            }

            override fun isSelectableYear(year: Int): Boolean =
                (min == null || year >= min.year) && (max == null || year <= max.year)
        }
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPick(LocalDate.fromEpochDays((it / DAY_MS).toInt())) }
                onDismiss()
            }) { Text("Done", style = MellowTheme.type.link.copy(color = MellowColors.Sage)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", style = MellowTheme.type.link) }
        }
    ) {
        DatePicker(state = state, showModeToggle = false)
    }
}

/** A clock to pick a time of day; [onPick] gets "HH:mm". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MellowTimePickerDialog(
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    initialHour: Int = 8,
    initialMinute: Int = 0
) {
    val state = rememberTimePickerState(initialHour = initialHour, initialMinute = initialMinute, is24Hour = false)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                onPick(state.hour.toString().padStart(2, '0') + ":" + state.minute.toString().padStart(2, '0'))
                onDismiss()
            }) { Text("Done", style = MellowTheme.type.link.copy(color = MellowColors.Sage)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", style = MellowTheme.type.link) }
        },
        text = { TimePicker(state = state) }
    )
}
