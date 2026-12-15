package com.umicorp.autolotto720

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiSetStringsTest {

    private val languages = listOf("values", "values-en", "values-ja")

    private val strings: Map<String, Map<String, String>> = languages.associateWith(::load)

    private fun load(dir: String): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$dir/strings.xml"))
            .getElementsByTagName("string")
        return (0 until nodes.length).map(nodes::item)
            .associate { it.attributes.getNamedItem("name").nodeValue to it.textContent }
    }

    private fun text(dir: String, key: String): String? = strings.getValue(dir)[key]

    private fun placeholders(text: String): String =
        Regex("""%\d+\$[a-z]""").findAll(text).map { it.value }.distinct().sorted().joinToString(" ")

    private val newKeyPlaceholders = mapOf(
        "setCountLabel" to "",
        "setModeDesc" to "",
        "setTotalLabel" to "",
        "setTotalValue" to "%1\$d %2\$s",
        "setPreviewLabel" to "%1\$d",
        "setGroupsAll" to "",
        "setGroupsSome" to "%1\$s",
        "setLimitWarnDaily" to "%1\$s %2\$s",
        "setLimitWarnRound" to "%1\$s %2\$s",
        "setLimitWarnBoth" to "%1\$s %2\$s %3\$s",
        "buttonBudgetSettings" to "",
        "buttonSaveSets" to "%1\$d",
        "snackbarSaveSets" to "%1\$d",
        "snackbarSaveSetsOverLimit" to "%1\$d",
        "instantConfirmSetBody" to "%1\$d %2\$d %3\$d %4\$s",
        "extraPickSetNote" to "",
        "instantSetProgress" to "%1\$d %2\$d",
        "setPurchaseSummary" to "%1\$d %2\$d %3\$d",
        "instantPartialTitle" to "",
        "setPartialSummary" to "%1\$d %2\$d %3\$d %4\$d",
        "setRemainingNotPurchased" to "%1\$d",
        "setBuyMoreHint" to "",
        "setResultUnknown" to "%1\$d",
        "setPartialInSet" to "%1\$d %2\$d %3\$d",
        "setSalesClosedRemaining" to "%1\$d",
        "setFailReason" to "%1\$s",
        "instantBudgetExceededBody" to "%1\$s %2\$s %3\$s",
        "notifyBudgetRoundBody" to "%1\$d %2\$s %3\$s",
        "notifyBudgetDailyBody" to "%1\$d %2\$s %3\$s",
        "notifyBudgetBothBody" to "%1\$d %2\$s %3\$s %4\$s",
        "budgetLimitNote" to "",
        "budgetCurrentSetting" to "%1\$s",
        "budgetCurrentSettingEmpty" to "",
        "buttonNumbersTab" to "",
        "budgetCurrentOverLimit" to "%1\$s",
        "setsConfigured" to "%1\$d",
        "budgetDialogNumbersTotal" to "%1\$s",
        "notifyPartialTitle" to "",
        "cdGoToNumbersTab" to "",
        "notifyAutoPurchaseDoneTitle" to "",
        "notifyCheckNeededTitle" to "",
        "notifyBudgetTitle" to "",
        "reasonBalanceLow" to "",
        "reasonBalanceUnknown" to "",
        "reasonInterrupted" to "",
        "reasonPrepareFailed" to "",
    )

    @Test
    fun `every new key exists in every language`() {
        val missing = languages.flatMap { dir ->
            newKeyPlaceholders.keys.filter { text(dir, it) == null }.map { "$dir/$it" }
        }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun `new keys carry the same placeholder set in every language`() {
        languages.forEach { dir ->
            newKeyPlaceholders.forEach { (key, expected) ->
                assertEquals("$dir/$key", expected, text(dir, key)?.let(::placeholders))
            }
        }
    }

    @Test
    fun `dialog bodies split into the same number of lines in every language`() {
        val lineCounts = mapOf("instantConfirmSetBody" to 4, "instantBudgetExceededBody" to 2)
        languages.forEach { dir ->
            lineCounts.forEach { (key, lines) ->
                assertEquals("$dir/$key", lines, text(dir, key)?.split("\\n")?.size)
            }
        }
    }

    @Test
    fun `settings hints name the Numbers tab in every language`() {
        val numbersTab = mapOf("values" to "번호 탭", "values-en" to "Numbers tab", "values-ja" to "番号タブ")
        numbersTab.forEach { (dir, tab) ->
            listOf("hintChangeInNumberTab", "hintSetupGamesInNumberTab").forEach { key ->
                assertTrue("$dir/$key", text(dir, key).orEmpty().contains(tab))
            }
        }
    }

    @Test
    fun `extra pick body has no weekly limit sentence in any language`() {
        val weeklyLimit = mapOf("values" to "주간 한도", "values-en" to "weekly limit", "values-ja" to "週間上限")
        weeklyLimit.forEach { (dir, phrase) ->
            val body = text(dir, "extraPickBody")
            assertNotNull("$dir/extraPickBody", body)
            assertFalse("$dir/extraPickBody: $body", body!!.contains(phrase))
        }
    }

    @Test
    fun `partial set group label wraps the group list like the all-groups label`() {
        assertEquals("%1\$s조", text("values", "setGroupsSome"))
        assertEquals("Groups %1\$s", text("values-en", "setGroupsSome"))
        assertEquals("%1\$s組", text("values-ja", "setGroupsSome"))
    }
}
