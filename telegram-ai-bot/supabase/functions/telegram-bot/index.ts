// Telegram AI Agent Bot — Supabase Edge Function (Deno / TypeScript)
// Powered by Google Gemini Interactions API + Supabase Postgres + Telegram Bot API (Colored Emoji Buttons)

const TELEGRAM_TOKEN = Deno.env.get("TELEGRAM_BOT_TOKEN") ?? "";
const GEMINI_KEY = Deno.env.get("GEMINI_API_KEY") ?? "";
const WEBHOOK_SECRET = Deno.env.get("TELEGRAM_WEBHOOK_SECRET") ?? "";
const SUPABASE_URL = Deno.env.get("SUPABASE_URL") ?? "";
const SUPABASE_SERVICE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";

const TG_API = `https://api.telegram.org/bot${TELEGRAM_TOKEN}`;
const TG_FILE = `https://api.telegram.org/file/bot${TELEGRAM_TOKEN}`;
const GEMINI_BASE = "https://generativelanguage.googleapis.com";

type UserMode = "fast" | "smart" | "agent" | "coder";
type UserPersona = "friendly" | "formal" | "concise" | "teacher";

interface BotUser {
  telegram_id: number;
  username: string | null;
  first_name: string | null;
  last_name: string | null;
  display_name: string | null;
  bio: string | null;
  mode: UserMode;
  persona: UserPersona;
  voice_reply: boolean;
  tts_voice: string;
  awaiting_input: string | null;
  last_interaction_id: string | null;
  last_bot_text: string | null;
  messages_count: number;
  voice_count: number;
  images_count: number;
  files_count: number;
  created_at?: string;
}

const MODE_LABELS: Record<UserMode, string> = {
  fast: "⚡ سریع",
  smart: "🧠 باهوش",
  agent: "🤖 ایجنتیک (جستجو + ابزار)",
  coder: "💻 کدنویس حرفه‌ای",
};

const PERSONA_LABELS: Record<UserPersona, string> = {
  friendly: "😊 صمیمی",
  formal: "🎩 رسمی",
  concise: "🎯 کوتاه و دقیق",
  teacher: "👨‍🏫 معلم و توضیح‌دهنده",
};

const PERSONA_PROMPTS: Record<UserPersona, string> = {
  friendly: "لحن تو صمیمی، گرم، انرژی‌بخش و روان به زبان فارسی باشد.",
  formal: "لحن تو کاملاً رسمی، حرفه‌ای و دقیق به زبان فارسی باشد.",
  concise: "پاسخ‌ها کوتاه، خلاصه، ساختاریافته و بدون حاشیه‌گویی باشند.",
  teacher: "مانند یک استاد حرفه‌ای موضوعات را گام‌به‌گام و با مثال روشن توضیح بده.",
};

const TTS_VOICES = ["Kore", "Puck", "Aoede", "Charon", "Fenrir", "Leda"];

// ────────────────────────── Helpers ──────────────────────────

