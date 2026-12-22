import express from "express";
import { timingSafeEqual } from "node:crypto";
import { runAgent, sanitizeFaceSignals } from "./agent.js";

function sameToken(a, b) {
  const x = Buffer.from(a);
  const y = Buffer.from(b);
  return x.length === y.length && timingSafeEqual(x, y);
}

export function createApp({ apiKey, appToken, model = "gemini-3.8-flash", rateLimit = 20, fetchImpl } = {}) {
  const app = express();
  const hits = new Map();
  let windowStart = Date.now();

  app.get("/health", (_req, res) => res.json({ ok: true, service: "ASTRA AI API" }));

  app.post("/chat", (req, res, next) => {
    // Простой лимит запросов в минуту на IP (в памяти одного процесса).
    if (Date.now() - windowStart >= 60_000) { hits.clear(); windowStart = Date.now(); }
    const count = (hits.get(req.ip) || 0) + 1;
    hits.set(req.ip, count);
    if (count > rateLimit) return res.status(429).json({ error: "Слишком много запросов. Подождите минуту." });

    if (appToken && !sameToken(req.get("authorization") || "", `Bearer ${appToken}`)) {
      return res.status(401).json({ error: "Неверный токен доступа." });
    }
    next();
  }, express.json({ limit: "64kb" }), async (req, res) => {
    if (!apiKey) return res.status(503).json({ error: "На сервере не настроен GEMINI_API_KEY." });
    const message = typeof req.body?.message === "string" ? req.body.message.trim() : "";
    if (!message || message.length > 4000) return res.status(400).json({ error: "Сообщение должно содержать 1–4000 символов." });

    const history = Array.isArray(req.body.history) ? req.body.history.slice(-12) : [];
    const contents = [];
    for (const item of history) {
      if (!item || !["user", "model"].includes(item.role) || typeof item.text !== "string") continue;
      const text = item.text.trim().slice(0, 4000);
      if (text) contents.push({ role: item.role, parts: [{ text }] });
    }
    contents.push({ role: "user", parts: [{ text: message }] });

    try {
      const result = await runAgent({
        contents, apiKey, model, fetchImpl,
        faceSignals: sanitizeFaceSignals(req.body.faceSignals)
      });
      res.json({ ...result, model });
    } catch (error) {
      console.error("Agent error:", error.message);
      res.status(502).json({ error: "ИИ-сервис временно недоступен." });
    }
  });

  return app;
}
