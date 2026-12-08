-- 智能定时器 · Supabase 云端指令通道建表脚本
-- 用法：Supabase 控制台 → 左侧 SQL Editor → New query → 粘贴全文 → Run
-- 幂等：可重复执行，不会丢数据（CREATE TABLE IF NOT EXISTS / DROP POLICY IF EXISTS）

-- 1. 指令队列（App 每 5 分钟拉取 pending，执行后回写 done/failed）
CREATE TABLE IF NOT EXISTS public.st_commands (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  device TEXT NOT NULL DEFAULT 'main',
  cmd_text TEXT NOT NULL,
  passwd TEXT,
  source TEXT NOT NULL DEFAULT 'web',
  status TEXT NOT NULL DEFAULT 'pending',
  result TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  executed_at TIMESTAMPTZ
);

-- 2. 状态快照（App 上报定时列表，网页控制台展示）
CREATE TABLE IF NOT EXISTS public.st_state (
  device TEXT PRIMARY KEY,
  payload JSONB NOT NULL DEFAULT '{}'::jsonb,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 3. 授权：publishable key 映射为 Postgres 的 anon 角色
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.st_commands TO anon, authenticated;
GRANT SELECT, INSERT, UPDATE ON TABLE public.st_state TO anon, authenticated;

-- 4. 开启 RLS 并放行（真正的门禁在手机端的口令校验，不依赖数据库权限）
ALTER TABLE public.st_commands ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.st_state ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS st_commands_all ON public.st_commands;
CREATE POLICY st_commands_all ON public.st_commands
  FOR ALL TO anon, authenticated USING (true) WITH CHECK (true);

DROP POLICY IF EXISTS st_state_all ON public.st_state;
CREATE POLICY st_state_all ON public.st_state
  FOR ALL TO anon, authenticated USING (true) WITH CHECK (true);

-- 完成。回到 App：把 Project URL 与 publishable key 发给助手即可接入。
