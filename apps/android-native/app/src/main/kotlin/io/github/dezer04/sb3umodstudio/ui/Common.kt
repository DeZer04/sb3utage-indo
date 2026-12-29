// Small building blocks shared by the screens, styled like the web studio (studio.css): buttons (primary / quiet /
// ghost), a select, labelled sliders, check boxes, the (i) tips, boxed sections, report lines.
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

val Sm = PaddingValues(horizontal = 12.dp, vertical = 6.dp)

@Composable
fun Ico(name: String, modifier: Modifier = Modifier.size(18.dp), tint: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified) =
    Icon(Lucide[name], contentDescription = null, modifier = modifier, tint = if (tint == androidx.compose.ui.graphics.Color.Unspecified) androidx.compose.material3.LocalContentColor.current else tint)

/** "btn primary": a filled crimson button */
@Composable
fun Primary(text: String, icon: String? = null, small: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Button(onClick, modifier.heightIn(min = if (small) 36.dp else 44.dp), enabled = enabled, shape = RoundedCornerShape(10.dp),
        contentPadding = if (small) Sm else ButtonDefaults.ContentPadding) { BtnContent(text, icon) }

/** "btn quiet": an outlined button */
@Composable
fun Quiet(text: String, icon: String? = null, small: Boolean = true, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalStudio.current
    OutlinedButton(onClick, modifier.heightIn(min = if (small) 36.dp else 44.dp), enabled = enabled, shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, c.line), colors = ButtonDefaults.outlinedButtonColors(contentColor = c.ink, containerColor = c.paper),
        contentPadding = if (small) Sm else ButtonDefaults.ContentPadding) { BtnContent(text, icon) }
}

/** "btn ghost": text only */
@Composable
fun Ghost(text: String, icon: String? = null, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) =
    TextButton(onClick, modifier.heightIn(min = 36.dp), enabled = enabled, contentPadding = Sm,
        colors = ButtonDefaults.textButtonColors(contentColor = LocalStudio.current.crimson)) { BtnContent(text, icon) }

@Composable
private fun RowScope.BtnContent(text: String, icon: String?) {
    if (icon != null) { Ico(icon, Modifier.size(16.dp)); androidx.compose.foundation.layout.Spacer(Modifier.width(6.dp)) }
    Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun IconBtn(icon: String, label: String, enabled: Boolean = true, tint: androidx.compose.ui.graphics.Color = LocalStudio.current.ink, onClick: () -> Unit) =
    IconButton(onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) {
        Ico(icon, Modifier.size(20.dp), if (enabled) tint else LocalStudio.current.muted.copy(alpha = 0.5f))
    }

@Composable
fun Txt(text: String, modifier: Modifier = Modifier, size: TextUnit = 14.sp, muted: Boolean = false, bold: Boolean = false, mono: Boolean = false,
        color: androidx.compose.ui.graphics.Color? = null, maxLines: Int = Int.MAX_VALUE) {
    val c = LocalStudio.current
    Text(text, modifier, color = color ?: if (muted) c.muted else c.ink, fontSize = size, fontWeight = if (bold) FontWeight.SemiBold else null,
        fontFamily = if (mono) FontFamily.Monospace else null, maxLines = maxLines, overflow = TextOverflow.Ellipsis, lineHeight = size * 1.35f)
}

/** a <select>: the current label, a menu of options */
@Composable
fun <T> Select(label: String?, options: List<Pair<T, String>>, value: T, modifier: Modifier = Modifier, enabled: Boolean = true, heads: Map<T, String> = emptyMap(), onChange: (T) -> Unit) {
    val c = LocalStudio.current
    var open by remember { mutableStateOf(false) }
    Column(modifier) {
        if (label != null) Txt(label, size = 13.sp, muted = true)
        Box {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, c.line, RoundedCornerShape(8.dp))
                .background(c.paper).clickable(enabled) { open = true }.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Txt(options.firstOrNull { it.first == value }?.second ?: "", Modifier.weight(1f), maxLines = 1, color = if (enabled) c.ink else c.muted)
                Ico("chevron-down", Modifier.size(16.dp), c.muted)
            }
            DropdownMenu(open, { open = false }, Modifier.heightIn(max = 420.dp)) {
                for ((v, t) in options) {
                    // <optgroup>: said over the first of its options
                    heads[v]?.let { h -> DropdownMenuItem(text = { Text(h, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = c.muted) }, onClick = {}, enabled = false) }
                    DropdownMenuItem(text = { Text(t, color = if (v == value) c.crimson else c.ink) }, onClick = { open = false; onChange(v) })
                }
            }
        }
    }
}

