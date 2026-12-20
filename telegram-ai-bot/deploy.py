import json
import os
import secrets
import urllib.error
import urllib.request
import uuid

SB_TOKEN = os.environ["SB_TOKEN"]
TG_TOKEN = os.environ["TG_TOKEN"]
GEMINI_KEY = os.environ["GEMINI_KEY"]
REF = os.environ["SB_REF"]

BASE_SB = f"https://api.supabase.com/v1/projects/{REF}"
HEADERS_JSON = {
    "Authorization": f"Bearer {SB_TOKEN}",
    "Content-Type": "application/json",
    "User-Agent": "Mozilla/5.0",
}

wh_secret = secrets.token_hex(24)

# 1. Set secrets
sec_payload = [
    {"name": "TELEGRAM_BOT_TOKEN", "value": TG_TOKEN},
    {"name": "GEMINI_API_KEY", "value": GEMINI_KEY},
    {"name": "TELEGRAM_WEBHOOK_SECRET", "value": wh_secret},
]
req = urllib.request.Request(
    f"{BASE_SB}/secrets",
    data=json.dumps(sec_payload).encode(),
    headers=HEADERS_JSON,
    method="POST",
)
with urllib.request.urlopen(req, timeout=30) as r:
    print("SECRETS_STATUS:", r.status)

# 2. Deploy Edge Function via multipart/form-data
index_path = os.path.join(
    os.path.dirname(__file__),
    "supabase",
    "functions",
    "telegram-bot",
    "index.ts",
)
with open(index_path, "rb") as f:
    code = f.read()

boundary = "----SupabaseBoundary" + uuid.uuid4().hex
meta = json.dumps(
    {
        "entrypoint_path": "index.ts",
        "name": "telegram-bot",
        "verify_jwt": False,
    }
)

parts = [
    (
        f"--{boundary}\r\n"
        'Content-Disposition: form-data; name="metadata"\r\n'
        "Content-Type: application/json\r\n\r\n"
        f"{meta}\r\n"
    ).encode(),
    (
        f"--{boundary}\r\n"
        'Content-Disposition: form-data; name="file"; filename="index.ts"\r\n'
        "Content-Type: application/typescript\r\n\r\n"
    ).encode()
    + code
    + b"\r\n",
    f"--{boundary}--\r\n".encode(),
]
body = b"".join(parts)

req2 = urllib.request.Request(
    f"{BASE_SB}/functions/deploy?slug=telegram-bot",
    data=body,
    headers={
        "Authorization": f"Bearer {SB_TOKEN}",
        "Content-Type": f"multipart/form-data; boundary={boundary}",
        "User-Agent": "Mozilla/5.0",
    },
    method="POST",
)
try:
    with urllib.request.urlopen(req2, timeout=90) as r:
        print("DEPLOY_STATUS:", r.status, r.read().decode())
except urllib.error.HTTPError as e:
    print("DEPLOY_ERR:", e.code, e.read().decode())
    raise

# 3. Configure Telegram Webhook
webhook_url = f"https://{REF}.supabase.co/functions/v1/telegram-bot"
tg_base = f"https://api.telegram.org/bot{TG_TOKEN}"


def tg_post(method, payload):
    rq = urllib.request.Request(
        f"{tg_base}/{method}",
        data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(rq, timeout=30) as resp:
        return json.loads(resp.read().decode())


print(
    "SET_WEBHOOK:",
    json.dumps(
        tg_post(
            "setWebhook",
            {
                "url": webhook_url,
                "secret_token": wh_secret,
                "allowed_updates": ["message", "callback_query"],
                "drop_pending_updates": False,
            },
        ),
        ensure_ascii=False,
    ),
)

# 4. Configure Bot Profile & Commands (Persian)
print(
    "SET_NAME:",
    tg_post("setMyName", {"name": "هوش مصنوعی ایجنت | Ai Agent"}),
)
print(
    "SET_SHORT_DESC:",
    tg_post(
        "setMyShortDescription",
        {
            "short_description": "🤖 دستیار هوش مصنوعی ایجنتیک | ویس، ساخت عکس، تحلیل فایل، جستجوی وب و پروفایل شخصی ✨"
        },
    ),
)
print(
    "SET_DESC:",
    tg_post(
        "setMyDescription",
        {
            "description": (
                "سلام! من دستیار هوش مصنوعی پیشرفته، سریع و ایجنتیک تو هستم ✨\n\n"
                "🤖 حالت ایجنتیک با جستجوی زنده گوگل و حافظه گفتگو\n"
                "🎙️ گفتگوی صوتی دوطرفه (ارسال و دریافت ویس)\n"
                "🎨 ساخت عکس حرفه‌ای و تحلیل تصاویر\n"
                "📎 بررسی PDF، کد، CSV و انواع فایل‌ها\n"
                "👤 پروفایل شخصی و دکمه‌های رنگی زیبا\n\n"
                "برای شروع دکمه Start را بزن! 🚀"
            )
        },
    ),
)
print(
    "SET_COMMANDS:",
    tg_post(
        "setMyCommands",
        {
            "commands": [
                {"command": "start", "description": "🏠 شروع و نمایش منوی اصلی"},
                {"command": "agent", "description": "🤖 فعال‌سازی حالت ایجنتیک"},
                {"command": "img", "description": "🎨 ساخت عکس با هوش مصنوعی"},
                {"command": "voice", "description": "🎙️ روشن/خاموش کردن پاسخ صوتی"},
                {"command": "profile", "description": "👤 مشاهده و ویرایش پروفایل من"},
                {"command": "settings", "description": "⚙️ تنظیمات مدل، لحن و صدا"},
                {"command": "reset", "description": "🧹 پاک کردن حافظه گفتگو"},
            ]
        },
    ),
)
print("WEBHOOK_INFO:", json.dumps(tg_post("getWebhookInfo", {}), ensure_ascii=False))
