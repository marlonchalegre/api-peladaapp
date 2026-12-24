ALTER TABLE "Peladas" DROP COLUMN IF EXISTS last_video_check_at;
--;;
ALTER TABLE "Peladas" DROP COLUMN IF EXISTS video_offset_ms;
--;;
ALTER TABLE "Peladas" DROP COLUMN IF EXISTS youtube_video_id;
--;;
ALTER TABLE "Organizations" DROP COLUMN IF EXISTS youtube_channel_id;
--;;
ALTER TABLE "Organizations" DROP COLUMN IF EXISTS youtube_channel_url;
