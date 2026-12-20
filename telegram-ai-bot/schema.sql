-- Telegram AI Agent Bot Schema
CREATE TABLE IF NOT EXISTS public.bot_users (
  telegram_id BIGINT PRIMARY KEY,
  username TEXT,
  first_name TEXT,
  last_name TEXT,
  display_name TEXT,
  bio TEXT DEFAULT '',
  mode TEXT NOT NULL DEFAULT 'agent',         -- fast | smart | agent | coder
  persona TEXT NOT NULL DEFAULT 'friendly',   -- friendly | formal | concise | teacher
  voice_reply BOOLEAN NOT NULL DEFAULT false,
  tts_voice TEXT NOT NULL DEFAULT 'Kore',
  awaiting_input TEXT,                        -- null | 'image_prompt' | 'edit_name' | 'edit_bio' | 'file_question'
  last_interaction_id TEXT,
  last_bot_text TEXT,
  messages_count INTEGER NOT NULL DEFAULT 0,
  voice_count INTEGER NOT NULL DEFAULT 0,
  images_count INTEGER NOT NULL DEFAULT 0,
  files_count INTEGER NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.bot_messages (
  id BIGSERIAL PRIMARY KEY,
  telegram_id BIGINT NOT NULL REFERENCES public.bot_users(telegram_id) ON DELETE CASCADE,
  role TEXT NOT NULL,                         -- user | model
  kind TEXT NOT NULL DEFAULT 'text',          -- text | voice | image | file
  content TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_bot_messages_user_created
  ON public.bot_messages(telegram_id, created_at DESC);

-- Enable RLS (Edge Function uses service_role key)
ALTER TABLE public.bot_users ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.bot_messages ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "service_role_all_bot_users" ON public.bot_users;
CREATE POLICY "service_role_all_bot_users" ON public.bot_users
  FOR ALL USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');

DROP POLICY IF EXISTS "service_role_all_bot_messages" ON public.bot_messages;
CREATE POLICY "service_role_all_bot_messages" ON public.bot_messages
  FOR ALL USING (auth.role() = 'service_role') WITH CHECK (auth.role() = 'service_role');