function bytesToBase64(bytes: Uint8Array): string {
  let binary = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

function base64ToBytes(b64: string): Uint8Array {
  const binary = atob(b64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function escapeHtml(s: string): string {
  return s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
}

function markdownToTelegramHtml(text: string): string {
  // Preserve code blocks first
  const codeBlocks: string[] = [];
  let out = text.replace(/```(\w*)\n?([\s\S]*?)```/g, (_m, lang, code) => {
    const idx = codeBlocks.length;
    const safeCode = escapeHtml(code.trimEnd());
    codeBlocks.push(
      lang ? `<pre><code class="language-${escapeHtml(lang)}">${safeCode}</code></pre>` : `<pre>${safeCode}</pre>`
    );
    return `@@CODEBLOCK_${idx}@@`;
  });

  // Preserve inline code
  const inlineCodes: string[] = [];
  out = out.replace(/`([^`\n]+)`/g, (_m, code) => {
    const idx = inlineCodes.length;
    inlineCodes.push(`<code>${escapeHtml(code)}</code>`);
    return `@@INLINE_${idx}@@`;
  });

  out = escapeHtml(out);
  out = out.replace(/\*\*(.+?)\*\*/g, "<b>$1</b>");
  out = out.replace(/__(.+?)__/g, "<b>$1</b>");
  out = out.replace(/(?<!\*)\*([^\*\n]+)\*(?!\*)/g, "<i>$1</i>");
  out = out.replace(/^###\s+(.+)$/gm, "<b>🔹 $1</b>");
  out = out.replace(/^##\s+(.+)$/gm, "<b>💠 $1</b>");
  out = out.replace(/^#\s+(.+)$/gm, "<b>✨ $1</b>");

  // Restore inline code and code blocks
  out = out.replace(/@@INLINE_(\d+)@@/g, (_m, i) => inlineCodes[Number(i)]);
  out = out.replace(/@@CODEBLOCK_(\d+)@@/g, (_m, i) => codeBlocks[Number(i)]);
  return out;
}

function splitMessage(text: string, maxLen = 3800): string[] {
  if (text.length <= maxLen) return [text];
  const parts: string[] = [];
  let remaining = text;
  while (remaining.length > maxLen) {
    let idx = remaining.lastIndexOf("\n\n", maxLen);
    if (idx < maxLen * 0.4) idx = remaining.lastIndexOf("\n", maxLen);
    if (idx < maxLen * 0.4) idx = maxLen;
    parts.push(remaining.slice(0, idx));
    remaining = remaining.slice(idx).trimStart();
  }
  if (remaining) parts.push(remaining);
  return parts;
}

// ────────────────────────── Keyboards (Colored + Emoji) ──────────────────────────

function mainReplyKeyboard() {
  return {
    keyboard: [
      [
        { text: "🤖 حالت ایجنتیک", style: "primary" },
        { text: "🎨 ساخت عکس", style: "success" },
      ],
      [
        { text: "🎙️ گفتگو صوتی", style: "primary" },
        { text: "📎 تحلیل فایل", style: "primary" },
      ],
      [
        { text: "👤 پروفایل من", style: "primary" },
        { text: "⚙️ تنظیمات", style: "primary" },
      ],
      [
        { text: "🧹 شروع مجدد گفتگو", style: "danger" },
      ],
    ],
    resize_keyboard: true,
    is_persistent: true,
    input_field_placeholder: "پیام، ویس، عکس یا فایل بفرست... ✨",
  };
}

function replyActionsInline(voiceReplyOn: boolean) {
  return {
    inline_keyboard: [
      [
        { text: "🔊 شنیدن پاسخ", callback_data: "tts:last", style: "primary" },
        {
          text: voiceReplyOn ? "🎙️ صوت خودکار: روشن" : "🔇 صوت خودکار: خاموش",
          callback_data: "toggle:voice_reply",
          style: voiceReplyOn ? "success" : "danger",
        },
      ],
      [
        { text: "🎨 ساخت عکس", callback_data: "action:image", style: "success" },
        { text: "🧹 گفتگو جدید", callback_data: "action:reset", style: "danger" },
      ],
    ],
  };
}

function profileInline(user: BotUser) {
  return {
    inline_keyboard: [
      [
        { text: "✏️ تغییر نام", callback_data: "edit:name", style: "primary" },
        { text: "📝 ویرایش بیوگرافی", callback_data: "edit:bio", style: "primary" },
      ],
      [
        { text: "⚙️ تنظیمات هوش مصنوعی", callback_data: "menu:settings", style: "success" },
      ],
      [
        { text: "🧹 پاک کردن حافظه گفتگو", callback_data: "action:reset", style: "danger" },
      ],
    ],
  };
}

function settingsInline(user: BotUser) {
  const m = user.mode;
  return {
    inline_keyboard: [
      [
        { text: `${m === "agent" ? "✅ " : ""}🤖 ایجنتیک`, callback_data: "mode:agent", style: m === "agent" ? "success" : "primary" },
        { text: `${m === "smart" ? "✅ " : ""}🧠 باهوش`, callback_data: "mode:smart", style: m === "smart" ? "success" : "primary" },
      ],
      [
        { text: `${m === "fast" ? "✅ " : ""}⚡ سریع`, callback_data: "mode:fast", style: m === "fast" ? "success" : "primary" },
        { text: `${m === "coder" ? "✅ " : ""}💻 کدنویس`, callback_data: "mode:coder", style: m === "coder" ? "success" : "primary" },
      ],
      [
        {
          text: user.voice_reply ? "🔊 پاسخ صوتی: روشن" : "🔇 پاسخ صوتی: خاموش",
          callback_data: "toggle:voice_reply",
          style: user.voice_reply ? "success" : "danger",
        },
        { text: `🎤 صدا: ${user.tts_voice}`, callback_data: "cycle:voice", style: "primary" },
      ],
      [
        { text: `🎭 لحن: ${PERSONA_LABELS[user.persona]}`, callback_data: "cycle:persona", style: "primary" },
      ],
      [
        { text: "👤 پروفایل من", callback_data: "menu:profile", style: "primary" },
        { text: "🏠 منوی اصلی", callback_data: "menu:home", style: "success" },
      ],
    ],
  };
}

function imagePromptInline() {
  return {
    inline_keyboard: [
      [
        { text: "🚀 سبک واقعی", callback_data: "imgstyle:realistic", style: "primary" },
        { text: "🌸 سبک انیمه", callback_data: "imgstyle:anime", style: "primary" },
      ],
      [
        { text: "🎨 نقاشی دیجیتال", callback_data: "imgstyle:digital", style: "success" },
        { text: "❌ انصراف", callback_data: "action:cancel", style: "danger" },
      ],
    ],
  };
}

// ────────────────────────── Telegram API ──────────────────────────

async function tgCall(method: string, payload: Record<string, unknown>) {
  const res = await fetch(`${TG_API}/${method}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(payload),
  });
  const data = await res.json().catch(() => ({ ok: false }));
  if (!data.ok) {
    console.error(`TG ${method} error:`, JSON.stringify(data));
  }
  return data;
}

async function sendChatAction(chatId: number, action: string) {
  await tgCall("sendChatAction", { chat_id: chatId, action });
}

async function sendSmartMessage(
  chatId: number,
  text: string,
  replyMarkup?: Record<string, unknown>,
  replyToId?: number
) {
  const chunks = splitMessage(text);
  for (let i = 0; i < chunks.length; i++) {
    const isLast = i === chunks.length - 1;
    const html = markdownToTelegramHtml(chunks[i]);
    const payload: Record<string, unknown> = {
      chat_id: chatId,
      text: html,
      parse_mode: "HTML",
      link_preview_options: { is_disabled: true },
    };
    if (i === 0 && replyToId) payload.reply_to_message_id = replyToId;
    if (isLast && replyMarkup) payload.reply_markup = replyMarkup;

    const r = await tgCall("sendMessage", payload);
    if (!r.ok) {
      // Fallback to plain text if HTML fails
      const fallback: Record<string, unknown> = {
        chat_id: chatId,
        text: chunks[i],
        link_preview_options: { is_disabled: true },
      };
      if (i === 0 && replyToId) fallback.reply_to_message_id = replyToId;
      if (isLast && replyMarkup) fallback.reply_markup = replyMarkup;
      await tgCall("sendMessage", fallback);
    }
  }
}

async function editSmartMessage(
  chatId: number,
  messageId: number,
  text: string,
  replyMarkup?: Record<string, unknown>
) {
  const payload: Record<string, unknown> = {
    chat_id: chatId,
    message_id: messageId,
    text: markdownToTelegramHtml(text),
    parse_mode: "HTML",
    link_preview_options: { is_disabled: true },
  };
  if (replyMarkup) payload.reply_markup = replyMarkup;
  const r = await tgCall("editMessageText", payload);
  if (!r.ok && !String(r.description ?? "").includes("message is not modified")) {
    await tgCall("editMessageText", {
      chat_id: chatId,
      message_id: messageId,
      text,
      reply_markup: replyMarkup,
    });
  }
}

async function sendPhotoBytes(chatId: number, bytes: Uint8Array, mime: string, caption: string) {
  const ext = mime.includes("png") ? "png" : "jpg";
  const form = new FormData();
  form.append("chat_id", String(chatId));
  form.append("photo", new Blob([bytes], { type: mime }), `image.${ext}`);
  form.append("caption", caption.slice(0, 1000));
  form.append("reply_markup", JSON.stringify({
    inline_keyboard: [
      [
        { text: "🎨 ساخت عکس جدید", callback_data: "action:image", style: "success" },
        { text: "🏠 منوی اصلی", callback_data: "menu:home", style: "primary" },
      ],
    ],
  }));
  const res = await fetch(`${TG_API}/sendPhoto`, { method: "POST", body: form });
  return res.json();
}

