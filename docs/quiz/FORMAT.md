# Формат файла викторины `*.deixis-quiz.json`

Версия формата: **1**. Модель — `core/.../quiz/Quiz.kt`, проверка — `QuizValidator`, проверка ответов — `grade()`
и `QuizRun` (`QuizGrading.kt`). Для нейросетей есть короткая инструкция — [FOR_AI.md](FOR_AI.md).

## Принципы

- Файл — **данные**, не код. Скриптов, HTML и ссылок на сеть в нём нет и быть не может: такой файл безопасно
  открыть и показать на телефонах зрителей.
- UTF-8, обычный JSON. Расширение — `.deixis-quiz.json`.
- **Совместимость.** Новые необязательные поля версию не меняют: старый Deixis их пропускает (проверка пишет
  предупреждение «неизвестное поле»). `version` растёт только при несовместимой смене; файл более новой версии
  отвергается понятной ошибкой, а не читается наполовину.
- Размеры: файл ≤ 32 МБ, картинка ≤ 2 МБ, вопросов ≤ 200, вариантов 2–8 (см. константы `QuizValidator`).

## Структура

| Поле | Тип | Заметки |
|---|---|---|
| `format` | строка | всегда `"deixis-quiz"` |
| `version` | число | 1 |
| `title` | строка | обязательно, до 200 знаков |
| `language` | строка | `ru` / `uz` / `en`, язык содержимого |
| `description` | строка | |
| `settings` | объект | `passPercent`, `shuffleQuestions`, `shuffleOptions`, `showExplanations`, `defaultTimeLimitSec` |
| `assets` | объект | id → `{ "mime": "image/png", "data": "<base64>" }`; png, jpeg, webp, gif (SVG нельзя) |
| `questions` | массив | обязательно, 1–200 |

Вопрос: `id`, `type`, `text`, `image` (id из `assets`), `points`, `timeLimitSec`, `explanation`, `options`, `answer`, `scoring`.
Вариант: `id`, `text`, `correct`, `image`.

## Типы вопросов

| Тип | Что нужно | Ответ ученика |
|---|---|---|
| `single` | 2–8 вариантов, один `correct` | один id варианта |
| `multiple` | 2–8 вариантов, один и больше `correct` | набор id |
| `truefalse` | `answer: true/false` | `"true"` или `"false"` |

Остальные типы (добавлены 2026-12-04, версия формата прежняя — поля необязательные):

| Тип | Что нужно | Ответ игрока |
|---|---|---|
| `order` | `options` 2–8 **в верном порядке** (игрокам показываются вперемешку), `scoring` `all`/`partial` | все id в его порядке |
| `match` | `pairs` 2–8: `{ "id", "left", "right" }` (правые части показываются вперемешку), `scoring` | пары `левыйId=правыйId` |
| `fill` | в `text` слова-пропуски в двойных фигурных скобках `{{Волга\|волга}}` (через `\|` — допустимые написания), `scoring` | `номер=слово` на каждый пропуск |
| `input` | `accepted` — от 1 до 10 принимаемых ответов | текст |
| `poll` | `options` 2–8 без верных; очков нет | один id; в зале — распределение |
| `wordcloud` | `maxWords` 1–5 (по умолчанию 3); очков нет | слова; в зале — самые частые |

Сверка текста (`input`, `fill`): без регистра, «ё» как «е», пробелы по краям и повторные схлопнуты. `order`, `match`, `fill` при
`scoring: "partial"` дают `points × верных / всего`. Опрос и облако слов в сумму очков не входят. Самостоятельное прохождение
с пульта доступно только для вопросов с вариантами (`single`, `multiple`, `truefalse`); остальные — в живой игре.
Пример на все типы — [example-all-types.deixis-quiz.json](example-all-types.deixis-quiz.json).

## Очки

`single` и `truefalse`: `points` за верный ответ, иначе 0. `multiple` при `scoring: "all"` (по умолчанию) —
`points` только за точный набор; при `"partial"` — `points × (верных выбрано − неверных выбрано) / верных всего`,
округляя вниз, не меньше 0. Чужие id в ответе игнорируются. Баллы за скорость — в живой игре (шаг 4 плана).

## Коды замечаний проверки

Ошибки (файл не открывается): `file_too_big`, `bad_json`, `bad_structure`, `wrong_format`, `newer_version`,
`bad_version`, `empty_title`, `title_too_long`, `bad_time`, `bad_percent`, `bad_id`, `bad_mime`, `bad_base64`,
`asset_too_big`, `assets_too_big`, `no_questions`, `too_many_questions`, `duplicate_id`, `empty_text`,
`text_too_long`, `bad_points`, `missing_asset`, `no_answer`, `bad_option_count`, `no_correct`, `many_correct`,
`bad_scoring`, `unsupported_type`, `unknown_type`, `bad_pair_count`, `no_blanks`, `too_many_blanks`, `empty_blank`, `bad_accepted`, `bad_max_words`.
Предупреждения (файл открывается): `unknown_key`, `ignored_options`, `one_correct`, `all_correct`.
У каждого замечания есть путь вида `questions[2].options[1].text`.
