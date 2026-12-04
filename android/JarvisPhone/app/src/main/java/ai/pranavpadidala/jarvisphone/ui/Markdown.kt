package ai.pranavpadidala.jarvisphone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Bullet(val text: String, val marker: String, val indent: Int) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Code(val language: String, val code: String) : MdBlock
    data object Rule : MdBlock
}

private fun parse(markdown: String): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    val lines = markdown.replace("\r\n", "\n").split('\n')
    val paragraph = StringBuilder()
    fun flush() {
        if (paragraph.isNotBlank()) blocks += MdBlock.Paragraph(paragraph.toString().trim())
        paragraph.clear()
    }
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.startsWith("```") -> {
                flush()
                val language = trimmed.removePrefix("```").trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    if (code.isNotEmpty()) code.append('\n')
                    code.append(lines[i])
                    i++
                }
                blocks += MdBlock.Code(language, code.toString())
            }
            trimmed.isEmpty() -> flush()
            Regex("^(#{1,6})\\s+(.+)$").matches(trimmed) -> {
                flush()
                val match = Regex("^(#{1,6})\\s+(.+)$").find(trimmed)!!
                blocks += MdBlock.Heading(match.groupValues[1].length, match.groupValues[2])
            }
            trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                flush(); blocks += MdBlock.Rule
            }
            trimmed.startsWith(">") -> {
                flush(); blocks += MdBlock.Quote(trimmed.trimStart('>').trim())
            }
            Regex("^(\\s*)[-*+]\\s+(.+)$").matches(line) -> {
                flush()
                val m = Regex("^(\\s*)[-*+]\\s+(.+)$").find(line)!!
                val indent = m.groupValues[1].length / 2
                blocks += MdBlock.Bullet(m.groupValues[2], if (indent > 0) "◦" else "•", indent)
            }
            Regex("^(\\s*)(\\d+)[.)]\\s+(.+)$").matches(line) -> {
                flush()
                val m = Regex("^(\\s*)(\\d+)[.)]\\s+(.+)$").find(line)!!
                blocks += MdBlock.Bullet(m.groupValues[3], m.groupValues[2] + ".", m.groupValues[1].length / 2)
            }
            else -> {
                if (paragraph.isNotEmpty()) paragraph.append('\n')
                paragraph.append(line.trimEnd())
            }
        }
        i++
    }
    flush()
    return blocks
}

private val inlinePattern =
    Regex("`([^`]+)`|\\*\\*(.+?)\\*\\*|__(.+?)__|(?<![\\w*])\\*([^*\\s][^*]*?)\\*(?![\\w*])|\\[([^\\]]+)]\\(([^)\\s]+)\\)")

fun inlineMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    var position = 0
    for (match in inlinePattern.findAll(text)) {
        append(text.substring(position, match.range.first))
        val g = match.groupValues
        when {
            g[1].isNotEmpty() -> withStyle(
                SpanStyle(fontFamily = FontFamily.Monospace, background = JarvisColors.InlineCode, fontSize = 14.sp)
            ) { append(" ${g[1]} ") }
            g[2].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(inlineMarkdown(g[2])) }
            g[3].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(inlineMarkdown(g[3])) }
            g[4].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(inlineMarkdown(g[4])) }
            g[5].isNotEmpty() -> withStyle(SpanStyle(color = JarvisColors.Accent)) { append(g[5]) }
        }
        position = match.range.last + 1
    }
    append(text.substring(position))
}

/** Renders a reply the way ChatGPT/Claude do: headings, lists, quotes, code blocks with copy. */
@Composable
fun MarkdownText(markdown: String, modifier: Modifier = Modifier) {
    val blocks = parse(markdown)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (block in blocks) {
            when (block) {
                is MdBlock.Heading -> Text(
                    inlineMarkdown(block.text),
                    fontSize = when (block.level) { 1 -> 22.sp; 2 -> 19.sp; 3 -> 17.sp; else -> 16.sp },
                    fontWeight = FontWeight.SemiBold,
                    color = JarvisColors.TextPrimary,
                    modifier = Modifier.padding(top = 4.dp)
                )
                is MdBlock.Paragraph -> Text(inlineMarkdown(block.text), style = bodyStyle())
                is MdBlock.Bullet -> Row(Modifier.padding(start = (block.indent * 16).dp)) {
                    Text(block.marker, style = bodyStyle(), modifier = Modifier.width(22.dp))
                    Text(inlineMarkdown(block.text), style = bodyStyle())
                }
                is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(
                        Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .background(JarvisColors.SurfaceHigh)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(inlineMarkdown(block.text), style = bodyStyle().copy(color = JarvisColors.TextSecondary))
                }
                is MdBlock.Code -> CodeBlock(block.language, block.code)
                MdBlock.Rule -> Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .height(1.dp)
                        .background(JarvisColors.Border)
                )
            }
        }
    }
}

@Composable
private fun bodyStyle() = androidx.compose.ui.text.TextStyle(
    color = JarvisColors.TextPrimary,
    fontSize = 16.sp,
    lineHeight = 25.sp
)

@Composable
private fun CodeBlock(language: String, code: String) {
    val clipboard = LocalClipboardManager.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(JarvisColors.CodeBackground)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(JarvisColors.CodeHeader)
                .padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(language.ifBlank { "code" }, color = JarvisColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = null, tint = JarvisColors.TextSecondary, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy", color = JarvisColors.TextSecondary, fontSize = 12.sp)
            }
        }
        Text(
            code,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = Color(0xFFE6E6E6),
            softWrap = false,
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(14.dp)
        )
    }
}

private typealias Color = androidx.compose.ui.graphics.Color