async function sendAudioBytes(chatId: number, bytes: Uint8Array, mime: string, caption?: string) {
  const ext = mime.includes("wav") ? "wav" : mime.includes("ogg") ? "ogg" : "mp3";
  const form = new FormData();
  form.append("chat_id", String(chatId));
  form.append("audio", new Blob([bytes], { type: mime }), `voice_reply.${ext}`);
  form.append("title", "پاسخ صوتی هوش مصنوعی");
  if (caption) form.append("caption", caption.slice(0, 200));
  const res = await fetch(`${TG_API}/sendAudio`, { method: "POST", body: form });
  return res.json();
}

async function downloadTelegramFile(fileId: string): Promise<{ bytes: Uint8Array; filePath: string }> {
  const info = await tgCall("getFile", { file_id: fileId });
  if (!info.ok || !info.result?.file_path) {
    throw new Error("دریافت اطلاعات فایل از تلگرام ناموفق بود.");
  }
  const filePath = info.result.file_path as string;
  const res = await fetch(`${TG_FILE}/${filePath}`);
  if (!res.ok) throw new Error("دانلود فایل از تلگرام ناموفق بود.");
  const buf = new Uint8Array(await res.arrayBuffer());
  return { bytes: buf, filePath };
}

// ────────────────────────── Supabase REST ──────────────────────────

function sbHeaders(extra?: Record<string, string>) {
  return {
    apikey: SUPABASE_SERVICE_KEY,
    Authorization: `Bearer ${SUPABASE_SERVICE_KEY}`,
    "Content-Type": "application/json",
    ...extra,
  };
}

async function getOrCreateUser(from: {
  id: number;
  username?: string;
  first_name?: string;
  last_name?: string;
}): Promise<BotUser> {
  const res = await fetch(
    `${SUPABASE_URL}/rest/v1/bot_users?telegram_id=eq.${from.id}&select=*`,
    { headers: sbHeaders() }
  );
  const rows = (await res.json()) as BotUser[];
  if (Array.isArray(rows) && rows.length > 0) {
    return rows[0];
  }

  const displayName = [from.first_name, from.last_name].filter(Boolean).join(" ").trim() || "کاربر عزیز";
  const newUser = {
    telegram_id: from.id,
    username: from.username ?? null,
    first_name: from.first_name ?? null,
    last_name: from.last_name ?? null,
    display_name: displayName,
    bio: "",
    mode: "agent" as UserMode,
    persona: "friendly" as UserPersona,
    voice_reply: false,
    tts_voice: "Kore",
    awaiting_input: null,
    last_interaction_id: null,
    last_bot_text: null,
    messages_count: 0,
    voice_count: 0,
    images_count: 0,
    files_count: 0,
  };

  const ins = await fetch(`${SUPABASE_URL}/rest/v1/bot_users`, {
    method: "POST",
    headers: sbHeaders({ Prefer: "return=representation" }),
    body: JSON.stringify(newUser),
  });
  const inserted = (await ins.json()) as BotUser[];
  return Array.isArray(inserted) && inserted[0] ? inserted[0] : (newUser as BotUser);
}

async function updateUser(telegramId: number, patch: Partial<BotUser>) {
  await fetch(`${SUPABASE_URL}/rest/v1/bot_users?telegram_id=eq.${telegramId}`, {
    method: "PATCH",
    headers: sbHeaders(),
    body: JSON.stringify({ ...patch, updated_at: new Date().toISOString() }),
  });
}

async function logMessage(telegramId: number, role: "user" | "model", kind: string, content: string) {
  await fetch(`${SUPABASE_URL}/rest/v1/bot_messages`, {
    method: "POST",
    headers: sbHeaders(),
    body: JSON.stringify({
      telegram_id: telegramId,
      role,
      kind,
      content: content.slice(0, 4000),
    }),
  }).catch(() => {});
}

// ────────────────────────── Gemini API ──────────────────────────

function extractTextFromInteraction(data: Record<string, unknown>): string {
  const steps = Array.isArray(data.steps) ? data.steps : [];
  const texts: string[] = [];
  for (let i = steps.length - 1; i >= 0; i--) {
    const step = steps[i] as Record<string, unknown>;
    if (step.type !== "model_output") continue;
    const content = Array.isArray(step.content) ? step.content : [];
    const stepTexts: string[] = [];
    for (const part of content) {
      const p = part as Record<string, unknown>;
      if (p.type === "text" && typeof p.text === "string" && p.text.trim()) {
        stepTexts.push(p.text);
      }
    }
    if (stepTexts.length > 0) {
      texts.unshift(...stepTexts);
      break;
    }
  }
  return texts.join("\n").trim();
}

function extractMediaFromInteraction(
  data: Record<string, unknown>,
  mediaType: "image" | "audio"
): { data: string; mime_type: string } | null {
  const steps = Array.isArray(data.steps) ? data.steps : [];
  for (let i = steps.length - 1; i >= 0; i--) {
    const step = steps[i] as Record<string, unknown>;
    if (step.type !== "model_output") continue;
    const content = Array.isArray(step.content) ? step.content : [];
    for (let j = content.length - 1; j >= 0; j--) {
      const p = content[j] as Record<string, unknown>;
      if (p.type === mediaType && typeof p.data === "string") {
        return {
          data: p.data,
          mime_type: typeof p.mime_type === "string" ? p.mime_type : mediaType === "image" ? "image/png" : "audio/wav",
        };
      }
    }
  }
  return null;
}

function buildSystemInstruction(user: BotUser): string {
  const name = user.display_name || user.first_name || "کاربر";
  const bioSection = user.bio?.trim()
    ? `\nاطلاعات شخصی کاربر (در پاسخ‌هایت در نظر بگیر): ${user.bio.trim()}`
    : "";

  const modeExtra =
    user.mode === "agent"
      ? "\nتو در حالت ایجنتیک هستی: با دقت برنامه‌ریزی کن، اگر نیاز به اطلاعات به‌روز بود از جستجوی گوگل استفاده کن، لینک‌ها را بررسی کن، و راه‌حل کامل و عملی بده."
      : user.mode === "coder"
      ? "\nتو یک مهندس نرم‌افزار ارشد هستی: کدهای تمیز، بهینه، آماده اجرا و بدون خطا بنویس و توضیح مختصر بده."
      : "";

  return `تو یک دستیار هوش مصنوعی پیشرفته، بسیار سریع و باهوش در تلگرام هستی که نام کاربر را می‌دانی (${name}).
${PERSONA_PROMPTS[user.persona]}${modeExtra}${bioSection}
پاسخ‌هایت را خوانا، با ساختار مناسب، و با ایموجی‌های به‌جا (نه زیاد) به زبان فارسی (مگر کاربر زبان دیگری بخواهد) بنویس.`;
}

