package com.aeriotv.android.core.media.live

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.fail
import java.io.File

/**
 * What a contract check found: checks the app relies on ([must], a failure fails the test) and
 * answers to the open questions a fixture README lists ([answer], numbered as there).
 */
class LiveReport(private val server: String) {
    private data class Check(val name: String, val ok: Boolean, val detail: String)
    private data class Answer(val question: Int, val name: String, val answer: String)

    private val checks = ArrayList<Check>()
    private val answers = ArrayList<Answer>()
    private val notes = LinkedHashMap<String, String>()

    fun must(name: String, ok: Boolean, detail: String = "") {
        checks += Check(name, ok, detail)
        println("[$server contract] ${if (ok) "ok  " else "FAIL"} $name ${detail.take(300)}")
    }

    fun answer(question: Int, name: String, answer: String) {
        answers += Answer(question, name, answer)
        println("[$server contract] Q$question $name: $answer")
    }

    fun note(key: String, value: String) {
        notes[key] = value
    }

    fun write(markdown: File, json: File) {
        markdown.writeText(
            buildString {
                appendLine("## $server contract check")
                notes.forEach { (k, v) -> appendLine("- $k: $v") }
                appendLine()
                appendLine("| Check | Result | Detail |")
                appendLine("|---|---|---|")
                checks.forEach { appendLine("| ${it.name} | ${if (it.ok) "ok" else "**failed**"} | ${it.detail.cell()} |") }
                appendLine()
                appendLine("| Open question | Answer |")
                appendLine("|---|---|")
                answers.sortedBy { it.question }.forEach { appendLine("| ${if (it.question > 0) "${it.question}. " else ""}${it.name} | ${it.answer.cell()} |") }
            },
        )
        json.writeText(
            JsonObject(
                mapOf(
                    "server" to JsonPrimitive(server),
                    "notes" to JsonObject(notes.mapValues { JsonPrimitive(it.value) }),
                    "checks" to JsonArray(checks.map { JsonObject(mapOf("name" to JsonPrimitive(it.name), "ok" to JsonPrimitive(it.ok), "detail" to JsonPrimitive(it.detail))) }),
                    "answers" to JsonArray(answers.map { JsonObject(mapOf("question" to JsonPrimitive(it.question), "name" to JsonPrimitive(it.name), "answer" to JsonPrimitive(it.answer))) }),
                ),
            ).toString(),
        )
    }

    fun assertNoFailures() {
        val failed = checks.filterNot { it.ok }
        if (failed.isNotEmpty()) fail("$server contract: " + failed.joinToString("; ") { "${it.name} (${it.detail})" })
    }

    private fun String.cell() = replace("|", "\\|").replace("\n", " ").take(300)
}
