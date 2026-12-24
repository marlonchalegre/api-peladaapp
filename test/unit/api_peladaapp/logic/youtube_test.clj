(ns api-peladaapp.logic.youtube-test
  (:require
   [api-peladaapp.logic.youtube :as logic.youtube]
   [clojure.test :refer [deftest is testing]]))

(deftest parse-channel-input-test
  (testing "Parses canonical UC channel IDs and URLs"
    (is (= {:type :id :value "UC1234567890123456789012"}
           (logic.youtube/parse-channel-input "UC1234567890123456789012")))
    (is (= {:type :id :value "UC1234567890123456789012"}
           (logic.youtube/parse-channel-input "https://www.youtube.com/channel/UC1234567890123456789012"))))
  (testing "Parses @handles and handle URLs"
    (is (= {:type :handle :value "@minhapelada"}
           (logic.youtube/parse-channel-input "@minhapelada")))
    (is (= {:type :handle :value "@minhapelada"}
           (logic.youtube/parse-channel-input "https://www.youtube.com/@minhapelada")))
    (is (= {:type :handle :value "@minhapelada"}
           (logic.youtube/parse-channel-input "https://www.youtube.com/c/minhapelada"))))
  (testing "Returns nil for invalid or blank inputs"
    (is (nil? (logic.youtube/parse-channel-input "")))
    (is (nil? (logic.youtube/parse-channel-input "https://example.com/foo")))))

(deftest extract-video-id-test
  (testing "Extracts 11-char video ID from various YouTube URL formats"
    (is (= "dQw4w9WgXcQ" (logic.youtube/extract-video-id "dQw4w9WgXcQ")))
    (is (= "dQw4w9WgXcQ" (logic.youtube/extract-video-id "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s")))
    (is (= "dQw4w9WgXcQ" (logic.youtube/extract-video-id "https://youtu.be/dQw4w9WgXcQ?t=10")))
    (is (= "dQw4w9WgXcQ" (logic.youtube/extract-video-id "https://www.youtube.com/live/dQw4w9WgXcQ")))
    (is (= "dQw4w9WgXcQ" (logic.youtube/extract-video-id "https://www.youtube.com/shorts/dQw4w9WgXcQ"))))
  (testing "Returns nil for invalid URLs"
    (is (nil? (logic.youtube/extract-video-id "https://example.com/not-a-video")))))

(deftest uploads-playlist-id-test
  (is (= "UU1234567890" (logic.youtube/uploads-playlist-id "UC1234567890")))
  (is (nil? (logic.youtube/uploads-playlist-id "invalid"))))

(deftest compute-video-offset-ms-test
  (testing "Computes offset from livestream actualStartTime and pelada timer_started_at"
    (let [pelada {:timer-started-at "2026-12-24T20:05:00Z"
                  :scheduled-at "2026-12-24T20:00:00Z"}
          video {:liveStreamingDetails {:actualStartTime "2026-12-24T20:00:00Z"}}]
      (is (= 300000 (logic.youtube/compute-video-offset-ms pelada video)))))
  (testing "Defaults to 0 when actualStartTime is absent"
    (let [pelada {:timer-started-at "2026-12-24T20:05:00Z"}
          video {:snippet {:publishedAt "2026-12-25T10:00:00Z"}}]
      (is (= 0 (logic.youtube/compute-video-offset-ms pelada video))))))

(deftest find-matching-video-test
  (let [pelada {:scheduled-at "2026-12-24T20:00:00Z"
                :timer-started-at "2026-12-24T20:05:00Z"
                :closed-at "2026-12-24T22:00:00Z"}]
    (testing "Prefers livestream whose actualStartTime is within the pelada window"
      (let [videos [{:id "upload-1"
                     :snippet {:publishedAt "2026-12-25T10:00:00Z"}}
                    {:id "stream-1"
                     :snippet {:publishedAt "2026-12-24T19:58:00Z"}
                     :liveStreamingDetails {:actualStartTime "2026-12-24T20:00:00Z"}}]]
        (is (= "stream-1" (:id (logic.youtube/find-matching-video pelada videos))))))
    (testing "Matches upload published within 48h after closed_at"
      (let [videos [{:id "too-old"
                     :snippet {:publishedAt "2026-12-20T10:00:00Z"}}
                    {:id "upload-ok"
                     :snippet {:publishedAt "2026-12-25T09:00:00Z"}}
                    {:id "too-late"
                     :snippet {:publishedAt "2026-12-27T10:00:00Z"}}]]
        (is (= "upload-ok" (:id (logic.youtube/find-matching-video pelada videos))))))))