async function callGeminiInteraction(
  user: BotUser,
  input: unknown,
  useTools = true
): Promise<{ text: string; interactionId: string | null; modelUsed: string }> {
  const systemInstruction = buildSystemInstruction(user);

  // Ordered candidate models per mode with instant fallback on 503/429
  const candidates: Array<{ model: string; tools: boolean; timeoutMs: number }> =
    user.mode === "fast"
      ? [
          { model: "gemini-3.5-flash-lite", tools: false, timeoutMs: 20000 },
          { model: "gemini-3.1-flash-lite", tools: false, timeoutMs: 20000 },
        ]
      : user.mode === "agent"
      ? [
          { model: "gemini-4-hydrogen", tools: useTools, timeoutMs: 25000 },
          { model: "gemini-3.5-flash-lite", tools: useTools, timeoutMs: 20000 },
          { model: "gemini-3.5-flash-lite", tools: false, timeoutMs: 18000 },
          { model: "gemini-3.1-flash-lite", tools: false, timeoutMs: 18000 },
        ]
      : [
          { model: "gemini-4-hydrogen", tools: false, timeoutMs: 25000 },
          { model: "gemini-3.5-flash-lite", tools: false, timeoutMs: 20000 },
          { model: "gemini-3.1-flash-lite", tools: false, timeoutMs: 18000 },
        ];

  let lastErr = "خطای ناشناخته";
  for (const c of candidates) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), c.timeoutMs);
    try {
      const body: Record<string, unknown> = {
        model: c.model,
        input,
        system_instruction: systemInstruction,
      };
      if (user.last_interaction_id) {
        body.previous_interaction_id = user.last_interaction_id;
      }
      if (c.tools) {
        body.tools = [{ type: "google_search" }, { type: "url_context" }];
      }

      const res = await fetch(`${GEMINI_BASE}/v1/interactions?key=${GEMINI_KEY}`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body),
        signal: controller.signal,
      });
      clearTimeout(timer);

      if (!res.ok) {
        const errText = await res.text().catch(() => "");
        lastErr = `${res.status}: ${errText.slice(0, 200)}`;
        console.warn(`Gemini ${c.model} (tools=${c.tools}) failed:`, lastErr);
        // If previous_interaction_id caused a 400/404, retry without it
        if ((res.status === 400 || res.status === 404) && body.previous_interaction_id) {
          delete body.previous_interaction_id;
          const retry = await fetch(`${GEMINI_BASE}/v1/interactions?key=${GEMINI_KEY}`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(body),
          });
          if (retry.ok) {
            const data = (await retry.json()) as Record<string, unknown>;
            const text = extractTextFromInteraction(data);
            if (text) return { text, interactionId: (data.id as string) ?? null, modelUsed: c.model };
          }
        }
        continue;
      }

      const data = (await res.json()) as Record<string, unknown>;
      const text = extractTextFromInteraction(data);
      if (text) {
        return { text, interactionId: (data.id as string) ?? null, modelUsed: c.model };
      }
    } catch (e) {
      clearTimeout(timer);
      lastErr = e instanceof Error ? e.message : String(e);
      console.warn(`Gemini ${c.model} exception:`, lastErr);
    }
  }

  throw new Error(`ارتباط با هوش مصنوعی برقرار نشد (${lastErr})`);
}

async function generateTTS(text: string, voice: string): Promise<{ bytes: Uint8Array; mime: string } | null> {
  // Trim very long replies for fast TTS
  const cleanText = text
    .replace(/```[\s\S]*?```/g, " کد ارسال شد. ")
    .replace(/[#*`_~]/g, "")
    .slice(0, 1200)
    .trim();
  if (!cleanText) return null;

  for (const model of ["gemini-3.8-flash-lite-tts", "gemini-3.8-flash-tts"]) {
    try {
      const res = await fetch(`${GEMINI_BASE}/v1beta/interactions?key=${GEMINI_KEY}`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          model,
          input: [
            {
              type: "user_input",
              content: [
                {
                  type: "text",
                  text: cleanText,
                  annotations: [{ type: "speech_metadata", style: "natural and friendly" }],
                },
              ],
            },
          ],
          response_format: { type: "audio" },
          generation_config: { speech_config: [{ voice }] },
        }),
      });
      if (!res.ok) continue;
      const data = (await res.json()) as Record<string, unknown>;
      const audio = extractMediaFromInteraction(data, "audio");
      if (audio?.data) {
        return { bytes: base64ToBytes(audio.data), mime: audio.mime_type || "audio/wav" };
      }
    } catch (e) {
      console.warn(`TTS ${model} failed:`, e);
    }
  }
  return null;
}

