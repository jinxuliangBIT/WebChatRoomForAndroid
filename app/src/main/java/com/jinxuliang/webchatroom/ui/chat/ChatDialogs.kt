package com.jinxuliang.webchatroom.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 问 AI 对话框：标题"问AI"，用户输入问题后确认发送。
 */
@Composable
fun AskAIDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var question by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    AlertDialog(
        onDismissRequest = {
            focusManager.clearFocus()
            onDismiss()
        },
        title = { Text("问AI") },
        text = {
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                placeholder = { Text("输入你的问题...") },
                singleLine = false
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (question.isNotBlank()) {
                        onConfirm(question)
                    }
                },
                enabled = question.isNotBlank()
            ) {
                Text("发送")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

/**
 * 改名对话框：文本框显示当前用户名并自动全选，等待用户输入新名字。
 */
@Composable
fun RenameDialog(
    currentUserName: String,
    error: String,
    isRenaming: Boolean,
    onNameChange: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    // 初始值为当前用户名，并将选区设为全文以实现自动全选
    var nameValue by remember {
        mutableStateOf(TextFieldValue(currentUserName, selection = TextRange(0, currentUserName.length)))
    }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current

    // 弹出时自动聚焦文本框
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    AlertDialog(
        onDismissRequest = {
            if (!isRenaming) {
                focusManager.clearFocus()
                onDismiss()
            }
        },
        title = { Text("改名") },
        text = {
            Column {
                OutlinedTextField(
                    value = nameValue,
                    onValueChange = {
                        nameValue = it
                        onNameChange()
                    },
                    modifier = Modifier.focusRequester(focusRequester),
                    placeholder = { Text("输入新名字...") },
                    singleLine = true,
                    enabled = !isRenaming,
                    isError = error.isNotEmpty()
                )
                if (error.isNotEmpty()) {
                    Text(
                        text = error,
                        color = Color.Red,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (nameValue.text.isNotBlank()) {
                        focusManager.clearFocus()
                        onConfirm(nameValue.text.trim())
                    }
                },
                enabled = !isRenaming &&
                    nameValue.text.isNotBlank() &&
                    nameValue.text.trim() != currentUserName
            ) {
                Text(if (isRenaming) "提交中..." else "确定")
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    focusManager.clearFocus()
                    onDismiss()
                },
                enabled = !isRenaming
            ) {
                Text("取消")
            }
        }
    )
}