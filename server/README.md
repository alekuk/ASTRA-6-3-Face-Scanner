# ASTRA AI 6.3 — сервер ИИ-агента Gemini

> Необязателен: с версии 1.2 приложение обращается к Gemini напрямую, с ключом пользователя.

Node.js-сервис между Android-приложением и Gemini. Ключ Gemini хранится только здесь — не в APK и не в Git.

## Запуск
Нужен Node.js 20+.

```sh
npm install
export GEMINI_API_KEY=...      # ключ из Google AI Studio
export ASTRA_APP_TOKEN=...     # длинная случайная строка; её же вводят в приложении
export GEMINI_MODEL=...        # необязательно, по умолчанию gemini-3.8-flash
npm start
```

Тесты (без ключа и сети): `npm test`.

## Инструменты агента
| Инструмент | Что делает |
|---|---|
| `get_current_time` | Дата и время в нужном часовом поясе |
| `get_face_signals` | Показатели сканера, если пользователь разрешил их передать |

Новый инструмент: добавить описание в `TOOL_DECLARATIONS` и обработку в `runTool` (`agent.js`).

## API
`GET /health` — проверка.

`POST /chat` (заголовок `Authorization: Bearer <ASTRA_APP_TOKEN>`):
```json
{"message":"Я улыбаюсь?","history":[],"faceSignals":{"faces":1,"smile":80,"leftEyeOpen":95,"rightEyeOpen":97}}
```
Ответ: `{"answer":"...","toolsUsed":["get_face_signals"],"model":"..."}`.

## Публикация
Приложение принимает только HTTPS. Лимит — 20 запросов в минуту на IP, в памяти одного процесса; за обратным прокси все клиенты могут иметь общий IP. Общий токен — это защита для личного использования, а не полноценная авторизация пользователей.
