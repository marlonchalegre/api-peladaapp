(ns api-peladaapp.logic.youtube
  (:require
   [api-peladaapp.helpers.time :as helpers.time]
   [clojure.string :as str])
  (:import
   [java.time Duration Instant]))

(defn parse-channel-input
  "Parses a YouTube channel URL, @handle, or UC... channel ID.
   Returns {:type :id|:handle :value <str>} or nil."
  [input]
  (let [trimmed (some-> input str/trim)]
    (when (seq trimmed)
      (or (when (re-matches #"UC[A-Za-z0-9_-]{20,}" trimmed)
            {:type :id :value trimmed})
          (when-let [m (re-find #"youtube\.com/channel/(UC[A-Za-z0-9_-]{20,})" trimmed)]
            {:type :id :value (second m)})
          (when (str/starts-with? trimmed "@")
            {:type :handle :value trimmed})
          (when-let [m (re-find #"youtube\.com/(@[A-Za-z0-9_.-]+)" trimmed)]
            {:type :handle :value (second m)})
          (when-let [m (re-find #"youtube\.com/(?:c|user)/([A-Za-z0-9_.-]+)" trimmed)]
            {:type :handle :value (str "@" (second m))})))))

(defn extract-video-id
  "Extracts an 11-char YouTube video ID from a URL or raw ID string."
  [input]
  (let [trimmed (some-> input str/trim)]
    (when (seq trimmed)
      (or (when (re-matches #"[A-Za-z0-9_-]{11}" trimmed)
            trimmed)
          (some-> (re-find #"(?:v=|youtu\.be/|youtube\.com/live/|youtube\.com/shorts/|youtube\.com/embed/)([A-Za-z0-9_-]{11})" trimmed)
                  second)))))

(defn uploads-playlist-id
  "Derives the uploads playlist ID (UU...) from a canonical channel ID (UC...)."
  [channel-id]
  (when (and (string? channel-id) (str/starts-with? channel-id "UC"))
    (str "UU" (subs channel-id 2))))

(defn- safe-instant [v]
  (when v
    (try
      (helpers.time/->instant v)
      (catch Exception _ nil))))

(defn compute-video-offset-ms
  "Computes video_offset_ms so that video_ms = session_time_ms + video_offset_ms.
   When a livestream has actualStartTime, aligns pelada start with stream start.
   Defaults to 0 for pre-recorded uploads."
  [pelada video]
  (let [actual-start (safe-instant (get-in video [:liveStreamingDetails :actualStartTime]))
        pelada-start (or (safe-instant (:timer-started-at pelada))
                         (safe-instant (:scheduled-at pelada)))]
    (if (and actual-start pelada-start)
      (- (.toEpochMilli ^Instant pelada-start)
         (.toEpochMilli ^Instant actual-start))
      0)))

(defn find-matching-video
  "Finds the best matching YouTube video for a closed pelada from a list of video maps.
   Matches livestreams near the pelada window or uploads published within 48h after closed_at."
  [pelada videos]
  (let [closed-at (safe-instant (:closed-at pelada))
        pelada-start (or (safe-instant (:timer-started-at pelada))
                         (safe-instant (:scheduled-at pelada))
                         closed-at)]
    (when (and closed-at pelada-start (seq videos))
      (let [stream-min (.minus ^Instant pelada-start (Duration/ofHours 2))
            stream-max (.plus ^Instant closed-at (Duration/ofHours 2))
            upload-max (.plus ^Instant closed-at (Duration/ofHours 48))
            candidates
            (->> videos
                 (keep (fn [v]
                         (let [actual-start (safe-instant (get-in v [:liveStreamingDetails :actualStartTime]))
                               published-at (safe-instant (get-in v [:snippet :publishedAt]))]
                           (cond
                             (and actual-start
                                  (not (.isBefore actual-start stream-min))
                                  (not (.isAfter actual-start stream-max)))
                             {:video v
                              :priority 0
                              :diff-ms (Math/abs (- (.toEpochMilli actual-start)
                                                    (.toEpochMilli ^Instant pelada-start)))}

                             (and published-at
                                  (not (.isBefore published-at pelada-start))
                                  (not (.isAfter published-at upload-max)))
                             {:video v
                              :priority 1
                              :diff-ms (Math/abs (- (.toEpochMilli published-at)
                                                    (.toEpochMilli ^Instant closed-at)))}

                             :else nil))))
                 (sort-by (juxt :priority :diff-ms)))]
        (:video (first candidates))))))
