(ns api-peladaapp.youtube-scheduler-test
  (:require
   [api-peladaapp.adapters.youtube :as adapter.youtube]
   [api-peladaapp.config :as config]
   [api-peladaapp.db.organization :as db.organization]
   [api-peladaapp.db.pelada :as db.pelada]
   [api-peladaapp.logic.scheduler :as scheduler]
   [api-peladaapp.test-helpers :as th]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   [java.time Duration Instant]))

(use-fixtures :once th/test-system-fixture)

(deftest test-scheduler-checks-and-matches-pelada-youtube-video
  (let [db-val (-> th/*test-system* :database :database)
        db (if (fn? db-val) (db-val) db-val)
        now (Instant/now)
        closed-at (.minus now (Duration/ofHours 2))
        started-at (.minus now (Duration/ofHours 4))
        stream-start (.minus started-at (Duration/ofMinutes 5))]
    (testing "execute-tasks! matches uploaded YouTube video and respects 3h cooldown"
      (let [org-id (db.organization/insert-organization
                    {:name "YouTube Org"
                     :owner-id nil
                     :youtube-channel-url "https://www.youtube.com/channel/UC1234567890123456789012"
                     :youtube-channel-id "UC1234567890123456789012"}
                    db)
            pelada-id (db.pelada/insert-pelada
                       {:organization-id org-id
                        :scheduled-at (str started-at)
                        :num-teams 2
                        :players-per-team 5}
                       db)
            _ (db.pelada/update-pelada
               pelada-id
               {:status "closed"
                :closed-at (str closed-at)
                :timer-started-at (str started-at)}
               db)
            fetch-calls (atom 0)]
        (with-redefs [config/get-key (fn [k] (if (= k :youtube-api-key) "fake-api-key" nil))
                      adapter.youtube/fetch-recent-channel-videos
                      (fn [_channel-id]
                        (swap! fetch-calls inc)
                        (if (= 1 @fetch-calls)
                          []
                          [{:id "vid12345678"
                            :snippet {:publishedAt (str (.plus closed-at (Duration/ofMinutes 30)))}
                            :liveStreamingDetails {:actualStartTime (str stream-start)}}]))]
          ;; First run: no video yet, sets last_video_check_at
          (scheduler/execute-tasks! db)
          (let [after-first (db.pelada/get-pelada pelada-id db)]
            (is (= 1 @fetch-calls))
            (is (nil? (:youtube-video-id after-first)))
            (is (some? (:last-video-check-at after-first))))

          ;; Immediate second run: skipped because 3h have not elapsed
          (scheduler/execute-tasks! db)
          (is (= 1 @fetch-calls))

          ;; Simulate 4h elapsed since last_video_check_at
          (db.pelada/update-pelada pelada-id {:last-video-check-at (.minus now (Duration/ofHours 4))} db)
          (scheduler/execute-tasks! db)
          (let [after-match (db.pelada/get-pelada pelada-id db)]
            (is (= 2 @fetch-calls))
            (is (= "vid12345678" (:youtube-video-id after-match)))
            (is (= 300000 (:video-offset-ms after-match)))))))))
