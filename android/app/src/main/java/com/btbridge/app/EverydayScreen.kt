package com.btbridge.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.BrowserPages
import com.btbridge.app.core.EverydayTab
import com.btbridge.app.core.EverydayTabs
import com.btbridge.app.core.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The tabs that are open in the computer's everyday browser (PROTOCOL.md section 7, "pc"). A tap opens the same page again, in the
 * background, and what the user has on the computer isn't touched; the menu of a line has the other ways.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EverydayScreen(s: Session, onBack: () -> Unit, onOpen: (RemoteTarget) -> Unit) {
    var all by remember { mutableStateOf<EverydayTabs?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    /** The line whose menu is open: the browser and the tab. */
    var menu by remember { mutableStateOf<Pair<String, Int>?>(null) }
    BackHandler(onBack = onBack)

    LaunchedEffect(reload) {
        loading = true
        try {
            all = withContext(Dispatchers.IO) { EverydayTabs.of(s) }
            error = null
        } catch (e: Exception) {
            error = com.btbridge.app.core.Heb.of(e)
        } finally {
            loading = false
        }
    }

    fun target(browser: String, t: EverydayTab?, copy: Boolean) =
        RemoteTarget("הדפדפן הרגיל", browser = true, pc = browser, tab = t?.id, copy = copy)

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("הדפדפן הרגיל במחשב", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } },
            actions = { IconButton(onClick = { reload++ }) { Icon(Icons.Filled.Refresh, "רענן") } },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            val got = all ?: return@Column
            if (got.browsers.isEmpty()) {
                Text(
                    if (got.ready) "אין דפדפן מחובר עכשיו. צריך שכרום או אדג' יהיה פתוח במחשב, ושהתוסף של גשר בלוטוס יהיה פעיל בו."
                    else "כדי לראות כאן את הכרטיסיות שפתוחות במחשב, צריך להוסיף לדפדפן שם תוסף, פעם אחת: בגשר בלוטוס שבמחשב, הגדרות, \"הדפדפן הרגיל בטלפון\".",
                    Modifier.padding(16.dp),
                )
                return@Column
            }
            Text("הקשה פותחת את הדף שוב, ברקע. מה שפתוח במחשב לא משתנה.", Modifier.padding(16.dp, 8.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.weight(1f)) {
                for (b in got.browsers) {
                    if (got.browsers.size > 1) item(key = b.id) {
                        Text(b.name, Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    item(key = b.id + " new") {
                        ListItem(
                            headlineContent = { Text("כרטיסייה חדשה") }, leadingContent = { Icon(Icons.Filled.Add, null) },
                            modifier = Modifier.clickable { onOpen(target(b.id, null, copy = false)) },
                        )
                        HorizontalDivider()
                    }
                    items(b.tabs, key = { b.id + " " + it.id }) { t ->
                        ListItem(
                            headlineContent = { Text(t.title.ifBlank { t.url }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(BrowserPages.site(t.url) + if (t.active) " · מוצגת במחשב" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingContent = {
                                Box {
                                    IconButton(onClick = { menu = b.id to t.id }) { Icon(Icons.Filled.MoreVert, "אפשרויות") }
                                    DropdownMenu(menu == b.id to t.id, { menu = null }) {
                                        DropdownMenuItem(text = { Text("פתח שוב ברקע") }, onClick = { menu = null; onOpen(target(b.id, t, copy = true)) })
                                        DropdownMenuItem(text = {
                                            Column {
                                                Text("המשך באותה כרטיסייה")
                                                Text("בזמן הצפייה היא תיראה צרה גם במחשב", style = MaterialTheme.typography.bodySmall)
                                            }
                                        }, onClick = { menu = null; onOpen(target(b.id, t, copy = false)) })
                                        DropdownMenuItem(text = { Text("פתח בדפדפן הנפרד") },
                                            onClick = { menu = null; onOpen(RemoteTarget("דפדפן נפרד", browser = true, start = t.url)) })
                                    }
                                }
                            },
                            modifier = Modifier.clickable { onOpen(target(b.id, t, copy = true)) },
                        )
                        HorizontalDivider()
                    }
                    if (b.tabs.isEmpty()) item(key = b.id + " none") { Text("אין כרטיסיות של אתרים.", Modifier.padding(16.dp)) }
                }
            }
        }
    }
}
