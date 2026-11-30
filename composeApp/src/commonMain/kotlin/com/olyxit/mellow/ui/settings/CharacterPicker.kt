package com.olyxit.mellow.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.model.AccountCharacter
import com.olyxit.mellow.ui.components.image
import com.olyxit.mellow.ui.components.label
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import org.jetbrains.compose.resources.painterResource

/**
 * The fixed set of characters, side by side; the chosen one is ringed in sage. Picking one
 * changes who stands in every scene straight away.
 */
@Composable
fun CharacterPicker(selected: AccountCharacter, onSelect: (AccountCharacter) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AccountCharacter.entries.forEach { character ->
            val chosen = character == selected
            val shape = RoundedCornerShape(18.dp)
            Column(
                modifier = Modifier
                    .width(84.dp)
                    .clip(shape)
                    .background(if (chosen) MellowColors.SageWash else MellowColors.Well)
                    .border(2.dp, if (chosen) MellowColors.Sage else MellowColors.Hairline, shape)
                    .selectable(
                        selected = chosen,
                        role = Role.RadioButton,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onSelect(character) }
                    )
                    .padding(top = 10.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Image(
                    painter = painterResource(character.image),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.height(104.dp)
                )
                BasicText(
                    text = character.label(),
                    style = MellowTheme.type.label.copy(color = if (chosen) MellowColors.SageDeep else MellowColors.InkSoft),
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}
