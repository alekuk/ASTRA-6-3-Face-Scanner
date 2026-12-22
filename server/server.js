import { createApp } from "./app.js";

const PORT = Number(process.env.PORT || 3000);
const { GEMINI_API_KEY, GEMINI_MODEL, ASTRA_APP_TOKEN } = process.env;

if (!ASTRA_APP_TOKEN) console.warn("ASTRA_APP_TOKEN не задан: /chat открыт для всех, кто знает адрес.");

createApp({ apiKey: GEMINI_API_KEY, appToken: ASTRA_APP_TOKEN, model: GEMINI_MODEL || undefined })
  .listen(PORT, () => console.log(`ASTRA AI API listening on port ${PORT}`));