/** <label>Hue <output>…</output><input type=range></label> */
@Composable
fun SliderRow(label: String, value: Int, range: IntRange, out: String, enabled: Boolean = true, onChange: (Int) -> Unit) {
    val c = LocalStudio.current
    Column(Modifier.fillMaxWidth()) {
        Row { Txt(label, Modifier.weight(1f), size = 13.sp); Txt(out, size = 13.sp, mono = true, muted = true) }
        Slider(value.toFloat(), { onChange(it.toInt()) }, enabled = enabled, valueRange = range.first.toFloat()..range.last.toFloat(),
            colors = SliderDefaults.colors(thumbColor = c.crimson, activeTrackColor = c.crimson, inactiveTrackColor = c.line), modifier = Modifier.heightIn(max = 48.dp))
    }
}

@Composable
fun Check(label: String, checked: Boolean, enabled: Boolean = true, tip: String? = null, onChange: (Boolean) -> Unit) {
    val c = LocalStudio.current
    Row(Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled) { onChange(!checked) }.padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, { onChange(it) }, enabled = enabled, colors = CheckboxDefaults.colors(checkedColor = c.crimson, uncheckedColor = c.muted))
        Txt(label, size = 14.sp, color = if (enabled) c.ink else c.muted)
        if (tip != null) Tip(tip)
    }
}

/** the (i) tip: tap to read the explanation */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Tip(text: String) {
    val c = LocalStudio.current
    val state = rememberTooltipState(isPersistent = true)
    val scope = rememberCoroutineScope()
    TooltipBox(TooltipDefaults.rememberPlainTooltipPositionProvider(), tooltip = { PlainTooltip(Modifier.width(260.dp)) { Text(text) } }, state = state) {
        Box(Modifier.size(28.dp).clip(RoundedCornerShape(14.dp)).clickable { scope.launch { state.show() } }.semantics { contentDescription = "Info: $text" },
            contentAlignment = Alignment.Center) { Ico("info", Modifier.size(15.dp), c.muted) }
    }
}

/** <fieldset class="box"> with a legend */
@Composable
fun Box2(title: String, tip: String? = null, content: @Composable () -> Unit) {
    val c = LocalStudio.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, c.line, RoundedCornerShape(12.dp)).background(c.paper).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Txt(title, bold = true, size = 15.sp); if (tip != null) Tip(tip) }
        content()
    }
}

@Composable
fun Report(lines: List<ReportLine>) {
    val c = LocalStudio.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (l in lines) when (l.kind) {
            'e' -> Row { Ico("triangle-alert", Modifier.size(15.dp).padding(top = 2.dp), c.crimson); Txt(" " + l.text, size = 13.sp, color = c.crimson) }
            'w' -> Txt("⚠ " + l.text, size = 13.sp, color = c.warn)
            'k' -> Row { Ico("circle-check", Modifier.size(15.dp).padding(top = 2.dp), c.ok); Txt(" " + l.text, size = 13.sp, color = c.ok) }
            'm' -> Txt(l.text, size = 12.sp, muted = true, mono = true)
            else -> Txt(l.text, size = 13.sp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Buttons(content: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }

@Composable
fun Badge(n: Int) {
    val c = LocalStudio.current
    Box(Modifier.clip(RoundedCornerShape(9.dp)).background(c.crimson).padding(horizontal = 6.dp, vertical = 1.dp)) { Text(n.toString(), color = c.crimsonInk, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
}

@Composable
fun Card(title: String, icon: String, text: String, modifier: Modifier = Modifier) {
    val c = LocalStudio.current
    Column(modifier.clip(RoundedCornerShape(12.dp)).border(1.dp, c.line, RoundedCornerShape(12.dp)).background(c.paper).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Ico(icon, Modifier.size(18.dp), c.crimson); Txt("  $title", bold = true) }
        Txt(text, size = 13.sp, muted = true)
    }
}

/** a text field in the studio's look */
@Composable
fun Field(label: String, value: String, placeholder: String = "", tip: String? = null, lines: Int = 1, modifier: Modifier = Modifier, number: Boolean = false, onChange: (String) -> Unit) {
    val c = LocalStudio.current
    Column(modifier) {
        // the label row is as tall as an (i) tip, so fields side by side line up; none for a bare search field
        if (label.isNotEmpty() || tip != null)
            Row(Modifier.heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) { Txt(label, size = 13.sp, muted = true); if (tip != null) Tip(tip) }
        androidx.compose.foundation.text.BasicTextField(value, onChange, singleLine = lines == 1, minLines = lines,
            keyboardOptions = if (number) androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number) else androidx.compose.foundation.text.KeyboardOptions.Default,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink, fontSize = 15.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.crimson),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, c.line, RoundedCornerShape(8.dp)).background(c.paper).heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 13.dp),
            decorationBox = { inner -> Box { if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = c.muted, fontSize = 15.sp, maxLines = lines, overflow = TextOverflow.Ellipsis); inner() } })
    }
}
