import { test } from "node:test";
import assert from "node:assert/strict";
import { createApp } from "../app.js";

async function call(options, body, headers = {}) {
  const server = createApp(options).listen(0);
  try {
    const res = await fetch(`http://127.0.0.1:${server.address().port}/chat`, {
      method: "POST", headers: { "Content-Type": "application/json", ...headers }, body: JSON.stringify(body)
    });
    return { status: res.status, body: await res.json() };
  } finally {
    server.close();
  }
}

const reply = (parts) => ({ ok: true, json: async () => ({ candidates: [{ content: { role: "model", parts } }] }) });

test("агент вызывает инструмент и возвращает ответ", async () => {
  const requests = [];
  const fetchImpl = async (_url, init) => {
    requests.push(JSON.parse(init.body));
    return requests.length === 1
      ? reply([{ functionCall: { id: "c1", name: "get_face_signals", args: {} }, thoughtSignature: "sig" }])
      : reply([{ text: "Вы улыбаетесь." }]);
  };
  const res = await call({ apiKey: "k", fetchImpl }, { message: "Я улыбаюсь?", faceSignals: { smile: 91.4, extra: "x" } });

  assert.equal(res.status, 200);
  assert.equal(res.body.answer, "Вы улыбаетесь.");
  assert.deepEqual(res.body.toolsUsed, ["get_face_signals"]);
  const [, modelTurn, toolTurn] = requests[1].contents;
  assert.equal(modelTurn.parts[0].thoughtSignature, "sig");
  assert.deepEqual(toolTurn.parts[0].functionResponse, { id: "c1", name: "get_face_signals", response: { available: true, smile: 91 } });
});

test("бесконечный цикл инструментов обрывается", async () => {
  let n = 0;
  const fetchImpl = async () => { n++; return reply([{ functionCall: { name: "get_current_time" } }]); };
  const res = await call({ apiKey: "k", fetchImpl }, { message: "время" });
  assert.equal(res.status, 502);
  assert.equal(n, 5);
});

test("проверка токена, ключа, ввода и лимита", async () => {
  assert.equal((await call({ apiKey: "k", appToken: "t" }, { message: "a" })).status, 401);
  assert.equal((await call({ appToken: "t" }, { message: "a" }, { Authorization: "Bearer t" })).status, 503);
  assert.equal((await call({ apiKey: "k" }, { message: "" })).status, 400);
  assert.equal((await call({ apiKey: "k", rateLimit: 0 }, { message: "a" })).status, 429);
});