async function enhanceImagePromptToEnglish(prompt: string): Promise<string> {
  try {
    const res = await fetch(`${GEMINI_BASE}/v1/interactions?key=${GEMINI_KEY}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        model: "gemini-3.5-flash-lite",
        input: `Translate and enhance this image generation prompt into a single vivid English prompt (max 35 words). Return ONLY the prompt text with no quotes or explanation:\n${prompt}`,
      }),
    });
    if (res.ok) {
      const data = (await res.json()) as Record<string, unknown>;
      const t = extractTextFromInteraction(data);
      if (t) return t.replace(/^["']|["']$/g, "").trim();
    }
  } catch {
    // ignore
  }
  return prompt;
}

async function generateImage(prompt: string): Promise<{ bytes: Uint8Array; mime: string; engine: string }> {
  // 1) Try Gemini Nano Banana (works automatically when key is on Paid Tier)
  for (const model of ["gemini-3.1-flash-lite-image", "gemini-nano-banana-2.1"]) {
    try {
      const res = await fetch(`${GEMINI_BASE}/v1beta/interactions?key=${GEMINI_KEY}`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          model,
          input: prompt,
          response_modalities: ["image"],
        }),
      });
      if (res.ok) {
        const data = (await res.json()) as Record<string, unknown>;
        const img = extractMediaFromInteraction(data, "image");
        if (img?.data) {
          return {
            bytes: base64ToBytes(img.data),
            mime: img.mime_type || "image/png",
            engine: "Gemini Nano Banana",
          };
        }
      }
    } catch {
      // fall through
    }
  }

  // 2) Free fallback: refine prompt with Gemini -> Pollinations Flux
  const enPrompt = await enhanceImagePromptToEnglish(prompt);
  const seed = Math.floor(Math.random() * 1000000);
  const url = `https://image.pollinations.ai/prompt/${encodeURIComponent(enPrompt)}?width=1024&height=1024&nologo=true&seed=${seed}`;
  const res = await fetch(url);
  if (!res.ok) {
    throw new Error("ساخت عکس با خطا مواجه شد. لطفاً دوباره امتحان کنید.");
  }
  const bytes = new Uint8Array(await res.arrayBuffer());
  const mime = res.headers.get("content-type") || "image/jpeg";
  return { bytes, mime, engine: "Flux AI" };
}

// ────────────────────────── UI Renderers ──────────────────────────

function renderWelcome(user: BotUser): string {
  const name = user.display_name || user.first_name || "دوست عزیز";
  return (
    `سلام <b>${escapeHtml(name)}</b> عزیز! ✨\n` +
    `به دستیار هوش مصنوعی <b>Ai Agent Bot</b> خوش اومدی!\n\n` +
    `🚀 <b>قابلیت‌های فعال تو:</b>\n` +
    `🤖 <b>حالت ایجنتیک:</b> حافظه گفتگو + جستجوی زنده وب + تحلیل لینک\n` +
    `🎙️ <b>گفتگوی صوتی:</b> ویس بفرست، صوتی هم جواب بگیر!\n` +
    `🎨 <b>ساخت و تحلیل عکس:</b> هر تصویری بگو برات می‌سازم یا عکستو تحلیل می‌کنم\n` +
    `📎 <b>فایل و سند:</b> PDF، کد، CSV، متن و… بفرست\n` +
    `👤 <b>پروفایل شخصی:</b> نام، بیوگرافی، لحن و مدل اختصاصی تو\n\n` +
    `حالت فعلی: <b>${MODE_LABELS[user.mode]}</b>\n` +
    `کافیه بنویسی، ویس بدی یا از دکمه‌های رنگی پایین استفاده کنی! 👇`
  );
}

function renderProfile(user: BotUser): string {
  return (
    `👤 <b>پروفایل شخصی تو</b>\n` +
    `━━━━━━━━━━━━━━━━\n` +
    `🏷️ <b>نام نمایشی:</b> ${escapeHtml(user.display_name || "تنظیم نشده")}\n` +
    `📝 <b>بیوگرافی / زمینه شخصی:</b> ${user.bio?.trim() ? escapeHtml(user.bio.trim()) : "<i>هنوز ثبت نشده</i>"}\n` +
    `🤖 <b>حالت فعال:</b> ${MODE_LABELS[user.mode]}\n` +
    `🎭 <b>لحن گفتگو:</b> ${PERSONA_LABELS[user.persona]}\n` +
    `🔊 <b>پاسخ صوتی خودکار:</b> ${user.voice_reply ? "✅ روشن" : "🔇 خاموش"}\n` +
    `🎤 <b>صدای گوینده:</b> <code>${user.tts_voice}</code>\n\n` +
    `📊 <b>آمار استفاده:</b>\n` +
    `💬 پیام‌ها: <b>${user.messages_count}</b>  |  🎙️ ویس‌ها: <b>${user.voice_count}</b>\n` +
    `🎨 عکس‌ها: <b>${user.images_count}</b>  |  📎 فایل‌ها: <b>${user.files_count}</b>`
  );
}

function renderSettings(user: BotUser): string {
  return (
    `⚙️ <b>تنظیمات هوشمند ربات</b>\n` +
    `━━━━━━━━━━━━━━━━\n` +
    `حالت فعلی: <b>${MODE_LABELS[user.mode]}</b>\n` +
    `لحن: <b>${PERSONA_LABELS[user.persona]}</b>\n` +
    `صدای گوینده: <b>${user.tts_voice}</b>\n\n` +
    `از دکمه‌های رنگی زیر برای تغییر سریع استفاده کن: 👇`
  );
}

// ────────────────────────── Core Flows ──────────────────────────

async function handleImageGeneration(chatId: number, user: BotUser, prompt: string) {
  await sendChatAction(chatId, "upload_photo");
  const status = await tgCall("sendMessage", {
    chat_id: chatId,
    text: `🎨 در حال ساخت تصویر برای:\n<i>«${escapeHtml(prompt)}»</i>\nلطفاً چند لحظه صبر کن... ⏳`,
    parse_mode: "HTML",
  });

  try {
    const img = await generateImage(prompt);
    await sendPhotoBytes(
      chatId,
      img.bytes,
      img.mime,
      `🎨 تصویر آماده شد!\n✨ موتور: ${img.engine}\n📝 پرامپت: ${prompt}`
    );
    await updateUser(user.telegram_id, {
      awaiting_input: null,
      images_count: user.images_count + 1,
    });
    await logMessage(user.telegram_id, "user", "image", prompt);
    if (status.ok && status.result?.message_id) {
      await tgCall("deleteMessage", { chat_id: chatId, message_id: status.result.message_id });
    }
  } catch (e) {
    const msg = e instanceof Error ? e.message : "خطا در ساخت عکس";
    if (status.ok && status.result?.message_id) {
      await editSmartMessage(chatId, status.result.message_id, `❌ ${msg}`);
    } else {
      await sendSmartMessage(chatId, `❌ ${msg}`);
    }
    await updateUser(user.telegram_id, { awaiting_input: null });
  }
}

async function handleAIChat(
  chatId: number,
  user: BotUser,
  input: unknown,
  kind: "text" | "voice" | "image" | "file",
  logText: string,
  replyToId?: number
) {
  await sendChatAction(chatId, "typing");
  try {
    const { text, interactionId } = await callGeminiInteraction(user, input, user.mode === "agent");
    const patch: Partial<BotUser> = {
      last_interaction_id: interactionId,
      last_bot_text: text.slice(0, 3500),
      awaiting_input: null,
      messages_count: user.messages_count + 1,
    };
    if (kind === "voice") patch.voice_count = user.voice_count + 1;
    if (kind === "file") patch.files_count = user.files_count + 1;
    await updateUser(user.telegram_id, patch);

    await logMessage(user.telegram_id, "user", kind, logText);
    await logMessage(user.telegram_id, "model", kind, text);

    await sendSmartMessage(chatId, text, replyActionsInline(user.voice_reply), replyToId);

    // Send voice reply if enabled or if user sent a voice note and voice_reply is on
    if (user.voice_reply) {
      await sendChatAction(chatId, "record_voice");
      const tts = await generateTTS(text, user.tts_voice);
      if (tts) {
        await sendAudioBytes(chatId, tts.bytes, tts.mime);
      }
    }
  } catch (e) {
    const msg = e instanceof Error ? e.message : "خطایی رخ داد.";
    await sendSmartMessage(chatId, `❌ متأسفانه خطایی پیش اومد:\n${msg}`, mainReplyKeyboard(), replyToId);
  }
}

// ────────────────────────── Update Handlers ──────────────────────────

async function handleCallback(cb: Record<string, unknown>) {
  const cbId = String(cb.id);
  const data = String(cb.data ?? "");
  const from = cb.from as { id: number; username?: string; first_name?: string; last_name?: string };
  const message = cb.message as { chat: { id: number }; message_id: number } | undefined;
  if (!message) {
    await tgCall("answerCallbackQuery", { callback_query_id: cbId });
    return;
  }

  const chatId = message.chat.id;
  const messageId = message.message_id;
  const user = await getOrCreateUser(from);

  if (data === "action:reset") {
    await updateUser(user.telegram_id, { last_interaction_id: null, awaiting_input: null });
    await tgCall("answerCallbackQuery", { callback_query_id: cbId, text: "حافظه گفتگو پاک شد! 🧹" });
    await sendSmartMessage(chatId, "🧹 <b>حافظه گفتگو پاک شد!</b>\nموضوع جدیدت رو بگو تا شروع کنیم. ✨", mainReplyKeyboard());
    return;
  }

  if (data === "action:cancel") {
    await updateUser(user.telegram_id, { awaiting_input: null });
    await tgCall("answerCallbackQuery", { callback_query_id: cbId, text: "لغو شد." });
    await editSmartMessage(chatId, messageId, "❌ عملیات لغو شد.", undefined);
    return;
  }

  if (data === "action:image") {
    await updateUser(user.telegram_id, { awaiting_input: "image_prompt" });
    await tgCall("answerCallbackQuery", { callback_query_id: cbId, text: "پرامپت عکس را بفرست 🎨" });
    await sendSmartMessage(
      chatId,
      "🎨 <b>ساخت عکس با هوش مصنوعی</b>\n\nتوصیف تصویری که می‌خوای بسازم رو بنویس (فارسی یا انگلیسی).\nمثال: <i>یک گربه فضانورد روی ماه با سبک سایبرپانک</i>",
      imagePromptInline()
    );
    return;
  }

  if (data.startsWith("imgstyle:")) {
    const style = data.split(":")[1];
    const sample =
      style === "realistic"
        ? "A cinematic photorealistic futuristic city in Tehran at sunset, ultra detailed, 8k"
        : style === "anime"
        ? "Beautiful anime illustration of a cozy rooftop cafe at night under glowing stars, studio ghibli vibe"
        : "Vibrant digital painting of a glowing crystal phoenix rising from neon flames, masterpiece";
    await tgCall("answerCallbackQuery", { callback_query_id: cbId, text: "در حال ساخت نمونه... 🎨" });
    await handleImageGeneration(chatId, user, sample);
    return;
  }

  if (data === "tts:last") {
    if (!user.last_bot_text) {
      await tgCall("answerCallbackQuery", { callback_query_id: cbId, text: "پاسخ قبلی پیدا نشد!", show_alert: true });
      return;
    }
    await tgCall("answerCallbackQuery", { callback_query_id: cbId, text: "در حال تولید ویس... 🔊" });
    await sendChatAction(chatId, "record_voice");
    const tts = await generateTTS(user.last_bot_text, user.tts_voice);
    if (tts) {
      await sendAudioBytes(chatId, tts.bytes, tts.mime, "🔊 نسخه صوتی پاسخ");
    } else {
      await sendSmartMessage(chatId, "⚠️ تولید ویس الان با خطا مواجه شد، لطفاً دوباره تلاش کن.");
    }
    return;
  }

  if (data === "toggle:voice_reply") {
    const next = !user.voice_reply;
    await updateUser(user.telegram_id, { voice_reply: next });
    user.voice_reply = next;
    await tgCall("answerCallbackQuery", {
      callback_query_id: cbId,
      text: next ? "🔊 پاسخ صوتی خودکار روشن شد!" : "🔇 پاسخ صوتی خاموش شد.",
    });
    await editSmartMessage(chatId, messageId, renderSettings(user), settingsInline(user));
    return;
  }

  if (data.startsWith("mode:")) {
    const mode = data.split(":")[1] as UserMode;
    if (mode in MODE_LABELS) {
      await updateUser(user.telegram_id, { mode });
      user.mode = mode;
      await tgCall("answerCallbackQuery", { callback_query_id: cbId, text: `حالت تغییر کرد: ${MODE_LABELS[mode]}` });
      await editSmartMessage(chatId, messageId, renderSettings(user), settingsInline(user));
    }
    return;
  }

  if (data === "cycle:voice") {
    const idx = TTS_VOICES.indexOf(user.tts_voice);
    const nextVoice = TTS_VOICES[(idx + 1) % TTS_VOICES.length];
    await updateUser(user.telegram_id, { tts_voice: nextVoice });
    user.tts_voice = nextVoice;
    await tgCall("answerCallbackQuery", { callback_query_id: cbId, text: `صدای جدید: ${nextVoice} 🎤` });
    await editSmartMessage(chatId, messageId, renderSettings(user), settingsInline(user));
    return;
  }

  if (data === "cycle:persona") {
    const order: UserPersona[] = ["friendly", "formal", "concise", "teacher"];
    const nextPersona = order[(order.indexOf(user.persona) + 1) % order.length];
    await updateUser(user.telegram_id, { persona: nextPersona });
    user.persona = nextPersona;
    await tgCall("answerCallbackQuery", { callback_query_id: cbId, text: `لحن جدید: ${PERSONA_LABELS[nextPersona]}` });
    await editSmartMessage(chatId, messageId, renderSettings(user), settingsInline(user));
    return;
  }

  if (data === "edit:name") {
    await updateUser(user.telegram_id, { awaiting_input: "edit_name" });
    await tgCall("answerCallbackQuery", { callback_query_id: cbId });
    await sendSmartMessage(chatId, "✏️ نام نمایشی جدیدت رو بنویس و ارسال کن:", {
      inline_keyboard: [[{ text: "❌ انصراف", callback_data: "action:cancel", style: "danger" }]],
    });
    return;
  }

  if (data === "edit:bio") {
    await updateUser(user.telegram_id, { awaiting_input: "edit_bio" });
    await tgCall("answerCallbackQuery", { callback_query_id: cbId });
    await sendSmartMessage(
      chatId,
      "📝 یک بیوگرافی کوتاه از خودت بنویس (شغل، علاقه‌مندی‌ها، هدف).\nهوش مصنوعی از این اطلاعات برای شخصی‌سازی پاسخ‌ها استفاده می‌کنه! ✨",
      {
        inline_keyboard: [[{ text: "❌ انصراف", callback_data: "action:cancel", style: "danger" }]],
      }
    );
    return;
  }

  if (data === "menu:settings") {
    await tgCall("answerCallbackQuery", { callback_query_id: cbId });
    await editSmartMessage(chatId, messageId, renderSettings(user), settingsInline(user));
    return;
  }

  if (data === "menu:profile") {
    await tgCall("answerCallbackQuery", { callback_query_id: cbId });
    await editSmartMessage(chatId, messageId, renderProfile(user), profileInline(user));
    return;
  }

  if (data === "menu:home") {
    await tgCall("answerCallbackQuery", { callback_query_id: cbId });
    await sendSmartMessage(chatId, renderWelcome(user), mainReplyKeyboard());
    return;
  }

  await tgCall("answerCallbackQuery", { callback_query_id: cbId });
}

async function handleMessage(msg: Record<string, unknown>) {
  const chat = msg.chat as { id: number };
  const from = msg.from as { id: number; username?: string; first_name?: string; last_name?: string } | undefined;
  if (!chat || !from) return;

  const chatId = chat.id;
  const messageId = msg.message_id as number;
  const user = await getOrCreateUser(from);
  const text = typeof msg.text === "string" ? msg.text.trim() : "";
  const caption = typeof msg.caption === "string" ? msg.caption.trim() : "";

  // 1) Commands & Persistent Menu Buttons
  if (text === "/start" || text === "/help") {
    await updateUser(user.telegram_id, { awaiting_input: null });
    await sendSmartMessage(chatId, renderWelcome(user), mainReplyKeyboard());
    return;
  }

  if (text === "/profile" || text === "👤 پروفایل من") {
    await updateUser(user.telegram_id, { awaiting_input: null });
    await sendSmartMessage(chatId, renderProfile(user), profileInline(user));
    return;
  }

  if (text === "/settings" || text === "⚙️ تنظیمات") {
    await updateUser(user.telegram_id, { awaiting_input: null });
    await sendSmartMessage(chatId, renderSettings(user), settingsInline(user));
    return;
  }

  if (text === "/reset" || text === "🧹 شروع مجدد گفتگو") {
    await updateUser(user.telegram_id, { last_interaction_id: null, awaiting_input: null });
    await sendSmartMessage(chatId, "🧹 <b>حافظه گفتگو پاک شد!</b>\nسوال یا دستور جدیدت رو بفرست. ✨", mainReplyKeyboard());
    return;
  }

  if (text === "🤖 حالت ایجنتیک" || text === "/agent") {
    await updateUser(user.telegram_id, { mode: "agent", awaiting_input: null });
    user.mode = "agent";
    await sendSmartMessage(
      chatId,
      "🤖 <b>حالت ایجنتیک فعال شد!</b>\nالان ربات می‌تونه توی وب جستجو کنه، لینک‌ها رو بخونه و قدم‌به‌قدم مسائلت رو حل کنه. ✨",
      settingsInline(user)
    );
    return;
  }

  if (text === "🎙️ گفتگو صوتی" || text === "/voice") {
    const next = !user.voice_reply;
    await updateUser(user.telegram_id, { voice_reply: next, awaiting_input: null });
    user.voice_reply = next;
    await sendSmartMessage(
      chatId,
      next
        ? "🎙️ <b>گفتگوی صوتی روشن شد!</b>\nهر ویسی بفرستی یا پیام بدی، جواب رو هم متنی و هم صوتی دریافت می‌کنی! 🔊"
        : "🔇 <b>پاسخ صوتی خودکار خاموش شد.</b>\nهنوز می‌تونی ویس بفرستی تا بفهمم و متنی جواب بدم (یا دکمه «🔊 شنیدن پاسخ» رو بزنی).",
      settingsInline(user)
    );
    return;
  }

  if (text === "📎 تحلیل فایل") {
    await sendSmartMessage(
      chatId,
      "📎 <b>تحلیل فایل و اسناد</b>\n\nهر فایلی (<b>PDF، TXT، CSV، JSON، کدهای برنامه‌نویسی، عکس، ویس</b>) رو همینجا بفرست!\nمی‌تونی زیر فایل (Caption) سوالت رو هم بنویسی. ✨",
      mainReplyKeyboard()
    );
    return;
  }

  if (text === "🎨 ساخت عکس" || text === "/img") {
    await updateUser(user.telegram_id, { awaiting_input: "image_prompt" });
    await sendSmartMessage(
      chatId,
      "🎨 <b>ساخت عکس با هوش مصنوعی</b>\n\nتوصیف تصویری که می‌خوای بسازم رو بنویس (فارسی یا انگلیسی):",
      imagePromptInline()
    );
    return;
  }

  if (text.startsWith("/img ")) {
    const prompt = text.slice(5).trim();
    if (prompt) {
      await handleImageGeneration(chatId, user, prompt);
      return;
    }
  }

  // 2) Handle awaiting inputs
  if (text && user.awaiting_input === "edit_name") {
    const newName = text.slice(0, 60);
    await updateUser(user.telegram_id, { display_name: newName, awaiting_input: null });
    user.display_name = newName;
    await sendSmartMessage(chatId, `✅ نام نمایشی تو به <b>${escapeHtml(newName)}</b> تغییر کرد!`, profileInline(user));
    return;
  }

  if (text && user.awaiting_input === "edit_bio") {
    const newBio = text.slice(0, 500);
    await updateUser(user.telegram_id, { bio: newBio, awaiting_input: null });
    user.bio = newBio;
    await sendSmartMessage(chatId, "✅ بیوگرافی شخصی تو ذخیره شد! از این به بعد پاسخ‌ها بر اساس اون شخصی‌سازی می‌شن. ✨", profileInline(user));
    return;
  }

  if (text && user.awaiting_input === "image_prompt") {
    await handleImageGeneration(chatId, user, text);
    return;
  }

  // 3) Voice / Audio Messages
  const voice = (msg.voice ?? msg.audio) as { file_id: string; mime_type?: string } | undefined;
  if (voice?.file_id) {
    await sendChatAction(chatId, "typing");
    try {
      const { bytes, filePath } = await downloadTelegramFile(voice.file_id);
      const mime =
        voice.mime_type ||
        (filePath.endsWith(".oga") || filePath.endsWith(".ogg")
          ? "audio/ogg"
          : filePath.endsWith(".mp3")
          ? "audio/mp3"
          : "audio/ogg");
      const b64 = bytesToBase64(bytes);
      const input = [
        { type: "audio", mime_type: mime, data: b64 },
        {
          type: "text",
          text: caption || "این پیام صوتی کاربر را با دقت بشنو، منظور او را کامل بفهم و یک پاسخ هوشمند، مفید و مستقیم به زبان فارسی بده.",
        },
      ];
      await handleAIChat(chatId, user, input, "voice", caption || "[پیام صوتی]", messageId);
    } catch (e) {
      await sendSmartMessage(chatId, `❌ خطا در پردازش ویس: ${e instanceof Error ? e.message : e}`);
    }
    return;
  }

  // 4) Photo Messages
  const photos = msg.photo as Array<{ file_id: string }> | undefined;
  if (Array.isArray(photos) && photos.length > 0) {
    await sendChatAction(chatId, "typing");
    try {
      const best = photos[photos.length - 1];
      const { bytes } = await downloadTelegramFile(best.file_id);
      const b64 = bytesToBase64(bytes);
      const input = [
        { type: "image", mime_type: "image/jpeg", data: b64 },
        {
          type: "text",
          text: caption || "این تصویر را با دقت تحلیل کن و تمام نکات مهم، متن‌ها یا پاسخ سوال داخل آن را به زبان فارسی توضیح بده.",
        },
      ];
      await handleAIChat(chatId, user, input, "image", caption || "[تصویر ارسالی]", messageId);
    } catch (e) {
      await sendSmartMessage(chatId, `❌ خطا در تحلیل عکس: ${e instanceof Error ? e.message : e}`);
    }
    return;
  }

  // 5) Document / File Messages
  const doc = msg.document as { file_id: string; file_name?: string; mime_type?: string; file_size?: number } | undefined;
  if (doc?.file_id) {
    if ((doc.file_size ?? 0) > 15 * 1024 * 1024) {
      await sendSmartMessage(chatId, "⚠️ حجم فایل نباید بیشتر از ۱۵ مگابایت باشد.");
      return;
    }
    await sendChatAction(chatId, "typing");
    try {
      const { bytes } = await downloadTelegramFile(doc.file_id);
      const fileName = doc.file_name ?? "file";
      const mime = doc.mime_type ?? "application/octet-stream";
      const lower = fileName.toLowerCase();

      const promptText =
        caption || `این فایل (${fileName}) را با دقت بررسی کن، خلاصه و تحلیل کاملی ارائه بده و اگر نکته مهمی دارد بیان کن.`;

      let input: unknown;
      if (mime === "application/pdf" || lower.endsWith(".pdf")) {
        input = [
          { type: "document", mime_type: "application/pdf", data: bytesToBase64(bytes) },
          { type: "text", text: promptText },
        ];
      } else if (mime.startsWith("image/")) {
        input = [
          { type: "image", mime_type: mime, data: bytesToBase64(bytes) },
          { type: "text", text: promptText },
        ];
      } else if (mime.startsWith("audio/")) {
        input = [
          { type: "audio", mime_type: mime, data: bytesToBase64(bytes) },
          { type: "text", text: promptText },
        ];
      } else {
        // Text, code, JSON, CSV, MD, HTML, XML, SQL, etc.
        const decoded = new TextDecoder("utf-8", { fatal: false }).decode(bytes).slice(0, 60000);
        input = `${promptText}\n\n--- محتوای فایل ${fileName} ---\n${decoded}`;
      }

      await handleAIChat(chatId, user, input, "file", `[فایل: ${fileName}] ${caption}`, messageId);
    } catch (e) {
      await sendSmartMessage(chatId, `❌ خطا در پردازش فایل: ${e instanceof Error ? e.message : e}`);
    }
    return;
  }

  // 6) Normal Text Message
  if (text) {
    await handleAIChat(chatId, user, text, "text", text, messageId);
  }
}

// ────────────────────────── Entrypoint ──────────────────────────

Deno.serve(async (req) => {
  if (req.method === "GET") {
    return new Response(JSON.stringify({ ok: true, bot: "Ai7AgentBot", status: "running" }), {
      headers: { "Content-Type": "application/json" },
    });
  }

  if (WEBHOOK_SECRET) {
    const headerSecret = req.headers.get("x-telegram-bot-api-secret-token");
    if (headerSecret !== WEBHOOK_SECRET) {
      return new Response("Forbidden", { status: 403 });
    }
  }

  try {
    const update = (await req.json()) as Record<string, unknown>;
    if (update.callback_query) {
      await handleCallback(update.callback_query as Record<string, unknown>);
    } else if (update.message) {
      await handleMessage(update.message as Record<string, unknown>);
    }
  } catch (e) {
    console.error("Update error:", e);
  }

  // Always return 200 so Telegram marks the update as delivered
  return new Response(JSON.stringify({ ok: true }), {
    headers: { "Content-Type": "application/json" },
  });
});
