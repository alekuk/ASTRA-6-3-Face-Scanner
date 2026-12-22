// Агент Gemini: модель сама решает, какие инструменты вызвать, сервер выполняет их
// и возвращает результат, пока модель не даст финальный текстовый ответ.

export const SYSTEM_PROMPT = [
  "Ты ASTRA AI 6.3 — доброжелательный, точный русскоязычный ИИ-агент. Отвечай ясно, кратко и безопасно.",
  "Если вопрос касается текущей даты или времени — вызови get_current_time.",
  "Если пользователь спрашивает о своём лице или результатах сканирования — вызови get_face_signals.",
  "Показатели лица — это грубые вероятности улыбки и открытости глаз, а не эмоции или диагноз.",
  "Не утверждай, что можешь выявлять ложь, мысли или скрытые чувства по лицу."
].join(" ");

export const TOOL_DECLARATIONS = [
  {
    name: "get_face_signals",
    description: "Последние показатели сканера лица на устройстве: количество лиц, вероятность улыбки и открытости глаз (0–100). Доступны, только если пользователь разрешил их передачу."
  },
  {
    name: "get_current_time",
    description: "Текущие дата и время в указанном часовом поясе.",
    parameters: {
      type: "OBJECT",
      properties: { timeZone: { type: "STRING", description: "IANA-пояс, например Europe/Moscow. По умолчанию UTC." } }
    }
  }
];

/** Оставляет только известные числовые поля из того, что прислал клиент. */
export function sanitizeFaceSignals(raw) {
  if (!raw || typeof raw !== "object") return null;
  const signals = {};
  for (const [key, max] of [["faces", 20], ["smile", 100], ["leftEyeOpen", 100], ["rightEyeOpen", 100]]) {
    const value = raw[key];
    if (Number.isFinite(value) && value >= 0 && value <= max) signals[key] = Math.round(value);
  }
  return Object.keys(signals).length ? signals : null;
}

function runTool(name, args, context) {
  if (name === "get_face_signals") {
    return context.faceSignals
      ? { available: true, ...context.faceSignals }
      : { available: false, reason: "Пользователь не передал показатели сканера." };
  }
  if (name === "get_current_time") {
    const timeZone = typeof args?.timeZone === "string" ? args.timeZone : "UTC";
    try {
      const now = new Intl.DateTimeFormat("ru-RU", { dateStyle: "full", timeStyle: "medium", timeZone }).format(context.now());
      return { timeZone, now };
    } catch {
      return { error: "Неизвестный часовой пояс." };
    }
  }
  return { error: `Неизвестный инструмент: ${name}` };
}

export async function runAgent({ contents, faceSignals = null, apiKey, model, fetchImpl = fetch, now = () => new Date(), maxSteps = 5 }) {
  const url = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`;
  const conversation = [...contents];
  const toolsUsed = [];
  const signal = AbortSignal.timeout(60_000);

  for (let step = 0; step < maxSteps; step++) {
    const response = await fetchImpl(url, {
      method: "POST",
      headers: { "Content-Type": "application/json", "x-goog-api-key": apiKey },
      signal,
      body: JSON.stringify({
        systemInstruction: { parts: [{ text: SYSTEM_PROMPT }] },
        contents: conversation,
        tools: [{ functionDeclarations: TOOL_DECLARATIONS }],
        // Лимит включает «размышления» модели, поэтому он с запасом.
        generationConfig: { maxOutputTokens: 4096 }
      })
    });
    const data = await response.json();
    if (!response.ok) throw new Error(`Gemini ${response.status}: ${data?.error?.message || "unknown error"}`);

    const content = data?.candidates?.[0]?.content;
    const parts = content?.parts ?? [];
    const calls = parts.filter((part) => part.functionCall);

    if (!calls.length) {
      const answer = parts.filter((part) => !part.thought).map((part) => part.text || "").join("").trim();
      if (!answer) throw new Error(`Gemini returned an empty answer (${data?.candidates?.[0]?.finishReason})`);
      return { answer, toolsUsed };
    }

    // Ход модели возвращаем без изменений: в нём thoughtSignature, без которой API отклонит запрос.
    conversation.push(content);
    conversation.push({
      role: "user",
      parts: calls.map(({ functionCall }) => {
        toolsUsed.push(functionCall.name);
        return {
          functionResponse: {
            ...(functionCall.id && { id: functionCall.id }),
            name: functionCall.name,
            response: runTool(functionCall.name, functionCall.args, { faceSignals, now })
          }
        };
      })
    });
  }
  throw new Error("Agent exceeded the tool step limit");
}
