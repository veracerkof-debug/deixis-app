package app.deixis.desktop

import app.deixis.core.DeixisJson
import app.deixis.core.quiz.QuizFile
import app.deixis.core.quiz.QuizTypes
import app.deixis.core.quiz.QuizValidator
import app.deixis.phone.LessonStore
import app.deixis.phone.blankLesson
import app.deixis.phone.newQuestion
import app.deixis.phone.sampleLesson
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Свои уроки: файлы в папке пульта читаются теми же проверкой и плеером, что и любой файл урока. */
class LessonStoreTest {
    private fun store() = LessonStore(File(createTempDirectory("lessons").toFile(), "lessons"))

    @Test
    fun theSampleLessonPassesTheSameValidatorAsAnyFile() {
        val json = DeixisJson.encodeToString(QuizFile.serializer(), sampleLesson())
        val r = QuizValidator.validate(json)
        assertTrue(r.ok, r.errors.joinToString { "${it.code} ${it.path}" })
    }

    @Test
    fun createReadDuplicateAndDelete() {
        val s = store()
        val id = s.create(sampleLesson())
        assertEquals(1, s.list.value.size)
        assertEquals(3, s.read(id)?.questions?.size)
        val copy = s.duplicate(id, " (copy)")
        assertNotNull(copy)
        assertEquals(2, s.list.value.size)
        s.delete(id)
        assertEquals(1, s.list.value.size)
        assertNull(s.read(id))
    }

    @Test
    fun importRejectsABrokenFileAndKeepsAGoodOne() {
        val s = store()
        val (badId, bad) = s.import("{ not json")
        assertNull(badId); assertTrue(bad.errors.isNotEmpty())
        val example = File("../docs/quiz/example.deixis-quiz.json").readText()
        val (id, ok) = s.import(example)
        assertNotNull(id, ok.errors.joinToString { it.code })
        assertEquals(1, s.list.value.size)
    }

    @Test
    fun theAllTypesExampleIsValid() {
        val r = QuizValidator.validate(File("../docs/quiz/example-all-types.deixis-quiz.json").readText())
        assertTrue(r.ok, r.errors.joinToString { "${it.code} ${it.path}" })
        assertEquals(9, r.quiz!!.questions.map { it.type }.toSet().size)
    }

    @Test
    fun everyNewQuestionTypeBecomesValidOnceItsFieldsAreFilled() {
        val f = blankLesson("x")
        for (t in QuizTypes.supported) {
            val q = newQuestion(t, f).copy(text = if (t == QuizTypes.FILL) "Слово {{да}}" else "Вопрос")
            val filled = q.copy(
                options = q.options.mapIndexed { i, o -> o.copy(text = "в${i + 1}") },
                pairs = q.pairs.mapIndexed { i, p -> p.copy(left = "л$i", right = "п$i") },
                accepted = q.accepted.map { "ответ" },
            )
            val r = QuizValidator.validate(DeixisJson.encodeToString(QuizFile.serializer(), f.copy(questions = listOf(filled))))
            assertTrue(r.ok, "$t: " + r.errors.joinToString { "${it.code} ${it.path}" })
        }
    }

    @Test
    fun aNewBlankLessonAsksForTextButEveryTypeOfNewQuestionHasValidShape() {
        val f = blankLesson("x")
        for (t in listOf(QuizTypes.SINGLE, QuizTypes.MULTIPLE, QuizTypes.TRUE_FALSE)) {
            val q = newQuestion(t, f).copy(text = "Вопрос")
            val withText = f.copy(questions = listOf(q.copy(options = q.options.mapIndexed { i, o -> o.copy(text = "в${i + 1}") })))
            val r = QuizValidator.validate(DeixisJson.encodeToString(QuizFile.serializer(), withText))
            assertTrue(r.ok, "$t: " + r.errors.joinToString { "${it.code} ${it.path}" })
        }
    }
}
