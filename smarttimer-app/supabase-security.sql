-- 智能定时器 · 安全加固脚本（v1.9.11）
-- 用法：Supabase 控制台 → 左侧 SQL Editor → New query → 粘贴全文 → Run
-- 幂等：可重复执行，不会丢数据。
--
-- 背景：publishable key 是公开的，旧版 RLS 对所有行完全放行，且指令表里
-- 明文存了控制口令 —— 任何人拿到 key 就能读到所有口令、伪造指令控制任意手机。
--
-- 加固后：
--   1. 指令新增 sig/ts/nonce 三列，口令从此不再上云（只传 HMAC 签名）；
--   2. 收紧权限：anon 不能删指令、不能碰 passwd 列、不能改 cmd_text/device；
--   3. 可选：每天自动清理 7 天前的指令，避免日志无限累积。
--
-- 重要：请先执行本脚本，再升级两端的 App / 网页控制台，否则新版客户端
-- 写入的 sig/ts/nonce 列不存在会失败。

-- 1. 新列（签名 / 毫秒时间戳 / 随机数）
ALTER TABLE public.st_commands ADD COLUMN IF NOT EXISTS sig TEXT;
ALTER TABLE public.st_commands ADD COLUMN IF NOT EXISTS ts BIGINT;
ALTER TABLE public.st_commands ADD COLUMN IF NOT EXISTS nonce TEXT;

-- 清空历史遗留的明文口令
UPDATE public.st_commands SET passwd = NULL WHERE passwd IS NOT NULL;

-- 2. 撤销表级权限，改为列级授权
--    关键：passwd 列完全不授予 anon/authenticated，口令从此无法经 API 读取或写入
REVOKE ALL ON TABLE public.st_commands FROM anon, authenticated;
GRANT SELECT (id, device, cmd_text, sig, ts, nonce, source, status, result, created_at, executed_at)
  ON public.st_commands TO anon, authenticated;
GRANT INSERT (device, cmd_text, sig, ts, nonce, source)
  ON public.st_commands TO anon, authenticated;
GRANT UPDATE (status, result, executed_at)
  ON public.st_commands TO anon, authenticated;
-- 故意不授予 DELETE：任何人不能删除指令队列

-- 3. 重建 RLS 策略（不含 DELETE；没对应策略即默认拒绝）
DROP POLICY IF EXISTS st_commands_all ON public.st_commands;
DROP POLICY IF EXISTS st_commands_select ON public.st_commands;
DROP POLICY IF EXISTS st_commands_insert ON public.st_commands;
DROP POLICY IF EXISTS st_commands_update ON public.st_commands;
CREATE POLICY st_commands_select ON public.st_commands
  FOR SELECT TO anon, authenticated USING (true);
CREATE POLICY st_commands_insert ON public.st_commands
  FOR INSERT TO anon, authenticated WITH CHECK (true);
CREATE POLICY st_commands_update ON public.st_commands
  FOR UPDATE TO anon, authenticated USING (true) WITH CHECK (true);

-- 4. st_state 同样去掉 DELETE 能力（只留最新状态快照）
REVOKE DELETE ON TABLE public.st_state FROM anon, authenticated;
DROP POLICY IF EXISTS st_state_all ON public.st_state;
DROP POLICY IF EXISTS st_state_select ON public.st_state;
DROP POLICY IF EXISTS st_state_insert ON public.st_state;
DROP POLICY IF EXISTS st_state_update ON public.st_state;
CREATE POLICY st_state_select ON public.st_state
  FOR SELECT TO anon, authenticated USING (true);
CREATE POLICY st_state_insert ON public.st_state
  FOR INSERT TO anon, authenticated WITH CHECK (true);
CREATE POLICY st_state_update ON public.st_state
  FOR UPDATE TO anon, authenticated USING (true) WITH CHECK (true);

-- 5. 可选：指令 7 天自动过期。若项目未启用 pg_cron，此段会跳过且不影响功能。
DO $$
BEGIN
  BEGIN
    CREATE EXTENSION IF NOT EXISTS pg_cron;
    PERFORM cron.unschedule('st_commands_cleanup');
  EXCEPTION WHEN OTHERS THEN NULL;
  END;
  BEGIN
    PERFORM cron.schedule('st_commands_cleanup', '0 3 * * *',
      'DELETE FROM public.st_commands WHERE created_at < now() - interval ''7 days''');
    RAISE NOTICE '已启用指令自动清理（每天 03:00，保留 7 天）';
  EXCEPTION WHEN OTHERS THEN
    RAISE NOTICE 'pg_cron 不可用，跳过自动清理（不影响功能）：%', SQLERRM;
  END;
END $$;

-- 完成。确认：SELECT column_name, column_privileges FROM information_schema.columns
-- WHERE table_name='st_commands'; 中 passwd 不应含 anon 权限。
