package com.screen.classifier.evaluation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class EvaluationCsvParserTest {

    @Test
    fun parsesBinaryZeroOneEncoding() {
        val csv = """
            text,labels
            "Parliament passed a new budget law today.",1
            "Best sourdough bread recipe for beginners.",0
            "Election turnout reached record highs.",1
        """.trimIndent()

        val result = EvaluationCsvParser.parse(csv)
        assertTrue(result is EvaluationCsvParseResult.Success)
        val dataset = (result as EvaluationCsvParseResult.Success).dataset

        assertEquals(listOf("political"), dataset.candidateLabels)
        assertEquals(3, dataset.units.size)
        assertEquals(listOf("political"), dataset.units[0].groundTruthLabels)
        assertEquals(emptyList<String>(), dataset.units[1].groundTruthLabels)
        assertEquals(listOf("political"), dataset.units[2].groundTruthLabels)
    }

    @Test
    fun parsesBinaryTrueFalseEncodingCaseInsensitively() {
        val csv = """
            TEXT,LABELS
            "Senate debates healthcare reform.",TRUE
            "Cat sleeping on a sunny windowsill.",False
            "Municipal council approves transit plan.",true
            "Weekend hiking trail review.",FALSE
        """.trimIndent()

        val result = EvaluationCsvParser.parse(csv)
        assertTrue(result is EvaluationCsvParseResult.Success)
        val dataset = (result as EvaluationCsvParseResult.Success).dataset

        assertEquals(listOf("political"), dataset.candidateLabels)
        assertEquals(4, dataset.units.size)
        assertEquals(listOf("political"), dataset.units[0].groundTruthLabels)
        assertEquals(emptyList<String>(), dataset.units[1].groundTruthLabels)
        assertEquals(listOf("political"), dataset.units[2].groundTruthLabels)
        assertEquals(emptyList<String>(), dataset.units[3].groundTruthLabels)
    }

    @Test
    fun parsesEmptyAndNamedSingleLabelEncoding() {
        val csv = """
            text,labels
            "Prime minister addresses inflation.",political
            "Summer pasta salad with basil.",
            "Voter registration deadline is Friday.",political
        """.trimIndent()

        val result = EvaluationCsvParser.parse(csv)
        assertTrue(result is EvaluationCsvParseResult.Success)
        val dataset = (result as EvaluationCsvParseResult.Success).dataset

        assertEquals(listOf("political"), dataset.candidateLabels)
        assertEquals(3, dataset.units.size)
        assertEquals(listOf("political"), dataset.units[0].groundTruthLabels)
        assertEquals(emptyList<String>(), dataset.units[1].groundTruthLabels)
        assertEquals(listOf("political"), dataset.units[2].groundTruthLabels)
    }

    @Test
    fun parsesMultiLabelSemicolonSeparatedEncodingAndDeduplicatesWithinRow() {
        val csv = """
            id,text,labels,notes
            1,"Central bank reacts to new tariff legislation.",political;economy,sample
            2,"New solar subsidies announced before election.","political; climate ; economy;Political",sample
            3,"Homemade pizza dough tips.",,sample
        """.trimIndent()

        val result = EvaluationCsvParser.parse(csv)
        assertTrue(result is EvaluationCsvParseResult.Success)
        val dataset = (result as EvaluationCsvParseResult.Success).dataset

        assertEquals(listOf("political", "economy", "climate"), dataset.candidateLabels)
        assertEquals(3, dataset.units.size)
        assertEquals(listOf("political", "economy"), dataset.units[0].groundTruthLabels)
        assertEquals(listOf("political", "climate", "economy"), dataset.units[1].groundTruthLabels)
        assertEquals(emptyList<String>(), dataset.units[2].groundTruthLabels)
    }

    @Test
    fun handlesUtf8BomQuotedCommasEscapedQuotesAndMultilineText() {
        val csv = "\uFEFFtext,labels\r\n" +
            "\"Line 1, with \"\"quoted\"\" text\r\nLine 2 in same cell.\",political\r\n" +
            "\"Café política & elecciones — España\",1\r\n\r\n"

        val result = EvaluationCsvParser.parse(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        assertTrue(result is EvaluationCsvParseResult.Success)
        val dataset = (result as EvaluationCsvParseResult.Success).dataset

        assertEquals(2, dataset.units.size)
        assertEquals("Line 1, with \"quoted\" text\nLine 2 in same cell.", dataset.units[0].text)
        assertEquals("Café política & elecciones — España", dataset.units[1].text)
    }

    @Test
    fun allNegativeDatasetFallsBackToDefaultCandidateLabel() {
        val csv = """
            text,labels
            "Morning coffee routine.",0
            "Park run results.",false
        """.trimIndent()

        val result = EvaluationCsvParser.parse(csv)
        assertTrue(result is EvaluationCsvParseResult.Success)
        val dataset = (result as EvaluationCsvParseResult.Success).dataset

        assertEquals(listOf("political"), dataset.candidateLabels)
        assertEquals(2, dataset.units.size)
        assertTrue(dataset.units.all { it.groundTruthLabels.isEmpty() })
    }

    @Test
    fun rejectsMissingRequiredColumns() {
        val csv = """
            caption,category
            "Some text",political
        """.trimIndent()

        val result = EvaluationCsvParser.parse(csv)
        assertTrue(result is EvaluationCsvParseResult.Failure)
        val failure = result as EvaluationCsvParseResult.Failure
        assertTrue(failure.message.contains("text"))
        assertTrue(failure.message.contains("labels"))
    }

    @Test
    fun rejectsInvalidUtf8Bytes() {
        val invalidUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x01)
        val result = EvaluationCsvParser.parse(ByteArrayInputStream(invalidUtf8))
        assertTrue(result is EvaluationCsvParseResult.Failure)
        assertTrue((result as EvaluationCsvParseResult.Failure).message.contains("UTF-8"))
    }

    @Test
    fun rejectsHeaderOnlyAndEmptyFiles() {
        assertTrue(EvaluationCsvParser.parse("") is EvaluationCsvParseResult.Failure)
        assertTrue(EvaluationCsvParser.parse("text,labels\n\n") is EvaluationCsvParseResult.Failure)
    }

    @Test
    fun rejectsMalformedQuotesAndMalformedLabelEncodings() {
        val unclosedQuote = "text,labels\n\"unterminated text,1"
        val unclosedResult = EvaluationCsvParser.parse(unclosedQuote)
        assertTrue(unclosedResult is EvaluationCsvParseResult.Failure)
        assertTrue((unclosedResult as EvaluationCsvParseResult.Failure).message.contains("unclosed"))

        val badLabels = """
            text,labels
            "Row with empty segment.",political;;economy
            "Row with invalid number.",2
            "Row mixing binary and multi-label.",1;economy
            "",political
        """.trimIndent()

        val badResult = EvaluationCsvParser.parse(badLabels)
        assertTrue(badResult is EvaluationCsvParseResult.Failure)
        val failure = badResult as EvaluationCsvParseResult.Failure
        assertEquals(4, failure.details.size)
    }

    @Test
    fun parsesMultiClassSingleLabelStringsAndCanonicalizesCase() {
        val csv = """
            text,labels
            "Parliament passes new tax law.",political
            "Flash sale: 40% off shoes today!",commercial
            "Weekend hike with my dog.",personal
            "Senate debates climate bill.","Political"
            "Local boutique grand opening.", COMMERCIAL 
        """.trimIndent()

        val result = EvaluationCsvParser.parse(csv)
        assertTrue(result is EvaluationCsvParseResult.Success)
        val dataset = (result as EvaluationCsvParseResult.Success).dataset

        assertEquals(listOf("political", "commercial", "personal"), dataset.candidateLabels)
        assertEquals(5, dataset.units.size)
        assertEquals(listOf("political"), dataset.units[0].groundTruthLabels)
        assertEquals(listOf("commercial"), dataset.units[1].groundTruthLabels)
        assertEquals(listOf("personal"), dataset.units[2].groundTruthLabels)
        assertEquals(listOf("political"), dataset.units[3].groundTruthLabels)
        assertEquals(listOf("commercial"), dataset.units[4].groundTruthLabels)
    }

    @Test
    fun parsesMultiClassCsvWithEmptyNegativeRowsCleanly() {
        val csv = """
            text,labels
            "City council approves transit funding.",political
            "Buy two get one free!",commercial
            "Random uncategorized meme.",
            "Dinner with family.",personal
        """.trimIndent()

        val result = EvaluationCsvParser.parse(csv)
        assertTrue(result is EvaluationCsvParseResult.Success)
        val dataset = (result as EvaluationCsvParseResult.Success).dataset

        assertEquals(listOf("political", "commercial", "personal"), dataset.candidateLabels)
        assertEquals(4, dataset.units.size)
        assertEquals(emptyList<String>(), dataset.units[2].groundTruthLabels)
    }
}
