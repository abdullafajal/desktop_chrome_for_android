package dev.deskbrowser.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.deskbrowser.app.gecko.DialogRequest
import dev.deskbrowser.app.gecko.Prompts

/** Shows the first queued page/extension dialog. Each request resolves exactly once. */
@Composable
fun Dialogs(prompts: Prompts) {
    val request = prompts.queue.firstOrNull() ?: return

    // Remove first, then answer: the answer may queue another dialog.
    fun done(answer: () -> Unit) {
        prompts.finish(request)
        answer()
    }

    when (request) {
        is DialogRequest.Alert -> AlertDialog(
            onDismissRequest = { done(request.done) },
            title = titleOf(request.title),
            text = { Text(request.message ?: "") },
            confirmButton = { TextButton(onClick = { done(request.done) }) { Text("OK") } },
        )

        is DialogRequest.Confirm -> AlertDialog(
            onDismissRequest = { done { request.result(false) } },
            title = titleOf(request.title),
            text = { Text(request.message ?: "") },
            confirmButton = { TextButton(onClick = { done { request.result(true) } }) { Text(request.positive) } },
            dismissButton = { TextButton(onClick = { done { request.result(false) } }) { Text(request.negative) } },
        )

        is DialogRequest.Text -> {
            var value by remember(request) { mutableStateOf(request.initial) }
            AlertDialog(
                onDismissRequest = { done { request.result(null) } },
                title = titleOf(request.title),
                text = {
                    Column {
                        request.message?.let { Text(it); Spacer(Modifier.padding(4.dp)) }
                        OutlinedTextField(value, { value = it }, singleLine = true)
                    }
                },
                confirmButton = { TextButton(onClick = { done { request.result(value) } }) { Text("OK") } },
                dismissButton = { TextButton(onClick = { done { request.result(null) } }) { Text("Cancel") } },
            )
        }

        is DialogRequest.Auth -> {
            var user by remember(request) { mutableStateOf("") }
            var pass by remember(request) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { done { request.result(null) } },
                title = { Text(request.title?.takeIf { it.isNotBlank() } ?: "Sign in") },
                text = {
                    Column {
                        request.message?.let { Text(it); Spacer(Modifier.padding(4.dp)) }
                        if (!request.passwordOnly) {
                            OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true)
                        }
                        OutlinedTextField(
                            pass, { pass = it }, label = { Text("Password") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        )
                    }
                },
                confirmButton = { TextButton(onClick = { done { request.result(user to pass) } }) { Text("Sign in") } },
                dismissButton = { TextButton(onClick = { done { request.result(null) } }) { Text("Cancel") } },
            )
        }

        is DialogRequest.Choice -> {
            val picked = remember(request) {
                mutableStateListOf<String>().apply { addAll(request.items.filter { it.selected && !it.header }.map { it.id }) }
            }
            AlertDialog(
                onDismissRequest = { done { request.result(null) } },
                title = titleOf(request.title),
                text = {
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(request.items) { item ->
                            if (item.header) {
                                Text(
                                    item.label, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                                )
                            } else {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = item.enabled) {
                                            if (request.multiple) {
                                                if (item.id in picked) picked.remove(item.id) else picked.add(item.id)
                                            } else {
                                                done { request.result(listOf(item.id)) }
                                            }
                                        }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (request.multiple) {
                                        Checkbox(checked = item.id in picked, onCheckedChange = null, enabled = item.enabled)
                                    } else {
                                        RadioButton(selected = item.selected, onClick = null, enabled = item.enabled)
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Text(item.label)
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    if (request.multiple) {
                        TextButton(onClick = { done { request.result(picked.toList()) } }) { Text("OK") }
                    }
                },
                dismissButton = { TextButton(onClick = { done { request.result(null) } }) { Text("Cancel") } },
            )
        }

        is DialogRequest.Install -> AlertDialog(
            onDismissRequest = { done { request.result(false) } },
            title = { Text(if (request.isUpdate) "Update ${request.name}?" else "Add ${request.name}?") },
            text = {
                Column {
                    if (request.permissions.isEmpty()) {
                        Text("This extension doesn't ask for any special permissions.")
                    } else {
                        Text(if (request.isUpdate) "The new version asks to:" else "It can:")
                        Spacer(Modifier.padding(3.dp))
                        for (p in request.permissions) Text("•  $p", fontSize = 14.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { done { request.result(true) } }) {
                    Text(if (request.isUpdate) "Update" else "Add extension")
                }
            },
            dismissButton = { TextButton(onClick = { done { request.result(false) } }) { Text("Cancel") } },
        )
    }
}

private fun titleOf(title: String?): (@Composable () -> Unit)? {
    if (title.isNullOrBlank()) return null
    val content: @Composable () -> Unit = { Text(title) }
    return content
}
