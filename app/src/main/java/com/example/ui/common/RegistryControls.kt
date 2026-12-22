package com.example.ui.common

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.engine.doc.ControlModel
import com.example.engine.doc.J
import com.example.engine.doc.SettingDef
import com.example.engine.doc.SettingType
import com.example.engine.doc.SettingsRegistry
import com.example.ui.components.ColorPickerRow
import com.example.viewmodel.MainViewModel

/**
 * The controls of one registry group (V3, C4, L2.2): a setting added to the registry appears here by itself. Switches, sliders,
 * choices and colours are made; texts are not yet, and are left out until the group that needs them moves over.
 */
@Composable
fun RegistryGroup(vm: MainViewModel, group: String) {
    val defs = remember(group) { SettingsRegistry.all.filter { it.group == group && it.aiWritable } }
    for (def in defs) key(def.pointer) { RegistryControl(vm, def) }
}

/** A group under its own name. */
@Composable
fun RegistrySection(vm: MainViewModel, group: String) {
    Text(group, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    RegistryGroup(vm, group)
}

@Composable
private fun RegistryControl(vm: MainViewModel, def: SettingDef) {
    val flow = remember(def) { vm.settingFlow(def) }
    val value by flow.collectAsStateWithLifecycle(initialValue = vm.settingNow(def))
    when {
        def.type == SettingType.BOOL -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Name(def, Modifier.weight(1f))
            Switch(checked = (value as? J.Bool)?.value == true, onCheckedChange = { vm.setSetting(def, J.Bool.of(it)) })
        }
        def.type == SettingType.COLOR -> ColorPickerRow(def.label, ControlModel.color(def, value), ControlModel.showAlpha(def)) {
            vm.setSetting(def, J.num(it), drag = true)
        }
        def.choices != null -> Column {
            Name(def, Modifier)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in def.choices) {
                    val written = if (def.type == SettingType.INT) J.Num(choice) else J.Str(choice)
                    FilterChip(selected = ControlModel.isSelected(def, value, choice), onClick = { vm.setSetting(def, written) }, label = { Text(choice) })
                }
            }
        }
        def.type == SettingType.FLOAT || def.type == SettingType.INT -> Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Name(def, Modifier.weight(1f))
                Text(ControlModel.label(def, value), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = ControlModel.sliderPosition(def, value),
                onValueChange = { vm.setSetting(def, ControlModel.fromSlider(def, it), drag = true) },
                valueRange = def.min!!.toFloat()..def.max!!.toFloat()
            )
        }
    }
}

@Composable
private fun Name(def: SettingDef, modifier: Modifier) {
    Column(modifier) {
        Text(def.label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
        def.help?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f))
        }
    }
}
