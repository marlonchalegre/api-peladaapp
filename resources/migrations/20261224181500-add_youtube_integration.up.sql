ALTER TABLE "Organizations" ADD COLUMN IF NOT EXISTS youtube_channel_url TEXT;
--;;
ALTER TABLE "Organizations" ADD COLUMN IF NOT EXISTS youtube_channel_id TEXT;
--;;
ALTER TABLE "Peladas" ADD COLUMN IF NOT EXISTS youtube_video_id TEXT;
--;;
ALTER TABLE "Peladas" ADD COLUMN IF NOT EXISTS video_offset_ms BIGINT DEFAULT 0;
--;;
ALTER TABLE "Peladas" ADD COLUMN IF NOT EXISTS last_video_check_at TIMESTAMPTZ;
