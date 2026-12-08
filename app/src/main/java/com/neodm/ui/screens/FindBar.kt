package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.IconBtn
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

/**
 * Find in page (spec 013, A5): the Chrome-style find bar, shown
 * INSTEAD of the page toolbar while `state.findBarOpen` (round-1
 * simplification, F-19 — it replaces the toolbar, never stacks under
 * it). Typing searches the
 * current page live (each keystroke re-runs the find); Enter / the
 * down chevron goes to the next match, the up chevron to the previous
 * one; the count shows "3/12" (or "No results" when nothing matches);
 * X closes the bar and clears the page highlight.
 *
 * The match count comes from the WebView find API via the engine listener
 * (`state.onFindResult`) — real numbers from the page, never guessed.
 */
@Composable
fun FindBar(state: NeoState) {
    val c = Neo.colors
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    Row(
        Modifier.fillMaxWidth().background(c.tone).statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).height(44.dp).background(c.card, CircleShape)
                .border(1.dp, c.line, CircleShape).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = state.findQuery,
                onValueChange = { state.findInPage(it) },
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(color = c.ink, fontWeight = FontWeight.Medium),
                cursorBrush = SolidColor(c.pri),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { state.findNext() }),
                modifier = Modifier.weight(1f).focusRequester(focusRequester),
                decorationBox = { field ->
                    if (state.findQuery.isEmpty()) {
                        Text("Find in page", color = c.mute, fontWeight = FontWeight.Medium)
                    }
                    field()
                },
            )
            // Real match count from the WebView find API ("3/12"); "No
            // results" when the query has no match. Hidden while the
            // field is empty (nothing searched yet).
            if (state.findQuery.isNotBlank()) {
                Text(
                    if (state.findFound) "${state.findCurrent}/${state.findTotal}" else "No results",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (state.findFound) c.mute else c.pri,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        IconBtn(
            NeoIcon.ChevronUp, "Previous match",
            onClick = { state.findPrevious() },
        )
        IconBtn(
            NeoIcon.ChevronDown, "Next match",
            onClick = { state.findNext() },
        )
        IconBtn(
            NeoIcon.Close, "Close find bar",
            onClick = { state.closeFindBar() },
        )
    }
}
